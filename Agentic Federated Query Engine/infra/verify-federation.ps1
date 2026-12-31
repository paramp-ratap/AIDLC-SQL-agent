# Learning walkthrough: PowerShell entry point for federation verification and Java benchmark execution.
param([switch]$Benchmark, [switch]$ConcurrencyBenchmark, [switch]$OlistBenchmark, [switch]$ThreeSourceBenchmark)

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$envFile = Join-Path $PSScriptRoot '.env'
$readerKeys = @('FQE_POSTGRES_READER_PASSWORD', 'FQE_MYSQL_READER_PASSWORD')
if ($ThreeSourceBenchmark) {
    $readerKeys += 'FQE_MONGO_READER_PASSWORD'
}

if (-not (Test-Path -LiteralPath $envFile)) {
    throw 'Initialize the local databases and create infra/.env first. See infra/README.md.'
}

$localValues = @{}
foreach ($line in Get-Content -LiteralPath $envFile) {
    if ($line -match '^(FQE_(?:POSTGRES|MYSQL|MONGO)_READER_PASSWORD)=(.+)$') {
        $localValues[$Matches[1]] = $Matches[2]
    }
}

$previous = @{}
foreach ($key in $readerKeys) {
    if (-not $localValues.ContainsKey($key)) {
        throw "Missing local reader setting: $key"
    }
    $previous[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
}

Push-Location (Join-Path $project 'backend')
try {
    foreach ($key in $readerKeys) {
        [Environment]::SetEnvironmentVariable($key, $localValues[$key], 'Process')
    }

    if ($ThreeSourceBenchmark) {
        & python (Join-Path $PSScriptRoot 'olist/load_olist.py') --with-reviews
        if ($LASTEXITCODE -ne 0) { throw 'Three-source Olist loading failed.' }
    }

    & .\mvnw.cmd -B -ntp -Pdatabase-integration verify
    if ($LASTEXITCODE -ne 0) {
        throw 'Java integration verification failed.'
    }

    & .\mvnw.cmd -B -ntp exec:exec@jdbc-demo
    if ($LASTEXITCODE -ne 0) {
        throw 'JDBC demonstration failed.'
    }

    & .\mvnw.cmd -B -ntp exec:exec@sql-demo
    if ($LASTEXITCODE -ne 0) {
        throw 'SQL demonstration failed.'
    }

    if ($Benchmark -or $ConcurrencyBenchmark) {
        $compose = Join-Path $PSScriptRoot 'compose.yaml'
        Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot 'benchmark/postgres.sql') |
            & docker compose --env-file $envFile -f $compose exec -T orders sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"'
        if ($LASTEXITCODE -ne 0) { throw 'PostgreSQL benchmark fixture setup failed.' }
        Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot 'benchmark/mysql.sql') |
            & docker compose --env-file $envFile -f $compose exec -T payments sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot billing'
        if ($LASTEXITCODE -ne 0) { throw 'MySQL benchmark fixture setup failed.' }

        if ($Benchmark) {
            & .\mvnw.cmd -B -ntp exec:exec@optimization-benchmark
            if ($LASTEXITCODE -ne 0) { throw 'Optimization benchmark failed.' }
        }
        if ($ConcurrencyBenchmark) {
            & .\mvnw.cmd -B -ntp exec:exec@concurrency-benchmark
            if ($LASTEXITCODE -ne 0) { throw 'Concurrency benchmark failed.' }
        }
    }
    if ($OlistBenchmark) {
        if (-not $ThreeSourceBenchmark) {
            & python (Join-Path $PSScriptRoot 'olist/load_olist.py')
            if ($LASTEXITCODE -ne 0) { throw 'Olist loading failed.' }
        }
        & .\mvnw.cmd -B -ntp exec:exec@olist-benchmark
        if ($LASTEXITCODE -ne 0) { throw 'Olist benchmark failed.' }
    }
    if ($ThreeSourceBenchmark) {
        & .\mvnw.cmd -B -ntp exec:exec@olist-three-source-benchmark
        if ($LASTEXITCODE -ne 0) { throw 'Three-source Olist benchmark failed.' }
    }
}
finally {
    foreach ($key in $readerKeys) {
        [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process')
    }
    Pop-Location
}
