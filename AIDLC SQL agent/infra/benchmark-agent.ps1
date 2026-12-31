# Learning walkthrough: Windows entry point for the agent benchmark. It supplies local configuration to Python and restores process environment where applicable.
param([string[]] $Models = @('qwen3:4b','qwen3:1.7b'), [switch] $Holdout)
$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
& (Join-Path $PSScriptRoot 'setup-api-tokens.ps1')
$keys = @('FQE_POSTGRES_READER_PASSWORD','FQE_MYSQL_READER_PASSWORD','FQE_MONGO_READER_PASSWORD','FQE_METADATA_PASSWORD','FQE_API_TOKEN','FQE_REVIEWER_TOKEN')
$values = @{}
foreach ($line in Get-Content -LiteralPath (Join-Path $PSScriptRoot '.env')) {
    if ($line -match '^(FQE_(?:POSTGRES|MYSQL|MONGO)_READER_PASSWORD|FQE_METADATA_PASSWORD|FQE_API_TOKEN|FQE_REVIEWER_TOKEN)=(.+)$') {
        $values[$Matches[1]] = $Matches[2]
    }
}
$previous = @{}
foreach ($key in $keys) {
    if (!$values.ContainsKey($key)) { throw "Missing local setting $key" }
    $previous[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
}
Push-Location $project
try {
    foreach ($key in $keys) { [Environment]::SetEnvironmentVariable($key, $values[$key], 'Process') }
    $arguments = @($Models)
    if ($Holdout) { $arguments += '--holdout' }
    & python (Join-Path $PSScriptRoot 'benchmark_agent.py') @arguments
    if ($LASTEXITCODE -ne 0) { throw 'Agent benchmark failed.' }
} finally {
    foreach ($key in $keys) { [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process') }
    Pop-Location
}
