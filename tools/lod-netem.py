"""Route the Windows benchmark client to a dedicated server in a WSL netns.

No TCP proxy: both endpoints keep their original TCP connection and congestion
control. Requires Ubuntu WSL with iproute2, iptables and ethtool.
"""
import argparse
import json
import os
import shlex
from pathlib import Path
import socket
import statistics
import subprocess
import time


def wsl(script):
    result = subprocess.run(
        ['wsl.exe', '-d', 'Ubuntu', '-u', 'root', '--', 'bash', '-se'],
        input=script.encode('utf-8'), stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if result.returncode:
        print(result.stdout.decode('utf-8'), flush=True)
        result.check_returncode()
    return result.stdout.decode('utf-8').strip()


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--rtt-ms', type=float, default=30)
parser.add_argument('--jitter-ms', type=float, default=2, help='Uniform +/- one-way delay variation')
parser.add_argument('--loss-percent', type=float, default=0.25, help='Independent packet loss in each direction')
parser.add_argument('--rate-mbps', type=float, default=0, help='Per-direction wire rate; zero leaves only the mod budget')
parser.add_argument('--placement', choices=['router', 'sender'], default='router', help='Router ingress avoids sender TCP Small Queues interacting with netem; sender reproduces the old setup')
parser.add_argument('--congestion-control', choices=['cubic', 'bbr'], default='cubic', help='Dedicated Linux server TCP congestion control')
parser.add_argument('--preserve-order', action='store_true', help='Keep FIFO packet order despite delay jitter')
parser.add_argument('--bulk-seconds', type=float, default=0, help='Run a continuous TCP sender instead of the game, for transport diagnosis')
parser.add_argument('--bulk-direction', choices=['download', 'upload'], default='download', help='Download uses Linux TCP; upload uses the native Windows sender TCP')
parser.add_argument('--sample-seconds', type=float, default=0.2, help='TCP state sampling interval')
parser.add_argument('--output', type=Path, required=True)
parser.add_argument('command', nargs=argparse.REMAINDER)
args = parser.parse_args()
if args.rtt_ms < 0 or not 0 <= args.jitter_ms <= args.rtt_ms / 2 or not 0 <= args.loss_percent < 100 or args.rate_mbps < 0 or args.bulk_seconds < 0 or args.sample_seconds <= 0:
    parser.error('Invalid delay, jitter, loss or rate')
command = args.command[1:] if args.command[:1] == ['--'] else args.command
if command and args.bulk_seconds:
    parser.error('--bulk-seconds cannot be combined with a game command')
output = args.output.resolve()
output.mkdir(parents=True, exist_ok=False)
namespace = 'vdlod' + str(os.getpid())
host_link = 'vdh' + str(os.getpid())
peer_link = 'vdp' + str(os.getpid())
ingress_link = 'vdi' + str(os.getpid())
chain = 'VDLOD' + str(os.getpid())
keepalive = subprocess.Popen(['wsl.exe', '-d', 'Ubuntu', '-u', 'root', '--', 'bash', '-c',
                              'echo $$; exec sleep 86400'], stdout=subprocess.PIPE, text=True)
keepalive_pid = int(keepalive.stdout.readline())
network = json.loads(wsl('ip -j address show dev eth0'))[0]
front = next(a['local'] for a in network['addr_info'] if a['family'] == 'inet')
gateway = json.loads(wsl('ip -j route show default'))[0]['gateway']
forwarding = wsl('cat /proc/sys/net/ipv4/ip_forward')
front_offloads = wsl('ethtool -k eth0')
offload_names = {'tso': 'tcp-segmentation-offload', 'gso': 'generic-segmentation-offload',
                 'gro': 'generic-receive-offload', 'tx-tcp-mangleid-segmentation': 'tx-tcp-mangleid-segmentation'}
restore_offloads = ' '.join(name + ' ' + ('on' if feature + ': on' in front_offloads else 'off')
                            for name, feature in offload_names.items())
if command:
    command += ['--server-address', front + ':25577', '--server-bind', '0.0.0.0', '--server-netns', namespace]
config = dict(vars(args), output=str(output), command=command, front=front,
              gateway=gateway, namespace=namespace, model='kernel NAT routing, original endpoint TCP',
              veth_mtu=1500, offloads=False, distribution='uniform')
(output / 'config.json').write_text(json.dumps(config, indent=2), encoding='utf-8')
setup = f'''
ip netns add {namespace}
ip link add {host_link} type veth peer name {peer_link}
ip link set {peer_link} netns {namespace}
ip addr add 10.203.0.1/30 dev {host_link}
ip link set {host_link} up
ip netns exec {namespace} ip addr add 10.203.0.2/30 dev {peer_link}
ip netns exec {namespace} ip link set {peer_link} up
ip netns exec {namespace} ip link set lo up
ip netns exec {namespace} ip route add default via 10.203.0.1
{'modprobe tcp_bbr' if args.congestion_control == 'bbr' else ''}
ip netns exec {namespace} sysctl -qw net.ipv4.tcp_congestion_control={args.congestion_control}
ethtool -K {host_link} tso off gso off gro off
ip netns exec {namespace} ethtool -K {peer_link} tso off gso off gro off
ethtool -K eth0 tso off gso off gro off
sysctl -qw net.ipv4.ip_forward=1
ip netns exec {namespace} sysctl -qw net.ipv4.ip_forward=1
iptables -t nat -N {chain}
iptables -t nat -A {chain} -p tcp -j DNAT --to-destination 10.203.0.2:25576
iptables -t nat -A PREROUTING -i eth0 -s {gateway} -p tcp --dport 25577 -j {chain}
iptables -I FORWARD -i {host_link} -j ACCEPT
iptables -I FORWARD -o {host_link} -j ACCEPT
'''
if args.placement == 'router':
    setup += f'''
modprobe ifb
ip link add {ingress_link} type ifb
ip link set {ingress_link} up
ethtool -K {ingress_link} tso off gso off gro off
tc qdisc add dev {host_link} handle ffff: ingress
tc filter add dev {host_link} parent ffff: protocol all matchall action mirred egress redirect dev {ingress_link}
ip netns exec {namespace} tc qdisc add dev {peer_link} root fq
'''
for direction in (1, 2):
    impairment = f'limit 10000 delay {args.rtt_ms / 2}ms'
    if args.jitter_ms:
        # Without "distribution", netem uses uniform variation.
        impairment += f' {args.jitter_ms}ms'
    if args.loss_percent:
        impairment += f' loss random {args.loss_percent}%'
    if args.rate_mbps:
        impairment += f' rate {args.rate_mbps}mbit'
    prefix = f'ip netns exec {namespace} ' if direction == 2 and args.placement == 'sender' else ''
    link = (peer_link if args.placement == 'sender' else ingress_link) if direction == 2 else host_link
    setup += f'{prefix}tc qdisc add dev {link} root handle {direction + 10}: netem {impairment}\n'
    if args.preserve_order:
        setup += f'{prefix}tc qdisc add dev {link} parent {direction + 10}:1 handle {direction + 20}: pfifo limit 10000\n'

stats_script = f'tc -j -s qdisc show dev {host_link}\n' + (f'ip netns exec {namespace} tc -j -s qdisc show dev {peer_link}' if args.placement == 'sender' else f'tc -j -s qdisc show dev {ingress_link}')

def stats():
    return [json.loads(line) for line in wsl(stats_script).splitlines()]

try:
    (output / 'setup.txt').write_text(wsl(setup), encoding='utf-8')
    (output / 'front-offloads-before.txt').write_text(front_offloads, encoding='utf-8')
    (output / 'offloads.txt').write_text(wsl(f'ethtool -k {host_link}\nip netns exec {namespace} ethtool -k {peer_link}'), encoding='utf-8')
    (output / 'environment.txt').write_text(wsl('uname -r\ntc -V\ncat /proc/sys/net/ipv4/tcp_congestion_control'), encoding='utf-8')
    # Echo traverses exactly the same route as the game, including both netem lanes.
    echo_script = '''import socket
with socket.socket() as listener:
    listener.bind(('0.0.0.0',25576)); listener.listen(1); listener.settimeout(15)
    print('READY',flush=True)
    with listener.accept()[0] as stream:
        stream.setsockopt(socket.IPPROTO_TCP,socket.TCP_NODELAY,1)
        stream.settimeout(15)
        while data:=stream.recv(65536): stream.sendall(data)
'''
    with subprocess.Popen(['wsl.exe', '-d', 'Ubuntu', '-u', 'root', '--', 'ip', 'netns', 'exec', namespace,
                           'python3', '-u', '-c', echo_script], stdout=subprocess.PIPE, text=True) as echo_process:
        if echo_process.stdout.readline().strip() != 'READY':
            raise RuntimeError('Echo did not start')
        rtts = []
        with socket.create_connection((front, 25577), timeout=10) as stream:
            stream.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            for _ in range(80):
                start = time.perf_counter()
                stream.sendall(b'netem')
                received = b''
                while len(received) < 5:
                    part = stream.recv(5 - len(received))
                    if not part:
                        raise EOFError('Echo closed')
                    received += part
                assert received == b'netem'
                rtts.append((time.perf_counter() - start) * 1000)
                time.sleep(0.01)
        if echo_process.wait(timeout=20):
            raise RuntimeError('Echo failed')
    ordered = sorted(rtts)
    probe = dict(samples=rtts, min_ms=min(rtts), median_ms=statistics.median(rtts),
                 p05_ms=ordered[4], p95_ms=ordered[75], max_ms=max(rtts))
    (output / 'rtt-probe.json').write_text(json.dumps(probe, indent=2), encoding='utf-8')
    print('NETEM_READY', front + ':25577', json.dumps({k: v for k, v in probe.items() if k != 'samples'}), flush=True)
    (output / 'before.json').write_text(json.dumps(stats(), indent=2), encoding='utf-8')
    if command or args.bulk_seconds:
        bulk_script = f'''import socket,time,json
with socket.socket() as listener:
    listener.bind(('0.0.0.0',25576)); listener.listen(1)
    print('READY',flush=True)
    with listener.accept()[0] as stream:
        stream.setsockopt(socket.IPPROTO_TCP,socket.TCP_NODELAY,1)
        stream.settimeout(30)
        start=time.monotonic(); sent=0; block=b'x'*65536
        while time.monotonic()-start < {args.bulk_seconds}: stream.sendall(block); sent+=len(block)
        stream.shutdown(socket.SHUT_WR)
        while stream.recv(1): pass
        print(json.dumps(dict(sent_bytes=sent,seconds=time.monotonic()-start)),flush=True)
'''
        if args.bulk_direction == 'upload':
            bulk_script = '''import socket,time,json
with socket.socket() as listener:
    listener.setsockopt(socket.SOL_SOCKET,socket.SO_RCVBUF,4194304)
    listener.bind(('0.0.0.0',25576)); listener.listen(1)
    print('READY',flush=True)
    with listener.accept()[0] as stream:
        stream.settimeout(30)
        start=time.monotonic(); received=0
        while data:=stream.recv(262144): received+=len(data)
        print(json.dumps(dict(received_bytes=received,seconds=time.monotonic()-start)),flush=True)
'''
        process = subprocess.Popen(command) if command else subprocess.Popen(
            ['wsl.exe', '-d', 'Ubuntu', '-u', 'root', '--', 'ip', 'netns', 'exec', namespace,
             'python3', '-u', '-c', bulk_script], stdout=subprocess.PIPE, text=True)
        linux_output = '/mnt/' + output.drive[0].lower() + output.as_posix()[2:]
        monitor_script = f'''echo $$
exec > {shlex.quote(linux_output + '/tcp.txt')}
while true; do date +%s.%N; ss -tinm 'sport = :25576'; sleep {args.sample_seconds}; done
'''
        monitor = subprocess.Popen(['wsl.exe', '-d', 'Ubuntu', '-u', 'root', '--', 'ip', 'netns', 'exec', namespace,
                                    'bash', '-c', monitor_script], stdout=subprocess.PIPE, text=True)
        monitor_pid = int(monitor.stdout.readline())
        try:
            if not command:
                if process.stdout.readline().strip() != 'READY':
                    raise RuntimeError('Bulk sender did not start')
                samples = []
                with socket.create_connection((front, 25577), timeout=30) as stream:
                    stream.settimeout(30)
                    start = sampled = time.perf_counter()
                    received = 0
                    if args.bulk_direction == 'upload':
                        stream.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                        stream.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 4194304)
                        block = b'x' * 65536
                        while time.perf_counter() - start < args.bulk_seconds:
                            stream.sendall(block)
                            received += len(block)
                        stream.shutdown(socket.SHUT_WR)
                        while stream.recv(1):
                            pass
                    else:
                        while data := stream.recv(262144):
                            received += len(data)
                            now = time.perf_counter()
                            if now - sampled >= 1:
                                samples.append(dict(seconds=now-start, received_bytes=received))
                                sampled = now
                    seconds = time.perf_counter() - start
                sender = json.loads(process.stdout.readline())
                if sender['sent_bytes' if args.bulk_direction == 'download' else 'received_bytes'] != received:
                    raise AssertionError(f'Incomplete TCP bulk delivery: {sender}, received={received}')
                result = dict(seconds=seconds, received_bytes=received, mbps=received*8/seconds/1e6,
                              samples=samples, sender=sender)
                (output / 'bulk.json').write_text(json.dumps(result, indent=2), encoding='utf-8')
                print('BULK_COMPLETE', result['mbps'], flush=True)
            returncode = process.wait()
        finally:
            wsl(f'kill {monitor_pid}')
            monitor.wait(timeout=10)
    else:
        returncode = 0
    (output / 'after.json').write_text(json.dumps(stats(), indent=2), encoding='utf-8')
    if returncode:
        raise subprocess.CalledProcessError(returncode, command)
finally:
    # Remove only this invocation's interfaces and rules; restore previous forwarding.
    cleanup = f'''
if iptables -t nat -C PREROUTING -i eth0 -s {gateway} -p tcp --dport 25577 -j {chain} 2>/dev/null; then
    iptables -t nat -D PREROUTING -i eth0 -s {gateway} -p tcp --dport 25577 -j {chain}
fi
for direction in -i -o; do
    if iptables -C FORWARD "$direction" {host_link} -j ACCEPT 2>/dev/null; then
        iptables -D FORWARD "$direction" {host_link} -j ACCEPT
    fi
done
if iptables -t nat -S {chain} >/dev/null 2>&1; then
    iptables -t nat -F {chain}
    iptables -t nat -X {chain}
fi
if ip link show {host_link} >/dev/null 2>&1; then ip link del {host_link}; fi
if ip link show {ingress_link} >/dev/null 2>&1; then ip link del {ingress_link}; fi
if ip netns list | grep -Eq '^{namespace}([[:space:]]|$)'; then ip netns del {namespace}; fi
sysctl -qw net.ipv4.ip_forward={forwarding}
ethtool -K eth0 {restore_offloads}
kill {keepalive_pid}
'''
    (output / 'cleanup.txt').write_text(wsl(cleanup), encoding='utf-8')
    keepalive.wait(timeout=10)
