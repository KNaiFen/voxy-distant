"""Installed-package water geometry capture in the existing isolated benchmark environment."""
import argparse,hashlib,json,os,re,shutil,socket,subprocess,time,traceback,zipfile
from pathlib import Path

p=argparse.ArgumentParser()
p.add_argument('--output',type=Path,required=True)
p.add_argument('--run',action='store_true')
p.add_argument('--cost',action='store_true')
p.add_argument('--noxy-jar',type=Path)
p.add_argument('--vd-jar',type=Path)
p.add_argument('--smoke-jar',type=Path)
p.add_argument('--photon',type=Path)
p.add_argument('--install-launch',type=Path)
p.add_argument('--runtime-mod',type=Path,action='append',default=[])
a=p.parse_args()
root=Path(__file__).resolve().parents[1];workspace=root.parent;client=workspace/'noxy/build/rebuild-check/client';server=root/'build/benchmarks/lod-square256-cache128/server';out=a.output.resolve()
noxy_ver=next(line.split('=',1)[1].strip() for line in (workspace/'noxy/gradle.properties').read_text(encoding='utf8').splitlines() if line.startswith('mod_version'))
vd_ver=re.search(r"(?m)^version\s*=\s*'([^']+)'",(root/'build.gradle').read_text(encoding='utf8')).group(1)
def pick_existing(explicit,candidates,label):
    if explicit is not None:return explicit.resolve()
    for candidate in candidates:
        if candidate.is_file():return candidate.resolve()
    raise FileNotFoundError(f'Missing {label}; checked: {", ".join(str(c) for c in candidates)}')
packages=[
    pick_existing(a.noxy_jar,[workspace/f'noxy/versions/1.20.1-forge/build/libs/noxy-{noxy_ver}+1.20.1-legacyforge-windows.jar',workspace/'.dist/noxy/water-lod-20261023/noxy-0.1.31+1.20.1-legacyforge-windows.jar'],'noxy install jar'),
    pick_existing(a.vd_jar,[root/f'versions/1.20.1-forge/build/libs/voxy-distant-{vd_ver}-windows.jar',workspace/f'.dist/voxy-distant/voxy-distant-{vd_ver}-windows.jar',workspace/'.dist/noxy/water-lod-20261023/voxy-distant-0.2.63-forge-1.20.1-windows.jar'],'voxy-distant install jar'),
    pick_existing(a.smoke_jar,[root/f'versions/1.20.1-forge/build/render-acceptance/distant-smoke-render-acceptance-{vd_ver}-test-only.jar',root/f'versions/1.20.1-forge/build/libs/distant-smoke-render-acceptance-{vd_ver}-test-only.jar',*sorted((root/'versions/1.20.1-forge/build/render-acceptance').glob('distant-smoke-render-acceptance-*-test-only.jar'),reverse=True),*sorted((root/'build/libs').glob('distant-smoke-render-acceptance-*-test-only.jar'),reverse=True)],'render-acceptance smoke jar (build with -I tools/render-acceptance.gradle reobfRenderAcceptanceSmokeJar)'),
]
photon=pick_existing(a.photon,[workspace/'.dist/noxy/rendering-20261022/Photon-Noxy-Rendering-20261022.zip'],'Photon shader pack')
install_launch=pick_existing(a.install_launch,[root/'build/render-acceptance/install-launch.json',root/'versions/1.20.1-forge/build/client-launch.json'],'client launch spec')
smoke_launch=pick_existing(None,[root/'versions/1.20.1-forge/build/smoke-launch.json'],'server smoke launch spec')
spec=json.loads(smoke_launch.read_text(encoding='utf8'))
cp_candidates=[]
for launch_spec in [spec,json.loads((root/'versions/1.20.1-forge/build/client-launch.json').read_text(encoding='utf8'))] if (root/'versions/1.20.1-forge/build/client-launch.json').is_file() else [spec]:
    argv=launch_spec.get('args') or launch_spec.get('argv') or []
    if '-cp' in argv:cp_candidates.extend(argv[argv.index('-cp')+1].split(os.pathsep))
dep_prefixes=['create-','flywheel-','ponder-','registrate-','createthreadedtrains-','embeddium-']
server_dependencies=[]
for prefix in dep_prefixes:
    found=next((f for f in cp_candidates if Path(f).name.lower().startswith(prefix) and Path(f).is_file()),None)
    if found is None:
        matches=sorted((Path.home()/'.gradle/caches').glob(f'*/transforms/*/transformed/{prefix}*.jar'),key=lambda item:item.stat().st_mtime,reverse=True)
        found=str(matches[0]) if matches else None
    if found:server_dependencies.append(found)
client_dependencies=[m.resolve() for m in a.runtime_mod] if a.runtime_mod else sorted(p for p in (client/'mods').glob('*.jar') if not p.name.startswith(('noxy-','voxy-distant-','distant-smoke-')))
assert len(server_dependencies)==6 and all(Path(f).is_file() for f in server_dependencies),f'Expected 6 server dependencies in smoke/client launch or Gradle transforms, found: {server_dependencies}'
assert all(f.is_file() for f in client_dependencies),client_dependencies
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
    mods_root=(client/'mods').resolve()
    (client/'mods').rename(out/'restore-mods');(client/'mods').mkdir()
    for package in packages:shutil.copy2(package,client/'mods'/package.name)
    for dependency in client_dependencies:
        source=out/'restore-mods'/dependency.relative_to(mods_root) if dependency.is_relative_to(mods_root) else dependency
        shutil.copy2(source,client/'mods'/dependency.name)
    shutil.copy2(photon,client/'shaderpacks'/photon.name)
    (client/'shaderpacks'/(photon.name+'.txt')).write_text('NOXY_WORLD_CURVATURE=true\nPHOTON_SR=false\nTAAU=false\n',encoding='utf8')
    iris=client/'config/oculus.properties';text=iris.read_text(encoding='utf8');text=re.sub(r'(?m)^enableShaders=.*$','enableShaders=false',text);text=re.sub(r'(?m)^shaderPack=.*$','shaderPack='+photon.name,text);iris.write_text(text,encoding='utf8')
    install=json.loads(install_launch.read_text(encoding='utf8'))
    client_args=list(install.get('argv') or install['args']);client_args[0]=spec['args'][0];client_args[1:1]=['-DvoxyDistant.hiddenWindow=true','-DvoxyDistant.fixedCamera=true','-DvoxyDistant.lodBenchmark=true','-DvoxyDistant.renderAcceptance=true','-DvoxyDistant.benchmarkOutput='+str(out/'client')]
    for flag,value in [('--width','1920'),('--height','1080'),('--username','LodBench'),('--gameDir',str(client))]:
        if flag in client_args:client_args[client_args.index(flag)+1]=value
        else:client_args+=[flag,value]
    folders=spec['mod_classes'].split(';distant_smoke')[0]+';distant_smoke%%'+str(root/'versions/1.20.1-forge/build/classes/java/smoke')+';distant_smoke%%'+str(root/'versions/1.20.1-forge/build/resources/smoke')
    server_args=[v for v in spec['args'] if not v.startswith(('-Dfml.modFolders=','-Xmx','-Xms'))];server_args[1:1]=['-Xmx4G','-DvoxyDistant.lodBenchmark=true','-DvoxyDistant.benchmarkOutput='+str(out/'server'),'-Dfml.modFolders='+folders]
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
    if a.cost:actions={'photon':True,'reload':True}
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
