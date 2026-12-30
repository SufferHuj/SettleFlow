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

function Invoke-Compose {
    param([string[]]$ComposeArgs)
    $global:LASTEXITCODE = 0
    & docker compose @EnvArgs -f $ComposeFile @ComposeArgs
    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
}

switch ($Action) {
    "up" {
        Invoke-Compose @("up", "-d", "--build", "--wait", "--remove-orphans")
    }
    "status" {
        Invoke-Compose @("ps")
    }
    "reset" {
        Invoke-Compose @("down", "-v", "--remove-orphans")
        Invoke-Compose @("up", "-d", "--build", "--wait", "--remove-orphans")
    }
    "down" {
        Invoke-Compose @("down", "-v", "--remove-orphans")
    }
}
