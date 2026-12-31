# Learning walkthrough: PowerShell orchestrates local metadata setup, dataset loading, Maven integration verification and API regression scripts.
$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
& (Join-Path $PSScriptRoot 'setup-api-tokens.ps1')
$envFile = Join-Path $PSScriptRoot '.env'
$keys = @('FQE_POSTGRES_READER_PASSWORD','FQE_MYSQL_READER_PASSWORD','FQE_MONGO_READER_PASSWORD','FQE_METADATA_PASSWORD','FQE_API_TOKEN','FQE_REVIEWER_TOKEN')

& (Join-Path $PSScriptRoot 'setup-metadata.ps1')
& python (Join-Path $PSScriptRoot 'olist/load_olist.py') --with-reviews
if ($LASTEXITCODE -ne 0) { throw 'Olist setup failed.' }
& python (Join-Path $PSScriptRoot 'load_catalog_data.py')
if ($LASTEXITCODE -ne 0) { throw 'Expanded catalog dataset setup failed.' }

$values = @{}
foreach ($line in Get-Content -LiteralPath $envFile) {
    if ($line -match '^(FQE_(?:POSTGRES|MYSQL|MONGO)_READER_PASSWORD|FQE_METADATA_PASSWORD|FQE_API_TOKEN|FQE_REVIEWER_TOKEN)=(.+)$') {
        $values[$Matches[1]] = $Matches[2]
    }
}
$previous = @{}
foreach ($key in $keys) {
    if (-not $values.ContainsKey($key)) { throw "Missing local setting $key" }
    $previous[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
}
Push-Location (Join-Path $project 'backend')
try {
    foreach ($key in $keys) { [Environment]::SetEnvironmentVariable($key, $values[$key], 'Process') }
    & .\mvnw.cmd -B -ntp -Pdatabase-integration verify
    if ($LASTEXITCODE -ne 0) { throw 'Engine and API build verification failed.' }
    & python (Join-Path $PSScriptRoot 'verify_catalog.py')
    if ($LASTEXITCODE -ne 0) { throw 'Dynamic catalog verification failed.' }
    & python (Join-Path $PSScriptRoot 'verify_aggregation.py')
    if ($LASTEXITCODE -ne 0) { throw 'SQL aggregation verification failed.' }
    & python (Join-Path $PSScriptRoot 'verify_security.py')
    if ($LASTEXITCODE -ne 0) { throw 'API security verification failed.' }
    & python (Join-Path $PSScriptRoot 'verify_api.py')
    if ($LASTEXITCODE -ne 0) { throw 'Persistent API verification failed.' }
} finally {
    foreach ($key in $keys) { [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process') }
    Pop-Location
}
