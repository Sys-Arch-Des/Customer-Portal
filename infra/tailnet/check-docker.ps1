# Docker resource check for Machines 1-3 (M2-08). Prints a Markdown table for issue #32.
#   powershell -ExecutionPolicy Bypass -File infra\tailnet\check-docker.ps1 -Machine m2
# m1 = Dinh (backend), m2 = Tri (backend), m3 = Long (frontend).
# Exit code 0 = pass, 1 = below the minimum, 2 = Docker error, nonzero otherwise. Run it from the repo root.
# Minimums are decimal GB (1 GB = 10^9 bytes); Docker Desktop's "8 GB" setting reports about 8.2 GB.
# Works in Windows PowerShell 5.1 and PowerShell 7.
param([Parameter(Mandatory)][ValidateSet('m1', 'm2', 'm3')][string]$Machine)

$minimum = @{ m1 = @(8, 30); m2 = @(4, 20); m3 = @(2, 10) }[$Machine]
docker info *> $null
if ($LASTEXITCODE -ne 0) { Write-Host 'Docker is not running' -ForegroundColor Red; exit 2 }
$compose = docker compose version --short 2>$null
if ($LASTEXITCODE -ne 0) { Write-Host 'docker compose v2 is missing' -ForegroundColor Red; exit 2 }
$cpus = docker info --format '{{.NCPU}}'
$memText = docker info --format '{{.MemTotal}}'
# Free space where Docker stores images and volumes (inside Docker Desktop's VM or WSL distribution).
# The VM disk can be larger than the host disk behind it, so the check uses the smaller of the two.
docker pull -q busybox:1.37 *> $null
# Collect all output before checking the exit code: stopping a native pipeline early leaves $LASTEXITCODE at -1.
$rows = @(docker run --rm busybox:1.37 df -Pk /)
$dfExit = $LASTEXITCODE
[double]$memBytes = 0
[double]$vmKb = 0
if ($dfExit -ne 0 -or $rows.Count -lt 2 -or
    -not [double]::TryParse(($rows[1] -split '\s+')[3], 'None', [Globalization.CultureInfo]::InvariantCulture, [ref]$vmKb) -or
    -not [double]::TryParse("$memText".Trim(), 'None', [Globalization.CultureInfo]::InvariantCulture, [ref]$memBytes)) {
  Write-Host 'Could not read Docker memory or disk space' -ForegroundColor Red; exit 2
}
$hostKb = [double]((Get-Item -LiteralPath (Get-Location).Path).PSDrive.Free) / 1024
$diskBytes = [math]::Floor([math]::Min($vmKb, $hostKb)) * 1024

# Decide on the raw byte counts; round only for display.
$pass = ($memBytes -ge $minimum[0] * 1e9) -and ($diskBytes -ge $minimum[1] * 1e9)
$result = if ($pass) { 'PASS' } else { 'FAIL' }
$inv = [Globalization.CultureInfo]::InvariantCulture
$memGb = ($memBytes / 1e9).ToString('F1', $inv)
$diskGb = ($diskBytes / 1e9).ToString('F1', $inv)

Write-Output '| Machine | CPUs | Docker RAM | Free Docker disk | Minimum | Compose | Result |'
Write-Output '|---|---:|---:|---:|---|---|---|'
Write-Output "| $Machine | $cpus | $memGb GB | $diskGb GB | $($minimum[0]) GB RAM, $($minimum[1]) GB disk | $compose | $result |"
if ($pass) { exit 0 } else { exit 1 }
