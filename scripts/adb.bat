@echo off
setlocal
set "ROOT=%~dp0.."
set "ADB_LIBUSB=1"
"%ROOT%\.toolchain\android-sdk\platform-tools\adb.exe" %*
endlocal
