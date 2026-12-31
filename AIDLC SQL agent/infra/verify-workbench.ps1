# Learning walkthrough: PowerShell wrapper loads local fixture credentials and invokes the browser verification harness.
param([switch]$WithAI)
$ErrorActionPreference = 'Stop'
$keys = @('FQE_POSTGRES_READER_PASSWORD','FQE_MYSQL_READER_PASSWORD','FQE_MONGO_READER_PASSWORD','FQE_METADATA_PASSWORD','FQE_API_TOKEN','FQE_REVIEWER_TOKEN','FQE_TEST_AI')
$previous = @{}
foreach ($key in $keys) { $previous[$key] = [Environment]::GetEnvironmentVariable($key, 'Process') }
try {
    $values = @{}
    Get-Content -LiteralPath (Join-Path $PSScriptRoot '.env') | ForEach-Object {
        if ($_ -match '^(FQE_(?:POSTGRES|MYSQL|MONGO)_READER_PASSWORD|FQE_METADATA_PASSWORD|FQE_API_TOKEN|FQE_REVIEWER_TOKEN)=(.+)$') { $values[$Matches[1]] = $Matches[2] }
    }
    foreach ($key in $keys | Where-Object { $_ -ne 'FQE_TEST_AI' }) {
        if (-not $values.ContainsKey($key)) { throw "Missing local setting $key" }
        [Environment]::SetEnvironmentVariable($key, $values[$key], 'Process')
    }
    $env:FQE_TEST_AI = if ($WithAI) { '1' } else { '0' }
    & python (Join-Path $PSScriptRoot 'verify_workbench.py')
    if ($LASTEXITCODE -ne 0) { throw 'Workbench browser verification failed.' }
} finally {
    foreach ($key in $keys) { [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process') }
}
