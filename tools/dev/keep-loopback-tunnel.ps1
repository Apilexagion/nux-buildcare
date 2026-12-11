# 本项目回源隧道守护脚本（由计划任务以 SYSTEM 运行）。
# 只复用项目专用密钥与已校验 known_hosts；不读取/输出私钥内容，不重启 Docker/共享服务。
# 状态日志写入 ignored 的 .runtime/loopback-tunnel/watchdog.log，不进入 Git。

$ErrorActionPreference = 'Stop'

$repo       = 'F:\CODE\工程整改与售后\nux-buildcare'
$key        = 'C:\Users\MMJ\.ssh\nux-buildcare\id_ed25519'
$knownHosts = 'C:\Users\MMJ\.ssh\nux-buildcare\known_hosts'
$logDir     = Join-Path $repo '.runtime\loopback-tunnel'
$log        = Join-Path $logDir 'watchdog.log'

New-Item -ItemType Directory -Force -Path $logDir | Out-Null

function Write-Log {
    param([string]$Message)
    $line = '{0} {1}' -f (Get-Date -Format o), $Message
    Add-Content -LiteralPath $log -Value $line -Encoding utf8
}

$sshArgs = @(
    '-T', '-N',
    '-o', 'BatchMode=yes',
    '-o', 'IdentitiesOnly=yes',
    '-o', 'StrictHostKeyChecking=yes',
    '-o', 'ExitOnForwardFailure=yes',
    '-o', 'ServerAliveInterval=60',
    '-o', 'ServerAliveCountMax=3',
    '-o', "UserKnownHostsFile=$knownHosts",
    '-i', $key,
    '-p', '22',
    '-R', '127.0.0.1:18300:127.0.0.1:8300',
    'administrator@10.126.126.1'
)

Write-Log 'watchdog started'
while ($true) {
    Write-Log 'starting ssh tunnel'
    $exitCode = 0
    try {
        & ssh.exe @sshArgs 2>&1 | ForEach-Object {
            Write-Log ('ssh: ' + ($_ -replace '\s+', ' '))
        }
        $exitCode = $LASTEXITCODE
    } catch {
        Write-Log ('launch failed: ' + $_.Exception.Message)
        $exitCode = -1
    }
    Write-Log ("tunnel exited code={0}; retry in 10s" -f $exitCode)
    Start-Sleep -Seconds 10
}
