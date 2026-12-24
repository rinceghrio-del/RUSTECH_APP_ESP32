# DERETSO INSTALL SA PHONE pagkatapos ng pagbabago sa code.
#   deploy.bat                         -> git commit + push, hintayin ang GitHub build, i-install sa phone
#   deploy.bat -Message "bagong mata"  -> may sariling commit message
#   deploy.bat -NoPush                 -> huwag mag-push; kunin lang ang pinakabagong build at i-install
#   deploy.bat -Device 192.168.1.50:5555 -> sa phone na naka-Wi-Fi adb
# Kailangan: git, gh (GitHub CLI, naka-login: gh auth login), adb.
param(
    [string]$Message = "update",
    [string]$Device = "",
    [switch]$NoPush
)
$Repo     = "rinceghrio-del/RUSTECH_APP_ESP32"
$Pkg      = "com.example.facerobot"
$Workflow = "main.yml"
$Artifact = "FaceRobot-debug-apk"
Set-Location (Split-Path -Parent $PSScriptRoot)
function Step($m) { Write-Host ""; Write-Host "== $m" -ForegroundColor Cyan }
function Fail($m) { Write-Host $m -ForegroundColor Red; exit 1 }
foreach ($c in "git", "gh", "adb") {
    if (-not (Get-Command $c -ErrorAction SilentlyContinue)) { Fail "Kulang ang '$c'. I-install at ilagay sa PATH." }
}

if (-not $NoPush) {
    Step "1/5  Git commit at push"
    git add -A
    git diff --cached --quiet
    if ($LASTEXITCODE -ne 0) { git commit -m $Message }
    git push
    if ($LASTEXITCODE -ne 0) { Fail "Pumalya ang git push." }
}
$sha = (git rev-parse HEAD).Trim()

Step "2/5  Hinihintay ang GitHub build ng commit $($sha.Substring(0,7))"
$runId = ""
for ($i = 0; $i -lt 40 -and -not $runId; $i++) {
    $runId = (gh run list --repo $Repo --workflow $Workflow --commit $sha --limit 1 --json databaseId --jq ".[0].databaseId" 2>$null | Out-String).Trim()
    if (-not $runId) { Start-Sleep -Seconds 3 }
}
if (-not $runId) { Fail "Walang nakitang build run para sa commit na ito (nag-push ba? tama ba ang branch?)." }
gh run watch $runId --repo $Repo --exit-status
if ($LASTEXITCODE -ne 0) { Fail "Pumalya ang GitHub build. Buksan ang run $runId sa GitHub at ipakita sa akin ang error." }

Step "3/5  Dina-download ang APK"
if (Test-Path build_apk) { Remove-Item build_apk -Recurse -Force }
gh run download $runId --repo $Repo --name $Artifact --dir build_apk
if (-not (Test-Path "build_apk\app-debug.apk")) { Fail "Walang app-debug.apk sa na-download." }

Step "4/5  Ini-install sa phone"
if ($Device) { adb connect $Device | Out-Null }
if (-not ((adb devices) -match "\tdevice$")) { Fail "Walang nakikitang phone (USB o Wi-Fi adb)." }
adb install -r -d build_apk\app-debug.apk
if ($LASTEXITCODE -ne 0) { Fail "Pumalya ang install. Kung INSTALL_FAILED_UPDATE_INCOMPATIBLE: ibang keystore ang pirma ng nasa phone." }

Step "5/5  Binubuksan ang app"
adb shell am start -n "$Pkg/.MainActivity" | Out-Null
Write-Host ""
Write-Host "TAPOS. Naka-install na ang pinakabagong build sa phone." -ForegroundColor Green
