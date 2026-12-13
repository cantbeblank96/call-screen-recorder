@echo off
setlocal
for %%I in ("%~dp0..") do set "ROOT=%%~fI"
set "JAVA_HOME=%ROOT%\.toolchain\jdk-17"
set "ANDROID_HOME=%ROOT%\.toolchain\android-sdk"
set "PATH=%JAVA_HOME%\bin;%ANDROID_HOME%\platform-tools;%PATH%"
cd /d "%ROOT%"
call gradlew.bat assembleDebug %*
set "ERR=%ERRORLEVEL%"
endlocal & exit /b %ERR%
