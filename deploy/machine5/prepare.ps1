# Read-only unless explicitly creating a new stack. Never use the laptop's default region.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidatePattern('^vpc-[a-f0-9]+$')][string]$VpcId,
    [Parameter(Mandatory)][ValidatePattern('^subnet-[a-f0-9]+$')][string]$SubnetId,
    [Parameter(Mandatory)][ValidatePattern('^[\w+=,.@-]+$')][string]$SsmInstanceProfile,
    [switch]$Create
)
$ErrorActionPreference = 'Stop'
$region = 'ap-southeast-1'
function Invoke-Machine5Aws {
    & aws --region $region --no-cli-pager @args
    if ($LASTEXITCODE -ne 0) { throw "AWS check or operation failed in $region" }
}
$template = "file://$(Join-Path $PSScriptRoot 'host.yaml')"
$existing = Invoke-Machine5Aws ec2 describe-instances --filters 'Name=tag:Name,Values=rs-sq7-machine5' 'Name=instance-state-name,Values=pending,running,stopped,stopping,shutting-down' --query 'Reservations[].Instances[].InstanceId' --output text
if ($existing) { throw 'Machine 5 already exists. Check its state before continuing.' }
$network = Invoke-Machine5Aws ec2 describe-subnets --subnet-ids $SubnetId --query 'Subnets[0].VpcId' --output text
if ($network -ne $VpcId) { throw 'Subnet does not belong to the chosen VPC.' }
Invoke-Machine5Aws cloudformation validate-template --template-body $template --query Description --output text
if (!$Create) { Write-Output 'Singapore preflight complete. No resources created.'; return }
$stackParameters = @(
    "ParameterKey=VpcId,ParameterValue=$VpcId"
    "ParameterKey=SubnetId,ParameterValue=$SubnetId"
    "ParameterKey=SsmInstanceProfile,ParameterValue=$SsmInstanceProfile"
)
Invoke-Machine5Aws cloudformation create-stack --stack-name rs-sq7-machine5 --template-body $template --parameters @stackParameters
