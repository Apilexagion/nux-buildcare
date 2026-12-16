# 本项目回源隧道自愈守护脚本。
# 循环巡检公网入口，断线自动重建反向 SSH 隧道；带单实例锁，避免重复叠加进程。
# 只复用项目专用密钥与已校验 known_hosts；不读取/输出私钥，不重启 Docker/共享服务。
# 日志写入 ignored 的 .runtime/loopback-tunnel/watchdog.log，不进入 Git。
# 用法：-Once 只巡检一轮并退出（自检用，不重建、不占锁）；无参数则进入守护循环。

param([switch]$Once)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # PS 5.1/7 通用，抑制 Invoke-WebRequest 进度噪声

$repo       = 'F:\CODE\工程整改与售后\nux-buildcare'
$ssh        = 'C:\Windows\System32\OpenSSH\ssh.exe'
$key        = 'C:\Users\MMJ\.ssh\nux-buildcare\id_ed25519'
$knownHosts = 'C:\Users\MMJ\.ssh\nux-buildcare\known_hosts'
$logDir     = Join-Path $repo '.runtime\loopback-tunnel'
$log        = Join-Path $logDir 'watchdog.log'
$lockFile   = Join-Path $logDir 'guard.lock'
$publicUrl  = 'https://gczg.mmjai.cn/p0'
$forwardArg = '127.0.0.1:18300:127.0.0.1:8300'

New-Item -ItemType Directory -Force -Path $logDir | Out-Null
function Write-Log {
    param([string]$Message)
    Add-Content -LiteralPath $log -Value ('{0} {1}' -f (Get-Date -Format o), $Message) -Encoding utf8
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
    '-R', $forwardArg,
    'administrator@10.126.126.1'
)

function Get-TunnelProcs {
    @(Get-CimInstance Win32_Process -Filter "Name='ssh.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -like ('*' + $forwardArg + '*') -and $_.CommandLine -like '*nux-buildcare*' })
}

function Test-Public {
    try {
        $resp = Invoke-WebRequest -Uri $publicUrl -UseBasicParsing -TimeoutSec 12 -ErrorAction Stop
        return ($resp.StatusCode -eq 200)
    } catch { return $false }
}

function Invoke-Check {
    $procs = @(Get-TunnelProcs)
    $httpOk = Test-Public
    Write-Log ("check procs={0} httpOk={1}" -f $procs.Count, $httpOk)
    if (-not $httpOk) {
        Write-Log 'public unreachable, rebuilding tunnel'
        if ($Once) { Write-Log 'once mode: report only, skip rebuild'; return }
        foreach ($p in $procs) { Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue }
        Start-Sleep -Seconds 2
        try {
            Start-Process -FilePath $ssh -ArgumentList $sshArgs -WindowStyle Hidden -ErrorAction Stop | Out-Null
            Write-Log 'ssh launched'
        } catch { Write-Log ('launch failed: ' + $_.Exception.Message) }
    } elseif ($procs.Count -eq 0) {
        Write-Log 'http ok but no tunnel proc (maybe other ingress), no action'
    } else {
        Write-Log 'healthy'
    }
}

if ($Once) {
    Write-Log 'once self-check'
    Invoke-Check
    exit 0
}

# 单实例锁：锁文件存在时先校验记录的 PID 是否仍是本守护进程。
# 旧实现只看写入时间，守护被会话回收后锁残留 10 分钟，期间任何拉起都被误判为"已有守护"而退出，
# 隧道就此无人自愈反复 502。现在以 PID 存活为准，只有确认进程还在才让位。
if (Test-Path -LiteralPath $lockFile) {
    $lockPid = (Get-Content -LiteralPath $lockFile -Raw).Trim() -as [int]
    if ($null -ne $lockPid -and $lockPid -gt 0) {
        $alive = Get-CimInstance Win32_Process -Filter "ProcessId=$lockPid" -ErrorAction SilentlyContinue |
            Where-Object { $_.CommandLine -like '*keep-loopback-tunnel.ps1*' }
        if ($alive) { Write-Log ('another guard alive pid={0}, exit' -f $lockPid); exit 0 }
        Write-Log ('stale lock pid={0} not running, taking over' -f $lockPid)
    } else {
        Write-Log 'unreadable lock, taking over'
    }
    Remove-Item -LiteralPath $lockFile -Force -ErrorAction SilentlyContinue
}
Set-Content -LiteralPath $lockFile -Value $PID -Encoding ascii

Write-Log 'guard started'
while ($true) {
    try {
        Set-Content -LiteralPath $lockFile -Value $PID -Encoding ascii -ErrorAction SilentlyContinue
        Invoke-Check
    } catch {
        Write-Log ('loop error: ' + $_.Exception.Message)
    }
    Start-Sleep -Seconds 30
}
