"""Warm-cache season rebuild comparison; run against the prepared isolated client."""
import argparse,csv,hashlib,json,math,statistics,subprocess,sys,time,tomllib,zipfile,shutil,socket,traceback,re,os
from pathlib import Path
p=argparse.ArgumentParser();p.add_argument('--environment',type=Path,required=True);p.add_argument('--timeout',type=int,default=300)
p.add_argument('--preflight','--dry-run',dest='preflight',action='store_true',help='Read-only launch/input audit; never starts games, writes commands or changes the instance')
p.add_argument('--launch-build',type=Path,default=Path(__file__).resolve().parents[1]/'build')
p.add_argument('--server-home',type=Path,help='Existing shared benchmark server; required for preflight')
p.add_argument('--expected-noxy-version',help='Exact Noxy mods.toml version required for preflight')
p.add_argument('--sample-contract',choices=['season-60','a10-260'],default='season-60',help='Explicit FPS contract; --mode model-burst selects a10-260')
p.add_argument('--mode',choices=['season','model-burst','acceptance'],default='season')
p.add_argument('--install-launch',type=Path);p.add_argument('--smoke-jar',type=Path);p.add_argument('--noxy-install',type=Path);p.add_argument('--vd-install',type=Path)
p.add_argument('--runtime-mod',type=Path,action='append',default=[])
p.add_argument('--photon-pack',type=Path);p.add_argument('--photon-options',type=Path);p.add_argument('--output',type=Path)
p.add_argument('--controlled-failure',action='store_true')
p.add_argument('--water-near-probe',action='store_true',help='Short normal-only diagnostic using the optional water smoke hooks')
p.add_argument('--model-upload-probe',action='store_true',help='One complete installed-package model upload event; diagnostic only')
p.add_argument('--beacon-core-probe',action='store_true',help='Minimal normal core integration with a temporary verified-air fixture')
p.add_argument('--beacon-pressure-probe',action='store_true',help='32 real beacon observations with 16 colour segments and subpixel views')
p.add_argument('--beacon-skip-animation',action='store_true',help='Skip previously verified animation for a focused fixture diagnostic')
p.add_argument('--beacon-cost-probe',action='store_true',help='Run the single 32-column normal representative cost sequence')
p.add_argument('--beacon-rear-probe',action='store_true',help='Include resident native transparency behind a distant core at render distance 22')
p.add_argument('--beacon-final-contact',action='store_true',help='Check revised native foreground glass/water and short phase scopes')
p.add_argument('--beacon-graphics-probe',action='store_true',help='Check Fabulous capability gate and restore Fancy on the same installed package')
a=p.parse_args();b=a.environment.resolve();o=b/'out/client'
def acceptance():
 required=['install_launch','smoke_jar','noxy_install','vd_install','server_home','photon_pack','photon_options']
 for name in required:
  if getattr(a,name) is None:p.error('--mode acceptance requires --'+name.replace('_','-'))
 client=b/'client';server=a.server_home.resolve();build=a.launch_build.resolve()
 run=(a.output or build/'render-acceptance'/('run-'+str(time.time_ns()))).resolve()
 if run.exists():raise FileExistsError(run)
 packages=[path.resolve() for path in [a.noxy_install,a.vd_install,a.smoke_jar,*a.runtime_mod]]
 if len({path.name for path in packages})!=len(packages):raise ValueError('Duplicate runtime mod filenames')
 identity={str(path.resolve()):dict(bytes=path.stat().st_size,sha256=hashlib.sha256(path.read_bytes()).hexdigest()) for path in [*packages,a.photon_pack,a.photon_options,a.install_launch]}
 install=json.loads(a.install_launch.read_text(encoding='utf8'));spec=json.loads((build/'smoke-launch.json').read_text(encoding='utf8'))
 if Path(install['cwd']).resolve()!=client.resolve():raise ValueError('install launch cwd differs from isolated client')
 client_args=list(install['argv'])
 for flag,value in [('--width','1920'),('--height','1080'),('--username','LodBench'),('--gameDir',str(client))]:client_args[client_args.index(flag)+1]=value
 client_args[1:1]=['-DvoxyDistant.lodBenchmark=true','-DvoxyDistant.fixedCamera=true','-DvoxyDistant.renderAcceptance=true','-DvoxyDistant.benchmarkOutput='+str(run/'out/client')]
 if a.water_near_probe:client_args[1:1]=['-DvoxyDistant.waterSideAblation=true','-DvoxyDistant.translucentRoiSnapshot=true']
 if a.model_upload_probe:client_args[1:1]=['-DvoxyDistant.modelMetrics=true','-DvoxyDistant.rebuildBench=true']
 if a.beacon_core_probe or a.beacon_pressure_probe or a.beacon_graphics_probe:client_args[1:1]=['-Dnoxy.beaconCorePrototype=true']
 folders=spec['mod_classes'].split(';distant_smoke')[0]+';distant_smoke%%'+str(build/'classes/java/smoke')+';distant_smoke%%'+str(build/'resources/smoke')
 server_args=[v for v in spec['args'] if not v.startswith(('-Dfml.modFolders=','-Xmx','-Xms'))]
 server_args[1:1]=['-Xmx4G','-DvoxyDistant.lodBenchmark=true','-DvoxyDistant.benchmarkOutput='+str(run/'out/server'),'-Dfml.modFolders='+folders]
 if '--port' in server_args:server_args[server_args.index('--port')+1]='25680'
 else:server_args+=['--port','25680']
 if '--nogui' not in server_args:server_args+=['--nogui']
 if 'distant_benchmark.mixins.json' not in server_args:server_args+=['--mixin.config','distant_benchmark.mixins.json']
 report=dict(status='PREFLIGHT',scope='P0 tool self-check only; no product performance qualification',identity=identity,launches={'client':dict(cwd=str(client),argv=client_args),'server':dict(cwd=str(server),argv=server_args)},windows=[],cleanup_errors=[])
 if a.preflight:print(json.dumps(report,indent=2));return
 with socket.socket() as port:port.bind(('127.0.0.1',25680))
 run.mkdir(parents=True);processes={};streams=[];channel_failure=None;mods_moved=False;mods_created=False
 bases=[client/'config',server/'config',server/'world/serverconfig',server/'world/playerdata']
 original_files={base:{f for f in base.rglob('*') if f.is_file()} for base in bases}
 original_dirs={base:({base} if base.exists() else set())|{f for f in base.rglob('*') if f.is_dir()} for base in bases}
 saved={f:f.read_bytes() for files in original_files.values() for f in files}
 extras=[client/'options.txt',client/'optionsof.txt',client/'servers.dat',client/'servers.dat_old',server/'server.properties',server/'world/level.dat',server/'world/level.dat_old',client/'shaderpacks'/a.photon_pack.name,client/'shaderpacks'/(a.photon_pack.name+'.txt')]
 for path in extras:saved[path]=path.read_bytes() if path.exists() else None
 def save(): (run/'result.json').write_text(json.dumps(report,indent=2),encoding='utf8')
 def fail(error,**context):
  report.setdefault('first_failure',dict(error=str(error),**context));save()
 def state():
  path=run/'out/client/states.jsonl'
  return json.loads(path.read_text(encoding='utf8').splitlines()[-1]) if path.exists() and path.stat().st_size else {}
 def alive():
  for side,proc in processes.items():
   if proc.poll() is not None:raise RuntimeError(side+' exited: '+str(proc.returncode))
 def wait(predicate,label):
  end=time.monotonic()+a.timeout
  while time.monotonic()<end:
   alive()
   if predicate():return
   time.sleep(.2)
  raise TimeoutError(label)
 def command(name,**fields):
  nonlocal channel_failure
  if channel_failure:raise RuntimeError('Client command channel stopped: '+channel_failure)
  if processes['client'].poll() is not None:raise RuntimeError('Client already exited before '+name)
  key=name+'-'+str(time.time_ns());folder=run/'out/client';temporary=folder/'client-command.tmp';target=folder/'client-command.json'
  temporary.write_text(json.dumps(dict(id=key,command=name,**fields)),encoding='utf8');temporary.replace(target);reply=folder/'acks'/(key+'.json');end=time.monotonic()+a.timeout
  while time.monotonic()<end:
   if reply.exists():
    try:value=json.loads(reply.read_text(encoding='utf8'))
    except PermissionError:
     report['ackSharingRetries']=report.get('ackSharingRetries',0)+1;time.sleep(.05);continue
    if value['result']!='ok':fail('Client rejected '+name,ack=value);raise RuntimeError(value)
    return value
   if processes['client'].poll() is not None:
    if name=='quit' and processes['client'].returncode==0:return dict(result='ok',exit=0)
    raise RuntimeError('Client exited awaiting '+name)
   time.sleep(.05)
  channel_failure='timeout '+name;fail(channel_failure,id=key);raise TimeoutError(channel_failure)
 def console(text):
  processes['server'].stdin.write(text+'\n');processes['server'].stdin.flush()
 def status(photon):
  value=command('p0-status')
  expected=[0,181.62,32,0,45]
  if any(abs(x-y)>.02 for x,y in zip(value['pose'],expected)):raise RuntimeError('Actual camera differs: '+repr(value))
  if [value['width'],value['height'],value['distance'],value['fov']]!=[1920,1080,2,70] or value['sections']<=0 or value['vsync']:raise RuntimeError('Scene/projection/options precondition: '+repr(value))
  if value['shaders']!=photon or value['fallback'] or ('IrisVoxyRenderPipeline' in value['pipeline'])!=photon:raise RuntimeError('Actual render pipeline differs: '+repr(value))
  if photon and value['pack']!=a.photon_pack.name:raise RuntimeError('Actual Photon pack differs: '+repr(value))
  for program in value['programs'].values():
   if program['patched']!=photon:raise RuntimeError('Terrain program patch identity differs: '+repr(value))
   if photon and (program['frameCounter']==0 or program['blockBytes']>program['bufferBytes']):raise RuntimeError('Invalid UBO evidence: '+repr(value))
  return value
 save()
 try:
  if a.beacon_rear_probe:
   properties=server/'server.properties';text=properties.read_text(encoding='utf8');text,count=re.subn(r'(?m)^view-distance=.*$', 'view-distance=22',text);assert count==1;properties.write_text(text,encoding='utf8')
  mods=client/'mods'
  if mods.exists():mods.rename(run/'restore-mods');mods_moved=True
  mods.mkdir();mods_created=True
  for package in packages:
   source=run/'restore-mods'/package.relative_to(mods.resolve()) if mods_moved and package.is_relative_to(mods.resolve()) else package
   shutil.copy2(source,mods/package.name)
  pack=client/'shaderpacks'/a.photon_pack.name;pack.parent.mkdir(parents=True,exist_ok=True)
  if a.photon_pack.resolve()!=pack.resolve():shutil.copy2(a.photon_pack,pack)
  shader_options=a.photon_options.read_text(encoding='utf8');overrides={'PHOTON_SR':'false','TAAU':'false'}
  lines=shader_options.splitlines();lines=[line for line in lines if not any(line.startswith(key+'=') for key in overrides)];lines += [key+'='+value for key,value in overrides.items()]
  pack.with_name(pack.name+'.txt').write_text('\n'.join(lines)+'\n',encoding='utf8');report['shader_options']=lines
  for name in ['iris.properties','oculus.properties']:
   iris=client/'config'/name;iris.parent.mkdir(parents=True,exist_ok=True);lines=iris.read_text(encoding='utf8').splitlines() if iris.exists() else [];lines=[line for line in lines if not line.startswith(('enableShaders=','shaderPack='))];iris.write_text('\n'.join(lines+['enableShaders=false','shaderPack='+pack.name])+'\n',encoding='utf8')
  config=client/'config/voxy_distant.toml';text=config.read_text(encoding='utf8')
  for section in ['objects','tracks']:
   text,count=re.subn(r'(\[client\.'+section+r'\][^\[]*?\benabled\s*=\s*)(true|false)',r'\g<1>false',text,count=1)
   if count!=1:raise RuntimeError('Missing existing client '+section+' configuration')
  config.write_text(text,encoding='utf8')
  for arg in client_args:
   if arg.startswith(('-Djna.tmpdir=','-Dorg.lwjgl.system.SharedLibraryExtractPath=','-Dio.netty.native.workdir=')):Path(arg.split('=',1)[1]).mkdir(parents=True,exist_ok=True)
  for side,home,argv in [('server',server,server_args),('client',client,client_args)]:
   folder=run/'out'/side;folder.mkdir(parents=True);stream=(folder/'console.log').open('w',encoding='utf8');streams.append(stream)
   env=os.environ.copy()
   if side=='server':env['MOD_CLASSES']=folders
   else:env.pop('MOD_CLASSES',None)
   processes[side]=subprocess.Popen(argv,cwd=home,env=env,stdin=subprocess.PIPE,stdout=stream,stderr=subprocess.STDOUT,text=True)
   if side=='server':wait(lambda:'Done (' in (folder/'console.log').read_text(encoding='utf8',errors='replace'),'server startup')
  wait(lambda:state().get('ready'),'client title');command('connect',address='127.0.0.1:25680');wait(lambda:state().get('in_world') and state().get('lod_hello'),'world and VD handshake')
  command('receive');command('p0-window',action='options')
  if a.beacon_core_probe or a.beacon_pressure_probe or a.beacon_graphics_probe:command('p0-window',action='beacon-config',enabled=True);command('renderer')
  if a.controlled_failure:raise RuntimeError('CONTROLLED_PRECONDITION_FAILURE after connect/receive/options')
  if a.beacon_graphics_probe:
   command('p0-window',action='beacon-config',enabled=True)
   for mode in ['FABULOUS','FANCY']:
    command('p0-window',action='beacon-graphics',mode=mode);command('renderer');time.sleep(3);value=command('p0-status');report[mode]=value;save()
    if value['beaconPipeline']!=(mode=='FANCY') or value['shaderTransparency']!=(mode=='FABULOUS'):raise RuntimeError('Graphics capability gate mismatch')
   report['status']='BEACON_GRAPHICS_GATE_PASS';save();return
  if a.beacon_pressure_probe:
   console('gamemode spectator LodBench');console('tp LodBench 16 300 100 0 0');command('move-camera',x=16,y=300,z=100,yaw=0,pitch=0);command('render-distance',chunks=8);command('fov',degrees=70);time.sleep(5)
   console('execute if blocks 9 298 127 23 319 157 9 270 127 all run say BEACON_PRESSURE_AIR_CONFIRMED')
   wait(lambda:'BEACON_PRESSURE_AIR_CONFIRMED' in (run/'out/server/console.log').read_text(encoding='utf8',errors='replace'),'pressure fixture exact-air check')
   report['beacon_pressure_fixture']=True;save()
   for x in range(10,23,4):
    for z in range(128,157,4):
     console(f'fill {x-1} 298 {z-1} {x+1} 298 {z+1} minecraft:iron_block');console(f'setblock {x} 299 {z} minecraft:beacon')
     for y in range(301,316):console(f'setblock {x} {y} {z} minecraft:'+('red' if y%2==0 else 'blue')+'_stained_glass')
   time.sleep(10);report['pressureNear']=command('p0-status')
   if report['pressureNear']['beacons']['active']!=32:raise RuntimeError('Pressure fixture did not observe 32 active beacons')
   console('setblock 10 316 128 minecraft:green_stained_glass');time.sleep(5);report['pressureRejected']=command('p0-status')
   if not any(s['snapshotStatus']=='SEGMENT_LIMIT_EXCEEDED' for s in report['pressureRejected']['beacons']['sources']):raise RuntimeError('17 segment beacon was not rejected whole')
   console('setblock 10 316 128 minecraft:air');time.sleep(5)
   for name,z,fov in ([('normal',-64,30)] if a.beacon_cost_probe else [('normal',-64,30),('subpixel',-512,70)]):
    console(f'tp LodBench 16 300 {z} 0 0');command('move-camera',x=16,y=300,z=z,yaw=0,pitch=0);command('render-distance',chunks=2);command('fov',degrees=fov);time.sleep(5);report[name]=command('p0-status');report[name+'Shot']=command('screenshot')
    command('p0-window',action='start',inner=False);time.sleep(6);report[name+'Frames']=command('p0-window',action='stop');save()
    if report[name]['beacons']['lod']!=32:raise RuntimeError('Pressure view did not select 32 whole beacons')
   if a.beacon_cost_probe:
    for index,enabled in enumerate([False,False,False,True,True,False,False,True,True,False,False,True,True,False]):
     command('p0-window',action='beacon-config',enabled=enabled);reload_start=time.monotonic();command('renderer');reload_seconds=time.monotonic()-reload_start;time.sleep(30);before=command('p0-status');report.setdefault('beaconReloads',[]).append(dict(index=index,enabled=enabled,seconds=reload_seconds,warmSeconds=30))
     if enabled and before['beacons']['lod']!=32:raise RuntimeError('Cost B did not select 32 columns after reload')
     command('p0-window',action='start',inner=False,seconds=30);time.sleep(31);window=command('p0-window',action='stop');end=time.monotonic()+10
     while window['pending'] and time.monotonic()<end:time.sleep(.1);window=command('p0-window',action='stop')
     rows=window['rows']
     if not rows or window['pending'] or window['drops']/len(rows)>.01 or any(row[2]<0 or row[8]<0 or row[9]!=(15 if enabled else 3) or row[10]<0 for row in rows):raise RuntimeError('Cost scope/query invalid')
     window.update(index=index,enabled=enabled,before=before);report['windows'].append(window);save()
   report['status']='BEACON_COST_CAPTURED' if a.beacon_cost_probe else 'BEACON_PRESSURE_CAPTURED';save();return
  if a.beacon_core_probe:
   console('gamemode spectator LodBench');console('tp LodBench 16 300 100 0 0');command('move-camera',x=16,y=300,z=100,yaw=0,pitch=0);command('render-distance',chunks=8);command('fov',degrees=30);time.sleep(5)
   console('execute if blocks 15 298 127 17 319 129 15 270 127 all run say BEACON_AIR_CONFIRMED')
   wait(lambda:'BEACON_AIR_CONFIRMED' in (run/'out/server/console.log').read_text(encoding='utf8',errors='replace'),'fixture exact-air check')
   console('execute if blocks 14 299 80 18 319 80 14 270 80 all run say BEACON_GLASS_AIR_CONFIRMED')
   wait(lambda:'BEACON_GLASS_AIR_CONFIRMED' in (run/'out/server/console.log').read_text(encoding='utf8',errors='replace'),'glass fixture exact-air check')
   console('execute if blocks 13 298 -49 19 319 -47 13 270 -49 all run say BEACON_NATIVE_AIR_CONFIRMED')
   wait(lambda:'BEACON_NATIVE_AIR_CONFIRMED' in (run/'out/server/console.log').read_text(encoding='utf8',errors='replace'),'native fixture exact-air check')
   report['beacon_fixture']=True;save();console('fill 15 298 127 17 298 129 minecraft:iron_block');console('setblock 16 299 128 minecraft:beacon');console('setblock 16 305 128 minecraft:red_stained_glass');console('setblock 16 310 128 minecraft:blue_stained_glass');time.sleep(10)
   if a.beacon_final_contact:
    console('execute if blocks 13 298 167 19 319 169 13 270 167 all run say BEACON_PREVIOUS_REAR_CLEAN_CONFIRMED');wait(lambda:'BEACON_PREVIOUS_REAR_CLEAN_CONFIRMED' in (run/'out/server/console.log').read_text(encoding='utf8',errors='replace'),'previous rear fixture cleanup verification');report['previousRearFixtureClean']=True
   report['beaconNear']=command('p0-status');console('tp LodBench 16 300 -64 0 0');command('move-camera',x=16,y=300,z=-64,yaw=0,pitch=0);command('render-distance',chunks=2);time.sleep(5)
   report['beaconFar']=command('p0-status');report['beaconFarShot']=command('screenshot');save()
   if not a.beacon_skip_animation:
    report['beaconAnimationStart']=command('p0-status');animation=run/'animation';animation.mkdir()
    from PIL import Image
    for index in range(12):
     shot=command('screenshot');path=Path(shot['path'])
     with Image.open(path) as image:image.crop((920,0,1000,570)).save(animation/(str(index).zfill(2)+'.png'))
     path.unlink();time.sleep(1.5)
    report['beaconAnimationEnd']=command('p0-status')
    if report['beaconAnimationEnd']['tick']-report['beaconAnimationStart']['tick']<320:raise RuntimeError('Animation observation did not cover two rotation periods')
   console('fill 14 299 80 18 319 80 minecraft:blue_stained_glass');time.sleep(3);report['beaconGlass']=command('p0-status');report['beaconGlassShot']=command('screenshot');save()
   console('fill 14 299 80 18 319 80 minecraft:air');time.sleep(2);report['beaconClearShot']=command('screenshot')
   for name,block in [('nativeBlockEntity','minecraft:chest'),('wall','minecraft:stone'),('nativeGlass','minecraft:blue_stained_glass'),('nativeWater','minecraft:water')]:
    if name=='nativeBlockEntity':
     console('setblock 16 301 -48 minecraft:iron_block');console('setblock 16 302 -48 minecraft:chest');console('tp LodBench 16.5 301 -64 0 0');command('move-camera',x=16.5,y=301,z=-64,yaw=0,pitch=0)
    if name=='nativeWater':console('fill 13 298 -49 19 319 -47 minecraft:barrier')
    if name!='nativeBlockEntity':console('fill 14 299 -48 18 318 -48 '+block)
    time.sleep(3);report[name]=command('p0-status',fixtureY=302);report[name+'Shot']=command('screenshot');save()
    if a.beacon_final_contact:
     command('p0-window',action='start',inner=False);time.sleep(6);window=command('p0-window',action='stop');report.setdefault('contactWindows',[]).append(dict(name=name,window=window));save()
     if window['pending'] or window['drops'] or not window['rows'] or any(row[9]!=15 or row[8]<0 or row[10]<0 for row in window['rows']):raise RuntimeError('Beacon local scope self-check failed')
     continue
    if name=='nativeBlockEntity':
     command('p0-window',action='beacon-config',enabled=False);command('renderer');time.sleep(3);report['nativeBEOff']=command('p0-status',fixtureY=302);report['nativeBEOffShot']=command('screenshot')
     command('p0-window',action='beacon-config',enabled=True);command('renderer');time.sleep(3);report['nativeBEOn']=command('p0-status',fixtureY=302);report['nativeBEOnShot']=command('screenshot');save()
     if a.beacon_rear_probe:
      console('fill 13 298 -49 19 319 -47 minecraft:air');console('tp LodBench 16 300 -172 0 0');command('move-camera',x=16,y=300,z=-172,yaw=0,pitch=0);command('render-distance',chunks=22);time.sleep(15)
      console('execute if blocks 13 298 167 19 319 169 13 270 167 all run say BEACON_REAR_AIR_CONFIRMED');wait(lambda:'BEACON_REAR_AIR_CONFIRMED' in (run/'out/server/console.log').read_text(encoding='utf8',errors='replace'),'rear exact-air check');report['beacon_rear_fixture']=True
      for rear,material in [('glass','minecraft:blue_stained_glass'),('water','minecraft:water')]:
       if rear=='water':console('fill 13 298 167 19 319 169 minecraft:barrier')
       console('fill 14 299 168 18 318 168 '+material);time.sleep(5);value=command('p0-status',fixtureZ=168);report['rear'+rear]=value;report['rear'+rear+'Shot']=command('screenshot');save()
       if not value['beaconNativeFixtureResident'] or value['beacons']['lod']!=1 or value['beacons']['vanilla']!=0:raise RuntimeError('Rear native transparency ownership/residency invalid')
     report['status']='BEACON_NATIVE_BE_COMPARED';save();return
   console('fill 14 299 -48 18 318 -48 minecraft:air');console('fill 13 298 -49 19 319 -47 minecraft:air');console('tp LodBench 16 300 100 0 0');command('move-camera',x=16,y=300,z=100,yaw=0,pitch=0);command('render-distance',chunks=8);time.sleep(5)
   console('setblock 16 305 128 minecraft:green_stained_glass');time.sleep(5);report['beaconReobserved']=command('p0-status')
   command('renderer');time.sleep(5);report['beaconReloaded']=command('p0-status')
   console('setblock 16 299 128 minecraft:air');time.sleep(2);report['beaconDeleted']=command('p0-status')
   if report['beaconDeleted']['beacons']['active']!=0:raise RuntimeError('Deleted beacon observation remains active')
   report['status']='BEACON_CORE_MINIMAL_CAPTURED';save();return
  if a.water_near_probe:
   x,y,z=311.36254944560403,171.1789161476868,816.5253820570197
   console('gamemode spectator LodBench');console(f'tp LodBench {x} {y} {z} -24.33327 12.593665')
   command('move-camera',x=x,y=y,z=z,yaw=-24.33327,pitch=12.593665);command('render-distance',chunks=2);command('fov',degrees=30);time.sleep(20)
   report['waterPose']=command('p0-status');report['waterScreenshot']=command('screenshot');save()
   request=run/'water-request.json';report['status']='WATER_READY_FOR_OBSERVED_ROI';save();end=time.monotonic()+a.timeout
   while time.monotonic()<end:
    alive()
    if request.exists():
     fields=json.loads(request.read_text(encoding='utf8'));request.unlink();report['waterArm']=command('water-near-combined',action='arm',expectedYaw=-24.33327,expectedPitch=12.593665,**fields)
     wait(lambda:command('water-near-combined',action='status').get('ready'),'water diagnostic')
     report.setdefault('waterCaptures',[]).append(command('water-near-combined',action='status'));save()
     if fields.get('finish'):break
    time.sleep(.2)
   else:raise TimeoutError('Observed water ROI request')
   report['status']='WATER_DIAGNOSTIC_CAPTURED';save();return
  console('gamemode spectator LodBench');console('tp LodBench 0 180 32 0 45');command('move-camera',x=0,y=180,z=32,yaw=0,pitch=45);command('render-distance',chunks=2);command('fov',degrees=70)
  wait(lambda:state().get('camera_pitch')==45 and state().get('render_distance')==2,'camera update');time.sleep(5)
  if a.model_upload_probe:
   def cpu_snapshot():
    sample=list(csv.DictReader((run/'out/client/client-samples.csv').open(encoding='utf8')))[-1]
    threads={}
    for row in csv.DictReader((run/'out/client/threads.csv').open(encoding='utf8')):threads[row['id']]=dict(name=row['name'],cpu_ns=int(row['cpu_ns']))
    return dict(time_ns=int(sample['time_ns']),process_cpu_ns=int(sample['process_cpu_ns']),threads=threads)
   def drained():
    value=state();return not value.get('rebuild_node_work',True) and all(value.get(key,-1)==0 for key in ['rebuild_tasks','rebuild_running','rebuild_parked','rebuild_queue','rebuild_upload_bytes','rebuild_geometry_results','rebuild_model_processing','rebuild_model_inflight','rebuild_bakeQueue','rebuild_uploadResults','rebuild_uploadedBatches','rebuild_biomeQueue','model_pending','model_parked','model_upload_queue'])
   command('renderer');wait(drained,'renderer reset drain');command('model-window-reset');before=command('model-status');cpu_before=cpu_snapshot();command('model-biomes');trigger=command('model-burst');start=time.monotonic()
   wait(lambda:state().get('model_burst_requested')==trigger['model_burst_requested'] and drained(),'complete model burst drain');after=command('model-status');cpu_after=cpu_snapshot()
   if any(after[key]!=0 for key in ['model_pending','model_parked','model_upload_queue']):raise RuntimeError('Model event did not fully drain: '+repr(after))
   report['modelEvent']=dict(before=before,trigger=trigger,after=after,wallSeconds=time.monotonic()-start,cpuBefore=cpu_before,cpuAfter=cpu_after,processCoreSeconds=(cpu_after['process_cpu_ns']-cpu_before['process_cpu_ns'])/1e9,scope='full model-biomes plus registry burst and drain; diagnostic only');report['status']='MODEL_UPLOAD_EVENT_CAPTURED';save();return
  for photon in [False,True]:
   if photon:command('p0-window',action='shader',enabled=True);time.sleep(5)
   before=status(photon);command('p0-window',action='reload');time.sleep(5)
   command('objects',objects=[dict(x=0,y=155,z=64,size=4,colour=[1,.2,.2])]);time.sleep(2);after=status(photon)
   for key in ['opaque','translucent','finish','tick','objectDraws']:
    if after[key]<=before[key]:raise RuntimeError('Render/tick entry did not advance: '+key)
   report.setdefault('lifecycle',[]).append(dict(photon=photon,before=before,afterReload=after));save()
   for index,inner in enumerate([False,False,False,True,True,False]):
    time.sleep(5);start=status(photon);command('p0-window',action='start',inner=inner);time.sleep(6);window=command('p0-window',action='stop');end=time.monotonic()+10
    while window['pending'] and time.monotonic()<end:time.sleep(.1);window=command('p0-window',action='stop')
    window.update(photon=photon,index=index,before=start);report['windows'].append(window);save()
    rows=window['rows']
    if not rows or window['pending'] or window['drops']/len(rows)>.01 or any(row[2]<0 or inner and row[3]<0 for row in rows):raise RuntimeError('Invalid/missing GPU samples: '+repr({k:v for k,v in window.items() if k!='rows'}))
    if window['tickEnd']<=window['tickStart'] or len({row[5] for row in rows})<2:raise RuntimeError('Natural tick/partial did not advance')
    finish=status(photon)
    for key in ['opaque','translucent','finish','objectDraws']:
     if finish[key]<=start[key]:raise RuntimeError('Render entry did not advance: '+key)
    window.update(frameCount=len(rows),ticks=window['tickEnd']-window['tickStart'],after=finish);save()
   command('p0-window',action='release');command('objects',objects=[])
  report['status']='TOOL_SELF_CHECK_PASS';save()
 except Exception:
  report['status']='CONTROLLED_FAILURE' if a.controlled_failure and 'CONTROLLED_PRECONDITION_FAILURE' in traceback.format_exc() else 'FAILED';fail(traceback.format_exc());raise
 finally:
  errors=report['cleanup_errors']
  client_proc=processes.get('client');server_proc=processes.get('server')
  if report.get('beacon_pressure_fixture') and server_proc and server_proc.poll() is None:
   try:
    console('tp LodBench 16 300 100 0 0')
    if client_proc and client_proc.poll() is None and not channel_failure:command('move-camera',x=16,y=300,z=100,yaw=0,pitch=0);command('render-distance',chunks=8)
    time.sleep(5);console('fill 9 298 127 23 319 157 minecraft:air');console('execute if blocks 9 298 127 23 319 157 9 270 127 all run say BEACON_PRESSURE_CLEAN_CONFIRMED')
    wait(lambda:'BEACON_PRESSURE_CLEAN_CONFIRMED' in (run/'out/server/console.log').read_text(encoding='utf8',errors='replace'),'pressure fixture cleanup');report['beaconPressureFixtureClean']=True
   except Exception as error:errors.append('beacon pressure fixture cleanup: '+repr(error))
  if report.get('beacon_fixture') and server_proc and server_proc.poll() is None:
   try:
    if report.get('beacon_rear_fixture'):
     console('fill 14 299 168 18 318 168 minecraft:air');console('fill 13 298 167 19 319 169 minecraft:air');console('execute if blocks 13 298 167 19 319 169 13 270 167 all run say BEACON_REAR_CLEAN_CONFIRMED')
     wait(lambda:'BEACON_REAR_CLEAN_CONFIRMED' in (run/'out/server/console.log').read_text(encoding='utf8',errors='replace'),'rear cleanup');report['beaconRearFixtureClean']=True
    console('tp LodBench 16 300 100 0 0')
    if client_proc and client_proc.poll() is None and not channel_failure:command('move-camera',x=16,y=300,z=100,yaw=0,pitch=0);command('render-distance',chunks=8)
    time.sleep(5)
    console('fill 15 298 127 17 319 129 minecraft:air');console('fill 14 299 80 18 319 80 minecraft:air');console('fill 14 299 -48 18 318 -48 minecraft:air');console('fill 13 298 -49 19 319 -47 minecraft:air');console('execute if blocks 15 298 127 17 319 129 15 270 127 all run say BEACON_CLEAN_CONFIRMED')
    wait(lambda:'BEACON_CLEAN_CONFIRMED' in (run/'out/server/console.log').read_text(encoding='utf8',errors='replace'),'fixture cleanup');report['beaconFixtureClean']=True
    console('execute if blocks 13 298 -49 19 319 -47 13 270 -49 all run say BEACON_NATIVE_CLEAN_CONFIRMED');console('execute if blocks 14 299 80 18 319 80 14 270 80 all run say BEACON_GLASS_CLEAN_CONFIRMED')
    wait(lambda:all(token in (run/'out/server/console.log').read_text(encoding='utf8',errors='replace') for token in ['BEACON_NATIVE_CLEAN_CONFIRMED','BEACON_GLASS_CLEAN_CONFIRMED']),'transparency fixture cleanup');report['beaconTransparencyFixtureClean']=True
   except Exception as error:errors.append('beacon fixture cleanup: '+repr(error))
  if client_proc and client_proc.poll() is None:
   try:
    if channel_failure:client_proc.terminate()
    else:
     command('objects',objects=[]);command('quit')
   except Exception as error:errors.append('client quit: '+repr(error));client_proc.terminate()
  if server_proc and server_proc.poll() is None:
   try:console('save-all flush');console('stop')
   except Exception as error:errors.append('server stop: '+repr(error));server_proc.terminate()
  for side,proc in processes.items():
   try:proc.wait(timeout=90)
   except subprocess.TimeoutExpired:proc.kill();proc.wait(timeout=20);errors.append('killed '+side)
   report.setdefault('exits',{})[side]=proc.returncode
  for stream in streams:stream.close()
  client_log=run/'out/client/console.log'
  if client_log.exists():
   gl_errors=[line for line in client_log.read_text(encoding='utf8',errors='replace').splitlines() if re.search(r'GL_INVALID_|type=ERROR|OpenGL debug message.*(?:error|ERROR)',line)]
   if gl_errors:report['glErrors']=dict(count=len(gl_errors),first=gl_errors[0]);report['status']='FAILED';fail('OpenGL debug error in client log',evidence=gl_errors[0])
  try:
   for base,files in original_files.items():
    for path in base.rglob('*'):
     if path.is_file() and path not in files:path.unlink()
   for path,data in saved.items():
    if data is None:
     if path.exists():path.unlink()
    else:path.parent.mkdir(parents=True,exist_ok=True);path.write_bytes(data)
   for base,dirs in original_dirs.items():
    for directory in sorted((({base} if base.exists() else set())|{f for f in base.rglob('*') if f.is_dir()})-dirs,key=lambda f:len(f.parts),reverse=True):directory.rmdir()
   if mods_created:
    target=(client/'mods').resolve()
    if target.parent!=client.resolve():raise RuntimeError('Temporary mods path escaped isolated client')
    shutil.rmtree(target)
   if mods_moved:(run/'restore-mods').rename(client/'mods')
   report['exact_restore']=all((path.read_bytes() if path.exists() else None)==data for path,data in saved.items()) and all({f for f in base.rglob('*') if f.is_file()}==files for base,files in original_files.items()) and all((({base} if base.exists() else set())|{f for f in base.rglob('*') if f.is_dir()})==dirs for base,dirs in original_dirs.items())
  except Exception as error:errors.append('restore: '+repr(error))
  try:
   with socket.socket() as port:port.bind(('127.0.0.1',25680))
   report['port_released']=True
  except OSError as error:errors.append('port 25680: '+repr(error));report['port_released']=False
  for folder in (run/'out').glob('*'):
   for name in ['acks','states.jsonl','client-command.json','client-command.tmp','frames.csv','client-samples.csv','threads.csv','voxy-import.csv','transport.jsonl','operations.csv','server-threads.csv','server-ticks.csv']:
    path=folder/name
    if path.is_dir():shutil.rmtree(path)
    elif path.exists():path.unlink()
   log=folder/'console.log'
   if log.exists():
    lines=log.read_text(encoding='utf8',errors='replace').splitlines();excerpt=[line for line in lines if any(word in line for word in ['ERROR','Exception','Failed','Stopping','Done ('])][:100]+lines[-20:];log.write_text('\n'.join(excerpt)+'\n',encoding='utf8')
  report['retained_bytes']=sum(path.stat().st_size for path in run.rglob('*') if path.is_file());save()
  if report.get('glErrors'):raise RuntimeError('Acceptance OpenGL debug error: '+repr(report['glErrors']))
  if 'first_failure' not in report and (errors or not report.get('exact_restore') or any(code!=0 for code in report.get('exits',{}).values())):raise RuntimeError('Acceptance cleanup failed: '+repr(report))
if a.mode=='acceptance':acceptance();raise SystemExit
if a.mode=='model-burst':a.sample_contract='a10-260'
if a.preflight:
 if a.server_home is None or a.expected_noxy_version is None:p.error('--preflight requires --server-home and --expected-noxy-version')
 build=a.launch_build.resolve();server=a.server_home.resolve();client=b/'client';errors=[];fingerprints={};launches={};versions={}
 def audit(path):
  path=path.resolve()
  if not path.is_file():errors.append('missing file: '+str(path));return False
  digest=hashlib.sha256()
  with path.open('rb') as stream:
   for block in iter(lambda:stream.read(1024*1024),b''):digest.update(block)
  fingerprints[str(path)]=dict(bytes=path.stat().st_size,sha256=digest.hexdigest());return True
 for side,specname,home in [('client','client',client),('server','smoke',server)]:
  specpath=build/(specname+'-launch.json')
  if not audit(specpath):continue
  spec=json.loads(specpath.read_text(encoding='utf8'));args=spec['args'];java=Path(args[0]);audit(java)
  classpath=args[args.index('-cp')+1].split(';')
  for value in classpath:
   path=Path(value)
   if not path.exists():errors.append('missing classpath: '+value)
  noxy=[Path(value) for value in classpath if Path(value).name.startswith('noxy-') and value.endswith('.jar')]
  if len(noxy)>1 or (len(noxy)!=1 and side=='client'):errors.append(side+': expected exactly one explicit Noxy jar')
  elif len(noxy)==1:
   jar=noxy[0]
   if audit(jar):
    with zipfile.ZipFile(jar) as archive:mods=tomllib.loads(archive.read('META-INF/mods.toml').decode('utf8'))
    version=next(item['version'] for item in mods['mods'] if item['modId']=='voxy');versions[side]=version
    if version!=a.expected_noxy_version:errors.append(side+': Noxy version '+version+' != '+a.expected_noxy_version)
  elif not noxy:versions[side]='server-only launch; no Noxy dependency'
  for argument in args:
   if argument.startswith('@'):
    argfile=Path(argument[1:].replace('\\\\','\\'))
    if audit(argfile):
     lines=argfile.read_text(encoding='utf8').splitlines()
     for i,line in enumerate(lines):
      if line in ('--fml.mcVersion','--fml.forgeVersion'):
       expected='1.20.1' if line=='--fml.mcVersion' else '47.4.20'
       if lines[i+1]!=expected:errors.append(str(argfile)+': '+line+' mismatch')
      if line in ('-p','--module-path'):
       for value in lines[i+1].split(';'):
        if not Path(value.replace('\\\\','\\')).exists():errors.append('missing module path: '+value)
      if line.startswith('-DlegacyClassPath.file='):audit(Path(line.split('=',1)[1].replace('\\\\','\\')))
  folders=spec['mod_classes'].split(';distant_smoke')[0]
  folders+=';distant_smoke%%'+str(build/'classes/java/smoke')+';distant_smoke%%'+str(build/'resources/smoke')
  for folder in folders.split(';'):
   directory=Path(folder.split('%%',1)[1])
   if not directory.is_dir():errors.append('missing mod classes: '+folder)
   else:
    for path in sorted(directory.rglob('*')):
     if path.is_file():audit(path)
  for classname in ['LodBenchmark.class','LodClientBenchmark.class']:
   if not list((build/'classes/java/smoke').rglob(classname)):errors.append('missing smoke class: '+classname)
  command=[value for value in args if not value.startswith(('-Dfml.modFolders=','-Xmx','-Xms'))]
  command[1:1]=['-Xmx8G','-DvoxyDistant.lodBenchmark=true','-DvoxyDistant.rebuildBench=true','-DvoxyDistant.benchmarkOutput='+str(b/'out'/side),'-Dfml.modFolders='+folders]
  command+=['--mixin.config','distant_benchmark.mixins.json']
  if side=='client':
   command[1:1]=['-DvoxyDistant.fixedCamera=true']+(['-DvoxyDistant.modelMetrics=true'] if a.mode=='model-burst' else [])
   command+=['--username','LodBench','--width','1280','--height','720']
  launches[side]=dict(cwd=str(home),MOD_CLASSES=folders,argv=command,windows_command=subprocess.list2cmdline(command))
  for path in sorted((home/'mods').glob('*.jar')):audit(path)
 for path in [server/'world/level.dat',server/'server.properties',server/'config/sereneseasons/seasons.toml',client/'config/sereneseasons/seasons.toml',client/'options.txt',client/'config/noxy-config.json',client/'config/noxy-render.json',client/'config/voxy_distant.toml',client/'config/oculus.properties']:
  audit(path)
 regions=sorted((server/'world/region').glob('r.*.mca'))
 if not regions:errors.append('shared world has no region corpus')
 for path in regions:audit(path)
 for path in sorted((client/'config').glob('*')):
  if path.is_file():audit(path)
 if not any('SereneSeasons' in path.name for path in (client/'mods').glob('*.jar')):errors.append('stationary season harness requires an explicit SereneSeasons client mod')
 if not any('SereneSeasons' in path.name for path in (server/'mods').glob('*.jar')):errors.append('rebuild-season sends a server season command; shared server requires SereneSeasons')
 if not (client/'.voxy').is_dir():errors.append('missing shared warm client cache')
 properties=dict(line.split('=',1) for line in (server/'server.properties').read_text(encoding='utf8').splitlines() if '=' in line and not line.startswith('#')) if (server/'server.properties').is_file() else {}
 for key,expected in [('level-name','world'),('server-port','25576'),('level-seed','91739173')]:
  if properties.get(key)!=expected:errors.append('server '+key+' must be '+expected)
 cache_files=[path for path in (client/'.voxy').rglob('*') if path.is_file()]
 if audit(client/'options.txt'):
  options=dict(line.split(':',1) for line in (client/'options.txt').read_text(encoding='utf8').splitlines() if ':' in line)
  if options['enableVsync']!='false':errors.append('fixed sample requires vsync false')
  expected_fps='60' if a.sample_contract=='season-60' else '260'
  if options['maxFps']!=expected_fps:errors.append(a.sample_contract+' requires maxFps '+expected_fps+'; current='+options['maxFps']+' (no configuration changed)')
  if a.sample_contract=='a10-260' and a.mode!='model-burst':errors.append('a10-260 requires explicit --mode model-burst; season rebuild-options resets FPS to 60')
 if audit(client/'config/oculus.properties'):
  props=dict(line.split('=',1) for line in (client/'config/oculus.properties').read_text(encoding='utf8').splitlines() if '=' in line and not line.startswith('#'))
  if props['enableShaders']=='true':audit(client/'shaderpacks'/props['shaderPack'])
 report=dict(preflight_passed=not errors,errors=errors,launches=launches,versions=versions,inputs=fingerprints,
  scene=dict(world_regions=len(regions),client_cache=str(client/'.voxy'),client_cache_files=len(cache_files),client_cache_bytes=sum(path.stat().st_size for path in cache_files),camera=[0,85.62,32,15,0],dimension='minecraft:overworld',season_order=['mid_winter','mid_spring'],rounds=[True,False,False,True,True,False],idle_before_seconds=5,idle_after_seconds=2,timeout=a.timeout),
  sampling=dict(contract=a.sample_contract,mode=a.mode,workload='One full Block.BLOCK_STATE_REGISTRY request after renderer reset; live count/SHA256 captured' if a.mode=='model-burst' else 'Six season ABBA rounds',required=['owner P95/P99/max','worker CPU core-seconds','GPU stages','drain seconds','heap/direct/GPU peak','identical input hashes'],scope='Model burst captures frame tails/process CPU/model queues/resources; exact direct/GPU ledger, worker core-seconds and A22 object route remain incomplete'),
  not_run=['No games/processes started','No world/cache copied','No instance configuration changed'],
  remaining=['Explicit authorization to launch the shared benchmark world/client','Freeze active time/weather/season and fixed camera from live acknowledgements','A10 exact worker/direct/GPU accounting and A22 object fixture before claiming complete baseline'])
 print(json.dumps(report,ensure_ascii=False,indent=2));raise SystemExit(0 if not errors else 2)
def state():return json.loads((o/'states.jsonl').read_text(encoding='utf8').splitlines()[-1])
def command(name,**fields):
 identity=name+str(time.time_ns());(o/'client-command.json').write_text(json.dumps(dict(id=identity,command=name,**fields)));reply=o/'acks'/f'{identity}.json'
 deadline=time.monotonic()+a.timeout
 while not reply.exists():
  if time.monotonic()>deadline:raise TimeoutError(name)
  time.sleep(.05)
 value=json.loads(reply.read_text(encoding='utf8'))
 if value['result']!='ok':raise RuntimeError(value)
 return value
zero=['rebuild_tasks','rebuild_running','rebuild_parked','rebuild_queue','rebuild_upload_bytes','rebuild_geometry_results','rebuild_model_processing','rebuild_model_inflight','rebuild_bakeQueue','rebuild_uploadResults','rebuild_uploadedBatches','rebuild_biomeQueue']
def idle(s):return not s['rebuild_node_work'] and all(s[k]==0 for k in zero)
def sample():return list(csv.DictReader((o/'client-samples.csv').open(encoding='utf8')))[-1]
def wait_idle():
 stable=None;previous_geometry=None;deadline=time.monotonic()+a.timeout
 while True:
  s=state();geometry=int(sample()['geometry_sections'])
  if idle(s):
   if previous_geometry!=geometry:stable=None
   previous_geometry=geometry
   if stable is None:stable=s['nano_time']
   if s['nano_time']-stable>=5_000_000_000:return s
  else:stable=None
  if time.monotonic()>deadline:raise TimeoutError(s)
  time.sleep(.2)
results=[]
if a.mode=='model-burst':
 # One fresh renderer and one registry burst per process. Repeated hot bursts would mostly deduplicate.
 command('cpu-view');command('renderer');wait_idle()
 before=state()
 if not before['in_world'] or before['max_fps']!=260 or before['vsync']:raise RuntimeError('model burst requires in-world uncapped fixed camera')
 for key,expected in [('camera_x',0),('camera_y',85.62),('camera_z',32),('camera_pitch',15),('camera_yaw',0)]:
  if abs(before[key]-expected)>.02:raise RuntimeError('fixed camera mismatch: '+key)
 reset=command('model-window-reset');cpu_before=int(sample()['process_cpu_ns']);trigger=command('model-burst');start=trigger['nano_time'];deadline=time.monotonic()+a.timeout;stable=None;first_idle=None;drain_cpu=None
 peaks={key:0 for key in ['model_pending','model_parked','model_upload_queue']}
 while True:
  s=state()
  for key in peaks:peaks[key]=max(peaks[key],s[key])
  if s['nano_time']>start and idle(s) and all(s[key]==0 for key in peaks):
   if stable is None:stable=s['nano_time'];first_idle=stable;drain_cpu=int(sample()['process_cpu_ns'])
   if s['nano_time']-stable>=2_000_000_000 and s['nano_time']>=start+10_000_000_000:break
  else:stable=None;first_idle=None;drain_cpu=None
  if time.monotonic()>deadline:raise TimeoutError(s)
  time.sleep(.2)
 if s['model_failures']!=before['model_failures']:raise RuntimeError('model burst increased mesh failures')
 window_end=start+10_000_000_000
 frames=sorted(int(r['frame_ns'])/1e6 for r in csv.DictReader((o/'frames.csv').open(encoding='utf8')) if start<=int(r['time_ns'])<=window_end and r['in_world']=='true')
 if not frames:raise RuntimeError('empty model burst frame window')
 q=lambda percent:frames[math.ceil(len(frames)*percent)-1]
 renders=sorted(int(r['render_ns'])/1e6 for r in csv.DictReader((o/'frames.csv').open(encoding='utf8')) if start<=int(r['time_ns'])<=window_end and r['in_world']=='true')
 rq=lambda percent:renders[math.ceil(len(renders)*percent)-1]
 resources=command('model-resources')
 cpu_rows=[r for r in csv.DictReader((o/'client-samples.csv').open(encoding='utf8')) if start<=int(r['time_ns'])<=window_end]
 if not cpu_rows:raise RuntimeError('empty fixed-window CPU samples')
 result=dict(mode='model-burst',workload_count=s['model_burst_requested'],workload_sha256=s['model_burst_sha256'],reset_ack_ns=reset['nano_time'],trigger_ns=start,complete_ns=first_idle,window_end_ns=window_end,window_seconds=10,drain_seconds=(first_idle-start)/1e9,cpu_to_drain_core_seconds=(drain_cpu-cpu_before)/1e9,cpu_window_core_seconds=(int(cpu_rows[-1]['process_cpu_ns'])-cpu_before)/1e9,frames=dict(n=len(frames),p95=q(.95),p99=q(.99),maximum=frames[-1]),owner_render_ms=dict(n=len(renders),p95=rq(.95),p99=rq(.99),maximum=renders[-1]),owner_upload=dict(calls=s['model_upload_calls'],nanos=s['model_upload_ns'],maximum_ns=s['model_upload_max_ns'],over_900us=s['model_upload_over_budget']),peaks=peaks,before=before,after=s,resources=resources,limitations=['No exact model direct/GPU ledger yet','CPU boundaries use latest 5Hz sampler records','Owner upload reset-to-confirm counters include control/confirmation beyond exact 10s','Renderer reset is repeated; warmup must be labelled separately'])
 (b/'model-burst-results.json').write_text(json.dumps(result,indent=2),encoding='utf8');print(json.dumps(result),flush=True);raise SystemExit(0)
# Alternate full/inc pairs in ABBA order, winter and spring transitions identical.
for index,incremental in enumerate([True,False,False,True,True,False]):
 command('rebuild-options',incremental=incremental,models=False)
 for season in ['mid_winter','mid_spring']:
  wait_idle();before=state();base_geometry=int(sample()['geometry_sections']);cpu_before=int(sample()['process_cpu_ns']);trigger=command('rebuild-season',season=season);start=trigger['nano_time'];stable=None;first_idle=None;visible99=None;deadline=time.monotonic()+a.timeout
  while True:
   s=state();changed=s['rebuild_appearance']!=before['rebuild_appearance'] if incremental else s['renderer_identity']!=before['renderer_identity'];geometry=int(sample()['geometry_sections'])
   if changed and visible99 is None and geometry>=base_geometry*.99:visible99=(s['nano_time']-start)/1e9
   if changed and idle(s):
    if stable is not None and geometry!=stable_geometry:stable=None;first_idle=None
    if stable is None:stable=s['nano_time'];first_idle=stable;stable_geometry=geometry
    if s['nano_time']-stable>=2_000_000_000:break
   else:stable=None;first_idle=None
   if time.monotonic()>deadline:raise TimeoutError(s)
   time.sleep(.2)
  end=s['nano_time'];frames=[int(r['frame_ns'])/1e6 for r in csv.DictReader((o/'frames.csv').open(encoding='utf8')) if start-20_000_000<=int(r['time_ns'])<=end and r['in_world']=='true'];frames.sort()
  q=lambda percent:frames[min(len(frames)-1,math.ceil(len(frames)*percent)-1)]
  result=dict(index=index,incremental=incremental,season=season,trigger_ns=start,complete_ns=first_idle,confirmed_ns=end,complete_seconds=(first_idle-start)/1e9,confirmation_seconds=(end-start)/1e9,geometry_99_seconds=visible99,baseline_geometry=base_geometry,final_geometry=geometry,renderer_before=before['renderer_identity'],renderer_after=s['renderer_identity'],cpu_core_seconds=(int(sample()['process_cpu_ns'])-cpu_before)/1e9,frames=dict(n=len(frames),p50=q(.5),p95=q(.95),p99=q(.99),p999=q(.999),maximum=frames[-1],over33=sum(x>33.333 for x in frames),over50=sum(x>50 for x in frames),over100=sum(x>100 for x in frames)),final_state=s,screenshot=command('screenshot')['path']);results.append(result);(b/'large-results.json').write_text(json.dumps(results,indent=2));print(json.dumps({k:result[k] for k in ['index','incremental','season','complete_seconds','confirmation_seconds','frames']}),flush=True)
