"""Real client/server lifecycle checks, sharing one small disposable scene."""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import time
import uuid
import csv
import math
import tomllib

root = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser()
parser.add_argument('--case', choices=['respawn','recovery','local-cache','server-identity'], required=True)
parser.add_argument('--launch-build',type=Path,default=root/'build')
args = parser.parse_args()
run = root / ('build/server-identity' if args.case=='server-identity' else 'build/gameplay-lifecycle')
server_home, client_home = run / 'server', run / 'client'
server_home.mkdir(parents=True, exist_ok=True)
if not client_home.exists():
    if args.case=='server-identity':
        (client_home/'config').mkdir(parents=True)
        shutil.copyfile(root/'build/benchmarks/lod-square256-cache128/client/config/voxy-config.json',client_home/'config/voxy-config.json')
    else:
        shutil.copytree(root / 'build/benchmarks/lod-square256-cache128/client', client_home)
shutil.copyfile(root / '.run/eula.txt', server_home / 'eula.txt')
(server_home / 'server.properties').write_text('server-ip=127.0.0.1\nserver-port=25576\nonline-mode=false\nview-distance=2\nsimulation-distance=2\nlevel-type=minecraft:flat\n', encoding='utf-8')
(server_home / 'config').mkdir(exist_ok=True)
(server_home / 'config/voxy_distant.toml').write_text('[server]\nradius=8\ngenerateMissingChunks=true\n[debug]\nenabled=true\nverbose=true\nintervalSeconds=2\n', encoding='utf-8')
(client_home / 'config/voxy_distant.toml').write_text('[client]\nreceiveServerLods=false\nradius=8\n[client.localGeneration]\nenabled=false\n', encoding='utf-8')
config_path=client_home/'config/noxy-config.json'
if not config_path.exists():
    config_path=client_home/'config/voxy-config.json'
voxy=json.loads(config_path.read_text())
voxy.update(enabled=True,ingest_enabled=False,section_render_distance=.25,service_threads=4)
config_path.write_text(json.dumps(voxy),encoding='utf-8')
(client_home/'options.txt').write_text('lang:zh_cn\nguiScale:2\nmaxFps:60\nrenderDistance:2\npauseOnLostFocus:false\ntutorialStep:none\n',encoding='utf-8')
out=run/('result-'+args.case+'-'+str(time.time_ns()));out.mkdir()
processes=[];logs=[]
measurements={}

def measure_local(label,start):
    end=state()['nano_time']
    with (out/'client/client-samples.csv').open(encoding='utf-8') as file:
        samples=[r for r in csv.DictReader(file) if start<=int(r['time_ns'])<=end]
    with (out/'client/frames.csv').open(encoding='utf-8') as file:
        frames=sorted(int(r['frame_ns'])/1e6 for r in csv.DictReader(file) if start<=int(r['time_ns'])<=end and r['in_world']=='true')
    threads={}
    with (out/'client/threads.csv').open(encoding='utf-8') as file:
        for r in csv.DictReader(file):
            if start<=int(r['time_ns'])<=end:threads.setdefault((r['id'],r['name']),[]).append(int(r['cpu_ns']))
    measurements[label]={'seconds':(end-start)/1e9,'cpu_seconds':(int(samples[-1]['process_cpu_ns'])-int(samples[0]['process_cpu_ns']))/1e9,
        'frame_p99_ms':frames[math.ceil(len(frames)*.99)-1],'frame_max_ms':frames[-1],
        'thread_cpu_seconds':{name:(values[-1]-values[0])/1e9 for (_,name),values in threads.items()},'state':state()}

def launch(kind,home):
    build=args.launch_build.resolve()
    spec=json.loads((build/('smoke-launch.json' if kind=='server' else 'client-launch.json')).read_text(encoding='utf-8'))
    folders=spec['mod_classes'].split(';distant_smoke')[0]+f';distant_smoke%%{build / "classes/java/smoke"};distant_smoke%%{build / "resources/smoke"}'
    output=out/kind;output.mkdir(exist_ok=True)
    command=[a for a in spec['args'] if not a.startswith(('-Dfml.modFolders=','-Xmx','-Xms'))]
    command[1:1]=['-Xmx3G','-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-Dfml.modFolders='+folders,'-DvoxyDistant.lodBenchmark=true','-DvoxyDistant.benchmarkOutput='+str(output)]
    if kind=='client':command+=['--username','LodBench','--width','960','--height','540']
    log=(output/'console.log').open('w',encoding='utf-8');logs.append(log)
    env=os.environ.copy();env['MOD_CLASSES']=folders
    p=subprocess.Popen(command,cwd=home,env=env,stdin=subprocess.PIPE,stdout=log,stderr=subprocess.STDOUT,text=True,encoding='utf-8');processes.append(p);return p

def state():
    p=out/'client/states.jsonl'
    return json.loads(p.read_text(encoding='utf-8').splitlines()[-1]) if p.exists() and p.stat().st_size else {}

def wait(predicate,seconds=120):
    end=time.monotonic()+seconds
    while time.monotonic()<end:
        if any(p.poll() is not None for p in processes):raise RuntimeError('Game exited; inspect '+str(out))
        if predicate():return
        time.sleep(.25)
    raise TimeoutError(str(state()))

def client(command,**fields):
    identity=uuid.uuid4().hex;p=out/'client/client-command.json';temp=p.with_suffix('.tmp')
    temp.write_text(json.dumps(dict(id=identity,command=command,**fields)),encoding='utf-8');temp.replace(p)
    ack=out/'client/acks'/f'{identity}.json';wait(ack.exists)
    value=json.loads(ack.read_text(encoding='utf-8'))
    if value['result']!='ok':raise AssertionError(value)
    return value

def server(text):
    service.stdin.write(text+'\n');service.stdin.flush()

def epoch():
    p=server_home/'logs/voxy-diagnostics/summary.json'
    if not p.exists():return 0
    events=json.loads(p.read_text(encoding='utf-8'))['latest_by_event'].values()
    return max((row['fields']['epoch'] for row in events if row['event']=='SERVER request' and row['fields']['radius']>0),default=0)

try:
    if args.case=='local-cache':
        world=client_home/'saves/Lifecycle'
        if not world.exists():
            if not (server_home/'world').exists():
                service=launch('server',server_home)
                wait(lambda:'Done (' in (out/'server/console.log').read_text(encoding='utf-8'))
                server('stop');service.wait(timeout=45);processes.remove(service)
            world.parent.mkdir(exist_ok=True);shutil.copytree(server_home/'world',world)
        game=launch('client',client_home);wait(lambda:state().get('ready'));client('open-world',world='Lifecycle')
        wait(lambda:state().get('in_world'));started=state()['nano_time'];client('local-cache-setup');
        wait(lambda:state().get('local_reason')=='范围内已完成',180)
        measure_local('initial',started)
        print('LOCAL_CACHE_FILLED',json.dumps(state(),ensure_ascii=False),flush=True)
        client('disconnect');wait(lambda:state().get('ready'));client('open-world',world='Lifecycle')
        wait(lambda:state().get('in_world'));client('local-cache-setup');time.sleep(8)
        result=state();print('LOCAL_CACHE_REOPENED',json.dumps(result,ensure_ascii=False),flush=True)
        assert result['local_submitted']==0, 'Persisted local LOD generated again'
        client('local-cache-check')
        if state().get('dead'):
            client('respawn');wait(lambda:not state().get('dead'))
        client('local-route-setup');wait(lambda:state().get('y')==180);time.sleep(2)
        client('prediction-toggle',enabled=True)
        started=state()['nano_time']
        client('cruise',waypoints=[[4,0],[4,4],[0,4],[0,0]],speed=22)
        wait(lambda:state().get('cruise_done') is False)
        wait(lambda:state().get('cruise_done'),90)
        wait(lambda:state().get('local_reason')=='范围内已完成' and state().get('prediction_amount')==0 and state().get('prediction_speed')==0,180)
        measure_local('movement',started)
        settled=state();time.sleep(3)
        assert state()['local_checks']==settled['local_checks'], 'Stationary planner rescanned'
        client('move-camera',x=2048,z=0);time.sleep(2);client('local-pause');time.sleep(3)
        paused=state();assert not any(paused[k] for k in ('local_generating','local_converting','local_bytes')), 'Pause retained local work'
        client('local-disable');time.sleep(3)
        assert not any(state()[k] for k in ('local_generating','local_converting','local_bytes')), 'Disable retained local work'
        print('LOCAL_ASYNC_MOVEMENT_PAUSE_PASS',json.dumps(paused,ensure_ascii=False),flush=True)
        client('disconnect');wait(lambda:state().get('ready'))
    else:
        service=launch('server',server_home)
        wait(lambda:'Done (' in (out/'server/console.log').read_text(encoding='utf-8'))
        game=launch('client',client_home);wait(lambda:state().get('ready'));client('connect')
        wait(lambda:state().get('in_world') and state().get('lod_hello'))
        server('gamerule doMobSpawning false\ngamerule keepInventory true\nspawnpoint LodBench 0 80 0\ngamemode creative LodBench')
    if args.case=='server-identity':
        server('execute in minecraft:overworld run tp LodBench 0 100 0')
        wait(lambda:state().get('dimension')=='minecraft:overworld' and state().get('hello_dimension')=='minecraft:overworld')
        config=server_home/'config/voxy_distant.toml'
        wait(lambda:bool(tomllib.loads(config.read_text(encoding='utf-8'))['server']['uuid']))
        identity=tomllib.loads(config.read_text(encoding='utf-8'))['server']['uuid']
        assert str(uuid.UUID(identity))==identity
        first=state();assert first['hello_world']==identity
        assert Path(first['storage_base'])==client_home/'.voxy/saves'/identity
        client('receive');wait(lambda:epoch()>0);time.sleep(5)
        cached=client('identity-cache');assert cached['cache_version']>0 and cached['cache_level']<5
        client('disconnect');wait(lambda:state().get('ready') and state().get('remote_world_id')=='null')
        client('connect',address='localhost:25576')
        wait(lambda:state().get('in_world') and state().get('lod_hello'))
        alias=state();assert (alias['storage_base'],alias['world_id'])==(first['storage_base'],first['world_id'])
        reopened=client('identity-cache');assert reopened['cache_version']>=cached['cache_version'] and reopened['cache_level']<=cached['cache_level']
        server('voxydistant reload');time.sleep(2)
        assert tomllib.loads(config.read_text(encoding='utf-8'))['server']['uuid']==identity
        server('execute in minecraft:the_nether run tp LodBench 0 100 0')
        wait(lambda:state().get('hello_dimension')=='minecraft:the_nether' and state().get('dimension')=='minecraft:the_nether')
        dimension=state();assert dimension['storage_base']==first['storage_base'] and dimension['world_id']!=first['world_id']
        client('disconnect');wait(lambda:state().get('ready'))
        server('stop');service.wait(timeout=45);processes.remove(service)
        properties=server_home/'server.properties'
        properties.write_text(properties.read_text(encoding='utf-8').replace('server-port=25576','server-port=25577'),encoding='utf-8')
        service=launch('server',server_home);wait(lambda:'Done (' in (out/'server/console.log').read_text(encoding='utf-8'))
        client('connect',address='127.0.0.1:25577');wait(lambda:state().get('in_world') and state().get('lod_hello'))
        assert state()['hello_world']==identity and state()['storage_base']==first['storage_base']
        client('disconnect');wait(lambda:state().get('ready'))
        server('stop');service.wait(timeout=45);processes.remove(service)
        properties.write_text(properties.read_text(encoding='utf-8').replace('server-port=25577','server-port=25576'),encoding='utf-8')
        custom='12345678-1234-5678-9abc-123456789abc'
        text=config.read_text(encoding='utf-8');config.write_text(text.replace('uuid = "'+identity+'"','uuid = "'+custom+'"'),encoding='utf-8')
        service=launch('server',server_home);wait(lambda:'Done (' in (out/'server/console.log').read_text(encoding='utf-8'))
        client('connect');wait(lambda:state().get('in_world') and state().get('lod_hello'))
        assert state()['hello_world']==custom and Path(state()['storage_base'])==client_home/'.voxy/saves'/custom
        assert tomllib.loads(config.read_text(encoding='utf-8'))['server']['uuid']==custom
        client('disconnect');wait(lambda:state().get('ready'))
        server('stop');service.wait(timeout=45);processes.remove(service)
        text=config.read_text(encoding='utf-8');config.write_text(text.replace('uuid = "'+custom+'"','uuid = ""'),encoding='utf-8')
        service=launch('server',server_home);wait(lambda:'Done (' in (out/'server/console.log').read_text(encoding='utf-8'))
        wait(lambda:tomllib.loads(config.read_text(encoding='utf-8')).get('server',{}).get('uuid')==identity)
        client('connect');wait(lambda:state().get('in_world') and state().get('lod_hello'))
        assert state()['hello_world']==identity and state()['storage_base']==first['storage_base']
        measurements={'generated_uuid':identity,'custom_uuid':custom,'first':first,'alias':alias,'dimension':dimension,'cache_version':cached['cache_version'],'cache_level':cached['cache_level']}
        client('disconnect');wait(lambda:state().get('ready'))
        server('stop');service.wait(timeout=45);processes.remove(service)
        text=config.read_text(encoding='utf-8');config.write_text(text.replace('uuid = "'+identity+'"','uuid = "invalid-uuid"'),encoding='utf-8')
        service=launch('server',server_home);service.wait(timeout=45);processes.remove(service)
        invalid=(out/'server/console.log').read_text(encoding='utf-8')
        assert 'Invalid UUID string: invalid-uuid' in invalid and 'Done (' not in invalid
        assert tomllib.loads(config.read_text(encoding='utf-8'))['server']['uuid']=='invalid-uuid'
        config.write_text(text,encoding='utf-8')
        measurements['invalid_uuid_rejected']=True
        print('LIVE_SERVER_IDENTITY_PASS',json.dumps(measurements,ensure_ascii=False),flush=True)
    elif args.case=='respawn':
        server('tp LodBench 1024 100 0')
        client('receive');wait(lambda:epoch()>0);before=epoch()
        server('kill LodBench');wait(lambda:state().get('dead'));client('respawn')
        wait(lambda:not state().get('dead') and epoch()>before)
        print('LIVE_SAME_DIMENSION_RESPAWN_PASS epoch',before,'->',epoch(),flush=True)
        server('execute in minecraft:the_nether run tp LodBench 0 100 0')
        wait(lambda:state().get('dimension')=='minecraft:the_nether' and state().get('hello_dimension')=='minecraft:the_nether')
        before=epoch();server('kill LodBench');wait(lambda:state().get('dead'));client('respawn')
        wait(lambda:state().get('dimension')=='minecraft:overworld' and state().get('hello_dimension')=='minecraft:overworld' and epoch()>before)
        print('LIVE_CROSS_DIMENSION_RESPAWN_PASS',json.dumps(state(),ensure_ascii=False),flush=True)
    elif args.case=='recovery':
        server('tp LodBench 0 100 0\ngamemode spectator LodBench')
        client('receive');wait(lambda:epoch()>0);time.sleep(5)
        before=client('discovery-state');client('rebuild-index')
        wait(lambda:'索引重建完成' in (out/'client/console.log').read_text(encoding='utf-8'))
        time.sleep(3);after=client('discovery-state')
        print('LIVE_INDEX_RECOVERY',before,after,flush=True)
        assert after['regions']>0 and after['generation']>before['generation'], 'Stationary index recovery failed'
        before_epoch=epoch();server('voxydistant import')
        wait(lambda:'import 维护任务已结束' in (out/'server/console.log').read_text(encoding='utf-8'),180)
        wait(lambda:epoch()>before_epoch,15)
        after=client('discovery-state');assert after['regions']>0
        print('LIVE_IMPORT_RECOVERY_PASS',after,flush=True)
    (out/'result.json').write_text(json.dumps(dict(passed=True,case=args.case,state=state(),measurements=measurements,launch_build=str(args.launch_build.resolve())),ensure_ascii=False,indent=2),encoding='utf-8')
finally:
    for p in reversed(processes):
        if p.poll() is None:
            if args.case!='local-cache' and p is service:p.stdin.write('stop\n');p.stdin.flush()
            else:p.terminate()
            try:p.wait(timeout=45)
            except subprocess.TimeoutExpired:p.kill();p.wait()
    for log in logs:log.close()
    print('ARTIFACTS',out,flush=True)
