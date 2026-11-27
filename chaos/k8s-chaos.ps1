# PowerShell version of chaos/k8s-chaos.sh (Windows + kubectl).
#   .\chaos\k8s-chaos.ps1 -Namespace ledgerflow -DurationSeconds 600 -BaseUrl https://ledgerflow.duckdns.org
param(
    [string]$Namespace = "ledgerflow",
    [int]$DurationSeconds = 600,
    [string]$BaseUrl = "http://localhost:8080",
    [string]$AdminUser = "admin",
    [string]$AdminPassword = "admin"
)
$ErrorActionPreference = "Stop"
$targets = @("payment-service", "ledger-service")
$end = (Get-Date).AddSeconds($DurationSeconds)
$kills = 0
Write-Host "Chaos in namespace $Namespace for $DurationSeconds s against $($targets -join ', ')"
while ((Get-Date) -lt $end) {
    $target = Get-Random -InputObject $targets
    $pod = kubectl -n $Namespace get pods -l "app.kubernetes.io/name=$target" -o jsonpath='{.items[0].metadata.name}'
    if ($pod) {
        Write-Host "$(Get-Date -Format T) kill -9 $pod"
        kubectl -n $Namespace delete pod $pod --grace-period=0 --force | Out-Null
        $kills++
    }
    Start-Sleep -Seconds (Get-Random -Minimum 20 -Maximum 60)
}
Write-Host "Killed $kills pods. Waiting for deployments..."
kubectl -n $Namespace rollout status deploy --timeout=300s | Out-Null
Start-Sleep -Seconds 90
$login = Invoke-RestMethod -Method Post -Uri "$BaseUrl/api/auth/login" -ContentType "application/json" `
    -Body (@{ username = $AdminUser; password = $AdminPassword } | ConvertTo-Json)
$report = Invoke-RestMethod -Method Post -Uri "$BaseUrl/api/ledger/reconciliation/runs" `
    -Headers @{ Authorization = "Bearer $($login.accessToken)" }
$report | ConvertTo-Json -Depth 6
if ($report.status -eq "OK") {
    Write-Host "RESULT: OK - 0 lost orders, 0 double charges, ledger balanced, after $kills pod kills."
} else {
    Write-Error "RESULT: $($report.status) - see report above."
}
