#requires -Version 5.1
# Fixture-only tests. Never run the actual machine inspection or read host keys.
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$script:Checks = 0
function Assert-Check([bool]$Passed, [string]$Name) {
    if (-not $Passed) { throw ('FAILED: ' + $Name) }
    $script:Checks++
}
$scriptPath = Join-Path $PSScriptRoot 'inspect_ecs_windows.ps1'
$tokens = $null; $errors = $null
$ast = [Management.Automation.Language.Parser]::ParseFile($scriptPath, [ref]$tokens, [ref]$errors)
Assert-Check ($errors.Count -eq 0) 'script parses'
$functions = $ast.FindAll({ param($node) $node -is [Management.Automation.Language.FunctionDefinitionAst] }, $false)
foreach ($definition in $functions) { . ([scriptblock]::Create($definition.Extent.Text)) }
Assert-Check ($functions.Count -eq 4) 'only expected helpers loaded'
$fixture = Join-Path ([IO.Path]::GetTempPath()) ('buildcare-windows-test-' + [Guid]::NewGuid().ToString('N'))
$fixture = [IO.Path]::GetFullPath($fixture)
$junctions = @()
$previousProgramData = $env:ProgramData
try {
    $directory = New-Item -ItemType Directory -Path $fixture
    $leaf = Join-Path $fixture 'ordinary.txt'
    [IO.File]::WriteAllText($leaf, 'fixture')
    Assert-Check (Test-PlainPath $leaf) 'ordinary file works on Windows PowerShell 5.1'
    Assert-Check (Test-PlainPath $fixture -Directory) 'ordinary directory'
    Assert-Check (Test-PlainPath ([IO.Path]::GetPathRoot($fixture)) -Directory) 'root traversal terminates'
    Assert-Check (-not (Test-PlainPath $fixture)) 'directory rejected as file'
    Assert-Check (-not (Test-PlainPath $leaf -Directory)) 'file rejected as directory'
    foreach ($unsafe in @('relative.txt', '\\server\share\key.pub', '\\?\C:\key.pub', '\Windows\notepad.exe', 'C:relative.txt', ($leaf + ':stream'), (Join-Path $fixture 'missing'), (Join-Path $fixture '..\ordinary.txt'))) {
        Assert-Check (-not (Test-PlainPath $unsafe)) 'unsafe or missing path rejected'
    }
    $link = Join-Path $fixture 'junction'
    New-Item -ItemType Junction -Path $link -Target $fixture | Out-Null
    $junctions += $link
    Assert-Check (-not (Test-PlainPath $link -Directory)) 'junction rejected'
    Assert-Check (-not (Test-PlainPath (Join-Path $link 'ordinary.txt'))) 'junction ancestor rejected'
    Assert-Check (-not (Test-PlainPath (Join-Path $link 'junction\ordinary.txt'))) 'cyclic junction rejected without recursive traversal'
    $parsed = Split-SshdCommand '"C:\Program Files\OpenSSH\sshd.exe" -D -f "C:\ProgramData\ssh\sshd_config"'
    Assert-Check ($parsed.executable -eq 'C:\Program Files\OpenSSH\sshd.exe' -and $parsed.config -eq 'C:\ProgramData\ssh\sshd_config') 'quoted command and explicit config'
    $parsed = Split-SshdCommand 'C:\OpenSSH\sshd.exe -D'
    Assert-Check ($parsed.config -eq (Join-Path $env:ProgramData 'ssh\sshd_config')) 'default config'
    foreach ($command in @('C:\OpenSSH\other.exe', 'C:\OpenSSH\sshd.exe -E secret.log', 'C:\OpenSSH\sshd.exe -D & other.exe', 'C:\Program Files\OpenSSH\sshd.exe')) {
        Assert-Check ($null -eq (Split-SshdCommand $command)) 'ambiguous or unsupported service command rejected'
    }
    $selected = Read-SelectedSshdSettings @('port 22', 'hostkey C:/ssh/ssh_host_ed25519_key', 'hostkey C:/ssh/ssh_host_rsa_key', 'banner possible-sensitive-path', 'setenv secret=value')
    Assert-Check ($selected.Count -eq 2 -and $selected.hostkey.Count -eq 2) 'only whitelisted settings survive'
    $prefix = [byte[]](0,0,0,11,115,115,104,45,101,100,50,53,53,49,57,0,0,0,32)
    $blob = $prefix + [byte[]](1..32)
    $public = Join-Path $fixture 'fixture.pub'
    $publicLine = 'ssh-ed25519 ' + [Convert]::ToBase64String($blob)
    [IO.File]::WriteAllText($public, ($publicLine + ' fixture-only'))
    $result = Read-Ed25519Public $public
    Assert-Check ($result.publicKey -eq $publicLine -and $result.fingerprint -match '^SHA256:[A-Za-z0-9+/]{43}$') 'public key parsed and fingerprint calculated'
    $sha = [Security.Cryptography.SHA256]::Create()
    try { $expected = 'SHA256:' + [Convert]::ToBase64String($sha.ComputeHash($blob)).TrimEnd('=') } finally { $sha.Dispose() }
    Assert-Check ($result.fingerprint -eq $expected) 'fingerprint matches SSH wire blob'
    $invalidIndex = 0
    foreach ($invalid in @('not a key', ('ssh-ed25519 ' + [Convert]::ToBase64String([byte[]](1..51))), ($publicLine + "`n" + $publicLine), ('x' * 2049))) {
        [IO.File]::WriteAllText($public, $invalid)
        Assert-Check ($null -eq (Read-Ed25519Public $public)) ('invalid public key rejected ' + $invalidIndex)
        $invalidIndex++
    }
    Assert-Check ($null -eq (Read-Ed25519Public (Join-Path $link 'fixture.pub'))) 'public key behind junction rejected'
    # Run the reporting path with inert fixture commands; never query the host.
    function Get-CimInstance {
        param($ClassName, $Filter)
        if ($ClassName -eq 'Win32_OperatingSystem') { return [pscustomobject]@{ Caption='Fixture Windows'; Version='10.0'; BuildNumber='1'; OSArchitecture='64-bit' } }
        return $null
    }
    function Get-Process { param($Name, $ErrorAction) return @() }
    function Get-NetTCPConnection {
        param($State)
        return @([pscustomobject]@{ LocalAddress='0.0.0.0'; LocalPort=443; OwningProcess=4000 }, [pscustomobject]@{ LocalAddress='127.0.0.1'; LocalPort=9999; OwningProcess=5000 })
    }
    function Get-NetIPAddress { return @() }
    function Get-Command { param($Name, $CommandType, $ErrorAction) return $null }
    $env:ProgramData = $fixture
    $report = (& $scriptPath) | ConvertFrom-Json
    Assert-Check ($report.mode -eq 'READ_ONLY' -and $report.windows.caption -eq 'Fixture Windows') 'full reporting path produces JSON'
    Assert-Check ($report.listeners.Count -eq 1 -and $report.listeners[0].LocalPort -eq 443) 'unknown HTTPS owner is included, unrelated port omitted'
    Assert-Check ($report.sshd.exists -eq $false -and $report.sshd.hostEd25519.Count -eq 0) 'absent service is represented without installation'
    Assert-Check ($report.notes -contains 'NO_INSTALL_SERVICE_FIREWALL_CONFIG_OR_KEY_CHANGES') 'read-only completion marker'
    [pscustomobject]@{ result='PASS'; checks=$script:Checks; powershellVersion=$PSVersionTable.PSVersion.ToString(); scope='TEMPORARY_FIXTURES_AND_MOCKS_ONLY' } | ConvertTo-Json -Compress
} finally {
    $env:ProgramData = $previousProgramData
    foreach ($junction in $junctions) {
        if (-not $junction.StartsWith($fixture + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) { throw 'Unsafe junction cleanup path' }
        if ([IO.Directory]::Exists($junction)) { [IO.Directory]::Delete($junction) }
    }
    $tempParent = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\')
    if ([IO.Path]::GetDirectoryName($fixture) -ne $tempParent -or [IO.Path]::GetFileName($fixture) -notlike 'buildcare-windows-test-*') { throw 'Unsafe fixture cleanup path' }
    Remove-Item -LiteralPath $fixture -Recurse -Force -ErrorAction SilentlyContinue
}
