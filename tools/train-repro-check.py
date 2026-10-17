"""One reusable local client/server train scene; never touches external game instances."""
import argparse,json,os,socket,subprocess,time,uuid,tomllib,shutil
from pathlib import Path

root=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser();parser.add_argument('--wide',action='store_true');parser.add_argument('--slow',action='store_true');parser.add_argument('--expect-fixed',action='store_true');parser.add_argument('--no-screenshots',action='store_true');parser.add_argument('--large',action='store_true');parser.add_argument('--photon',action='store_true');parser.add_argument('--visual',action='store_true');parser.add_argument('--boundary',action='store_true');parser.add_argument('--no-railways',action='store_true');parser.add_argument('--reload',action='store_true');parser.add_argument('--zoom',action='store_true');parser.add_argument('--label');args=parser.parse_args()
home=root/'build/benchmarks/lod-square256-cache128';out=root/'build/train-repro-evidence'/(args.label or ('wide' if args.wide else 'normal'));out.mkdir(parents=True,exist_ok=True)
fixture_y=128
port=25579
with socket.socket() as probe:probe.bind(('127.0.0.1',port))
extra=[Path('C:/Users/15317/.gradle/caches/9.4.1/transforms/e3a52ebeca6e65cc23f39bcd202cf8c7/transformed/steamrails-1.6.14-beta-local.jar'),Path('C:/Users/15317/.gradle/caches/9.4.1/transforms/61a0de5a062a6a86fc97699d04516fd0/transformed/createbetterfps-1.1.2-local.jar')]
if args.no_railways:extra=extra[1:]
paths=[home/'server/server.properties',home/'server/config/voxy_distant.toml',home/'server/config/create-common.toml',home/'server/world/serverconfig/create-server.toml',home/'client/options.txt',home/'client/config/voxy_distant.toml',home/'client/config/noxy-config.json',home/'client/config/voxy-config.json',home/'client/config/oculus.properties',home/'client/shaderpacks/Photon-Objects-StageA-test.zip']
saved={p:p.read_bytes() if p.exists() else None for p in paths};processes=[];logs=[]
def launch(kind):
    spec=json.loads((root/'build'/('smoke-launch.json' if kind=='server' else 'client-launch.json')).read_text(encoding='utf8'));folders=spec['mod_classes'].split(';distant_smoke')[0]+';distant_smoke%%'+str(root/'build/classes/java/smoke')+';distant_smoke%%'+str(root/'build/resources/smoke')
    command=[a for a in spec['args'] if not a.startswith(('-Dfml.modFolders=','-Xmx','-Xms'))]
    libraries=extra+([Path('C:/Users/15317/.gradle/caches/9.4.1/transforms/17ac836be07cd5aa0fcf5a84143c9527/transformed/oculus-1.20.1-1.8.0.jar')] if kind=='client' else [])
    command[command.index('-cp')+1]+=';'+';'.join(map(str,libraries))
    output=out/kind;output.mkdir(exist_ok=True)
    statefile=output/'states.jsonl'
    if statefile.exists():statefile.unlink()
    legacy=root/'build/moddev'/(kind+'LegacyClasspath.txt');adjusted=out/(kind+'-legacy.txt');adjusted.write_text(legacy.read_text(encoding='utf8')+'\n'+'\n'.join(map(str,libraries)))
    command[1:1]=['-Xmx3G','-Dfile.encoding=UTF-8','-Dfml.modFolders='+folders,'-DlegacyClassPath.file='+str(adjusted),'-DvoxyDistant.lodBenchmark=true','-DvoxyDistant.benchmarkOutput='+str(output),'-DvoxyDistant.trainRepro=true','-DvoxyDistant.createShapeCommands=true']
    if kind=='server':
        command[1:1]=['-DvoxyDistant.createAssemblySmoke=true','-DvoxyDistant.twoCarriages=true','-DvoxyDistant.curvedTrack=true',f'-DvoxyDistant.fixtureY={fixture_y}','-DvoxyDistant.trackEnd=256']
        if args.large:command[1:1]=['-DvoxyDistant.largeBogey=true']
        if args.wide:command[1:1]=['-DvoxyDistant.trackMaterial=railways:create_andesite_wide','-DvoxyDistant.bogeyStyle=railways:wide_default']
        command+=['nogui']
    else:command[1:1]=['-DvoxyDistant.fixedCamera=true'];command+=['--username','LodBench','--width','960','--height','540']
    command+=['--mixin.config','distant_benchmark.mixins.json']
    log=(output/'console.log').open('w',encoding='utf8');logs.append(log);env=os.environ.copy();env['MOD_CLASSES']=folders
    process=subprocess.Popen(command,cwd=home/kind,env=env,stdin=subprocess.PIPE,stdout=log,stderr=subprocess.STDOUT,text=True,encoding='utf8');processes.append(process);return process
def state():
    p=out/'client/states.jsonl';return json.loads(p.read_text(encoding='utf8').splitlines()[-1]) if p.exists() and p.stat().st_size else {}
def wait(test,seconds=120):
    deadline=time.monotonic()+seconds
    while time.monotonic()<deadline:
        if any(p.poll() is not None for p in processes):raise RuntimeError('game exited: '+str(out))
        if test():return
        time.sleep(.25)
    raise TimeoutError(str(state()))
def client(command,**fields):
    identity=uuid.uuid4().hex;p=out/'client/client-command.json';temporary=p.with_suffix('.tmp');temporary.write_text(json.dumps(dict(id=identity,command=command,**fields)));temporary.replace(p)
    ack=out/'client/acks'/f'{identity}.json';wait(ack.exists);result=json.loads(ack.read_text(encoding='utf8'));assert result['result']=='ok',result;return result
def server(command):service.stdin.write(command+'\n');service.stdin.flush()
def snapshot(label,seconds=8):
    time.sleep(seconds);server('distant-train-source');time.sleep(1);data=state();(out/(label+'.json')).write_text(json.dumps(data,indent=2));print(label,json.dumps(data.get('object_diagnostics',{})),flush=True)
    if not args.no_screenshots:
        result=client('screenshot');(out/(label+'-screenshot.json')).write_text(json.dumps(result,indent=2))
try:
    (home/'server/server.properties').write_text(f'server-ip=127.0.0.1\nserver-port={port}\nonline-mode=false\nview-distance=2\nsimulation-distance=2\nlevel-type=minecraft:flat\n')
    (home/'server/config/voxy_distant.toml').write_text('[server]\nradius=64\ngenerateMissingChunks=false\ntotalBandwidthMbps='+('0.25' if args.slow else '32.0')+'\n[debug]\nenabled=true\nverbose=true\nintervalSeconds=2\n')
    (home/'client/config/voxy_distant.toml').write_text('[client]\nreceiveServerLods=false\nradius=32\n[client.localGeneration]\nenabled=false\n[debug]\nenabled=true\nintervalSeconds=2\n')
    (home/'client/options.txt').write_text('lang:en_us\nguiScale:2\nmaxFps:30\nrenderDistance:2\npauseOnLostFocus:false\ntutorialStep:none\n')
    config=home/'client/config/noxy-config.json'
    if not config.exists():config=home/'client/config/voxy-config.json'
    value=json.loads(config.read_text(encoding='utf8'));value.update(enabled=True,ingest_enabled=False,section_render_distance=.5,service_threads=2);config.write_text(json.dumps(value))
    (home/'client/config/oculus.properties').write_text('enableShaders='+str(args.photon).lower()+'\nshaderPack=Photon-Objects-StageA-test.zip\n')
    if args.photon:
        (home/'client/shaderpacks').mkdir(exist_ok=True);shutil.copyfile(root.parent/'noxy/build/rebuild-check/client/shaderpacks/Photon-Objects-StageA-test.zip',home/'client/shaderpacks/Photon-Objects-StageA-test.zip')
    service=launch('server');wait(lambda:'CREATE_REAL_ASSEMBLY_SUCCESS' in (out/'server/console.log').read_text(encoding='utf8'))
    configured=tomllib.loads((home/'server/config/voxy_distant.toml').read_text(encoding='utf8'))['server']['totalBandwidthMbps'];assert configured==(.25 if args.slow else 32),configured
    (out/'effective-config.json').write_text(json.dumps({'totalBandwidthMbps':configured}))
    game=launch('client');wait(lambda:state().get('ready'),180);client('connect',address=f'127.0.0.1:{port}');wait(lambda:state().get('in_world'))
    client('track-range-check')
    server('gamemode spectator LodBench');server('time set noon');server('weather clear');server('gamerule doDaylightCycle false');server('effect give LodBench minecraft:night_vision 999 0 true')
    client('move-camera',x=4,y=fixture_y+28,z=-24,pitch=48);server(f'tp LodBench 4 {fixture_y+28} -24 0 48');snapshot('near',12);server('distant-train-race')
    if args.zoom:
        client('fov',degrees=30);client('move-camera',x=8,y=fixture_y+4,z=-24,pitch=4);server(f'tp LodBench 8 {fixture_y+4} -24 0 4');snapshot('bogey-near-zoom',5);client('fov',degrees=70)
    wait(lambda:'CREATE_SHAPE_RACE ' in (out/'server/console.log').read_text(encoding='utf8'))
    race=json.loads(next(line.split('CREATE_SHAPE_RACE ',1)[1] for line in (out/'server/console.log').read_text(encoding='utf8').splitlines() if 'CREATE_SHAPE_RACE ' in line));(out/'shape-race.json').write_text(json.dumps(race,indent=2))
    if args.expect_fixed:assert race['afterNegativeCancel']==0 and race['newSlots']==2 and race['staleCancelSafe'],race
    if args.boundary:
        for distance in [32]:
            client('move-camera',x=96,y=fixture_y+16,z=-distance,pitch=25);server(f'tp LodBench 96 {fixture_y+16} {-distance} 0 25');snapshot('boundary-'+str(distance),6)
    client('move-camera',x=4,y=fixture_y+60,z=-160,pitch=20);server(f'tp LodBench 4 {fixture_y+60} -160 0 20');snapshot('far',18)
    if args.zoom:
        client('fov',degrees=30);client('move-camera',x=8,y=fixture_y+4,z=-48,pitch=2);server(f'tp LodBench 8 {fixture_y+4} -48 0 2');snapshot('bogey-zoom',8)
    if args.reload:
        client('resource-reload');time.sleep(15);snapshot('after-reload',5)
    if not args.visual:
        server('setworldspawn 4096 100 4096');server('distant-train-unforce');client('move-camera',x=4,y=fixture_y+80,z=-480,pitch=10);server(f'tp LodBench 4 {fixture_y+80} -480 0 10');snapshot('natural-unload',35)
    client('move-camera',x=4,y=fixture_y+28,z=-24,pitch=48);server(f'tp LodBench 4 {fixture_y+28} -24 0 48');snapshot('return',8)
finally:
    try:
        for process in reversed(processes):
            if process.poll() is None:
                if process is processes[0]:
                    try:process.stdin.write('stop\n');process.stdin.flush()
                    except BrokenPipeError:pass
                    try:process.wait(timeout=40)
                    except subprocess.TimeoutExpired:process.terminate();process.wait(timeout=15)
                else:
                    process.terminate();process.wait(timeout=15)
    finally:
        for log in logs:log.close()
        for path,data in saved.items():
            if data is None:
                if path.exists():path.unlink()
            else:path.write_bytes(data)
