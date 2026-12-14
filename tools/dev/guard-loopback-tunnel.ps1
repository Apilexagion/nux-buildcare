# 回源隧道巡检：检测公网入口是否可达，异常则拉起守护脚本。
# 可手动或由计划任务触发；幂等，重复运行不会叠加守护进程。
# 只复用项目专用密钥与已校验 known_hosts；不改容器/配置/启动项。

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$repo      = 'F:\CODE\工程整改与售后\nux-buildcare'
$guard     = Join-Path $repo 'tools\dev\keep-loopback-tunnel.ps1'
$logDir    = Join-Path $repo '.runtime\loopback-tunnel'
$log       = Join-Path $logDir 'guard.log'
$publicUrl = 'https://gczg.mmjai.cn/p0'

New-Item -ItemType Directory -Force -Path $logDir | Out-Null
function Write-Log {
    param([string]$Message)
    Add-Content -LiteralPath $log -Value ('{0} {1}' -f (Get-Date -Format o), $Message) -Encoding utf8
}

# 隧道进程：带本项目 -R 18300 参数的 ssh.exe
$procs = @(Get-CimInstance Win32_Process -Filter "Name='ssh.exe'" -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandLine -like '*127.0.0.1:18300:127.0.0.1:8300*' -and $_.CommandLine -like '*nux-buildcare*' })
$tunnelAlive = $procs.Count -gt 0

# 公网可达性
$httpOk = $false
try {
    $resp = Invoke-WebRequest -Uri $publicUrl -UseBasicParsing -TimeoutSec 12 -ErrorAction Stop
    $httpOk = ($resp.StatusCode -eq 200)
} catch { $httpOk = $false }

Write-Log ("check tunnelAlive={0} httpOk={1} procs={2}" -f $tunnelAlive, $httpOk, $procs.Count)

if ($tunnelAlive -and $httpOk) { Write-Log 'healthy, no action'; exit 0 }

# 隧道不在：拉起守护（守护自带单实例锁）。隧道进程在但公网不通时交给 ssh keepalive，避免重复重建。
if (-not $tunnelAlive) {
    Write-Log 'tunnel down, starting guard'
    Start-Process -FilePath 'powershell.exe' -ArgumentList @(
        '-NoLogo','-NoProfile','-NonInteractive','-ExecutionPolicy','Bypass','-WindowStyle','Hidden','-File', $guard
    ) -WindowStyle Hidden | Out-Null
    Write-Log 'guard launched'
} else {
    Write-Log 'tunnel process alive but http failed; leaving to ssh keepalive'
}
