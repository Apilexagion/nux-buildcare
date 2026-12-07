"""生成本项目本机配置；只报告状态，不打印凭证。"""
from pathlib import Path
import secrets

ROOT = Path(__file__).resolve().parents[2]

def read_env(path):
    result = {}
    if path.exists():
        for line in path.read_text(encoding="utf-8-sig").splitlines():
            if line.strip() and not line.lstrip().startswith("#") and "=" in line:
                k, v = line.split("=", 1)
                result[k.strip()] = v.strip()
    return result

def main():
    path = ROOT / ".env"
    current = read_env(path)
    example = read_env(ROOT / ".env.example")
    additions = []
    for key, value in example.items():
        if key not in current or (key in {"MYSQL_ROOT_PASSWORD", "MYSQL_PASSWORD"} and not current[key]):
            value = secrets.token_hex(32) if key in {"MYSQL_ROOT_PASSWORD", "MYSQL_PASSWORD"} else value
            current[key] = value
            additions.append(f"{key}={value}")
    if additions:
        with path.open("a", encoding="utf-8", newline="\n") as out:
            out.write("\n" + "\n".join(additions) + "\n")
    private = ROOT / ".private"
    private.mkdir(exist_ok=True)
    safe = {k:v for k,v in current.items() if k != "MYSQL_ROOT_PASSWORD"}
    safe.update({"MYSQL_HOST":"mysql", "MYSQL_PORT":"3306", "MYSQL_DATABASE":"nux_buildcare", "MYSQL_USERNAME":"buildcare",
      "TEST_DB_URL":"jdbc:mysql://mysql:3306/nux_buildcare_test?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai",
      "TEST_DB_USERNAME":"buildcare", "TEST_DB_PASSWORD":current["MYSQL_PASSWORD"]})
    (private / "api.env").write_text("\n".join(f"{k}={v}" for k,v in safe.items()) + "\n", encoding="utf-8")
    print("本机配置已准备；凭证没有输出，.env及.private均被Git忽略。")

if __name__ == "__main__":
    main()
