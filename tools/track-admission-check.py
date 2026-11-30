"""Reuse the disposable benchmark server; no UI client or world copies."""
from pathlib import Path
import argparse, json, os, queue, subprocess, threading, time

root = Path(__file__).resolve().parents[1]
home = root / 'build/benchmarks/lod-square256-cache128/server'
assert home.is_dir() and (home / 'eula.txt').exists()
parser = argparse.ArgumentParser()
parser.add_argument('--sender', action='store_true')
parser.add_argument('--label', default='before')
options = parser.parse_args()
out = root / ('build/sender-fairness-evidence' if options.sender else 'build/p1-admission-budget-evidence')
out.mkdir(exist_ok=True)
config_paths = [home / p for p in ['config/voxy_distant.toml', 'config/create-common.toml', 'world/serverconfig/create-server.toml']]
configs = {p: p.read_bytes() if p.exists() else None for p in config_paths}
launch = json.loads((root / 'versions/1.20.1-forge/build/smoke-launch.json').read_text(encoding='utf-8'))
folders = launch['mod_classes'] + ';distant_smoke%%' + str(root / 'versions/1.20.1-forge/build/classes/java/smoke') + ';distant_smoke%%' + str(root / 'versions/1.20.1-forge/build/resources/smoke')
args = [a for a in launch['args'] if not a.startswith(('-Dfml.modFolders=', '-Xmx', '-Xms'))]
args[1:1] = ['-Xmx3G', '-Dfile.encoding=UTF-8', '-DvoxyDistant.lodBenchmark=true', '-DvoxyDistant.benchmarkOutput=' + str(out), '-DvoxyDistant.createTrackSmoke=true', '-DvoxyDistant.trackFixtureReadOnly=true', '-Dfml.modFolders=' + folders]
args += ['--mixin.config', 'distant_benchmark.mixins.json', 'nogui']
env = os.environ.copy(); env['MOD_CLASSES'] = folders
process = subprocess.Popen(args, cwd=home, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding='utf8', errors='replace')
lines = queue.Queue()
def read():
    for line in process.stdout: lines.put(line)
threading.Thread(target=read, daemon=True).start()
seen = []; ready = False; retry_at = 0; finishing = False; deadline = time.monotonic() + 150
try:
    with (root / ('.logs/sender-fairness-' + options.label + '.log' if options.sender else '.logs/p1-admission-server.log')).open('w', encoding='utf8') as log:
        while process.poll() is None:
            line = lines.get(timeout=1) if not lines.empty() else ''
            if line:
                log.write(line); log.flush()
                if 'Done (' in line and not ready:
                    ready = True
                    process.stdin.write('distant-track-fixture sender-check\n' if options.sender else 'distant-track-fixture source-state-check\ndistant-track-fixture admission-check\n'); process.stdin.flush()
                if 'SENDER_FAIRNESS_CHECK ' in line:
                    data = json.loads(line.split('SENDER_FAIRNESS_CHECK ', 1)[1])
                    if data.get('busy'): retry_at = time.monotonic() + 1
                    else:
                        seen.append('sender')
                        (out / ('sender-' + options.label + '.json')).write_text(json.dumps(data, indent=2))
                        process.stdin.write('stop\n'); process.stdin.flush()
                if 'TRACK_SOURCE_STATE_CHECK ' in line:
                    data = json.loads(line.split('TRACK_SOURCE_STATE_CHECK ', 1)[1]); seen.append('source-state')
                    (out / 'source-state-after.json').write_text(json.dumps(data, indent=2))
                if 'TRACK_ADMISSION_CHECK ' in line:
                    data = json.loads(line.split('TRACK_ADMISSION_CHECK ', 1)[1])
                    if data.get('busy'): retry_at = time.monotonic() + 1
                    else:
                        seen.append('admission')
                        (out / 'admission-server-after.json').write_text(json.dumps(data, indent=2))
                        finishing = True; retry_at = time.monotonic() + 1
                if 'TRACK_ADMISSION_FINISH_CHECK ' in line:
                    data = json.loads(line.split('TRACK_ADMISSION_FINISH_CHECK ', 1)[1])
                    if data.get('busy'): retry_at = time.monotonic() + 1
                    else:
                        seen.append('released')
                        (out / 'admission-server-released.json').write_text(json.dumps(data, indent=2))
                        process.stdin.write('stop\n'); process.stdin.flush()
                if 'TRACK_' in line or 'SENDER_FAIRNESS_CHECK ' in line or 'Exception' in line or 'ERROR' in line: print(line.rstrip(), flush=True)
            if time.monotonic() > deadline: raise TimeoutError('server checks: ' + str(seen))
            if retry_at and time.monotonic() >= retry_at:
                retry_at = 0
                process.stdin.write('distant-track-fixture ' + ('sender-check' if options.sender else 'admission-finish-check' if finishing else 'admission-check') + '\n'); process.stdin.flush()
            time.sleep(.01)
        result = process.wait(timeout=30)
finally:
    try:
        if process.poll() is None:
            try: process.stdin.write('stop\n'); process.stdin.flush()
            except BrokenPipeError: pass
            try: process.wait(timeout=30)
            except subprocess.TimeoutExpired: process.terminate(); process.wait(timeout=15)
    finally:
        for path, data in configs.items():
            if data is None:
                if path.exists(): path.unlink()
            else: path.write_bytes(data)
assert result == 0 and seen == (['sender'] if options.sender else ['source-state', 'admission', 'released']), (result, seen)
print('SENDER_SERVER_PASS' if options.sender else 'TRACK_ADMISSION_SERVER_PASS', flush=True)
