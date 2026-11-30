"""Run the isolated dedicated integration harness using a prepared Gradle launch.

Requires versions/1.20.1-forge/build/smoke-launch.json with args and mod_classes from prepareServerRun.
The accepted EULA is copied from .run/eula.txt; this script never changes consent.
"""
import json
import gzip
import argparse
import os
from pathlib import Path
import queue
import shutil
import subprocess
import threading
import time
import tomllib

root = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser()
parser.add_argument('--diagnostics', action='store_true', help='Enable production diagnostics and verify transfer/database log events')
parser.add_argument('--hotspots', action='store_true', help='Measure production chooser/cancellation with synthetic queues')
parser.add_argument('--respawn', action='store_true', help='Check same-dimension and cross-dimension player respawn')
parser.add_argument('--saved-chunk-read', action='store_true', help='Check pending saves without occupying conversion workers')
parser.add_argument('--config-language', choices=['zh_cn', 'en_us'], default='zh_cn', help='Verify upgraded config comments in this language')
options = parser.parse_args()
run = root / 'build' / ('integration-saved-read' if options.saved_chunk_read else 'integration-respawn' if options.respawn else f'integration-{time.time_ns()}')
run.mkdir(exist_ok=options.respawn or options.saved_chunk_read)
shutil.copyfile(root / '.run/eula.txt', run / 'eula.txt')
(run / 'server.properties').write_text(
    'server-ip=127.0.0.1\nserver-port=0\nview-distance=2\nsimulation-distance=2\nlevel-seed=4572357931536778940\n', encoding='utf-8')
if options.diagnostics:
    (run / 'config').mkdir()
    (run / 'config/voxy_distant.toml').write_text(f'configLanguage = "{options.config_language}"\n[debug]\nenabled = true\nverbose = true\nintervalSeconds = 1\n', encoding='utf-8')
launch = json.loads((root / 'versions/1.20.1-forge/build/smoke-launch.json').read_text(encoding='utf-8'))
env = os.environ.copy()
env['MOD_CLASSES'] = launch['mod_classes'] + ';distant_smoke%%' + str(root / 'versions/1.20.1-forge/build/classes/java/smoke') + ';distant_smoke%%' + str(root / 'versions/1.20.1-forge/build/resources/smoke')
args = [arg for arg in launch['args'] if not arg.startswith('-Dfml.modFolders=')]
args.insert(1, '-Dfml.modFolders=' + env['MOD_CLASSES'])
args.insert(1, '-Dfile.encoding=UTF-8')
if options.hotspots:
    args.insert(1, '-DvoxyDistant.serverHotspotCheck=true')
if options.respawn:
    args.insert(1, '-DvoxyDistant.respawnCheck=true')
if options.saved_chunk_read:
    args.insert(1, '-DvoxyDistant.savedChunkReadCheck=true')
if options.diagnostics:
    args.insert(1, '-DvoxyDistant.diagnosticLogCheck=true')
process = subprocess.Popen(args, cwd=run, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                           stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace')
lines = queue.Queue()

def read():
    for line in process.stdout:
        lines.put(line)

threading.Thread(target=read, daemon=True).start()
passed = False
maintenance_stopped = False
deadline = time.monotonic() + 300
(root / '.logs').mkdir(exist_ok=True)
with (root / '.logs/integration-check.log').open('w', encoding='utf-8') as log:
    while process.poll() is None:
        try:
            line = lines.get(timeout=1)
        except queue.Empty:
            line = ''
        if line:
            log.write(line)
            log.flush()
            if 'DISTANT_SMOKE_' in line or 'DISTANT_MAINTENANCE_' in line or 'DISTANT_RESPAWN_' in line or 'SERVER_HOTSPOT' in line or 'SAVED_CHUNK_READ_' in line or 'Exception' in line or 'Error' in line:
                print(line, end='')
            passed |= 'DISTANT_SMOKE_PASS' in line
            if options.hotspots and 'DISTANT_SERVER_HOTSPOT_PASS' in line:
                passed = maintenance_stopped = True
            if options.respawn and 'DISTANT_RESPAWN_PASS' in line:
                passed = maintenance_stopped = True
            if options.saved_chunk_read and 'SAVED_CHUNK_READ_PASS' in line:
                passed = maintenance_stopped = True
            maintenance_stopped |= 'DISTANT_MAINTENANCE_STOP_PASS' in line
        if time.monotonic() > deadline:
            process.stdin.write('voxydistant stats\nstop\n')
            process.stdin.flush()
            break
    try:
        result = process.wait(timeout=30)
    except subprocess.TimeoutExpired:
        process.terminate()
        process.wait(timeout=30)
        result = 124
    while not lines.empty():
        line = lines.get()
        log.write(line)
        if options.saved_chunk_read and 'SAVED_CHUNK_READ_PASS' in line:
            passed = maintenance_stopped = True
        maintenance_stopped |= 'DISTANT_MAINTENANCE_STOP_PASS' in line
print('INTEGRATION_PASS', passed and maintenance_stopped, 'EXIT', result)
if options.diagnostics and not options.hotspots:
    content = (root / '.logs/integration-check.log').read_text(encoding='utf-8')
    events=[]
    for file in (run/'logs/voxy-diagnostics').glob('*.jsonl*'):
        with (gzip.open(file,'rt',encoding='utf-8') if file.suffix=='.gz' else file.open(encoding='utf-8')) as stream:events.extend(json.loads(line) for line in stream)
    summary=json.loads((run/'logs/voxy-diagnostics/summary.json').read_text(encoding='utf-8'))
    assert summary['records'] >= len(events), 'Shutdown summary did not include all retained records'
    assert 'An exception occurred processing Appender VoxyDiagnosticFile' not in content
    assert 'Exception in thread "Voxy diagnostic summary"' not in content
    events.extend(summary['latest_by_event'].values())
    assert 'DISTANT_DIAGNOSTIC_ROTATION_PASS' in content
    assert any(row['event']=='CHECK fields' and row['fields']=={'number':42,'flag':True,'values':{'中文':[1,2]}} for row in events)
    assert any(row['event']=='CHECK snapshot' and row['fields']=={'values':{'before':[3,4]},'pair':'5/6','text':'中文\n"quoted"'} for row in events)
    assert any(row.get('exception_type')=='java.lang.IllegalStateException' and 'expected' in row.get('stacktrace','') for row in events)
    required = ['SERVER cache', 'SERVER send_begin', 'SERVER submitted', 'SERVER receipt',
                'SERVER player_interval', 'SERVER encoded', 'DATABASE interval',
                'SERVER timings', 'SERVER throttle', 'SERVER waits', 'SERVER work_wait', 'CONFIG snapshot', 'RUNTIME mods']
    missing = [marker for marker in required if not any(row['event']==marker for row in events)]
    if not any('SERVER_BATCH_ENCODE' in row.get('fields',{}).get('metrics',{}) for row in events):missing.append('SERVER_BATCH_ENCODE')
    assert all(row['schema']==1 and isinstance(row['epoch_ms'],int) for row in events)
    if missing:
        raise AssertionError(f'Missing diagnostic events: {missing}')
    if 'DISTANT_CONFIG_UPGRADE_PASS' not in content:
        raise AssertionError('Config upgrade integration checks did not finish')
    config = (run / 'config/voxy_distant.toml').read_text(encoding='utf-8')
    values = tomllib.loads(config)
    assert values['configVersion'] == 7 and values['configLanguage'] == options.config_language
    assert values['client']['regionQueryWindow'] == 4
    assert ('同时等待服务端缓存核验' if options.config_language == 'zh_cn' else 'Outstanding region cache checks') in config
    assert values['server']['generation']['columnTimeoutSeconds'] == 60
    assert 'DISTANT_CACHE_ISOLATION_PASS' in content
    assert values['server']['generation']['pauseTriggerTicks'] == 20
    assert ('触发暂停需要连续' if options.config_language == 'zh_cn' else 'Consecutive ticks above pauseAboveMillis') in config
    assert len(list((run / 'config').glob('voxy_distant.toml.v0.*.bak'))) == 1
    print('CONFIG_MIGRATION_LANGUAGE_PASS', options.config_language)
    print('DIAGNOSTICS_PASS', run)
raise SystemExit(0 if passed and maintenance_stopped and result == 0 else 1)
