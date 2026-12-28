# Offline. The function intercepts every AWS call made by prepare.ps1.
$ErrorActionPreference = 'Stop'
$stub = @{mode='ok'; creates=0}
function aws {
    if ($args[0] -ne '--region' -or $args[1] -ne 'ap-southeast-1') {
        throw 'Unexpected region'
    }
    $global:LASTEXITCODE = 0
    switch ($args[4]) {
        'describe-instances' {
            if ($stub.mode -eq 'existing') { 'i-00000000000000000' }
            if ($stub.mode -eq 'denied') { $global:LASTEXITCODE = 254 }
        }
        'describe-subnets' { 'vpc-1234' }
        'validate-template' { 'Template OK' }
        'create-stack' {
            if ($args -notcontains 'ParameterKey=SubnetId,ParameterValue=subnet-abcd') {
                throw 'Missing subnet'
            }
            $stub.creates++
        }
        default { throw "Unexpected AWS command $($args[4])" }
    }
}
$params = @{VpcId='vpc-1234'; SubnetId='subnet-abcd'; SsmInstanceProfile='test'}
& "$PSScriptRoot/prepare.ps1" @params
if ($stub.creates -ne 0) { throw 'Default command would spend money' }
foreach ($mode in 'denied','existing','wrongVpc') {
    $stub.mode = $mode
    $params.VpcId = if ($mode -eq 'wrongVpc') { 'vpc-abcd' } else { 'vpc-1234' }
    $blocked = $false
    try { & "$PSScriptRoot/prepare.ps1" @params -Create }
    catch { $blocked = $true }
    if (!$blocked -or $stub.creates -ne 0) { throw "Not blocked for $mode" }
}
$stub.mode = 'ok'
$params.VpcId = 'vpc-1234'
& "$PSScriptRoot/prepare.ps1" @params -Create
if ($stub.creates -ne 1) { throw 'Expected one simulated creation' }
Write-Output 'Machine 5 offline AWS checks passed'
