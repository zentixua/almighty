import json,sys,time,urllib.request,math,os
d,port=sys.argv[1],sys.argv[2]
tok=open(d+'/config/almighty/token').read().strip()
op=urllib.request.build_opener(urllib.request.ProxyHandler({}))
def rpc(m,p={}):
    r=urllib.request.Request(f'http://127.0.0.1:{port}/rpc',json.dumps({'method':m,'params':p}).encode(),{'Authorization':'Bearer '+tok,'Content-Type':'application/json'})
    try: return json.loads(op.open(r,timeout=90).read())
    except urllib.error.HTTPError as e: return {'http':e.code,'body':e.read().decode()[:400]}
def mark(s): open(d+'/marks.txt','a').write(f'{time.strftime("%H:%M:%S")} {s}\n'); print(time.strftime('%H:%M:%S'),s,flush=True)
dist=int(sys.argv[3]) if len(sys.argv)>3 else 400
for count,engine in ([(1,True),(4,True),(8,True)] if len(sys.argv)>4 else [(1,False),(1,True),(1,True),(4,True),(8,False),(8,True)]):
    names=[f'Walk{i}' for i in range(count)]
    for n in names:
        r=rpc('bot.spawn',{'name':n,'gamemode':'survival'})
        if 'http' in r or 'error' in r: print(r)
    time.sleep(8)
    mark(f'START {count} bots {"engine" if engine else "straight"}')
    st={}
    for i,n in enumerate(names):
        a=2*math.pi*i/8+float(sys.argv[5] if len(sys.argv)>5 else 0.3)
        step={'walk_to':[round(dist*math.cos(a)),round(dist*math.sin(a))],'sprint':True,'max_ticks':1100}
        if engine: step['path']=True
        r=rpc('bot.act',{'name':n,'actions':[step],'wait':0}); st[n]=r
    print(json.dumps(st[names[0]])[:300])
    time.sleep(58)
    for n in names:
        b=rpc('bot',{'name':n}) ; s=json.dumps(b)
        i=s.find('"last_program"'); print(n, 'pos',s[s.find('"pos"'):][:50], s[i:i+700] if i>0 else 'no end; '+s[:300])
        rpc('bot.remove',{'name':n})
    mark('END')
    time.sleep(3)
