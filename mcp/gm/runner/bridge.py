"""The mod's bridge (`POST /rpc {method, params}`), asynchronously: the runner's own calls (requests, memory, say)."""
import json


class BridgeError(Exception):
    def __init__(self, status, code, message):
        super().__init__(f"{status} {code}: {message}")
        self.status, self.code, self.message = status, code, message


class Bridge:
    """One HTTP client for the runner's calls. `worker` goes in X-Almighty-Worker (scaling X4: rates per worker)."""

    def __init__(self, rpc_url, token, worker="runner"):
        self.url = rpc_url
        self.headers = {"Authorization": "Bearer " + token, "X-Almighty-Worker": worker}
        import httpx   # here, so the runner's tests import BridgeError without it
        self.client = httpx.AsyncClient(timeout=httpx.Timeout(70.0, connect=5.0))

    async def call(self, method, params=None, timeout=70.0):
        r = await self.client.post(self.url, headers=self.headers, timeout=timeout,
                                   content=json.dumps({"method": method, "params": params or {}}))
        try:
            body = r.json()
        except ValueError:
            raise BridgeError(r.status_code, "http", r.text[:200])
        if not body.get("ok"):
            err = body.get("error") or {}
            raise BridgeError(r.status_code, err.get("code", "error"), err.get("message", ""))
        return body.get("result")

    async def close(self):
        await self.client.aclose()
