@echo off
chcp 65001 >nul
setlocal
for %%I in ("%~dp0..") do set "ROOT=%%~fI"

set "VERSION=v1.3.0"
set "REL_APK=%ROOT%\release\CallScreenRecorder-%VERSION%-release.apk"
set "SHIZUKU_APK=%ROOT%\app\src\main\assets\shizuku.apk"
set "PT_DIR=%ROOT%\.toolchain\android-sdk\platform-tools"
set "STAGE=%ROOT%\release\CallScreenRecorder-%VERSION%-Windows一键安装激活包"
set "OUT_ZIP=%ROOT%\release\CallScreenRecorder-%VERSION%-Windows一键安装激活包.zip"

if not exist "%REL_APK%" goto NO_APK

if exist "%STAGE%" rmdir /S /Q "%STAGE%"
if exist "%OUT_ZIP%" del /F /Q "%OUT_ZIP%"

mkdir "%STAGE%\bin"
copy /Y "%ROOT%\scripts\portable-activator-template.bat" "%STAGE%\双击一键安装并激活.bat" >nul
copy /Y "%REL_APK%" "%STAGE%\bin\CallScreenRecorder.apk" >nul
if exist "%SHIZUKU_APK%" copy /Y "%SHIZUKU_APK%" "%STAGE%\bin\shizuku.apk" >nul

copy /Y "%PT_DIR%\adb.exe" "%STAGE%\bin\adb.exe" >nul
copy /Y "%PT_DIR%\AdbWinApi.dll" "%STAGE%\bin\AdbWinApi.dll" >nul
copy /Y "%PT_DIR%\AdbWinUsbApi.dll" "%STAGE%\bin\AdbWinUsbApi.dll" >nul

echo 通话录屏助手 %VERSION% - Windows 绿色一键安装与防掉线激活包>"%STAGE%\使用说明.txt"
echo ==============================================================>>"%STAGE%\使用说明.txt"
echo.>>"%STAGE%\使用说明.txt"
echo 1. 请先将整个压缩包完整解压到一个普通文件夹，不要在压缩包内直接双击。>>"%STAGE%\使用说明.txt"
echo 2. 手机开启开发者选项中的「USB 调试」；华为/荣耀手机请同时开启「“仅充电”模式下允许 ADB 调试」。>>"%STAGE%\使用说明.txt"
echo 3. 确保手机和电脑连接在同一个 Wi-Fi 下，用数据线连接电脑并将 USB 选为「仅充电」。>>"%STAGE%\使用说明.txt"
echo 4. 双击运行「双击一键安装并激活.bat」，按屏幕中文提示操作即可：>>"%STAGE%\使用说明.txt"
echo    - 首次使用选 [1]：自动装好两个 App 并完成防拔线掉线激活；>>"%STAGE%\使用说明.txt"
echo    - 以后手机重启选 [2]：几秒钟重新激活 Shizuku。>>"%STAGE%\使用说明.txt"

powershell -NoProfile -Command "Compress-Archive -Path '%STAGE%' -DestinationPath '%OUT_ZIP%' -Force"
if errorlevel 1 goto ZIP_ERR

rmdir /S /Q "%STAGE%"
echo.
echo [完成] 绿色便携一键包已生成：%OUT_ZIP%
endlocal & exit /b 0

:NO_APK
echo [错误] 未找到 %REL_APK%，请先运行 scripts\build-release.bat
endlocal & exit /b 1

:ZIP_ERR
echo [错误] 压缩 ZIP 失败
endlocal & exit /b 1