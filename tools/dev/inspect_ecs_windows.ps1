#requires -Version 5.1
<# Read-only Windows ECS inspection. No install, service changes, firewall or key writes. #>
[CmdletBinding()]
param(
    [ValidatePattern('^[^,=\r\n]{1,128}$')][string]$TargetUser = $env:USERNAME,
    [string]$ClientAddress,
    [string]$LocalAddress,
    [ValidateRange(1,65535)][int]$LocalPort = 22
)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false)

function Test-PlainPath([string]$Path, [switch]$Directory) {
    # Drive-qualified paths only: reject UNC/device paths, drive-relative paths and ADS.
    if ($Path -notmatch '^[A-Za-z]:[\\/]' -or $Path.Substring(2).Contains(':') -or $Path -match '(?:^|[\\/])[.][.](?:[\\/]|$)') { return $false }
    try {
        $item = Get-Item -LiteralPath $Path -Force -ErrorAction Stop
        if ($Directory -and -not $item.PSIsContainer) { return $false }
        if (-not $Directory -and $item.PSIsContainer) { return $false }
        while ($null -ne $item) {
            if (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { return $false }
            # FileInfo has Directory, not Parent. Never restart from the leaf path.
            if ($item.PSIsContainer) { $item = $item.Parent } else { $item = $item.Directory }
        }
        return $true
    } catch { return $false }
}

function Split-SshdCommand([string]$CommandLine) {
    if ($CommandLine -notmatch '^\s*(?:"(?<quoted>[^"\r\n]+[.]exe)"|(?<plain>[^\s"\r\n]+[.]exe))(?<rest>.*)$') { return $null }
    $executable = if ($Matches.quoted) { $Matches.quoted } else { $Matches.plain }
    $rest = $Matches.rest.Trim()
    $config = Join-Path $env:ProgramData 'ssh\sshd_config'
    if ($rest) {
        if ($rest -notmatch '^(?:-D\s+)?-f\s+(?:"(?<quoted>[^"\r\n]+)"|(?<plain>[^\s"\r\n]+))(?:\s+-D)?$' -and $rest -ne '-D') { return $null }
        if ($rest -ne '-D') { $config = if ($Matches.quoted) { $Matches.quoted } else { $Matches.plain } }
    }
    if ([IO.Path]::GetFileName($executable) -ine 'sshd.exe') { return $null }
    return [pscustomobject]@{ executable = $executable; config = $config }
}

function Read-SelectedSshdSettings([string[]]$Lines) {
    $allowed = @('port','listenaddress','pubkeyauthentication','passwordauthentication','authenticationmethods','authorizedkeysfile','strictmodes','hostkey')
    $selected = [ordered]@{}
    foreach ($line in $Lines) {
        if ($line -match '^(?<key>[a-z]+)\s+(?<value>[^\r\n]*)$' -and $allowed -contains $Matches.key) {
            if (-not $selected.Contains($Matches.key)) { $selected[$Matches.key] = @() }
            $selected[$Matches.key] += $Matches.value
        }
    }
    return $selected
}

function Read-Ed25519Public([string]$Path) {
    if (-not (Test-PlainPath $Path) -or (Get-Item -LiteralPath $Path).Length -gt 2048) { return $null }
    $line = [IO.File]::ReadAllText($Path).Trim()
    if ($line -notmatch '^ssh-ed25519[ \t]+(?<blob>[A-Za-z0-9+/]+={0,2})(?:[ \t]+[^\r\n]*)?$') { return $null }
    try { $bytes = [Convert]::FromBase64String($Matches.blob) } catch { return $null }
    $prefix = [byte[]](0,0,0,11,115,115,104,45,101,100,50,53,53,49,57,0,0,0,32)
    if ($bytes.Length -ne 51) { return $null }
    for ($index = 0; $index -lt $prefix.Length; $index++) { if ($bytes[$index] -ne $prefix[$index]) { return $null } }
    $sha = [Security.Cryptography.SHA256]::Create()
    try { $fingerprint = 'SHA256:' + [Convert]::ToBase64String($sha.ComputeHash($bytes)).TrimEnd('=') } finally { $sha.Dispose() }
    return [pscustomobject]@{ publicKey = 'ssh-ed25519 ' + [Convert]::ToBase64String($bytes); fingerprint = $fingerprint; publicFile = $Path }
}

$notes = New-Object System.Collections.Generic.List[string]
$report = [ordered]@{ schemaVersion = 1; mode = 'READ_ONLY'; recordedAtUtc = [DateTime]::UtcNow.ToString('o'); windows = $null; currentAccount = $null; sshd = $null; gateways = @(); listeners = @(); easyTierAddresses = @(); tools = @(); notes = @() }
try {
    $os = Get-CimInstance Win32_OperatingSystem
    $report.windows = [ordered]@{ caption = $os.Caption; version = $os.Version; build = $os.BuildNumber; architecture = $os.OSArchitecture }
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = New-Object Security.Principal.WindowsPrincipal($identity)
    $report.currentAccount = [ordered]@{ name = $identity.Name; sid = $identity.User.Value; elevatedAdministrator = $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator) }
    $service = Get-CimInstance Win32_Service -Filter "Name='sshd'"
    $selected = [ordered]@{}
    $sshd = [ordered]@{ exists = ($null -ne $service); status = $null; executable = $null; configurationStatus = 'NOT_CHECKED'; configFile = $null; connectionContext = 'GLOBAL_ONLY_NOT_AUTHORIZATION_DECISION'; selectedSettings = $selected; hostEd25519 = @() }
    $sshdPid = 0
    if ($service) {
        $sshd.status = $service.State
        $sshdPid = [int]$service.ProcessId
        $command = Split-SshdCommand $service.PathName
        if ($command) { $sshd.executable = $command.executable; $sshd.configFile = $command.config }
        if ($service.State -eq 'Running' -and $sshdPid -gt 0) {
            $process = Get-CimInstance Win32_Process -Filter "ProcessId=$sshdPid"
            $active = Split-SshdCommand $process.CommandLine
            if (-not $command -or -not $active -or $active.executable -ine $command.executable -or $active.config -ine $command.config -or $process.ExecutablePath -ine $command.executable) {
                $sshd.configurationStatus = 'AMBIGUOUS_RUNNING_COMMAND'
            } elseif (-not (Test-PlainPath $command.executable) -or -not (Test-PlainPath $command.config)) {
                $sshd.configurationStatus = 'PATH_UNSAFE_OR_UNREADABLE'
            } else {
                $arguments = @('-T','-f',$command.config)
                if ($ClientAddress -or $LocalAddress) {
                    $clientIp = $null; $localIp = $null
                    if (-not [Net.IPAddress]::TryParse($ClientAddress,[ref]$clientIp) -or -not [Net.IPAddress]::TryParse($LocalAddress,[ref]$localIp)) {
                        throw 'INVALID_CONNECTION_CONTEXT'
                    }
                    $arguments += @('-C',"user=$TargetUser,host=$ClientAddress,addr=$ClientAddress,laddr=$LocalAddress,lport=$LocalPort")
                    $sshd.connectionContext = 'EXPLICIT_ADDRESSES_HOST_SET_TO_CLIENT_IP_MATCH_HOST_UNVERIFIED'
                }
                $effective = @(& $command.executable @arguments 2>$null)
                if ($LASTEXITCODE -eq 0) {
                    $selected = Read-SelectedSshdSettings $effective
                    $sshd.selectedSettings = $selected
                    $sshd.configurationStatus = 'SSHD_T_SUCCEEDED_RUNTIME_RELOAD_UNVERIFIED'
                    if ($selected.Contains('hostkey')) {
                        foreach ($privatePath in $selected.hostkey) {
                            $candidate = $privatePath.Trim('"') -replace '^__PROGRAMDATA__', $env:ProgramData
                            if ([IO.Path]::GetFileName($candidate) -ieq 'ssh_host_ed25519_key') {
                                $public = Read-Ed25519Public ($candidate + '.pub')
                                if ($public) { $sshd.hostEd25519 += $public }
                            }
                        }
                    }
                } else { $sshd.configurationStatus = 'SSHD_T_FAILED_OR_PRIVILEGE_REQUIRED' }
            }
        } else { $sshd.configurationStatus = 'SERVICE_NOT_RUNNING_NO_CHANGE_MADE' }
    }
    # Default .pub is public material only; it is not claimed as an active host key.
    if ($sshd.hostEd25519.Count -eq 0) {
        $defaultPublic = Read-Ed25519Public (Join-Path $env:ProgramData 'ssh\ssh_host_ed25519_key.pub')
        if ($defaultPublic) { $sshd.hostEd25519 += $defaultPublic; $notes.Add('DEFAULT_PUBLIC_KEY_FOUND_ACTIVE_KEY_UNVERIFIED') }
    }
    $report.sshd = $sshd
    $gatewayNames = @('nginx','caddy','easytier','easytier-core','buildcare-egress','nux-buildcare-egress')
    $ownerIds = @($sshdPid) | Where-Object { $_ -gt 0 }
    foreach ($name in $gatewayNames) {
        foreach ($gateway in @(Get-CimInstance Win32_Service -Filter ("Name='" + $name + "'"))) {
            $path = $null
            if ($gateway.PathName -match '^\s*(?:"(?<quoted>[^"\r\n]+[.]exe)"|(?<plain>[^\s"\r\n]+[.]exe))') { $path = if ($Matches.quoted) { $Matches.quoted } else { $Matches.plain } }
            $report.gateways += [pscustomobject]@{ name = $gateway.Name; status = $gateway.State; executable = $path }
            if ($gateway.ProcessId -gt 0) { $ownerIds += [int]$gateway.ProcessId }
        }
    }
    foreach ($process in @(Get-Process -Name nginx,caddy,easytier-core,easytier-cli -ErrorAction SilentlyContinue)) {
        $report.gateways += [pscustomobject]@{ name = $process.ProcessName; status = 'PROCESS_PRESENT'; executable = $process.Path }
        $ownerIds += $process.Id
    }
    try {
        # Also reveal occupied ingress ports when the owning service has another name
        # (for example IIS/HTTP.sys). Do not expose unrelated command lines or ports.
        $report.listeners = @(Get-NetTCPConnection -State Listen | Where-Object { $ownerIds -contains $_.OwningProcess -or $_.LocalPort -in @(22,80,443,$LocalPort) } | Select-Object LocalAddress,LocalPort,OwningProcess)
    } catch { $notes.Add('LISTENERS_UNAVAILABLE') }
    try {
        $report.easyTierAddresses = @(Get-NetIPAddress | Where-Object { $_.InterfaceAlias -match '^(?:et_|easytier)' -or $_.IPAddress -like '10.126.126.*' } | Select-Object InterfaceAlias,AddressFamily,IPAddress,PrefixLength,AddressState)
    } catch { $notes.Add('NETWORK_ADDRESSES_UNAVAILABLE') }
    foreach ($toolName in @('ssh.exe','ssh-keygen.exe','sshd.exe','nginx.exe','caddy.exe','easytier-core.exe','node.exe')) {
        $tool = Get-Command $toolName -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($tool) {
            $version = [Diagnostics.FileVersionInfo]::GetVersionInfo($tool.Source).FileVersion
            $report.tools += [pscustomobject]@{ name = $toolName; path = $tool.Source; fileVersion = $version }
        }
    }
    $notes.Add('NO_INSTALL_SERVICE_FIREWALL_CONFIG_OR_KEY_CHANGES')
    $notes.Add('AUTHORIZATION_REQUIRES_ACCOUNT_MATCH_CONFIG_AND_EXISTING_ACL_REVIEW')
} catch { $notes.Add('INSPECTION_PARTIAL_ERROR_DETAILS_REDACTED') }
$report.notes = @($notes)
$report | ConvertTo-Json -Depth 8
