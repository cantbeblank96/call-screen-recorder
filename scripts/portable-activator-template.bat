@echo off
chcp 65001 >nul
title 通话录屏助手 - 一键安装与防掉线激活工具
setlocal enabledelayedexpansion

set "BASE=%~dp0"
set "BIN=%BASE%bin"
set "ADB_LIBUSB=1"
set "ADB=%BIN%\adb.exe"
set "APP_APK=%BIN%\CallScreenRecorder.apk"
set "SHIZUKU_APK=%BIN%\shizuku.apk"

if not exist "%ADB%" (
    echo [错误] 未找到 bin\adb.exe，请先将整个压缩包完整解压后再双击运行！
    pause
    exit /b 1
)

:MENU
cls
echo ==================================================================
echo            通话录屏助手 - 一键安装与防掉线激活工具
echo ==================================================================
echo.
echo  【使用前准备】
echo    1. 手机开启「开发者选项」中的「USB 调试」
echo    2. 华为/荣耀手机务必同时开启「“仅充电”模式下允许 ADB 调试」
echo    3. 插上数据线后，USB 连接方式建议选「仅充电」
echo    4. 让手机与电脑连接在【同一个 Wi-Fi】下（用于防拔线掉线）
echo.
echo  请选择操作：
echo    [1] 首次安装并激活（安装 通话录屏助手 + Shizuku 并脱线启动）
echo    [2] 仅重新激活 Shizuku（手机重启后用，几秒钟恢复运行）
echo    [0] 退出
echo.
set "CHOICE="
set /p "CHOICE=请输入数字 (1 / 2 / 0) 并按回车: "
if not defined CHOICE exit /b 0
set "CHOICE=%CHOICE: =%"

if "%CHOICE%"=="1" goto RUN_FULL
if "%CHOICE%"=="2" goto RUN_ACTIVATE_ONLY
if "%CHOICE%"=="0" exit /b 0
goto MENU

:RUN_FULL
set "DO_INSTALL=1"
goto WAIT_DEVICE

:RUN_ACTIVATE_ONLY
set "DO_INSTALL=0"
goto WAIT_DEVICE

:WAIT_DEVICE
echo.
echo [步骤 1] 正在等待手机连接与 USB 调试授权...
"%ADB%" start-server >nul 2>&1

:POLL_LOOP
set "DEV_STATE="
set "DEV_SERIAL="
for /f "skip=1 tokens=1,2" %%A in ('"%ADB%" devices') do (
    if not "%%A"=="" (
        set "DEV_SERIAL=%%A"
        set "DEV_STATE=%%B"
    )
)

if not defined DEV_STATE (
    echo   未检测到手机：请检查数据线是否插好、是否开启“USB 调试”（按 Ctrl+C 可取消）...
    timeout /t 2 /nobreak >nul
    goto POLL_LOOP
)

if /i "%DEV_STATE%"=="unauthorized" (
    echo   已检测到手机（%DEV_SERIAL%），请解锁手机并点击【始终允许使用这台计算机进行调试】...
    timeout /t 2 /nobreak >nul
    goto POLL_LOOP
)

if /i not "%DEV_STATE%"=="device" (
    echo   当前设备状态：%DEV_STATE%，等待就绪...
    timeout /t 2 /nobreak >nul
    goto POLL_LOOP
)

for /f "delims=" %%M in ('"%ADB%" shell getprop ro.product.manufacturer') do set "BRAND=%%M"
for /f "delims=" %%N in ('"%ADB%" shell getprop ro.product.model') do set "MODEL=%%N"
echo   ✅ 已连接手机：%BRAND% %MODEL%（%DEV_SERIAL%）

if "%DO_INSTALL%"=="1" (
    echo.
    echo [步骤 2] 正在安装「通话录屏助手」...
    if exist "%APP_APK%" (
        "%ADB%" install -r "%APP_APK%"
        if errorlevel 1 (
            echo   [提示] 安装失败，请检查手机是否弹出了安装确认框，或开启“USB 安装”开关后重试。
            pause
            goto MENU
        )
        echo   ✅ 通话录屏助手安装完成！
    ) else (
        echo   [跳过] 未找到 bin\CallScreenRecorder.apk
    )

    echo.
    echo [步骤 3] 正在安装官方「Shizuku」辅助组件...
    if exist "%SHIZUKU_APK%" (
        "%ADB%" install -r "%SHIZUKU_APK%"
        if errorlevel 1 (
            echo   [提示] Shizuku 安装失败，请检查手机安装确认框后重试。
            pause
            goto MENU
        )
        echo   ✅ Shizuku 安装完成！
    ) else (
        echo   [跳过] 未找到 bin\shizuku.apk
    )
)

:CHECK_WIFI_IP
echo.
echo [步骤 4] 正在检测手机 Wi-Fi IP 并配置防拔线掉线模式...
set "PHONE_IP="
for /f "tokens=2 delims= /" %%I in ('"%ADB%" shell "ip addr show wlan0 2>/dev/null | grep 'inet '"') do (
    if not defined PHONE_IP set "PHONE_IP=%%I"
)

set "IS_HW_HONOR=0"
echo "%BRAND%" | findstr /I "HUAWEI HONOR" >nul 2>&1
if not errorlevel 1 set "IS_HW_HONOR=1"

set "TARGET="
if defined PHONE_IP (
    echo   ✅ 已检测到手机局域网 IP：%PHONE_IP%
    "%ADB%" tcpip 5555 >nul 2>&1
    timeout /t 2 /nobreak >nul
    echo.
    echo ==================================================================
    echo   ★ 防拔线掉线关键一步：请现在【拔掉手机的数据线】！
    echo      拔掉数据线后按任意键，工具将通过 Wi-Fi 无线启动 Shizuku...
    echo ==================================================================
    pause >nul

    "%ADB%" connect %PHONE_IP%:5555
    timeout /t 2 /nobreak >nul
    set "TARGET=-s %PHONE_IP%:5555"
) else (
    if "%IS_HW_HONOR%"=="1" (
        echo.
        echo ==================================================================
        echo   ⚠️ 重要提醒：检测到你是华为/荣耀手机（%BRAND% %MODEL%），
        echo      但手机当前尚未连接 Wi-Fi！
        echo      如果直接用 USB 启动，拔掉数据线后 Shizuku 会立即停止运行！
        echo ==================================================================
        echo.
        echo   请先在手机上连接与本电脑【同一个 Wi-Fi】，然后选择：
        echo     [1] 我已连好 Wi-Fi，重新检测并走防拔线无线激活（强烈推荐）
        echo     [2] 暂不连 Wi-Fi，仍直接用 USB 激活（拔线后会停止）
        echo.
        set "WIFI_CHOICE="
        set /p "WIFI_CHOICE=请输入数字 (1 / 2) 并按回车: "
        if "!WIFI_CHOICE!"=="1" goto CHECK_WIFI_IP
    ) else (
        echo   [提示] 未检测到手机 Wi-Fi IP，将直接通过 USB 激活。
    )
)

echo.
echo [步骤 5] 正在启动 Shizuku 后台服务...
"%ADB%" %TARGET% shell am start -n moe.shizuku.privileged.api/moe.shizuku.manager.MainActivity >nul 2>&1
timeout /t 1 /nobreak >nul

set "PKG_PATH="
for /f "delims=" %%P in ('"%ADB%" %TARGET% shell pm path moe.shizuku.privileged.api') do set "PKG_PATH=%%P"
if not defined PKG_PATH (
    echo   [错误] 手机上尚未安装 Shizuku，请返回菜单选择 [1] 先安装！
    pause
    goto MENU
)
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
echo 正在为您打开「通话录屏助手」...
"%ADB%" %TARGET% shell am start -n com.callrecorder.screen/.MainActivity >nul 2>&1

if defined PHONE_IP (
    "%ADB%" disconnect %PHONE_IP%:5555 >nul 2>&1
)

echo.
echo ==================================================================
echo   🎉 全部完成！Shizuku 已在脱线状态启动（不重启手机不会停止）
echo   首次使用请在手机上点击「一键授权 Shizuku」-^>「始终允许」即可！
echo   💡 华为/荣耀贴士：若拔线后 Shizuku 意外停止，无需重连电脑！
echo      只要手机未重启，直接打开 Shizuku 点界面的「5555」选项即可一键拉起。
echo ==================================================================
echo.
pause
endlocal
