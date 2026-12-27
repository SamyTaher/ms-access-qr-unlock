@echo off
chcp 65001 >nul
echo Adding Windows Firewall rule for MS Access QR Unlock (TCP 8765, Private LAN only)...
netsh advfirewall firewall delete rule name="MS Access QR Unlock (8765)" >nul 2>nul
netsh advfirewall firewall add rule name="MS Access QR Unlock (8765)" dir=in action=allow protocol=TCP localport=8765 profile=private
if %errorlevel% equ 0 (
    echo [OK] Firewall rule added successfully for Private networks!
) else (
    echo [ERROR] Please right-click this file and choose "Run as Administrator".
)
pause
