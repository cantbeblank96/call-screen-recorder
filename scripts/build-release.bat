@echo off
chcp 65001 >nul
setlocal
for %%I in ("%~dp0..") do set "ROOT=%%~fI"
set "JAVA_HOME=%ROOT%\.toolchain\jdk-17"
set "ANDROID_HOME=%ROOT%\.toolchain\android-sdk"
set "PATH=%JAVA_HOME%\bin;%ANDROID_HOME%\platform-tools;%PATH%"
cd /d "%ROOT%"

call gradlew.bat assembleRelease %*
set "ERR=%ERRORLEVEL%"
if not "%ERR%"=="0" (
    endlocal & exit /b %ERR%
)

if not exist "%ROOT%\release" mkdir "%ROOT%\release"
copy /Y "%ROOT%\app\build\outputs\apk\release\app-release.apk" "%ROOT%\release\CallScreenRecorder-v0.7.0-release.apk" >nul
echo Release APK copied to: %ROOT%\release\CallScreenRecorder-v0.7.0-release.apk
endlocal & exit /b 0
