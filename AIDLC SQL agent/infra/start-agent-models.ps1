# Learning walkthrough: Manages the locally configured model service used by the AI planning adapter.
param([string[]] $Models = @('qwen3:4b', 'qwen3:1.7b'))
$ErrorActionPreference = 'Stop'
$image = 'ollama/ollama@sha256:d77166071334b4e4f1047054cbf9492e444b2d34dcd4b4dea571ef3aeeed896d'
$name = 'fqe-ollama'
$existing = & docker ps -a --filter "name=^/$name$" --format '{{.Names}}'
if ($LASTEXITCODE -ne 0) { throw 'Docker is unavailable.' }
if (!$existing) {
    & docker run -d --name $name -p 127.0.0.1:11434:11434 -v fqe-ollama-models:/root/.ollama `
        -e OLLAMA_MAX_LOADED_MODELS=1 -e OLLAMA_NUM_PARALLEL=1 -e OLLAMA_NO_CLOUD=true $image
    if ($LASTEXITCODE -ne 0) { throw 'Could not create local Ollama container.' }
} else {
    & docker start $name
    if ($LASTEXITCODE -ne 0) { throw 'Could not start local Ollama container.' }
}
foreach ($model in $Models) {
    & docker exec $name ollama pull $model
    if ($LASTEXITCODE -ne 0) { throw "Could not pull $model." }
}
& docker exec $name ollama list
if ($LASTEXITCODE -ne 0) { throw 'Could not list local models.' }
