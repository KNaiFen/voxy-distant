"""Warm-cache season rebuild comparison; run against the prepared isolated client."""
import argparse,csv,hashlib,json,math,statistics,subprocess,sys,time,tomllib,zipfile
from pathlib import Path
p=argparse.ArgumentParser();p.add_argument('--environment',type=Path,required=True);p.add_argument('--timeout',type=int,default=300)
p.add_argument('--preflight','--dry-run',dest='preflight',action='store_true',help='Read-only launch/input audit; never starts games, writes commands or changes the instance')
p.add_argument('--launch-build',type=Path,default=Path(__file__).resolve().parents[1]/'build')
p.add_argument('--server-home',type=Path,help='Existing shared benchmark server; required for preflight')
p.add_argument('--expected-noxy-version',help='Exact Noxy mods.toml version required for preflight')
p.add_argument('--sample-contract',choices=['season-60','a10-260'],default='season-60',help='Explicit FPS contract; --mode model-burst selects a10-260')
p.add_argument('--mode',choices=['season','model-burst'],default='season')
a=p.parse_args();b=a.environment.resolve();o=b/'out/client'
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
