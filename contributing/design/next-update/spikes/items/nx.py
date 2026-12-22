# /// script
# requires-python = ">=3.11"
# dependencies = ["httpx"]
# ///
import httpx, json, sys
W="/home/user/wt/bugs/run/"
def tool(node, name, args, port=25650):
    tok=open(f"{W}{node}/server/config/almighty/token").read().strip()
    c=httpx.Client(timeout=70,trust_env=False,headers={"Authorization":"Bearer "+tok,"Accept":"application/json, text/event-stream"})
    u=f"http://127.0.0.1:{port}/mcp"
    r=c.post(u,json={"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"t","version":"1"}}})
    h={"Mcp-Session-Id":r.headers["mcp-session-id"]} if "mcp-session-id" in r.headers else {}
    r=c.post(u,headers=h,json={"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":name,"arguments":args}})
    try: j=r.json()
    except Exception: return r.text
    if "result" in j:
        return ("ERR " if j["result"].get("isError") else "")+"\n".join(x.get("text",x["type"]) for x in j["result"]["content"])
    return json.dumps(j)
if __name__=="__main__":
    print(tool(sys.argv[1],sys.argv[2],json.loads(sys.argv[3]))[:int(sys.argv[4]) if len(sys.argv)>4 else 1500])
