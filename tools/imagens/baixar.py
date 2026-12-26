import json,os,subprocess,sys
from concurrent.futures import ThreadPoolExecutor as T
D=sys.argv[1]; res=sys.argv[2]
def get(u,o):
    os.makedirs(os.path.dirname(o),exist_ok=True)
    if not os.path.exists(o): subprocess.run(['curl','-sS','-f','-m','90','-A','asset-fetch','-o',o,u])
def api(p): return json.loads(subprocess.run(['curl','-sS','-m','30','-A','asset-fetch','https://api.polyhaven.com/'+p],capture_output=True).stdout)
jobs=[]
def plan(a):
    f=api('files/'+a)
    if 'gltf' in f:
        g=f['gltf'][res if res in f['gltf'] else '1k']['gltf']; b=f'{D}/{a}/'
        out=[(g['url'],b+a+'.gltf')]
        for k,v in g['include'].items():
            p=os.path.normpath(k); assert not p.startswith(('..','/')); out.append((v['url'],b+p))
        return out
    return [(f['hdri']['2k']['hdr']['url'],f'{D}/hdri/{a}.hdr')]
with T(8) as t:
    for r in t.map(plan,sys.argv[3:]): jobs+=r
    list(t.map(lambda j:get(*j),jobs))
