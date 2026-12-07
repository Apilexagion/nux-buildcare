"""只备份本项目MySQL和配置，不执行恢复或删除。"""
from pathlib import Path
import subprocess, datetime, shutil, hashlib, json
ROOT=Path(__file__).resolve().parents[2]

def main():
    stamp=datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    dest=ROOT/"backups"/stamp
    dest.mkdir(parents=True,exist_ok=False)
    command=["docker","compose","--env-file",str(ROOT/".env"),"-f",str(ROOT/"infra/compose.p0.yml"),
      "exec","-T","mysql","sh","-c",'MYSQL_PWD="$MYSQL_PASSWORD" exec mysqldump -ubuildcare --single-transaction --no-tablespaces nux_buildcare']
    result=subprocess.run(command,stdout=subprocess.PIPE,stderr=subprocess.PIPE)
    if result.returncode:
        raise SystemExit("数据库备份失败，未创建成功记录；检查本项目容器状态。")
    sql=dest/"database.sql";sql.write_bytes(result.stdout)
    shutil.copyfile(ROOT/".env",dest/"configuration.env")
    manifest={"createdAt":stamp,"database":"nux_buildcare","bytes":sql.stat().st_size,"sha256":hashlib.sha256(result.stdout).hexdigest(),"restoreVerified":False,"containsSecrets":True,"configurationSha256":hashlib.sha256((dest/"configuration.env").read_bytes()).hexdigest()}
    (dest/"manifest.json").write_text(json.dumps(manifest,indent=2)+"\n",encoding="utf-8")
    print("本项目数据库备份已生成："+str(dest)+"；尚未恢复验收。")
if __name__=="__main__":main()
