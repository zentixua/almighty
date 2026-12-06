import json, sys, urllib.request
TOK = open('/home/gmhost/live-server/config/almighty/agents/driver.token').read().strip()
def call(method, params=None, timeout=70):
    req = urllib.request.Request('http://127.0.0.1:25690/rpc', data=json.dumps({"method": method, "params": params or {}}).encode(),
                                 headers={"authorization": "Bearer " + TOK, "content-type": "application/json"})
    try:
        return json.loads(urllib.request.urlopen(req, timeout=timeout).read())
    except urllib.error.HTTPError as e:
        return {"http": e.code, "body": e.read().decode()[:2000]}
if __name__ == "__main__":
    print(json.dumps(call(sys.argv[1], json.loads(sys.argv[2]) if len(sys.argv) > 2 else {}), ensure_ascii=False)[:6000])
