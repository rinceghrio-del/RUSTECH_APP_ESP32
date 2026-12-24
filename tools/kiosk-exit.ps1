# Palabas sa kiosk mula sa PC (kung na-lock ka sa labas).
#   kiosk-exit.bat                 -> i-OFF ang kiosk lang (Device Owner nananatili)
#   kiosk-exit.bat -Release        -> alisin din ang Device Owner (normal na phone ulit)
#   kiosk-exit.bat -Pin 4321 -Release
param(
    [string]$Pin = "1234",
    [switch]$Release,
    [string]$Device = ""
)
$Pkg = "com.example.facerobot"
if (-not (Get-Command adb -ErrorAction SilentlyContinue)) { Write-Host "Walang adb sa PATH." -ForegroundColor Red; exit 1 }
if ($Device) { adb connect $Device | Out-Null }
$cmd = "disable"
if ($Release) { $cmd = "release" }
adb shell am broadcast -n "$Pkg/.KioskCommandReceiver" -a com.example.facerobot.KIOSK --es cmd $cmd --es pin $Pin
Write-Host ""
Write-Host "Kung 'MALI ANG PIN' ang lumabas, ibigay ang tamang PIN: kiosk-exit.bat -Pin XXXX"
