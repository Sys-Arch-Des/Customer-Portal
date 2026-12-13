# PayPal sandbox smoke test for M2-07 (issue #31).
# Flow: token -> order (AUTHORIZE) -> buyer approval -> authorize -> capture -> refund -> payout.
# Reads PAYPAL_CLIENT_ID and PAYPAL_CLIENT_SECRET from .env at the repo root. Never prints them.
# Run from the repo root:
#   powershell -ExecutionPolicy Bypass -File infra\paypal-sandbox-smoke.ps1
param(
  [string]$PayoutReceiver = 'sb-mkye254513706@personal.example.com',
  [string]$OrderAmount = '10.00',
  [string]$PayoutAmount = '5.00',
  [int]$PollSeconds = 60
)
$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $PSScriptRoot
$envFile = Join-Path $root '.env'
if (-not (Test-Path $envFile)) { throw ".env not found at $envFile" }
$vars = @{}
Get-Content $envFile | ForEach-Object {
  if ($_ -match '^\s*([A-Za-z0-9_]+)\s*=\s*(.*)$') { $vars[$matches[1]] = $matches[2].Trim().Trim('"') }
}
$id = $vars['PAYPAL_CLIENT_ID']; $secret = $vars['PAYPAL_CLIENT_SECRET']
if (-not $id -or -not $secret) { throw 'PAYPAL_CLIENT_ID or PAYPAL_CLIENT_SECRET is empty in .env' }

$base = 'https://api-m.sandbox.paypal.com'
$run = Get-Date -Format 'yyyyMMddHHmmss'

function Invoke-PayPal([string]$Method, [string]$Path, $Body, [string]$RequestId) {
  $hdr = @{ Authorization = "Bearer $script:token" }
  if ($RequestId) { $hdr['PayPal-Request-Id'] = $RequestId }
  $req = @{ Method = $Method; Uri = "$base$Path"; Headers = $hdr; ContentType = 'application/json' }
  if ($null -ne $Body) { $req['Body'] = ($Body | ConvertTo-Json -Depth 10) }
  try { Invoke-RestMethod @req }
  catch {
    Write-Host "PayPal error on $Method $Path" -ForegroundColor Red
    if ($_.ErrorDetails.Message) { Write-Host $_.ErrorDetails.Message } else { Write-Host $_.Exception.Message }
    exit 1
  }
}

function Fail([string]$Message) {
  Write-Host "FAIL: $Message" -ForegroundColor Red
  exit 1
}

# 1. Access token
$basic = [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes("${id}:${secret}"))
try {
  $tok = Invoke-RestMethod -Method Post -Uri "$base/v1/oauth2/token" -Headers @{ Authorization = "Basic $basic" } `
    -Body @{ grant_type = 'client_credentials' } -ContentType 'application/x-www-form-urlencoded'
} catch {
  Write-Host 'Could not get an access token. Check the client ID and secret in .env (Sandbox app).' -ForegroundColor Red
  if ($_.ErrorDetails.Message) { Write-Host $_.ErrorDetails.Message }
  exit 1
}
$script:token = $tok.access_token
Write-Host '[1/6] Access token OK' -ForegroundColor Green

# 2. Order with intent AUTHORIZE
$orderBody = @{
  intent = 'AUTHORIZE'
  purchase_units = @(@{
    reference_id = 'm2-07-smoke'
    description = 'RoomScanner M2-07 sandbox smoke test'
    amount = @{ currency_code = 'USD'; value = $OrderAmount }
  })
  payment_source = @{ paypal = @{ experience_context = @{
    return_url = 'https://example.com/return'
    cancel_url = 'https://example.com/cancel'
    user_action = 'PAY_NOW'
    shipping_preference = 'NO_SHIPPING'
  } } }
}
$order = Invoke-PayPal 'Post' '/v2/checkout/orders' $orderBody "m2-07-order-$run"
$approve = ($order.links | Where-Object { $_.rel -eq 'payer-action' -or $_.rel -eq 'approve' } | Select-Object -First 1).href
if (-not $order.id -or -not $approve) { Fail 'Order response has no id or approval link' }
Write-Host "[2/6] Order created: $($order.id) ($($order.status))" -ForegroundColor Green
Write-Host ''
Write-Host 'Approve the order in the browser window that opens.'
Write-Host 'Log in with the sandbox PERSONAL account and click the pay button.'
Write-Host "Link: $approve"
Start-Process $approve
Read-Host 'After approving (the page goes to example.com), press Enter here'

# 3. Authorize
$auth = Invoke-PayPal 'Post' "/v2/checkout/orders/$($order.id)/authorize" @{} "m2-07-auth-$run"
$authObj = $auth.purchase_units[0].payments.authorizations[0]
if (-not $authObj.id -or $authObj.status -ne 'CREATED') { Fail "Authorization not created (status: $($authObj.status))" }
Write-Host "[3/6] Authorized: $($authObj.id) ($($authObj.status))" -ForegroundColor Green

# 4. Capture
$cap = Invoke-PayPal 'Post' "/v2/payments/authorizations/$($authObj.id)/capture" @{} "m2-07-capture-$run"
if (-not $cap.id -or $cap.status -ne 'COMPLETED') { Fail "Capture not completed (status: $($cap.status))" }
Write-Host "[4/6] Captured: $($cap.id) ($($cap.status))" -ForegroundColor Green

# 5. Full refund
$ref = Invoke-PayPal 'Post' "/v2/payments/captures/$($cap.id)/refund" @{} "m2-07-refund-$run"
if (-not $ref.id) { Fail 'Refund response has no id' }
$deadline = (Get-Date).AddSeconds($PollSeconds)
while ($ref.status -eq 'PENDING') {
  if ((Get-Date) -ge $deadline) { Fail "Refund still PENDING after $PollSeconds s" }
  Start-Sleep -Seconds 5
  $ref = Invoke-PayPal 'Get' "/v2/payments/refunds/$($ref.id)" $null $null
}
if ($ref.status -ne 'COMPLETED') { Fail "Refund not completed (status: $($ref.status))" }
Write-Host "[5/6] Refunded: $($ref.id) ($($ref.status))" -ForegroundColor Green

# 6. Payout
$payoutBody = @{
  sender_batch_header = @{ sender_batch_id = "m2-07-smoke-$run"; email_subject = 'RoomScanner sandbox payout' }
  items = @(@{
    recipient_type = 'EMAIL'
    amount = @{ value = $PayoutAmount; currency = 'USD' }
    receiver = $PayoutReceiver
    note = 'M2-07 smoke test'
    sender_item_id = "m2-07-item-$run"
  })
}
$po = Invoke-PayPal 'Post' '/v1/payments/payouts' $payoutBody $null
$batchId = $po.batch_header.payout_batch_id
if (-not $batchId) { Fail 'Payout response has no payout_batch_id' }
$deadline = (Get-Date).AddSeconds($PollSeconds)
while ($true) {
  $batch = Invoke-PayPal 'Get' "/v1/payments/payouts/$batchId" $null $null
  $item = $batch.items | Select-Object -First 1
  $batchStatus = $batch.batch_header.batch_status
  $itemStatus = $item.transaction_status
  if ($batchStatus -in @('DENIED', 'CANCELED')) { Fail "Payout batch $batchStatus" }
  $waiting = $batchStatus -in @('PENDING', 'PROCESSING')
  if (-not $waiting) {
    if ($batchStatus -ne 'SUCCESS') { Fail "Payout batch has unexpected status: $batchStatus" }
    if (-not $item) { Fail 'Payout batch SUCCESS but has no items' }
    $waiting = $itemStatus -in @('PENDING', 'ONHOLD')
  }
  if (-not $waiting) { break }
  if ((Get-Date) -ge $deadline) { Fail "Payout still pending after $PollSeconds s (batch: $batchStatus, item: $itemStatus)" }
  Start-Sleep -Seconds 5
}
if (-not $item.payout_item_id) { Fail 'Payout batch has no item id' }
if ($batchStatus -ne 'SUCCESS' -or $itemStatus -ne 'SUCCESS') { Fail "Payout not successful (batch: $batchStatus, item: $itemStatus)" }
Write-Host "[6/6] Payout batch: $batchId ($batchStatus), item $($item.payout_item_id) ($itemStatus)" -ForegroundColor Green

# Evidence (no secrets)
Write-Host ''
Write-Host '| Step | ID | Status |'
Write-Host '|---|---|---|'
Write-Host "| Order (AUTHORIZE, $OrderAmount USD) | $($order.id) | APPROVED |"
Write-Host "| Authorization | $($authObj.id) | $($authObj.status) |"
Write-Host "| Capture | $($cap.id) | $($cap.status) |"
Write-Host "| Refund | $($ref.id) | $($ref.status) |"
Write-Host "| Payout batch ($PayoutAmount USD) | $batchId | $($batch.batch_header.batch_status) |"
Write-Host "| Payout item | $($item.payout_item_id) | $($item.transaction_status) |"
Write-Host ''
Write-Host "Run at $(Get-Date -Format 'yyyy-MM-dd HH:mm') local time, sandbox api-m.sandbox.paypal.com"
Write-Host 'PASS: all steps completed' -ForegroundColor Green
exit 0
