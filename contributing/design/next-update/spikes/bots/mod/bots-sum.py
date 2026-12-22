import re,sys
d=sys.argv[1]; t=open(d+'/out.log',errors='replace').read(); mk=open(d+'/marks.txt').read().split('\n')
runs=[];cur=None
for m in mk:
    if 'START' in m: cur=[m[9:],m[:8],None]
    elif 'END' in m and cur: cur[2]=m[:8]; runs.append(cur); cur=None
blocks=re.findall(r'\[(?:\d+\w+ )?(\d\d:\d\d:\d\d)[^\]]*\][^\n]*\[probe\] (\d+) bots ((?:.*\n)(?:    .*\n)+)',t)
print(len(blocks),'probe blocks')
for name,a,b in runs:
    agg={};loads=[0]*4
    for tm,n,body in blocks:
        if not a<=tm<=b: continue
        for l in body.split('\n'):
            q=re.match(r'\s+(.+?)\s+n=(\d+)\s+avg\s+([\d.]+) us\s+p50\s+([\d.]+)\s+p99\s+([\d.]+)\s+max\s+([\d.]+)',l)
            if q: agg.setdefault(q[1],[]).append((int(q[2]),*map(float,q.groups()[2:])))
            q=re.findall(r'chunk loads seen (\d+), inside the engine (\d+), inside a bot tick (\d+)',l)
            if q: loads=[x+int(y) for x,y in zip(loads,q[0])]
    print('==',name,'| chunk loads seen/engine/bot tick',loads[:3])
    for k,v in agg.items():
        n=sum(x[0] for x in v); print(f'   {k:26} n={n:6} avg {sum(x[0]*x[1] for x in v)/n/1000:7.3f} ms  worst p99/100t {max(x[3] for x in v)/1000:7.2f}  max {max(x[4] for x in v)/1000:7.2f}')
