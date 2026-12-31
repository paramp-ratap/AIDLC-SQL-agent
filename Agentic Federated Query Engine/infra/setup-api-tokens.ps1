# Learning walkthrough: Generates independent opaque API credentials for local primary and reviewer identities.
$ErrorActionPreference = 'Stop'
$envFile = Join-Path $PSScriptRoot '.env'
if (!(Test-Path -LiteralPath $envFile)) { throw 'Create infra/.env first.' }
foreach ($key in @('FQE_API_TOKEN','FQE_REVIEWER_TOKEN')) {
    $entries = @(Get-Content -LiteralPath $envFile | Where-Object { $_ -match "^${key}=" })
    if ($entries.Count -eq 0) {
        $token = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
        Add-Content -LiteralPath $envFile -Value "$key=$token"
        Write-Output "Generated local $key."
    } elseif ($entries.Count -eq 1 -and ($entries[0] -eq 'FQE_API_TOKEN=replace-with-primary-api-token' -or $entries[0] -eq 'FQE_REVIEWER_TOKEN=replace-with-reviewer-api-token')) {
        $token = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
        $lines = Get-Content -LiteralPath $envFile | ForEach-Object { if ($_ -eq $entries[0]) { "$key=$token" } else { $_ } }
        Set-Content -LiteralPath $envFile -Value $lines -Encoding utf8
        Write-Output "Generated local $key from template."
    } elseif ($entries.Count -ne 1 -or $entries[0] -notmatch '=[0-9a-fA-F]{64}$') {
        throw "Configure exactly one valid 64-character hex value for $key."
    }
}
