"""只检查本机P0 HTTP及敏感query日志防护，不认证真实身份。"""
from pathlib import Path
import urllib.request, urllib.error, json, subprocess
ROOT=Path(__file__).resolve().parents[2]
BASE="http://127.0.0.1:15173"

def main():
    results=[]
    def call(path,expected,method="GET",body=None):
        req=urllib.request.Request(BASE+path,data=body,method=method,headers={"Content-Type":"application/json"} if body else {})
        try:response=urllib.request.urlopen(req,timeout=10)
        except urllib.error.HTTPError as error:response=error
        data=response.read()
        if response.status!=expected:
            raise SystemExit(f"HTTP检查失败：{path.split('?')[0]} 期望{expected}，实际{response.status}")
        results.append({"path":path.split("?")[0],"method":method,"status":response.status,"expected":expected,"passed":True})
        return data,dict(response.headers)
    data,_=call("/api/v1/health",200)
    assert json.loads(data)["status"]=="UP"
    data,headers=call("/api/v1/p0/status",200);status=json.loads(data)
    assert status["overall"]=="BLOCKED" and status["storage"]["autoCleanupEnabled"] is False
    assert status["checks"][0]["status"]=="LOCAL_VERIFIED"
    assert headers.get("Cache-Control")=="no-store"
    call("/api/v1/me",401)
    for provider in ["wecom","wechat"]:
        call(f"/api/v1/auth/{provider}/authorize",200 if status["capabilities"][provider] else 503)
    call("/api/v1/invites/consume",401,"POST",b'{"token":"invalid","verificationCode":"00000000"}')
    marker="P0_SENTINEL_DO_NOT_LOG_0707"
    call("/api/v1/auth/wechat/callback?code="+marker+"&state=invalid",400 if status["capabilities"]["wechat"] else 503)
    for path in ["/p0","/auth/result","/bind?token="+marker,"/p0/media","/p0/storage"]:
        data,headers=call(path,200)
        assert b'<div id="app"></div>' in data
        assert "frame-ancestors" in headers.get("Content-Security-Policy","")
    logs=subprocess.check_output(["docker","compose","--env-file",str(ROOT/".env"),"-f",str(ROOT/"infra/compose.p0.yml"),"logs","--no-log-prefix","api","web"],encoding="utf-8",timeout=15)
    assert marker not in logs,"敏感查询进入日志"
    output={"recordedAt":"2026-12-07","scope":"LOCAL_RUNNING_CONTAINERS_ONLY","checks":results,"sensitiveQueryAbsentFromLogs":True,"overallExternalGate":"BLOCKED"}
    (ROOT/"docs/testing").mkdir(parents=True,exist_ok=True)
    (ROOT/"docs/testing/http-smoke-2026-12-07.json").write_text(json.dumps(output,ensure_ascii=False,indent=2)+"\n",encoding="utf-8")
    print(f"{len(results)}项本地HTTP/路由检查通过；敏感query未进入API/Nginx日志，真实外部仍BLOCKED。")
if __name__=="__main__":main()
