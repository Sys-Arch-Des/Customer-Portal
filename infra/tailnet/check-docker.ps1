# Docker resource check for Machines 1-3 (M2-08). Prints one Markdown row for issue #32.
#   powershell -ExecutionPolicy Bypass -File infra\tailnet\check-docker.ps1 -Machine m2
# m1 = Dinh (backend), m2 = Tri (backend), m3 = Long (frontend).
# Exit code 0 = pass, 1 = below the minimum, nonzero otherwise. Run it from the repo root.
param([Parameter(Mandatory)][ValidateSet('m1', 'm2', 'm3')][string]$Machine)

$minimum = @{ m1 = @(8, 30); m2 = @(4, 20); m3 = @(2, 10) }[$Machine]
docker info *> $null
if ($LASTEXITCODE -ne 0) { Write-Host 'Docker is not running' -ForegroundColor Red; exit 2 }
$compose = docker compose version --short 2>$null
if ($LASTEXITCODE -ne 0) { Write-Host 'docker compose v2 is missing' -ForegroundColor Red; exit 2 }
$cpus = docker info --format '{{.NCPU}}'
$memBytes = [double](docker info --format '{{.MemTotal}}')
# Free space where Docker stores images and volumes (inside Docker Desktop's VM or WSL distribution).
# The VM disk can be larger than the host disk behind it, so the check uses the smaller of the two.
docker pull -q busybox:1.37 *> $null
$dfLine = (docker run --rm busybox:1.37 df -Pk / | Select-Object -Skip 1 | Select-Object -First 1)
if ($LASTEXITCODE -ne 0 -or -not $dfLine) { Write-Host 'Could not read Docker disk space' -ForegroundColor Red; exit 2 }
$vmKb = [double](($dfLine -split '\s+')[3])
$hostKb = [double]((Get-Item -LiteralPath (Get-Location).Path).PSDrive.Free) / 1024
$diskKb = [math]::Min($vmKb, $hostKb)

# Decimal GB: Docker Desktop's "8 GB" setting reports about 7.7 GiB.
$memGb = [math]::Round($memBytes / 1e9, 1)
$diskGb = [math]::Round($diskKb * 1024 / 1e9, 1)
$pass = ($memGb -ge $minimum[0]) -and ($diskGb -ge $minimum[1])
$result = if ($pass) { 'PASS' } else { 'FAIL' }

Write-Output '| Machine | CPUs | Docker RAM | Free Docker disk | Minimum | Compose | Result |'
Write-Output '|---|---:|---:|---:|---|---|---|'
Write-Output "| $Machine | $cpus | $memGb GB | $diskGb GB | $($minimum[0]) GB RAM, $($minimum[1]) GB disk | $compose | $result |"
if ($pass) { exit 0 } else { exit 1 }
