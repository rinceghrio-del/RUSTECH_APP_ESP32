# ISANG BESES LANG: gawing Device Owner ang RUSTECH app sa realme C25S at i-ON ang kiosk mode.
# Gamitin:  kiosk-setup.bat            (o)   kiosk-setup.bat -Apk C:\path\app-debug.apk -Pin 4321
param(
    [string]$Apk = "",
    [string]$Pin = "1234",
    [string]$Device = ""
)
$Pkg   = "com.example.facerobot"
$Admin = "$Pkg/.KioskAdminReceiver"
$Root  = Split-Path -Parent $PSScriptRoot
function Step($m) { Write-Host ""; Write-Host "== $m" -ForegroundColor Cyan }
function Fail($m) { Write-Host $m -ForegroundColor Red; exit 1 }

if (-not (Get-Command adb -ErrorAction SilentlyContinue)) { Fail "Walang adb. I-install ang Android platform-tools at ilagay sa PATH." }
if ($Device) { adb connect $Device | Out-Null }

Step "1/6  Naka-connect ba ang phone?"
adb devices
if (-not ((adb devices) -match "\tdevice$")) { Fail "Walang nakikitang phone. Saksakan ng USB, i-ON ang USB debugging, at i-Allow ang popup sa phone." }

Step "2/6  Na-install na ba ang app?"
$has = adb shell pm list packages $Pkg
if (-not ($has -match $Pkg)) {
    if (-not $Apk) { $Apk = Join-Path $Root "build_apk\app-debug.apk" }
    if (-not (Test-Path $Apk)) { Fail "Wala pang app sa phone at walang APK sa $Apk. I-run muna ang tools\deploy.bat (o ibigay ang -Apk)." }
    adb install -r -d $Apk
} else { Write-Host "Naka-install na." }

Step "3/6  Mga account at user sa phone (dapat WALA at ISA LANG)"
adb shell dumpsys account | Select-String "Accounts:"
adb shell pm list users

Step "4/6  Ginagawang Device Owner ang app"
$out = (adb shell dpm set-device-owner $Admin 2>&1) | Out-String
Write-Host $out
if ($out -match "Success") {
    Write-Host "Device Owner: SUCCESS" -ForegroundColor Green
} elseif ($out -match "already") {
    Write-Host "May account o ibang user pa sa phone. Settings > Users & accounts: tanggalin LAHAT (Google, realme/HeyTap, Mi-type accounts)." -ForegroundColor Yellow
    Write-Host "Alisin din ang Clone Apps / Dual apps / Guest / Second space. O mag-factory reset at SKIP ang pag-sign in sa setup." -ForegroundColor Yellow
    exit 1
} else {
    Write-Host "Hindi naging Device Owner. Basahin ang mensahe sa itaas (kadalasan: may account pa)." -ForegroundColor Yellow
    exit 1
}

Step "5/6  Binubuksan ang app at ino-ON ang kiosk"
adb shell am start -n "$Pkg/.MainActivity" | Out-Null
Start-Sleep -Seconds 4
adb shell am broadcast -n "$Pkg/.KioskCommandReceiver" -a com.example.facerobot.KIOSK --es cmd enable --es pin $Pin
Start-Sleep -Seconds 1
adb shell am start -n "$Pkg/.MainActivity" | Out-Null

Step "6/6  Kalagayan"
adb shell am broadcast -n "$Pkg/.KioskCommandReceiver" -a com.example.facerobot.KIOSK --es cmd status --es pin $Pin
Write-Host ""
Write-Host "TAPOS NA. Default PIN: $Pin (baguhin sa Menu > Kiosk Mode)." -ForegroundColor Green
Write-Host "Palabas: Menu > Kiosk Mode (PIN) o tools\kiosk-exit.bat"
