@echo off
chcp 65001 >nul
setlocal
for %%I in ("%~dp0..") do set "ROOT=%%~fI"
set "ADB_LIBUSB=1"
set "ADB=%ROOT%\.toolchain\android-sdk\platform-tools\adb.exe"
set "APP_APK=%ROOT%\release\CallScreenRecorder-v0.3.1-release.apk"
if not exist "%APP_APK%" set "APP_APK=%ROOT%\app\build\outputs\apk\debug\app-debug.apk"
set "SHIZUKU_APK=%ROOT%\app\src\main\assets\shizuku.apk"

echo ==================================================
echo   通话录屏助手 - 电脑端一键安装与激活 Shizuku 工具
echo ==================================================
echo.
echo [1/4] 正在检测已连接的安卓手机...
"%ADB%" devices
echo.
echo 若手机弹出“允许 USB 调试吗？”，请勾选“始终允许”并点击“确定”。
echo 按任意键继续安装与激活...
pause >nul

echo.
echo [2/4] 正在安装“通话录屏助手”...
"%ADB%" install -r "%APP_APK%"
if errorlevel 1 (
    echo [错误] 通话录屏助手安装失败，请检查 USB 调试与“USB 安装”开关是否开启。
    pause
    exit /b 1
)

echo.
echo [3/4] 正在安装官方 Shizuku 辅助组件...
"%ADB%" install -r "%SHIZUKU_APK%"
if errorlevel 1 (
    echo [错误] Shizuku 安装失败。
    pause
    exit /b 1
)

echo.
echo [4/4] 正在通过 ADB 一键启动 Shizuku 服务...
"%ADB%" shell am start -n moe.shizuku.privileged.api/moe.shizuku.manager.MainActivity >nul 2>&1
timeout /t 2 /nobreak >nul

for /f "delims=" %%P in ('"%ADB%" shell pm path moe.shizuku.privileged.api') do set "PKG_PATH=%%P"
set "PKG_PATH=%PKG_PATH:package:=%"
set "PKG_DIR=%PKG_PATH:/base.apk=%"

for /f "delims=" %%B in ('"%ADB%" shell "find %PKG_DIR% -name 'libshizuku.so' 2>/dev/null | head -n 1"') do set "SHIZUKU_BIN=%%B"
if defined SHIZUKU_BIN (
    "%ADB%" shell "%SHIZUKU_BIN%"
) else (
    "%ADB%" shell "sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh"
)

echo.
echo 正在打开“通话录屏助手”...
"%ADB%" shell am start -n com.callrecorder.screen/.MainActivity >nul 2>&1
echo.
echo ==================================================
echo   完成！请在手机上点击“一键授权 Shizuku” -> 始终允许
echo ==================================================
pause
endlocal
