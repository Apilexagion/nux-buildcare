param([switch]$Integration)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
Push-Location $repo
try {
  python tools/dev/prepare_env.py
  if ($LASTEXITCODE -ne 0) { throw '本机配置准备失败' }
  $source = (Resolve-Path services/api).Path
  $argsList = @('run', '--rm', '--network', 'nux-buildcare-p0_default',
    '--memory', '1536m', '--cpus', '2', '-v', "${source}:/workspace", '-v', 'nux-buildcare-p0_maven-cache:/root/.m2',
    '-w', '/workspace')
  if ($Integration) { $argsList += @('--env-file', '.private/test.env') }
  $argsList += @('maven:3.9.11-eclipse-temurin-17@sha256:e4a7ace3dc0d645ed97f8d9ad0b0d3f0b14fa8d150138f27f116d7105a639b82', 'mvn', '-B', '-ntp')
  if ($Integration) { $argsList += @('-Pintegration', 'verify') } else { $argsList += @('test', 'package') }
  & docker @argsList
  if ($LASTEXITCODE -ne 0) { throw 'Maven构建或测试失败，查看上方错误。' }
} finally { Pop-Location }
