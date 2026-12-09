#!/usr/bin/env bash
set -euo pipefail
# Linux原生入口：不读取/source任何env文件，不mount、不迁移、不创建NAS目录、不启用清理。
die() { printf '%s\n' 'ARCHIVE_LAUNCH_CONFIGURATION_REJECTED' >&2; exit 64; }
if [[ ${1:-} == --help && $# == 1 ]]; then
  printf '%s\n' '用法：run-archive-worker.sh --validate-config|--once|--daemon；配置由专用受保护EnvironmentFile提供。'
  exit 0
fi
[[ $# == 1 ]] || die
case "$1" in --validate-config|--once|--daemon) ;; *) die ;; esac
[[ $(uname -s) == Linux && $(id -u) != 0 ]] || die
# 禁止通过Java/Boot隐式入口、外部class路径或agent改变受审worker。
for variable in JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS JAVA_OPTS CLASSPATH LOADER_PATH LOADER_MAIN LOADER_HOME LOADER_CONFIG_LOCATION; do
  [[ -z ${!variable:-} ]] || die
done
jar=${ARCHIVE_WORKER_JAR:-}
expected=${ARCHIVE_WORKER_JAR_SHA256:-}
[[ $jar == /* && $jar != *$'\n'* && -f $jar && ! -L $jar && $expected =~ ^[0-9a-f]{64}$ ]] || die
[[ $(readlink -e -- "$jar") == "$jar" ]] || die
# JAR和其祖先必须root持有且不可由组/其他用户改写。
cursor=$jar
while :; do
  [[ ! -L $cursor && $(stat -c %u -- "$cursor") == 0 ]] || die
  mode=$(stat -c %a -- "$cursor")
  (( (8#$mode & 8#022) == 0 )) || die
  [[ $cursor == / ]] && break
  cursor=$(dirname -- "$cursor")
done
read -r actual _ < <(sha256sum -- "$jar")
[[ $actual == "$expected" ]] || die
truststore=${ARCHIVE_DB_TRUSTSTORE_FILE:-}
[[ $truststore == /* && $truststore != *$'\n'* && $truststore != *$'\r'* && -f $truststore && -r $truststore && ! -L $truststore ]] || die
[[ $(readlink -e -- "$truststore") == "$truststore" ]] || die
# 信任库与祖先均须root持有且不可由组/其他用户改写。
cursor=$truststore
while :; do
  [[ ! -L $cursor && $(stat -c %u -- "$cursor") == 0 ]] || die
  mode=$(stat -c %a -- "$cursor")
  (( (8#$mode & 8#022) == 0 )) || die
  [[ $cursor == / ]] && break
  cursor=$(dirname -- "$cursor")
done
[[ -x /usr/bin/java ]] || die
exec /usr/bin/java -Xms64m -Xmx512m -Dfile.encoding=UTF-8 \
  -Dloader.main=cn.meijia.buildcare.ArchiveWorkerMain -cp "$jar" \
  org.springframework.boot.loader.launch.PropertiesLauncher "$1"
