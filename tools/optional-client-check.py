"""Real Forge clients with/without VD and a vanilla-protocol peer, in one small scene."""
import json
import os
from pathlib import Path
import shutil
import shlex
import socket
import struct
import subprocess
import time
import zlib

root = Path(__file__).resolve().parents[1]
run = root / 'build/optional-login'
run.mkdir(parents=True, exist_ok=False)
processes, logs, results = [], [], {}


def launch(kind, mode='server'):
    home = run / mode
    home.mkdir()
    output = home / 'output'
    output.mkdir()
    (home / 'config').mkdir()
    if kind == 'server':
        (home / 'eula.txt').write_text('eula=true\n')
        (home / 'server.properties').write_text('server-ip=127.0.0.1\nserver-port=25576\nonline-mode=false\nview-distance=2\nsimulation-distance=2\nlevel-type=minecraft:flat\n')
        (home / 'config/voxy_distant.toml').write_text('[server]\nradius=8\ngenerateMissingChunks=false\n')
    else:
        (home / 'options.txt').write_text('maxFps:30\nrenderDistance:2\npauseOnLostFocus:false\ntutorialStep:none\n')
        (home / 'config/voxy_distant.toml').write_text('[client]\nreceiveServerLods=false\n[client.localGeneration]\nenabled=false\n')
    spec = json.loads((root / 'versions/1.20.1-forge/build' / ('smoke-launch.json' if kind == 'server' else 'client-launch.json')).read_text(encoding='utf-8'))
    args = []
    for arg in spec['args']:
        args.extend(shlex.split(Path(arg[1:]).read_text(encoding='utf-8'), comments=True) if arg.startswith('@') else [arg])
    absent = mode == 'absent'
    native_dependencies = [str(p) for p in (root / 'versions/1.20.1-forge/build/generated/jarJar/META-INF/jarjar').glob('*.jar') if p.name.startswith(('rocksdbjni-', 'zstd-jni-'))] if kind == 'server' else []
    excluded = {str(root / 'versions/1.20.1-forge/build/classes/java/main'), str(root / 'versions/1.20.1-forge/build/resources/main')}
    for index, arg in enumerate(args):
        if index and args[index-1] == '-cp':
            args[index] = ';'.join([p for p in arg.split(';') if not (absent and p in excluded) and not ((absent or kind == 'server') and 'noxy-' in p)] + native_dependencies)
        if arg.startswith('-DlegacyClassPath.file='):
            source = Path(arg.split('=', 1)[1])
            entries = source.read_text(encoding='utf-8').splitlines()
            path = home / 'legacy-classpath.txt'
            path.write_text('\n'.join([p for p in entries if not (absent and p in excluded) and not ((absent or kind == 'server') and 'noxy-' in p)] + native_dependencies) + '\n', encoding='utf-8')
            args[index] = '-DlegacyClassPath.file=' + str(path)
    if absent:
        smoke = home / 'smoke-classes'
        (smoke / 'dev/voxydistant/smoke').mkdir(parents=True)
        for file in (root / 'versions/1.20.1-forge/build/classes/java/smoke/dev/voxydistant/smoke').glob('OptionalConnectionCheck*.class'):
            shutil.copy2(file, smoke / 'dev/voxydistant/smoke' / file.name)
        (smoke / 'dev/voxydistant/smoke/ServerSmoke.class').write_bytes((root / 'versions/1.20.1-forge/build/classes/java/smoke/dev/voxydistant/smoke/ServerSmoke.class').read_bytes())
        for index in range(len(args)-2, -1, -1):
            if args[index] == '--mixin.config' and args[index+1] == 'voxy_distant.mixins.json':
                del args[index:index+2]
    folders = '' if absent else spec['mod_classes'].split(';distant_smoke')[0] + ';'
    folders += f'distant_smoke%%{smoke if absent else root / "versions/1.20.1-forge/build/classes/java/smoke"};distant_smoke%%{root / "versions/1.20.1-forge/build/resources/smoke"}'
    args[1:1] = ['-Xmx3G', '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
                 '-Dfml.modFolders=' + folders, '-DvoxyDistant.optionalConnectionCheck=true',
                 '-DvoxyDistant.optionalMode=' + mode, '-DvoxyDistant.benchmarkOutput=' + str(output)]
    if kind == 'client':
        args += ['--username', 'Peer' + mode, '--width', '960', '--height', '540']
    env = os.environ.copy()
    env['MOD_CLASSES'] = folders
    log = (output / 'console.log').open('w', encoding='utf-8')
    logs.append(log)
    process = subprocess.Popen(args, cwd=home, env=env, stdin=subprocess.PIPE, stdout=log, stderr=subprocess.STDOUT, text=True, encoding='utf-8')
    processes.append(process)
    return process, output


def wait(process, predicate, seconds=120):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if predicate():
            return
        if process.poll() is not None:
            raise RuntimeError(f'Process exited: {process.pid}')
        time.sleep(.25)
    raise TimeoutError(f'Process {process.pid} did not reach expected state')


def varint(number):
    value = bytearray()
    while number > 127:
        value.append((number & 127) | 128)
        number >>= 7
    return bytes(value + bytes([number]))


def text(value):
    encoded = value.encode('utf-8')
    return varint(len(encoded)) + encoded


def read_varint(read):
    value = 0
    for shift in range(0, 35, 7):
        byte = read(1)[0]
        value |= (byte & 127) << shift
        if not byte & 128:
            return value
    raise ValueError('Invalid VarInt')


def vanilla_login(server_output):
    with socket.create_connection(('127.0.0.1', 25576), timeout=15) as peer:
        compression = -1

        def read(length):
            value = bytearray()
            while len(value) < length:
                part = peer.recv(length-len(value))
                if not part:
                    raise EOFError('Vanilla peer disconnected')
                value.extend(part)
            return bytes(value)

        def send(packet):
            if compression >= 0:
                packet = varint(len(packet)) + zlib.compress(packet) if len(packet) >= compression else b'\0' + packet
            peer.sendall(varint(len(packet)) + packet)

        def receive():
            data = read(read_varint(read))
            if compression >= 0:
                import io
                stream = io.BytesIO(data)
                raw = read_varint(stream.read)
                data = zlib.decompress(stream.read()) if raw else stream.read()
            import io
            stream = io.BytesIO(data)
            return read_varint(stream.read), stream

        send(b'\0' + varint(763) + text('127.0.0.1') + struct.pack('>H', 25576) + b'\2')
        send(b'\0' + text('PeerVanilla') + b'\0')
        queries = 0
        while True:
            packet, body = receive()
            if packet == 0:
                raise AssertionError('Vanilla login rejected: ' + body.read().decode('utf-8'))
            if packet == 3:
                compression = read_varint(body.read)
            elif packet == 4:
                transaction = read_varint(body.read)
                send(b'\2' + varint(transaction) + b'\0')
                queries += 1
            elif packet == 2:
                break
            else:
                raise AssertionError(f'Unexpected vanilla login packet {packet}')
        while True:
            packet, body = receive()
            if packet == 0x28:  # 1.20.1 ClientboundLoginPacket (Join Game)
                break
            if packet == 0x1A:
                raise AssertionError('Vanilla play rejected: ' + body.read().decode('utf-8'))
        wait(service, lambda: any(p['name'] == 'PeerVanilla' for p in json.loads((server_output / 'server-players.json').read_text())), 15)
        player = next(p for p in json.loads((server_output / 'server-players.json').read_text()) if p['name'] == 'PeerVanilla')
        assert not player['lod_session'] and 'voxy_distant:lod' not in player['handshake_channels'], player
        return {'play_join_received': True, 'unknown_login_queries': queries, 'server_player': player}


try:
    with socket.socket() as probe:
        probe.bind(('127.0.0.1', 25576))
    service, server_output = launch('server')
    wait(service, lambda: 'Done (' in (server_output / 'console.log').read_text(encoding='utf-8'))
    wait(service, lambda: 'VD_OPTIONAL_PREDICATES_PASS' in (server_output / 'console.log').read_text(encoding='utf-8'))
    for mode in ('absent', 'compatible', 'mismatch'):
        client, output = launch('client', mode)
        wait(client, (output / 'client-result.json').exists)
        results[mode] = json.loads((output / 'client-result.json').read_text())
        client.wait(timeout=60)
        assert client.returncode == 0, mode
        if mode != 'mismatch':
            player = next(p for p in json.loads((server_output / 'server-players.json').read_text()) if p['name'] == 'Peer' + mode)
            assert player['lod_session'] == (mode == 'compatible'), player
            assert ('voxy_distant:lod' in player['handshake_channels']) == (mode == 'compatible'), player
            results[mode]['server_player'] = player
        print('OPTIONAL_LOGIN_PASS', mode, results[mode], flush=True)
    results['vanilla'] = vanilla_login(server_output)
    print('OPTIONAL_LOGIN_PASS vanilla', results['vanilla'], flush=True)
    (run / 'results.json').write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding='utf-8')
finally:
    for process in processes[1:]:
        if process.poll() is None:
            process.terminate()
            process.wait(timeout=30)
    if processes and processes[0].poll() is None:
        processes[0].stdin.write('stop\n')
        processes[0].stdin.flush()
        processes[0].wait(timeout=90)
    for log in logs:
        log.close()
    (run / 'exits.json').write_text(json.dumps([p.returncode for p in processes]))
