"""本机交互配置独立分组；Secret 隐藏输入，不处理数据库密码和生产开关。"""
from __future__ import annotations

import argparse
import getpass
from pathlib import Path
import sys
import warnings

from prepare_env import ConfigurationError, EnvDocument, ROOT, valid_value

GROUPS = {
    "wecom": ("企业微信身份", (("WECOM_CORP_ID", False, None), ("WECOM_AGENT_ID", False, "1000025"), ("WECOM_SECRET", True, None), ("P0_BOOTSTRAP_SUPERADMIN_USER_ID", False, None))),
    "wechat": ("普通微信服务号", (("WECHAT_APP_ID", False, None), ("WECHAT_APP_SECRET", True, None))),
    "wedrive": ("微盘验证工具", (("WECOM_WEDRIVE_SECRET", True, None), ("WEDRIVE_SPACE_ID", False, None), ("WEDRIVE_FOLDER_ID", False, None), ("WEDRIVE_DOWNLOAD_HOSTS", False, None))),
    "nas": ("NAS 验证目录", (("BUILDCARE_P0_NAS_ROOT", False, None),)),
    "egress": ("受控固定出口", (("P0_EGRESS_PROXY_HOST", False, None), ("P0_EGRESS_PROXY_PORT", False, None))),
    "domain": ("独立公共域名", (("P0_PUBLIC_BASE_URL", False, None),)),
}


class SafeArgumentParser(argparse.ArgumentParser):
    def error(self, message):
        # argparse 默认可能回显被误放进命令行的 Secret；只输出固定参数说明。
        self.print_usage(sys.stderr)
        self.exit(2, "参数无效；仅使用 --group 选择分组，Secret 必须在本机隐藏输入。\n")


def hidden_input(prompt: str) -> str:
    with warnings.catch_warnings():
        warnings.simplefilter("error", getpass.GetPassWarning)
        try:
            return getpass.getpass(prompt)
        except getpass.GetPassWarning as error:
            raise ConfigurationError("当前终端无法隐藏 Secret，请换用本机交互终端") from error


def configure(root: Path, groups: list[str], *, input_fn=input, secret_fn=hidden_input, output_fn=print) -> bool:
    if not groups or any(group not in GROUPS for group in groups) or len(set(groups)) != len(groups):
        raise ConfigurationError("必须明确选择有效且不重复的配置分组")
    path = root / ".env"
    document = EnvDocument.load(path)
    current = document.values()
    updates = {}
    output_fn("仅修改所选分组；空输入保留已有值。不会显示凭证、修改数据库密码或开启生产模式。")
    for group in groups:
        title, fields = GROUPS[group]
        output_fn(f"配置分组：{title}")
        for key, sensitive, suggestion in fields:
            existing = current.get(key, "")
            default = suggestion if suggestion and not existing else None
            marker = "已配置，留空保留" if existing else f"未配置，留空使用建议 {default}" if default else "未配置，留空跳过"
            value = (secret_fn if sensitive else input_fn)(f"{key}（{marker}）：")
            valid_value(value)
            if value: updates[key] = value
            elif default: updates[key] = default
    if not updates:
        output_fn("未产生配置变更。")
        return False
    confirmation = input_fn("写入所选分组到本机 .env？输入 yes 确认，其他内容取消：")
    if confirmation.strip().lower() != "yes":
        output_fn("已取消，配置文件未修改。")
        return False
    latest = EnvDocument.load(path)
    latest_values = latest.values()
    for key in updates:
        if latest_values.get(key) != current.get(key):
            raise ConfigurationError("所选配置在交互期间已发生变化，请重新运行")
    latest.update(updates)
    latest.save(path)
    output_fn("已保存所选分组，未输出凭证。下一步执行 prepare_env.py 生成分离的运行/测试文件；这不代表真实接入通过。")
    return True


def main() -> int:
    parser = SafeArgumentParser(description="本地隐藏输入 Secret，不接受命令行凭证。不会自动启用 production 或 Secure Cookie。")
    parser.add_argument("--group", choices=tuple(GROUPS), action="append", help="明确选择，可重复提供不同分组；不指定时交互选择")
    arguments = parser.parse_args()
    try:
        groups = arguments.group
        if not groups:
            print("可选分组：" + "、".join(GROUPS))
            groups = [value.strip() for value in input("输入要配置的分组名称，以逗号分隔：").split(",") if value.strip()]
        configure(ROOT, groups)
        return 0
    except (ConfigurationError, OSError, UnicodeError):
        print("配置未完成；请在本机检查输入和终端权限，未输出配置或凭证。", file=sys.stderr)
        return 1
    except (KeyboardInterrupt, EOFError):
        print("\n已取消，未写入本轮配置。", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
