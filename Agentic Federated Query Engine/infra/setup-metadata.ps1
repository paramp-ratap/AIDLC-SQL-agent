# Learning walkthrough: Reads or generates the local metadata credential and executes the PostgreSQL setup script with the local administrator.
$ErrorActionPreference = 'Stop'
$envFile = Join-Path $PSScriptRoot '.env'
$compose = Join-Path $PSScriptRoot 'compose.yaml'
if (-not (Test-Path -LiteralPath $envFile)) { throw 'Create infra/.env first.' }

$entry = Get-Content -LiteralPath $envFile | Where-Object { $_ -match '^FQE_METADATA_PASSWORD=' }
if (-not $entry) {
    $password = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
    Add-Content -LiteralPath $envFile -Value "FQE_METADATA_PASSWORD=$password"
    Write-Output 'Generated the local metadata-writer password.'
} elseif (@($entry).Count -ne 1 -or $entry -eq 'FQE_METADATA_PASSWORD=replace-with-metadata-writer-password') {
    throw 'Set one distinct FQE_METADATA_PASSWORD value in infra/.env.'
} else {
    $password = $entry.Substring('FQE_METADATA_PASSWORD='.Length)
}
if ([string]::IsNullOrWhiteSpace($password)) { throw 'Metadata password is blank.' }

$previous = [Environment]::GetEnvironmentVariable('FQE_METADATA_PASSWORD', 'Process')
try {
    [Environment]::SetEnvironmentVariable('FQE_METADATA_PASSWORD', $password, 'Process')
    Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot 'metadata/setup.sql') |
        & docker compose --env-file $envFile -f $compose exec -T -e FQE_METADATA_PASSWORD orders sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" --set=metadata_password="$FQE_METADATA_PASSWORD"'
    if ($LASTEXITCODE -ne 0) { throw 'Metadata database setup failed.' }
} finally {
    [Environment]::SetEnvironmentVariable('FQE_METADATA_PASSWORD', $previous, 'Process')
}
