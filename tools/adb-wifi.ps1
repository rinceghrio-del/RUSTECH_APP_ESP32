# Gawing Wi-Fi ang adb para hindi na kailangan ng USB cable (USB muna isang beses).
# Pagkatapos ng restart ng phone, ulitin ito (naka-USB muna).
$ErrorActionPreference = "Continue"
if (-not (Get-Command adb -ErrorAction SilentlyContinue)) { Write-Host "Walang adb sa PATH." -ForegroundColor Red; exit 1 }
adb tcpip 5555 | Out-Null
Start-Sleep -Seconds 3
$ip = ""
$lines = adb shell "ip -f inet addr show wlan0"
foreach ($l in $lines) { if ($l -match "inet (\d+\.\d+\.\d+\.\d+)") { $ip = $Matches[1]; break } }
if (-not $ip) { Write-Host "Hindi makita ang IP ng phone. Naka-Wi-Fi ba ito?" -ForegroundColor Red; exit 1 }
adb connect "${ip}:5555"
Write-Host ""
Write-Host "Puwede nang bunutin ang USB. Susunod: deploy.bat -Device ${ip}:5555" -ForegroundColor Green
