"""Paired warm old/new lifecycle costs; all disposable games stay under build/."""
import argparse,csv,json,math,os,shutil,subprocess,time,uuid
from pathlib import Path

root=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser();parser.add_argument('--order',default='old,new,new,old');parser.add_argument('--tag',default='measured');options=parser.parse_args()
run=root/'build/coarse-performance';run.mkdir(exist_ok=True)
homes=run/'games';baseline=run/'warm-fixture';result=run/'results';result.mkdir(exist_ok=True)

def read(path):return json.loads(path.read_text(encoding='utf-8'))
def rows(path):
    with path.open(encoding='utf-8') as f:return list(csv.DictReader(f))
def quantile(values,q):return sorted(values)[max(0,math.ceil(len(values)*q)-1)] if values else None

def execute(variant,label,prepare=False):
    out=result/label;out.mkdir();processes=[];logs=[];windows=[]
    def launch(kind):
        home=homes/kind;home.mkdir(parents=True,exist_ok=True);output=out/kind;output.mkdir()
        build=run/('launch-'+variant);spec=read(build/('smoke-launch.json' if kind=='server' else 'client-launch.json'))
        folders=spec['mod_classes'].split(';distant_smoke')[0]+f';distant_smoke%%{build/"classes/java/smoke"};distant_smoke%%{build/"resources/smoke"}'
        args=[a for a in spec['args'] if not a.startswith(('-Dfml.modFolders=','-Xmx','-Xms'))]
        args[1:1]=['-Xmx3G','-Xms1G','-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-Dfml.modFolders='+folders,'-DvoxyDistant.lodBenchmark=true','-DvoxyDistant.performanceProbe=true','-DvoxyDistant.benchmarkOutput='+str(output)]
        args+=['--mixin.config','distant_benchmark.mixins.json']
        if kind=='client':args.insert(1,'-DvoxyDistant.cpuCheck=true');args+=['--username','LodBench','--width','960','--height','540']
        env=os.environ.copy();env['MOD_CLASSES']=folders;log=(output/'console.log').open('w',encoding='utf-8');logs.append(log)
        p=subprocess.Popen(args,cwd=home,env=env,stdin=subprocess.PIPE,stdout=log,stderr=subprocess.STDOUT,text=True,encoding='utf-8');processes.append(p);return p
    def state():
        p=out/'client/states.jsonl';return json.loads(p.read_text(encoding='utf-8').splitlines()[-1]) if p.exists() and p.stat().st_size else {}
    def wait(predicate,seconds=120):
        end=time.monotonic()+seconds
        while time.monotonic()<end:
            if any(p.poll() is not None for p in processes):raise RuntimeError('process exited '+str(out))
            if predicate():return
            time.sleep(.1)
        raise TimeoutError(str(state()))
    def server(text):service.stdin.write(text+'\n');service.stdin.flush()
    def client(command,**values):
        identity=uuid.uuid4().hex;p=out/'client/client-command.json';temp=p.with_suffix('.tmp');temp.write_text(json.dumps(dict(id=identity,command=command,**values)));temp.replace(p)
        ack=out/'client/acks'/f'{identity}.json';wait(ack.exists);d=read(ack)
        if d['result']!='ok':raise AssertionError(d)
        return d
    def probe():
        identity=uuid.uuid4().hex;server('distant-perf-probe '+identity);p=out/'server'/f'probe-{identity}.json';wait(p.exists)
        return dict(server=read(p),client=client('perf-probe'))
    def window(name,action,**extra):
        start=probe();action();end=probe();windows.append(dict(name=name,start=start,end=end,**extra));(out/'windows.json').write_text(json.dumps(windows,indent=2));print(label,name,flush=True)
    def dimension(target):
        server(f'execute in {target} run tp LodBench 0 20 0 0 35');wait(lambda:state().get('dimension')==target and state().get('hello_dimension')==target);time.sleep(3)
    try:
        service=launch('server');wait(lambda:'Done (' in (out/'server/console.log').read_text(encoding='utf-8'))
        game=launch('client');wait(lambda:state().get('ready'));client('connect');wait(lambda:state().get('in_world') and state().get('lod_hello'))
        server('gamemode spectator LodBench\ngamerule randomTickSpeed 0\ngamerule doMobSpawning false\ngamerule doDaylightCycle false\ngamerule doWeatherCycle false\ntime set noon\nweather clear\nexecute in minecraft:overworld run tp LodBench 0 20 0 0 35')
        client('receive');time.sleep(12)
        # Prewarm both dimensions, route, rendering and receive code before measurement.
        for target in ['minecraft:the_end','minecraft:overworld']*2:dimension(target)
        # Reconnect restores a normal, complete vanilla revision table on both versions.
        client('disconnect');wait(lambda:state().get('ready'));client('connect');wait(lambda:state().get('in_world') and state().get('lod_hello'));time.sleep(5)
        client('cruise',waypoints=[[3,0],[-3,0],[0,0]],speed=48);time.sleep(10)
        server('tp LodBench 0 20 0 0 35');time.sleep(8)
        if not prepare:
            loaded=client('loaded-audit');assert loaded['loaded_insufficient']==0,loaded
        if not prepare:
            def updates():
                for i in range(40):server(f'setblock 2 5 2 minecraft:{"stone" if i%2==0 else "air"}');time.sleep(.5)
            def move():
                client('cruise',waypoints=[[3,0],[-3,0],[0,0]]*2,speed=48);time.sleep(20)
            for repeat in range(2):
                window('stationary',lambda:time.sleep(20),repeat=repeat)
                window('updates',updates,repeat=repeat)
                window('movement',move,repeat=repeat)
                server('tp LodBench 0 20 0 0 35');time.sleep(3)
            window('dimension',lambda:[dimension(t) for t in ['minecraft:the_end','minecraft:overworld']*3],switches=6)
            if variant=='new':
                # Equal 2-second windows; normal recapture isolates snapshot cost from confirmation.
                for repeat in range(6):
                    for mode in ('idle','recapture','missing','resend','missing-resend'):
                        def action(mode=mode):
                            if mode=='missing-resend':server('distant-smoke-forget-vanilla');time.sleep(.1)
                            if mode in ('recapture','missing','missing-resend'):client('perf-recapture',missing=mode!='recapture')
                            if mode=='resend':server('distant-perf-resend')
                            time.sleep(2)
                        window(mode,action,repeat=repeat)
            client('perf-gc');time.sleep(3);window('post_gc_idle',lambda:time.sleep(20))
        client('disconnect');wait(lambda:state().get('ready'));client('quit');game.wait(timeout=60);server('stop');service.wait(timeout=60)
    finally:
        for p in reversed(processes):
            if p.poll() is None:p.terminate();p.wait(timeout=45)
        for log in logs:log.close()
    if prepare:return
    summaries=[]
    samples=rows(out/'client/client-samples.csv');frames=rows(out/'client/frames.csv');ticks=rows(out/'server/server-ticks.csv')
    for w in windows:
        d={k:v for k,v in w.items() if k not in ('start','end')}
        for kind in ('client','server'):
            a=w['start'][kind];b=w['end'][kind];elapsed=(b['nano_time']-a['nano_time'])/1e9
            d[kind]={key:b[key]-a[key] for key in ('cpu_ns','gc_count','gc_ms','revisions','hellos','dirty','full_chunks')};d[kind].update(seconds=elapsed,cpu_ms_per_s=(b['cpu_ns']-a['cpu_ns'])/1e6/elapsed,heap_start=a['heap_bytes'],heap_end=b['heap_bytes'])
            d[kind]['thread_cpu_ms']={name:(value-a['threads'][name])/1e6 for name,value in b['threads'].items() if name in a['threads']}
        begin=w['start']['client']['nano_time'];end=w['end']['client']['nano_time'];f=[int(r['frame_ns'])/1e6 for r in frames if begin<=int(r['time_ns'])<=end and r['in_world']=='true'];s=[r for r in samples if begin<=int(r['time_ns'])<=end]
        d['frames']={'n':len(f),'p50_ms':quantile(f,.5),'p95_ms':quantile(f,.95),'p99_ms':quantile(f,.99),'max_ms':max(f) if f else None,'over50':sum(v>50 for v in f)}
        before=[r for r in samples if int(r['time_ns'])<=begin];after=[r for r in samples if int(r['time_ns'])<=end]
        if before and after:d['tcp_bytes']={key:int(after[-1][key])-int(before[-1][key]) for key in ('incoming_tcp_payload','outgoing_tcp_payload')}
        if s:d['queues_max']={key:max(int(r[key]) for r in s) for key in ('pending','queue','memory','full_retry')}
        t=[int(r['tick_ns'])/1e6 for r in ticks if w['start']['server']['nano_time']<=int(r['time_ns'])<=w['end']['server']['nano_time']];d['ticks']={'n':len(t),'p95_ms':quantile(t,.95),'p99_ms':quantile(t,.99),'max_ms':max(t) if t else None};summaries.append(d)
    for summary in summaries:
        mode=summary['name'];server=summary['server']
        assert server['revisions']==(1 if mode in ('missing','missing-resend') else 0),summary
        if mode in ('idle','recapture','missing'):assert server['full_chunks']==0,summary
        if mode in ('resend','missing-resend'):assert server['full_chunks']==1,summary
    console=(out/'client/console.log').read_text(encoding='utf-8')
    assert 'Voxy Distant receive failed' not in console and 'Critical error occurred in async processor' not in console,out
    (out/'summary.json').write_text(json.dumps(summaries,indent=2));(out/'complete').touch()

if not baseline.exists():
    (homes/'server/config').mkdir(parents=True,exist_ok=True);(homes/'client/config').mkdir(parents=True,exist_ok=True)
    shutil.copyfile(root/'.run/eula.txt',homes/'server/eula.txt')
    (homes/'server/server.properties').write_text('server-ip=127.0.0.1\nserver-port=25576\nonline-mode=false\nview-distance=2\nsimulation-distance=2\nlevel-type=minecraft:flat\nlevel-seed=12345\n')
    (homes/'server/config/voxy_distant.toml').write_text('[server]\nradius=8\ngenerateMissingChunks=true\n[debug]\nenabled=false\n')
    (homes/'client/config/voxy_distant.toml').write_text('[client]\nreceiveServerLods=false\nradius=8\n[client.localGeneration]\nenabled=false\n[debug]\nenabled=false\n')
    cfg=read(root/'build/benchmarks/lod-square256-cache128/client/config/voxy-config.json');cfg.update(enabled=True,ingest_enabled=False,section_render_distance=.25,service_threads=4);(homes/'client/config/noxy-config.json').write_text(json.dumps(cfg))
    (homes/'client/options.txt').write_text('lang:zh_cn\nguiScale:2\nmaxFps:120\nenableVsync:false\nrenderDistance:2\npauseOnLostFocus:false\ntutorialStep:none\n')
    execute('new','prepare',True);shutil.copytree(homes,baseline)
for index,variant in enumerate(options.order.split(',')):
    target=homes.resolve();assert target.is_relative_to(run.resolve());shutil.rmtree(target);shutil.copytree(baseline,target)
    execute(variant,f'{options.tag}-{index}-{variant}')
