"""One reusable local client/server train scene; never touches external game instances."""
import argparse,json,os,socket,subprocess,time,uuid,tomllib,shutil,sys
from pathlib import Path

root=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser();parser.add_argument('--wide',action='store_true');parser.add_argument('--slow',action='store_true');parser.add_argument('--expect-fixed',action='store_true');parser.add_argument('--no-screenshots',action='store_true');parser.add_argument('--large',action='store_true');parser.add_argument('--photon',action='store_true');parser.add_argument('--visual',action='store_true');parser.add_argument('--boundary',action='store_true');parser.add_argument('--no-railways',action='store_true');parser.add_argument('--reload',action='store_true');parser.add_argument('--zoom',action='store_true');parser.add_argument('--label');parser.add_argument('--patch',nargs='?',const='default',type=str);parser.add_argument('--batch',action='store_true');parser.add_argument('--styles',nargs='+');parser.add_argument('--representatives',action='store_true');parser.add_argument('--settings-check',action='store_true');parser.add_argument('--motion',action='store_true');parser.add_argument('--upside-down',action='store_true');args=parser.parse_args()
home=root/'build/benchmarks/lod-square256-cache128';out=root/'build/train-repro-evidence'/(args.label or ('wide' if args.wide else 'normal'));out.mkdir(parents=True,exist_ok=True)
fixture_y=128
port=25579
with socket.socket() as probe:probe.bind(('127.0.0.1',port))
def resolve_cached_mod(jar_name,*fallbacks):
    caches=Path.home()/'.gradle/caches'
    matches=sorted(caches.glob(f'*/transforms/*/transformed/{jar_name}'),key=lambda p:p.stat().st_mtime,reverse=True)
    if matches:return matches[0]
    for candidate in fallbacks:
        if candidate.is_file():return candidate
    raise FileNotFoundError(f'Missing transformed mod JAR {jar_name} in {caches}; run Gradle prepareClientRun/railways-compat build first')

extra=[
    resolve_cached_mod('steamrails-1.7.3-local.jar',root.parent/'.upstream/maven/dev/local/ncraft/steamrails/1.7.3-local/steamrails-1.7.3-local.jar'),
    resolve_cached_mod('createbetterfps-1.1.2-local.jar',root.parent/'.upstream/maven/dev/local/ncraft/createbetterfps/1.1.2-local/createbetterfps-1.1.2-local.jar'),
]
if args.no_railways:extra=extra[1:]
if args.patch:
    version=tomllib.loads((root/'railways-compat/src/main/resources/META-INF/mods.toml').read_text(encoding='utf8'))['mods'][0]['version']
    patch=root/'railways-compat/versions/1.20.1-forge/build/devlibs'/f'noxy-railways-compat-{version}.jar' if args.patch=='default' else Path(args.patch).resolve()
    assert patch.is_file(),patch
    extra.append(patch)
paths=[home/'server/server.properties',home/'server/config/voxy_distant.toml',home/'server/config/create-common.toml',home/'server/world/serverconfig/create-server.toml',home/'client/options.txt',home/'client/config/voxy_distant.toml',home/'client/config/noxy-config.json',home/'client/config/voxy-config.json',home/'client/config/oculus.properties',home/'client/shaderpacks/Photon-Noxy-0.4.45.zip']
saved={p:p.read_bytes() if p.exists() else None for p in paths};processes=[];logs=[]
def launch(kind,driver=False):
    spec=json.loads((root/'versions/1.20.1-forge/build'/('smoke-launch.json' if kind=='server' else 'client-launch.json')).read_text(encoding='utf8'));folders=spec['mod_classes'].split(';distant_smoke')[0]+';distant_smoke%%'+str(root/'versions/1.20.1-forge/build/classes/java/smoke')+';distant_smoke%%'+str(root/'versions/1.20.1-forge/build/resources/smoke')
    command=[a for a in spec['args'] if not a.startswith(('-Dfml.modFolders=','-Xmx','-Xms'))]
    command.insert(command.index('-cp'),'-Dlog4j.configurationFile='+(root/'build/moddev'/(kind+'Log4j2.xml')).as_uri())
    libraries=extra+([resolve_cached_mod('oculus-1.20.1-1.8.0.jar',root.parent/'noxy/build/rebuild-check/client/mods/oculus-1.20.1-1.8.0.jar')] if kind=='client' else [])
    command[command.index('-cp')+1]+=';'+';'.join(map(str,libraries))
    output=out/('driver' if driver else kind);output.mkdir(exist_ok=True)
    statefile=output/'states.jsonl'
    if statefile.exists():statefile.unlink()
    legacy=root/'build/moddev'/(kind+'LegacyClasspath.txt');adjusted=out/(kind+'-legacy.txt');adjusted.write_text(legacy.read_text(encoding='utf8')+'\n'+'\n'.join(map(str,libraries)))
    command[1:1]=['-Xmx3G','-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-Dfml.modFolders='+folders,'-DlegacyClassPath.file='+str(adjusted),'-DvoxyDistant.lodBenchmark=true','-DvoxyDistant.benchmarkOutput='+str(output),'-DvoxyDistant.trainRepro=true','-DvoxyDistant.createShapeCommands=true']
    if kind=='server':
        command[1:1]=['-DvoxyDistant.createAssemblySmoke=true','-DvoxyDistant.twoCarriages=true','-DvoxyDistant.curvedTrack=true',f'-DvoxyDistant.fixtureY={fixture_y}','-DvoxyDistant.trackEnd=256']
        if args.motion:command[1:1]=['-DvoxyDistant.bogeyMotionSmoke=true','-DvoxyDistant.driverSeat=true']
        if args.large:command[1:1]=['-DvoxyDistant.largeBogey=true']
        if args.wide:command[1:1]=['-DvoxyDistant.trackMaterial=railways:create_andesite_wide','-DvoxyDistant.bogeyStyle=railways:wide_default']
        command+=['nogui']
    else:command[1:1]=[] if driver else ['-DvoxyDistant.fixedCamera=true'];command+=['--username','ObjectActor' if driver else 'LodBench','--width','640' if driver else '960','--height','360' if driver else '540']
    command+=['--mixin.config','distant_benchmark.mixins.json']
    log=(output/'console.log').open('w',encoding='utf8');logs.append(log);env=os.environ.copy();env['MOD_CLASSES']=folders
    game_home=home/('driver' if driver else kind)
    if driver:
        (game_home/'config').mkdir(parents=True,exist_ok=True)
        for filename in ['noxy-config.json','voxy_distant.toml','oculus.properties']:shutil.copyfile(home/'client/config'/filename,game_home/'config'/filename)
        (game_home/'options.txt').write_text('maxFps:20\nrenderDistance:2\npauseOnLostFocus:false\ntutorialStep:none\n')
        (game_home/'config/oculus.properties').write_text('enableShaders=false\n')
    process=subprocess.Popen(command,cwd=game_home,env=env,stdin=subprocess.PIPE,stdout=log,stderr=subprocess.STDOUT,text=True,encoding='utf8');processes.append(process);return process
def state():
    p=out/'client/states.jsonl';return json.loads(p.read_text(encoding='utf8').splitlines()[-1]) if p.exists() and p.stat().st_size else {}
def wait(test,seconds=120):
    deadline=time.monotonic()+seconds
    while time.monotonic()<deadline:
        if any(p.poll() is not None for p in processes):raise RuntimeError('game exited: '+str(out))
        if test():return
        time.sleep(.25)
    raise TimeoutError(str(state()))
def client(command,driver=False,**fields):
    output=out/('driver' if driver else 'client');identity=uuid.uuid4().hex;p=output/'client-command.json';temporary=p.with_suffix('.tmp');temporary.write_text(json.dumps(dict(id=identity,command=command,**fields)));temporary.replace(p)
    ack=output/'acks'/f'{identity}.json';wait(ack.exists);result=json.loads(ack.read_text(encoding='utf8'));assert result['result']=='ok',result;return result
def server(command):service.stdin.write(command+'\n');service.stdin.flush()
def snapshot(label,seconds=8):
    time.sleep(seconds);server('distant-train-source');time.sleep(1);data=state();(out/(label+'.json')).write_text(json.dumps(data,indent=2));print(label,json.dumps(data.get('object_diagnostics',{})),flush=True)
    if not args.no_screenshots:
        result=client('screenshot');(out/(label+'-screenshot.json')).write_text(json.dumps(result,indent=2))
def server_records(prefix):
    return [json.loads(line.split(prefix,1)[1]) for line in (out/'server/console.log').read_text(encoding='utf8').splitlines() if line.startswith(prefix)]
def batch():
    server('distant-bogey-catalog');wait(lambda:server_records('BOGEY_CATALOG '))
    catalog=server_records('BOGEY_CATALOG ')[-1]
    if args.styles:catalog=[row for row in catalog if row['style'] in args.styles]
    assert catalog,'no matching railways style/size variants'
    (out/'catalog.json').write_text(json.dumps(catalog,indent=2))
    results=[]
    for index,row in enumerate(catalog):
        ready_start=time.monotonic()
        case=f'{index:03d}-{row["style"].replace(":","-")}-{row["size"].replace(":","-")}'
        provider=client('bogey-provider-check',type=row['block'],style=row['style'],size=row['size'])
        assembled=len(server_records('CREATE_REAL_ASSEMBLY_SUCCESS '))
        server('distant-bogey-case '+json.dumps(row['style'])+' '+json.dumps(row['size'])+' '+str(args.upside_down).lower())
        wait(lambda:len(server_records('CREATE_REAL_ASSEMBLY_SUCCESS '))>assembled,45)
        train_id=server_records('CREATE_REAL_ASSEMBLY_SUCCESS ')[-1]['train']
        def current():
            trains=state().get('train_repro',[])
            return len(trains)==2 and all(t['state']['key']['carriage']['trainId']==train_id for t in trains)
        wait(current,30)
        client('fov',degrees=30);client('move-camera',x=8,y=fixture_y+4,z=-24,pitch=4);server(f'tp LodBench 8 {fixture_y+4} -24 0 4');time.sleep(3)
        near=state()
        if args.representatives:
            shot=client('screenshot');(out/(case+'-near-screenshot.json')).write_text(json.dumps(shot,indent=2))
        client('move-camera',x=8,y=fixture_y+4,z=-48,pitch=2);server(f'tp LodBench 8 {fixture_y+4} -48 0 2')
        wait(lambda:state().get('object_diagnostics',{}).get('trainReadyShapes')==2,30);ready_seconds=time.monotonic()-ready_start;time.sleep(3)
        far=state();diagnostics=far['object_diagnostics']
        assert diagnostics['trainFailed']==0 and diagnostics['unsupportedBogeys']==0,(row,diagnostics)
        if not row['invisible']:assert diagnostics['visibleBogeys']>0,(row,diagnostics)
        assets=[a for a in diagnostics.get('bogeyAssets',[]) if a['type']==row['block'] and a['style']==row['style'] and a['size']==row['size']]
        assert len(assets)==1 and assets[0]['state']=='ready',(row,assets)
        assert assets[0]['parts']==provider['parts'],(row,assets,provider)
        assert len(diagnostics.get('bogeyAssets',[]))==1,(row,diagnostics.get('bogeyAssets'))
        if args.representatives:
            shot=client('screenshot');(out/(case+'-far-screenshot.json')).write_text(json.dumps(shot,indent=2))
        if args.motion:
            server('gamemode creative ObjectActor');server(f'tp ObjectActor 4 {fixture_y+5} -3');before=state();server('distant-train-drive 40');time.sleep(3);during=state();time.sleep(5);after=state()
            positions=lambda data:[(t['state']['x'],t['state']['z']) for t in data['train_repro']]
            assert positions(before)!=positions(during) or positions(before)!=positions(after),(row,'train did not move')
            phases=lambda data:[t.get('wheelPhase') for t in data['train_repro']]
            assert phases(before)!=phases(during) or phases(before)!=phases(after),(row,'wheel phase did not advance')
            (out/(case+'-motion.json')).write_text(json.dumps({'before':before,'during':during,'after':after},indent=2))
        time.sleep(2);steady=state()['object_diagnostics']
        if not args.motion:assert steady['bogeyMeshBytes']==diagnostics['bogeyMeshBytes'] and steady['bogeyGpuReservedBytes']==diagnostics['bogeyGpuReservedBytes'],(row,diagnostics,steady)
        result={'variant':row,'provider':provider,'firstReadySeconds':ready_seconds,'near':near,'far':far,'steady':steady};results.append(result)
        (out/(case+'.json')).write_text(json.dumps(result,indent=2))
        print('BOGEY_VARIANT_PASS',row['style'],row['size'],flush=True)
    (out/'batch-summary.json').write_text(json.dumps({'variants':len(results),'photon':args.photon,'patch':str(patch) if args.patch else None,'passed':True},indent=2))
    client('settings-object-check')
    if args.representatives:
        client('settings-object-menu');shot=client('screenshot');(out/'objects-menu-screenshot.json').write_text(json.dumps(shot,indent=2));client('settings-close')
    client('settings-client-toggle',tracks=False,enabled=False);time.sleep(3);assert state()['object_diagnostics']['bogeyMeshBytes']==0
    client('settings-client-toggle',tracks=False,enabled=True);time.sleep(5)
    client('settings-client-toggle',tracks=True,enabled=False);time.sleep(3);assert state()['object_diagnostics']['trackMeshBytes']==0
    client('settings-client-toggle',tracks=True,enabled=True);time.sleep(5)
    client('resource-reload');time.sleep(15);assert state()['object_diagnostics']['trainFailed']==0
    (out/'lifecycle-final.json').write_text(json.dumps(state(),indent=2))
try:
    (home/'server/server.properties').write_text(f'server-ip=127.0.0.1\nserver-port={port}\nonline-mode=false\nview-distance=2\nsimulation-distance=2\nlevel-type=minecraft:flat\n')
    (home/'server/config/voxy_distant.toml').write_text('[server]\nradius=64\ngenerateMissingChunks=false\ntotalBandwidthMbps='+('0.25' if args.slow else '32.0')+'\n[debug]\nenabled=true\nverbose=true\nintervalSeconds=2\n')
    (home/'client/config/voxy_distant.toml').write_text('[client]\nreceiveServerLods=false\nradius=32\n[client.localGeneration]\nenabled=false\n[debug]\nenabled=true\nintervalSeconds=2\n')
    (home/'client/options.txt').write_text('lang:en_us\nguiScale:2\nmaxFps:30\nrenderDistance:2\npauseOnLostFocus:false\ntutorialStep:none\n')
    config=home/'client/config/noxy-config.json'
    if not config.exists():config=home/'client/config/voxy-config.json'
    value=json.loads(config.read_text(encoding='utf8'));value.update(enabled=True,ingest_enabled=False,section_render_distance=.5,service_threads=2);config.write_text(json.dumps(value))
    (home/'client/config/oculus.properties').write_text('enableShaders='+str(args.photon).lower()+'\nshaderPack=Photon-Noxy-0.4.45.zip\n')
    if args.photon:
        (home/'client/shaderpacks').mkdir(exist_ok=True);shutil.copyfile(root.parent.parent/'mc-shaders/.dist/photon/Photon-Noxy-0.4.45.zip',home/'client/shaderpacks/Photon-Noxy-0.4.45.zip')
    service=launch('server');wait(lambda:'CREATE_REAL_ASSEMBLY_SUCCESS' in (out/'server/console.log').read_text(encoding='utf8'))
    configured=tomllib.loads((home/'server/config/voxy_distant.toml').read_text(encoding='utf8'))['server']['totalBandwidthMbps'];assert configured==(.25 if args.slow else 32),configured
    (out/'effective-config.json').write_text(json.dumps({'totalBandwidthMbps':configured}))
    game=launch('client');wait(lambda:state().get('ready'),180);client('connect',address=f'127.0.0.1:{port}');wait(lambda:state().get('in_world'))
    if args.motion:
        launch('client',True)
        def driver_ready():
            p=out/'driver/states.jsonl';return p.exists() and json.loads(p.read_text(encoding='utf8').splitlines()[-1]).get('ready')
        wait(driver_ready,180);client('connect',driver=True,address=f'127.0.0.1:{port}');time.sleep(4)
    client('track-range-check')
    server('gamemode spectator LodBench');server('time set noon');server('weather clear');server('gamerule doDaylightCycle false');server('effect give LodBench minecraft:night_vision 999 0 true')
    if args.settings_check:
        server('distant-settings-compat-check');wait(lambda:'SETTINGS_COMPAT_PASS' in (out/'server/console.log').read_text(encoding='utf8'),120)
    if args.batch:
        batch();sys.exit(0)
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
