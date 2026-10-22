"""Installed-package water geometry capture in the existing isolated benchmark environment."""
import argparse,hashlib,json,os,re,shutil,socket,subprocess,time,traceback,zipfile
from pathlib import Path

p=argparse.ArgumentParser();p.add_argument('--output',type=Path,required=True);p.add_argument('--run',action='store_true');p.add_argument('--baseline',action='store_true');p.add_argument('--cost',action='store_true');a=p.parse_args()
root=Path(__file__).resolve().parents[1];workspace=root.parent;client=workspace/'noxy/build/rebuild-check/client';server=root/'build/benchmarks/lod-square256-cache128/server';out=a.output.resolve()
packages=[workspace/'noxy/versions/1.20.1-forge/build/libs/noxy-0.1.31+1.20.1-legacyforge-windows.jar',root/'build/libs/voxy-distant-0.2.63-forge-1.20.1-windows.jar',root/'build/libs/distant-smoke-render-acceptance-0.2.63-forge-1.20.1-test-only.jar']
if a.baseline:packages[:2]=[workspace/'.dist/noxy/rendering-20261022/noxy-0.1.30+1.20.1-legacyforge-windows.jar',workspace/'.dist/noxy/rendering-20261022/voxy-distant-0.2.62-forge-1.20.1-windows.jar']
photon=workspace/'.dist/noxy/rendering-20261022/Photon-Noxy-Rendering-20261022.zip'
assert photon.is_file()
prior_controller=json.loads((root/'build/render-acceptance/track-combined-controller-argv-03.json').read_text(encoding='utf8'))
client_dependencies=[Path(prior_controller[i+1]) for i,value in enumerate(prior_controller) if value=='--runtime-mod']
prior=json.loads((root/'build/render-acceptance/track-combined-03/result.json').read_text(encoding='utf8'))['launch']['server']['argv']
prior_cp=prior[prior.index('-cp')+1].split(';')
server_dependencies=[f for f in prior_cp if any(name in Path(f).name.lower() for name in ['create-','flywheel-','ponder-','registrate-','createthreadedtrains-','embeddium-'])]
assert len(server_dependencies)==6 and all(Path(f).is_file() for f in server_dependencies) and all(f.is_file() for f in client_dependencies)
for package in packages:
    assert package.is_file(),package
    with zipfile.ZipFile(package) as jar:assert jar.testzip() is None
with zipfile.ZipFile(packages[2]) as jar:
    for name in ['WaterGeometrySnapshot','mixin/WaterGeometrySnapshotMixin','mixin/HiddenWindowMixin']:assert 'dev/voxydistant/smoke/'+name+'.class' in jar.namelist()
assert client.is_dir() and server.is_dir()
with socket.socket() as port:port.bind(('127.0.0.1',25680))
if not a.run:print('WATER_LIVE_PREFLIGHT_PASS');raise SystemExit
out.mkdir(parents=True,exist_ok=False);processes={};streams=[];result={'status':'STARTING','packages':{str(f):hashlib.sha256(f.read_bytes()).hexdigest() for f in packages}}
bases=[client/'config',server/'config',server/'world/serverconfig',server/'world/playerdata'];sets={b:{f for f in b.rglob('*') if f.is_file()} for b in bases};saved={f:f.read_bytes() for files in sets.values() for f in files}
for f in [client/'options.txt',client/'optionsof.txt',client/'servers.dat',client/'servers.dat_old',server/'server.properties',server/'world/level.dat',server/'world/level.dat_old']:saved[f]=f.read_bytes() if f.exists() else None
for f in [client/'shaderpacks'/photon.name,client/'shaderpacks'/(photon.name+'.txt')]:saved[f]=f.read_bytes() if f.exists() else None
def save():(out/'result.json').write_text(json.dumps(result,indent=2),encoding='utf8')
def alive():
    if (out/'abort').exists():raise RuntimeError('Run aborted for precondition failure')
    for side,proc in processes.items():
        if proc.poll() is not None:raise RuntimeError(side+' exited '+str(proc.returncode))
def state():
    f=out/'client/states.jsonl';return json.loads(f.read_text(encoding='utf8').splitlines()[-1]) if f.exists() and f.stat().st_size else {}
def wait(predicate,label,seconds=240):
    end=time.monotonic()+seconds
    while time.monotonic()<end:
        alive()
        if predicate():return
        time.sleep(.2)
    raise TimeoutError(label+' '+str(state()))
def command(name,**fields):
    key=name+'-'+str(time.time_ns());folder=out/'client';f=folder/'client-command.tmp';f.write_text(json.dumps(dict(id=key,command=name,**fields)),encoding='utf8');f.replace(folder/'client-command.json');reply=folder/'acks'/(key+'.json')
    wait(reply.exists,'command '+name,120);value=json.loads(reply.read_text(encoding='utf8'));assert value['result']=='ok',value;return value
def console(text):processes['server'].stdin.write(text+'\n');processes['server'].stdin.flush()
try:
    (client/'mods').rename(out/'restore-mods');(client/'mods').mkdir()
    for package in packages:shutil.copy2(package,client/'mods'/package.name)
    for dependency in client_dependencies:shutil.copy2(dependency,client/'mods'/dependency.name)
    shutil.copy2(photon,client/'shaderpacks'/photon.name)
    (client/'shaderpacks'/(photon.name+'.txt')).write_text('NOXY_WORLD_CURVATURE=true\nPHOTON_SR=false\nTAAU=false\n',encoding='utf8')
    iris=client/'config/oculus.properties';text=iris.read_text(encoding='utf8');text=re.sub(r'(?m)^enableShaders=.*$','enableShaders=false',text);text=re.sub(r'(?m)^shaderPack=.*$','shaderPack='+photon.name,text);iris.write_text(text,encoding='utf8')
    install=json.loads((root/'build/render-acceptance/track-combined-launch-03.json').read_text(encoding='utf8'));spec=json.loads((root/'build/smoke-launch.json').read_text(encoding='utf8'))
    client_args=list(install['argv']);client_args[0]=spec['args'][0];client_args[1:1]=['-DvoxyDistant.hiddenWindow=true','-DvoxyDistant.fixedCamera=true','-DvoxyDistant.lodBenchmark=true','-DvoxyDistant.renderAcceptance=true','-DvoxyDistant.benchmarkOutput='+str(out/'client')]
    for flag,value in [('--width','1920'),('--height','1080'),('--username','LodBench'),('--gameDir',str(client))]:client_args[client_args.index(flag)+1]=value
    folders=spec['mod_classes'].split(';distant_smoke')[0]+';distant_smoke%%'+str(root/'build/classes/java/smoke')+';distant_smoke%%'+str(root/'build/resources/smoke')
    server_args=[v for v in spec['args'] if not v.startswith(('-Dfml.modFolders=','-Xmx','-Xms'))];server_args[1:1]=['-Xmx4G','-DvoxyDistant.lodBenchmark=true','-DvoxyDistant.benchmarkOutput='+str(out/'server'),'-Dfml.modFolders='+folders]
    if a.baseline:
        old_build=root/'.tools/track-sample-worktree/build';old_spec=json.loads((old_build/'smoke-launch.json').read_text(encoding='utf8'));server_args=[v for v in old_spec['args'] if not v.startswith(('-Dfml.modFolders=','-Xmx','-Xms'))];old_folders=old_spec['mod_classes'].split(';distant_smoke')[0]+';distant_smoke%%'+str(root/'build/classes/java/smoke')+';distant_smoke%%'+str(root/'build/resources/smoke');server_args[1:1]=['-Xmx4G','-DvoxyDistant.lodBenchmark=true','-DvoxyDistant.benchmarkOutput='+str(out/'server'),'-Dfml.modFolders='+old_folders];folders=old_folders
    cp_at=server_args.index('-cp')+1;present=server_args[cp_at].split(';');server_args[cp_at]+=';'+';'.join(f for f in server_dependencies if f not in present)
    server_args+=['--port','25680','--nogui']
    for side,args,home in [('server',server_args,server),('client',client_args,client)]:
        folder=out/side;folder.mkdir();stream=(folder/'console.log').open('w',encoding='utf8');streams.append(stream);env=os.environ.copy()
        if side=='server':env['MOD_CLASSES']=folders
        else:env.pop('MOD_CLASSES',None)
        processes[side]=subprocess.Popen(args,cwd=home,env=env,stdin=subprocess.PIPE,stdout=stream,stderr=subprocess.STDOUT,text=True,creationflags=subprocess.CREATE_NO_WINDOW);result.setdefault('pids',{})[side]=processes[side].pid;save()
        if side=='server':wait(lambda:'Done (' in (folder/'console.log').read_text(encoding='utf8',errors='replace'),'server ready')
    wait(lambda:state().get('ready'),'client ready');command('connect',address='127.0.0.1:25680');wait(lambda:state().get('in_world') and state().get('lod_hello'),'handshake');command('receive');command('p0-window',action='options')
    x,y,z=311.36254944560403,171.1789161476868,816.5253820570197
    console('gamemode spectator LodBench');console(f'tp LodBench {x} {y} {z} -24.33327 12.593665');command('move-camera',x=x,y=y,z=z,yaw=-24.33327,pitch=12.593665);command('render-distance',chunks=2);command('fov',degrees=30)
    def drained():
        s=state();return not s.get('rebuild_node_work',True) and all(s.get(k,-1)==0 for k in ['rebuild_tasks','rebuild_running','rebuild_parked','rebuild_queue','rebuild_upload_bytes','rebuild_geometry_results','rebuild_model_processing','rebuild_model_inflight','rebuild_bakeQueue','rebuild_uploadResults','rebuild_uploadedBatches','rebuild_biomeQueue','model_upload_queue'])
    time.sleep(35);wait(drained,'complete mesh drain');time.sleep(5);wait(drained,'stable mesh drain');result['drainedState']=state();result['normal']=command('p0-status');shot=command('screenshot');shutil.copy2(Path(shot['path']),out/'normal.png');result['normalShot']=shot
    command('water-geometry',action='arm',x=880,y=500,width=128,height=64);wait(lambda:command('water-geometry',action='status').get('ready'),'geometry');capture=command('water-geometry',action='status');(out/'normal-geometry.json').write_text(json.dumps(capture),encoding='utf8');result['status']='NORMAL_CAPTURED';save()
    if a.cost:
        command('p0-window',action='start',inner=False,seconds=20);time.sleep(21);window=command('p0-window',action='stop');wait(lambda:command('p0-window',action='stop')['pending']==0,'GPU query drain');window=command('p0-window',action='stop');result['costWindow']=window;result['status']='COST_CAPTURED';save()
    if not a.cost:
        command('water-geometry',action='arm',x=912,y=408,width=96,height=64,suppressSides=True);wait(lambda:command('water-geometry',action='status').get('ready'),'local side ablation');ablation=command('water-geometry',action='status');(out/'local-side-ablation.json').write_text(json.dumps(ablation),encoding='utf8');shot=command('screenshot');shutil.copy2(Path(shot['path']),out/'normal-local-side-B.png')
        command('water-geometry',action='restore');shot=command('screenshot');shutil.copy2(Path(shot['path']),out/'normal-restored-A.png');result['localSideAblation']={'suppressed':ablation['snapshot']['suppressed']};save()
    request=out/'continue.json'
    if a.cost:actions={'photon':not a.baseline,'reload':not a.baseline}
    else:wait(request.exists,'normal review and continuation',600);actions=json.loads(request.read_text(encoding='utf8'))
    if actions.get('photon'):
        command('p0-window',action='shader',enabled=True);command('p0-window',action='curvature',enabled=True);time.sleep(30);wait(drained,'photon mesh drain');result['photon']=command('p0-status');shot=command('screenshot');shutil.copy2(Path(shot['path']),out/'photon.png');result['status']='PHOTON_CAPTURED';save()
        assert result['photon']['sectionRenderDistance']==4 and result['photon']['curvature']['enabled'] and result['photon']['curvature']['contract']==1,result['photon']
        command('p0-window',action='curvature',enabled=False);time.sleep(10);wait(drained,'curvature off drain');result['curvatureOff']=command('p0-status');assert not result['curvatureOff']['curvature']['enabled'];save()
        command('p0-window',action='shader',enabled=False)
        for label,dx,dz,yaw in [('nearshore',48,-96,-24.33327),('lod-move',160,96,155.66673)]:
            command('move-camera',x=x+dx,y=y,z=z+dz,yaw=yaw,pitch=12.593665);time.sleep(15);wait(drained,label+' drain');shot=command('screenshot');shutil.copy2(Path(shot['path']),out/(label+'.png'));result[label]=command('p0-status');save()
        command('move-camera',x=x,y=y,z=z,yaw=-24.33327,pitch=12.593665);time.sleep(10);wait(drained,'return drain')
    if actions.get('reload'):
        command('renderer');time.sleep(15);wait(drained,'reload drain');result['reload']=command('p0-status');result['status']='CAPTURED';save()
except Exception:result['status']='FAILED';result['error']=traceback.format_exc();save();raise
finally:
    errors=[]
    if 'client' in processes and processes['client'].poll() is None:
        try:command('quit')
        except Exception as error:errors.append(repr(error));processes['client'].terminate()
    if 'server' in processes and processes['server'].poll() is None:
        try:console('save-all flush');console('stop')
        except Exception as error:errors.append(repr(error));processes['server'].terminate()
    for side,proc in processes.items():
        try:proc.wait(timeout=90)
        except subprocess.TimeoutExpired:proc.kill();proc.wait(timeout=20);errors.append('killed '+side)
        result.setdefault('exits',{})[side]=proc.returncode
    for stream in streams:stream.close()
    for base,files in sets.items():
        for f in base.rglob('*'):
            if f.is_file() and f not in files:f.unlink()
    for f,data in saved.items():
        if data is None:
            if f.exists():f.unlink()
        else:f.parent.mkdir(parents=True,exist_ok=True);f.write_bytes(data)
    mods=(client/'mods').resolve();assert mods.parent==client.resolve()
    if (out/'restore-mods').exists():shutil.rmtree(mods);(out/'restore-mods').rename(mods)
    result['exactRestore']=all((f.read_bytes() if f.exists() else None)==data for f,data in saved.items());result['cleanupErrors']=errors;save()
