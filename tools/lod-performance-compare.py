"""Alternate two Forge revision builds with identical disposable worlds and cold clients.

Prepare the small input and both development launches as in the performance report.
Keep only the compact per-window results; game directories and raw metrics are disposable.
"""
import argparse
import csv
import hashlib
import json
import math
from pathlib import Path
import shutil
import subprocess
import stat

root=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser()
parser.add_argument('--baseline-build',type=Path)
parser.add_argument('--order',default='old,new,new,old,old,new')
parser.add_argument('--output',type=Path,default=root/'build/lod-performance-evidence')
parser.add_argument('--model-matrix',action='store_true',help='Interpret order as off/wait/budget/both using the current Noxy build')
parser.add_argument('--model-options',choices=['off','wait','budget','both'],help='Use identical model settings in both revision builds')
parser.add_argument('--work-metrics',action='store_true',help='Count native work in both revision builds')
parser.add_argument('--profile-client',action='store_true',help='Collect JFR; profiling results are separate from ordinary timing runs')
parser.add_argument('--radius',type=int,default=24)
args=parser.parse_args()
if not args.model_matrix and args.baseline_build is None:parser.error('--baseline-build is required outside --model-matrix')
builds={mode:root/'build' for mode in ('off','wait','budget','both')} if args.model_matrix else {'old':args.baseline_build.resolve(),'new':root/'build'}
run=root/'build/coarse-recovery-travel'
evidence=args.output.resolve()
evidence.mkdir(exist_ok=True)

def remove(path):
    path=path.resolve()
    assert path.is_relative_to((root/'build').resolve())
    if path.is_dir():
        for item in [path,*path.rglob('*')]:
            assert not item.is_symlink() and not (getattr(item.lstat(),'st_file_attributes',0)&stat.FILE_ATTRIBUTE_REPARSE_POINT)
        shutil.rmtree(path)
    elif path.exists():path.unlink()

def rows(path,start,end):
    with path.open(encoding='utf-8') as file:
        return [row for row in csv.DictReader(file) if start<=int(row['time_ns'])<=end]

def distribution(values):
    values=sorted(values)
    return {'n':len(values),'mean':sum(values)/len(values),'max':values[-1],
            'p95':values[math.ceil(len(values)*.95)-1],'p99':values[math.ceil(len(values)*.99)-1],
            'over_33ms':sum(v>33.333 for v in values),'over_50ms':sum(v>50 for v in values)}

def cpu(samples):
    return (int(samples[-1]['process_cpu_ns'])-int(samples[0]['process_cpu_ns']))/(int(samples[-1]['time_ns'])-int(samples[0]['time_ns']))

def summarize(output):
    result=json.loads((output/'result.json').read_text(encoding='utf-8'))
    assert result['passed'] and result['exits']==[0,0]
    result['coverage_complete']=all(result[key]['insufficient']==0 for key in ('cold_coverage','first_travel_coverage','hot_coverage'))
    assert not (output/'client/gpu-visibility.csv').exists()
    assert not (output/'client/node-samples.jsonl').exists()
    metrics={}
    for label,window in result['windows'].items():
        start,end=window['start'],window['end']
        frames=rows(output/'client/frames.csv',start['client'],end['client'])
        ticks=rows(output/'server/server-ticks.csv',start['server'],end['server'])
        client=rows(output/'client/client-samples.csv',start['client'],end['client'])
        server=rows(output/'server/server-samples.csv',start['server'],end['server'])
        states=[json.loads(line) for line in (output/'client/states.jsonl').read_text(encoding='utf-8').splitlines()]
        states=[s for s in states if start['client']<=s['nano_time']<=end['client']]
        assert all(s['vsync'] is False and s['max_fps']==260 for s in states)
        thread_cpu={}
        for side,bounds,name in [('client','client','threads.csv'),('server','server','server-threads.csv')]:
            by_thread={}
            for row in rows(output/side/name,start[bounds],end[bounds]):
                by_thread.setdefault((row['id'],row['name']),[]).append(row)
            totals={}
            for (_,thread),samples in by_thread.items():
                if len(samples)<2:continue
                cores=(int(samples[-1]['cpu_ns'])-int(samples[0]['cpu_ns']))/(int(samples[-1]['time_ns'])-int(samples[0]['time_ns']))
                totals[thread]=totals.get(thread,0)+cores
            thread_cpu[side]=totals
        metrics[label]={
            'seconds':(end['client']-start['client'])/1e9,
            'frames_ms':distribution([int(f['frame_ns'])/1e6 for f in frames if f['in_world']=='true']),
            'render_ms':distribution([int(f['render_ns'])/1e6 for f in frames if f['in_world']=='true']),
            'ticks_ms':distribution([int(t['tick_ns'])/1e6 for t in ticks]),
            'client_cpu_cores':cpu(client),'server_cpu_cores':cpu(server),'thread_cpu_cores':thread_cpu,
            'receive_memory_peak_mib':max(int(s['memory']) for s in client)/2**20,
            'queue_peak':max(int(s['queue']) for s in client),'pending_peak':max(int(s['pending']) for s in client),
            'mesh_queue_peak':max(int(s['mesh_queue']) for s in client),
            'client_heap_peak_mib':max(int(s['heap_bytes']) for s in client)/2**20,
            'geometry_sections_end':int(client[-1]['geometry_sections']),
            'applied_delta':int(client[-1]['applied'])-int(client[0]['applied']),
            'received_bytes_delta':int(client[-1]['received'])-int(client[0]['received']),
            'hits_delta':int(server[-1]['hits'])-int(server[0]['hits']),
            'misses_delta':int(server[-1]['misses'])-int(server[0]['misses']),
            'completed_delta':int(server[-1]['completed'])-int(server[0]['completed']),
            'peak_speed':max(s['prediction_speed'] for s in states),
        }
        if args.model_matrix or args.model_options:
            assert all(s['model_wait_enabled']==(result['model_options'] in ('wait','both')) and
                       s['model_budget_enabled']==(result['model_options'] in ('budget','both')) for s in states)
            metrics[label]['models']={key:max(s[key] for s in states) for key in
                ('model_pending','model_upload_queue','model_parked','model_failures','model_baked','model_upload_max_ns')}
            metrics[label]['models']['upload_calls_delta']=states[-1]['model_upload_calls']-states[0]['model_upload_calls']
            metrics[label]['models']['upload_ns_delta']=states[-1]['model_upload_ns']-states[0]['model_upload_ns']
            metrics[label]['models']['upload_over_budget_delta']=states[-1]['model_upload_over_budget']-states[0]['model_upload_over_budget']
        if args.work_metrics:
            metrics[label]['work']={key:states[-1][key]-states[0][key] for key in states[-1] if key.startswith('work_')}
    result['metrics']=metrics
    return result

results=[]
for index,revision in enumerate(args.order.split(','),1):
    assert revision in builds
    for name in ('server-game','game','import-complete'):
        remove(run/name)
    variant=f'perf-{index}-{revision}-cold'
    output=run/variant
    assert not output.exists()
    print(f'START {variant}',flush=True)
    command=['python',str(root/'tools/coarse-recovery-check.py'),'--mode','performance','--variant',variant,
             '--launch-build',str(builds[revision]),'--radius',str(args.radius)]
    if args.model_matrix:command+=['--model-options',revision]
    elif args.model_options:command+=['--model-options',args.model_options]
    if args.profile_client:command+=['--profile-client']
    if args.work_metrics:command+=['--work-metrics']
    completed=subprocess.run(command,cwd=root,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,encoding='utf-8')
    print(completed.stdout,flush=True)
    if completed.returncode:
        raise RuntimeError(f'{variant} failed; retained minimal scene for diagnosis at {run}')
    result=summarize(output)
    if revision=='new':
        assert all(result[key]['insufficient']==0 for key in ('cold_coverage','first_travel_coverage','hot_coverage')),result
    result['revision']=revision
    result['command']=command
    result['profiled']=args.profile_client
    result['noxy_jar_hashes']={str(p):hashlib.sha256(p.read_bytes()).hexdigest()
        for launch in ('client','smoke')
        for item in json.loads((builds[revision]/(launch+'-launch.json')).read_text(encoding='utf-8'))['args']
        for part in item.split(';')
        if ('noxy-' in Path(part).name or 'voxy-0.2.15-beta-noxy.' in part) and (p:=Path(part)).is_file()}
    result['main_class_hashes']={str(p.relative_to(builds[revision])):hashlib.sha256(p.read_bytes()).hexdigest()
                                 for p in (builds[revision]/'classes/java/main').rglob('Remote*.class')}
    results.append(result)
    if args.profile_client:shutil.copy2(output/'client/profile.jfr',evidence/(variant+'.jfr'))
    if (args.model_matrix or args.model_options) and (output/'client/mesh-inputs.bin').exists():
        shutil.copy2(output/'client/mesh-inputs.bin',evidence/'mesh-inputs.bin')
    (evidence/'results.json').write_text(json.dumps(results,ensure_ascii=False,indent=2),encoding='utf-8')
    size=sum(p.stat().st_size for p in output.rglob('*') if p.is_file())
    for name in ('server-game','game','import-complete'):
        path=run/name
        if path.is_dir():size+=sum(p.stat().st_size for p in path.rglob('*') if p.is_file())
        remove(path)
    remove(output)
    cleanup_path=evidence/'cleanup.json'
    cleanup=json.loads(cleanup_path.read_text(encoding='utf-8')) if cleanup_path.exists() else []
    cleanup.append({'variant':variant,'bytes':size})
    cleanup_path.write_text(json.dumps(cleanup,indent=2),encoding='utf-8')
    print(f'CLEAN {variant} bytes={size}',flush=True)
print(f'PERFORMANCE_PASS rounds={len(results)} results={evidence}',flush=True)
