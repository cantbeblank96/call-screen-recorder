@echo off
chcp 65001 >nul
setlocal
for %%I in ("%~dp0..") do set "ROOT=%%~fI"
set "ADB_LIBUSB=1"
set "ADB=%ROOT%\.toolchain\android-sdk\platform-tools\adb.exe"
set "APP_APK=%ROOT%\release\CallScreenRecorder-v0.9.2-release.apk"
if not exist "%APP_APK%" set "APP_APK=%ROOT%\app\build\outputs\apk\debug\app-debug.apk"
set "SHIZUKU_APK=%ROOT%\app\src\main\assets\shizuku.apk"

echo ============================================================
echo   通话录屏助手 - 电脑端一键安装与防掉线激活 Shizuku 工具
echo ============================================================
echo.
echo [提示] 华为/荣耀手机请务必先在开发者选项打开：
echo        1. USB 调试
echo        2. “仅充电”模式下允许 ADB 调试
echo        且插上电脑时 USB 模式选择“仅充电”，并与电脑连同一 Wi-Fi。
echo.
echo [1/5] 正在检测已连接的安卓手机...
"%ADB%" devices
echo.
echo 若手机弹出“允许 USB 调试吗？”，请勾选“始终允许”并点“确定”。
echo 按任意键继续...
pause >nul

echo.
echo [2/5] 正在安装“通话录屏助手”...
"%ADB%" install -r "%APP_APK%"
if errorlevel 1 (
    echo [错误] 通话录屏助手安装失败，请检查 USB 调试及“USB 安装”开关。
    pause
    exit /b 1
)

echo.
echo [3/5] 正在安装官方 Shizuku 辅助组件...
"%ADB%" install -r "%SHIZUKU_APK%"
if errorlevel 1 (
    echo [错误] Shizuku 安装失败。
    pause
    exit /b 1
)

echo.
echo [4/5] 正在检测手机 Wi-Fi IP 并启用脱线防掉线激活模式...
set "PHONE_IP="
for /f "tokens=2 delims= /" %%A in ('"%ADB%" shell "ip addr show wlan0 2>/dev/null | grep 'inet '"') do (
    if not defined PHONE_IP set "PHONE_IP=%%A"
)

if defined PHONE_IP (
    echo 已检测到手机局域网 IP：%PHONE_IP%
    "%ADB%" tcpip 5555
    timeout /t 2 /nobreak >nul
    echo.
    echo ============================================================
    echo   ★ 关键防掉线步骤：请现在【拔掉手机的数据线】！
    echo      拔掉数据线后，按任意键通过 Wi-Fi 无线启动 Shizuku...
    echo ============================================================
    pause >nul

    "%ADB%" connect %PHONE_IP%:5555
    timeout /t 1 /nobreak >nul
    set "TARGET=-s %PHONE_IP%:5555"
) else (
    echo 未检测到 Wi-Fi IP，将直接使用 USB 激活（若为华为/荣耀建议连同一 Wi-Fi 后重试以防拔线停运）。
    set "TARGET="
)

echo.
echo [5/5] 正在启动 Shizuku 服务...
"%ADB%" %TARGET% shell am start -n moe.shizuku.privileged.api/moe.shizuku.manager.MainActivity >nul 2>&1
timeout /t 1 /nobreak >nul

set "PKG_PATH="
for /f "delims=" %%P in ('"%ADB%" %TARGET% shell pm path moe.shizuku.privileged.api') do set "PKG_PATH=%%P"
set "PKG_PATH=%PKG_PATH:package:=%"
set "PKG_DIR=%PKG_PATH:/base.apk=%"

set "SHIZUKU_BIN="
for /f "delims=" %%B in ('"%ADB%" %TARGET% shell "find %PKG_DIR% -name 'libshizuku.so' 2>/dev/null | head -n 1"') do set "SHIZUKU_BIN=%%B"
if defined SHIZUKU_BIN (
    "%ADB%" %TARGET% shell "%SHIZUKU_BIN%"
) else (
    "%ADB%" %TARGET% shell "sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh"
)

echo.
echo 正在打开“通话录屏助手”...
"%ADB%" %TARGET% shell am start -n com.callrecorder.screen/.MainActivity >nul 2>&1

if defined PHONE_IP (
    "%ADB%" disconnect %PHONE_IP%:5555 >nul 2>&1
)

echo.
echo ============================================================
echo   全部完成！Shizuku 已在脱线状态启动，不重启手机将持续运行。
echo   请在手机上点击“一键授权 Shizuku” -^> 始终允许。
echo   华为/荣耀贴士：若拔线后 Shizuku 意外停止，无需重连电脑，
echo   手机未重启前直接打开 Shizuku 点“5555”即可一键原地拉起。
echo ============================================================
pause
endlocal
