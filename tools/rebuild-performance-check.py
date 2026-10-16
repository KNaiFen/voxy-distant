"""Warm-cache season rebuild comparison; run against the prepared isolated client."""
import argparse,csv,json,math,statistics,time
from pathlib import Path
p=argparse.ArgumentParser();p.add_argument('--environment',type=Path,required=True);p.add_argument('--timeout',type=int,default=300);a=p.parse_args();b=a.environment.resolve();o=b/'out/client'
def state():return json.loads((o/'states.jsonl').read_text(encoding='utf8').splitlines()[-1])
def command(name,**fields):
 identity=name+str(time.time_ns());(o/'client-command.json').write_text(json.dumps(dict(id=identity,command=name,**fields)));reply=o/'acks'/f'{identity}.json'
 while not reply.exists():time.sleep(.05)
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
