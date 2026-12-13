# Boundary and error tests for check-docker.ps1 with a stub docker command (M2-08). No Docker needed.
# Runs the script in the same PowerShell that runs this file (Windows PowerShell 5.1 or PowerShell 7):
#   powershell -ExecutionPolicy Bypass -File infra\tailnet\tests\test-check-docker.ps1
#   pwsh -File infra/tailnet/tests/test-check-docker.ps1
# Disk cases use m3 (10 GB) so the real drive's free space stays above the Docker fixture.
$ErrorActionPreference = 'Stop'
$script = Join-Path $PSScriptRoot '..\check-docker.ps1'
$shell = [Diagnostics.Process]::GetCurrentProcess().MainModule.FileName
$onWindows = [IO.Path]::DirectorySeparatorChar -eq '\'
$bin = Join-Path ([IO.Path]::GetTempPath()) ("check-docker-stub-" + [guid]::NewGuid())
New-Item -ItemType Directory -Path $bin | Out-Null

# A native stub, so the script's pipelines and $LASTEXITCODE behave as with the real docker CLI.
if ($onWindows) {
  Set-Content -Encoding Ascii -Path (Join-Path $bin 'docker.cmd') -Value @'
@echo off
if "%~1"=="info" goto info
if "%~1"=="compose" (echo 2.40.3& exit /b 0)
if "%~1"=="run" goto run
exit /b 0
:info
if "%~3"=="" exit /b 0
echo %~3| findstr /c:"NCPU" >nul && (echo 4& exit /b 0)
echo %FIXTURE_MEM%
exit /b 0
:run
echo Filesystem 1024-blocks Used Available Capacity Mounted on
if not "%FIXTURE_VM_KB%"=="none" echo overlay 100 1 %FIXTURE_VM_KB% 1%% /
exit /b %FIXTURE_DF_EXIT%
'@
} else {
  $stub = Join-Path $bin 'docker'
  Set-Content -Path $stub -Value @'
#!/bin/sh
case "$1" in
  info) case "${3:-}" in *NCPU*) echo 4 ;; *MemTotal*) echo "$FIXTURE_MEM" ;; esac ;;
  compose) echo 2.40.3 ;;
  run) echo 'Filesystem 1024-blocks Used Available Capacity Mounted on'
       [ "$FIXTURE_VM_KB" != none ] && echo "overlay 100 1 $FIXTURE_VM_KB 1% /"
       exit "$FIXTURE_DF_EXIT" ;;
esac
exit 0
'@
  chmod +x $stub
}

$failures = 0
function Check([string]$Name, [int]$Expected, [string]$Machine, [string]$Mem, [string]$VmKb, [int]$DfExit = 0) {
  $env:FIXTURE_MEM = $Mem; $env:FIXTURE_VM_KB = $VmKb; $env:FIXTURE_DF_EXIT = "$DfExit"
  # Windows PowerShell 5.1 turns a child's stderr into an error record; with 'Stop' that would end this test run.
  $ErrorActionPreference = 'Continue'
  $out = & $shell -NoProfile -ExecutionPolicy Bypass -File $script -Machine $Machine 2>&1 | Out-String
  $actual = $LASTEXITCODE
  if ($actual -eq $Expected) { Write-Output "ok   $Name (exit $actual)" }
  else { Write-Output "FAIL $Name`: expected exit $Expected, got $actual"; Write-Output $out; $script:failures++ }
}

$oldPath = $env:PATH
$env:PATH = $bin + [IO.Path]::PathSeparator + $env:PATH
try {
  $big = '999999999'
  Check 'm2 memory exactly 4 GB passes'      0 m2 4000000000 $big
  Check 'm2 memory 1 byte under 4 GB fails'   1 m2 3999999999 $big
  Check 'm2 memory 3.95 GB (shows 4.0) fails' 1 m2 3951845376 $big
  Check 'm3 disk exactly 10 GB passes'        0 m3 8000000000 9765625
  Check 'm3 disk 1 KiB under 10 GB fails'     1 m3 8000000000 9765624
  Check 'df in Docker fails'                  2 m3 8000000000 $big 1
  Check 'df in Docker prints no row'          2 m3 8000000000 none
  Check 'unknown machine'                     1 m9 8000000000 $big
} finally {
  $env:PATH = $oldPath
  Remove-Item -Recurse -Force $bin
}
if ($failures -eq 0) { Write-Output "all check-docker.ps1 tests passed ($($PSVersionTable.PSEdition) $($PSVersionTable.PSVersion))"; exit 0 }
Write-Output "$failures failed"; exit 1
