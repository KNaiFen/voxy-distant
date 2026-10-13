from pathlib import Path
import sys
import json,subprocess,os
root=Path(__file__).resolve().parents[1];base=root/'build/benchmarks/lod-square256-cache128'
run=root/'build/cache-codec-check';run.mkdir(exist_ok=True)
(run/'eula.txt').write_bytes((root/'.run/eula.txt').read_bytes())
(run/'server.properties').write_text('server-ip=127.0.0.1\nserver-port=0\nview-distance=2\nsimulation-distance=2\n')
(run/'config').mkdir(exist_ok=True);(run/'config/voxy_distant.toml').write_text('[server]\nenabled=false\ngenerateMissingChunks=false\n')
spec=json.loads((root/'build/smoke-launch.json').read_text())
folders=spec['mod_classes'].split(';distant_smoke')[0]+f';distant_smoke%%{root/"build/classes/java/smoke"};distant_smoke%%{root/"build/resources/smoke"}'
args=[a for a in spec['args'] if not a.startswith(('-Dfml.modFolders=','-Xmx','-Xms'))]
args[1:1]=['-Xmx4G','-Dfile.encoding=UTF-8','-Dfml.modFolders='+folders,'-DvoxyDistant.lodBenchmark=true','-DvoxyDistant.benchmarkOutput='+str(run),'-DvoxyDistant.cacheCodecCheck='+str(base/'server/world/data/voxy-distant')]
if '--convert' in sys.argv:args.insert(1,'-DvoxyDistant.layeredCacheOutput='+str(root/'build/cache-codec-databases'))
if '--templates' in sys.argv:args.insert(1,'-DvoxyDistant.templateBenchmark=true')
args+=['--mixin.config','distant_benchmark.mixins.json']
env=os.environ.copy();env['MOD_CLASSES']=folders
with (run/'console.log').open('w',encoding='utf-8') as log:r=subprocess.run(args,cwd=run,env=env,stdout=log,stderr=subprocess.STDOUT,timeout=1200)
text=(run/'console.log').read_text(encoding='utf-8',errors='replace')
assert r.returncode==0 and 'DISTANT_CACHE_CODEC_PASS' in text,text[-10000:]
print((run/'cache-codec.json').read_text())
