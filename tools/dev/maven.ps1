param([switch]$Integration, [switch]$KeepIntegrationCache)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
Push-Location $repo
try {
  if ($KeepIntegrationCache -and -not $Integration) { throw 'KeepIntegrationCache 仅供隔离集成测试使用' }
  if ($Integration) {
    $testArguments = @('-X', 'utf8', '-B', 'tools/dev/ci_api.py', '--local')
    if ($KeepIntegrationCache) { $testArguments += '--keep-cache' }
    & python @testArguments
    if ($LASTEXITCODE -ne 0) { throw '隔离空库集成测试未通过；未连接运行数据库。' }
    return
  }
  $source = (Resolve-Path services/api).Path
  $argsList = @('run', '--rm', '--network', 'bridge',
    '--memory', '1536m', '--cpus', '2', '-v', "${source}:/workspace", '-v', 'nux-buildcare-p0_maven-cache:/root/.m2',
    '-w', '/workspace')
  $argsList += @('maven:3.9.11-eclipse-temurin-17@sha256:e4a7ace3dc0d645ed97f8d9ad0b0d3f0b14fa8d150138f27f116d7105a639b82', 'mvn', '-B', '-ntp')
  $argsList += 'package'
  & docker @argsList
  if ($LASTEXITCODE -ne 0) { throw 'Maven构建或测试失败，查看上方错误。' }
} finally { Pop-Location }
