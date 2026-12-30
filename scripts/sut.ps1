param(
    [ValidateSet("up", "status", "reset", "down")]
    [string]$Action = "up"
)

$ErrorActionPreference = "Stop"
$ComposeFile = Join-Path $PSScriptRoot "..\docker\docker-compose.yml"
$EnvFile = Join-Path $PSScriptRoot "..\.env"
$EnvArgs = @()
if (Test-Path $EnvFile) {
    $EnvArgs = @("--env-file", $EnvFile)
}

switch ($Action) {
    "up" {
        docker compose @EnvArgs -f $ComposeFile up -d --build --wait
    }
    "status" {
        docker compose @EnvArgs -f $ComposeFile ps
    }
    "reset" {
        docker compose @EnvArgs -f $ComposeFile down -v
        docker compose @EnvArgs -f $ComposeFile up -d --build --wait
    }
    "down" {
        docker compose @EnvArgs -f $ComposeFile down -v
    }
}
