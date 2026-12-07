"""将已提交源码、已测试JAR和H5构建打包；始终排除本机凭证/数据。"""
from pathlib import Path
import hashlib, json, subprocess, zipfile
ROOT=Path(__file__).resolve().parents[2]

def git(*args):
    return subprocess.check_output(["git",*args],cwd=ROOT)

def main():
    if git("status","--porcelain").strip():
        raise SystemExit("请先完成阶段测试及Git提交，再生成部署包。")
    commit=git("rev-parse","HEAD").decode().strip()
    tracked=[p for p in git("ls-files","-z").decode("utf-8").split("\0") if p]
    jar=ROOT/"services/api/target/buildcare-p0-api-0.1.0-SNAPSHOT.jar"
    dist=ROOT/"apps/web/dist"
    if not jar.is_file() or not (dist/"index.html").is_file():
        raise SystemExit("缺少API或H5已验证构建产物。")
    with zipfile.ZipFile(jar) as z:
        if any("test-classes" in x or x.endswith("P0IntegrationIT.class") for x in z.namelist()):
            raise SystemExit("运行包不得包含测试适配器。")
    paths=[ROOT/p for p in tracked]+[jar]+list(dist.rglob("*"))
    paths=sorted({p for p in paths if p.is_file()})
    for p in paths:
        rel=p.relative_to(ROOT)
        if any(x in {".private",".runtime","backups","node_modules",".git"} for x in rel.parts) or p.name==".env":
            raise SystemExit("部署包清单存在禁止项。")
    manifest={"sourceCommit":commit,"phase":"P0_LOCAL_ONLY","externalAcceptance":"BLOCKED","containsCredentials":False,
      "files":[{"path":p.relative_to(ROOT).as_posix(),"bytes":p.stat().st_size,"sha256":hashlib.sha256(p.read_bytes()).hexdigest()} for p in paths]}
    out=ROOT/".runtime/releases";out.mkdir(parents=True,exist_ok=True)
    package=out/f"buildcare-p0-local-{commit[:8]}.zip"
    if package.exists():raise SystemExit("同提交部署包已存在，不覆盖。")
    with zipfile.ZipFile(package,"w",zipfile.ZIP_DEFLATED) as z:
        for p in paths:z.write(p,p.relative_to(ROOT).as_posix())
        z.writestr("release-manifest.json",json.dumps(manifest,ensure_ascii=False,indent=2)+"\n")
    print("P0本地部署包："+str(package))
    print("SHA256："+hashlib.sha256(package.read_bytes()).hexdigest())
if __name__=="__main__":main()
