@echo off
setlocal EnableDelayedExpansion
title Start Newzuku
set PKG=moe.shizuku.privileged.api

rem --- adb: beside this file, on the PATH, or from Android Studio
set "ADB="
if exist "%~dp0adb.exe" set "ADB=%~dp0adb.exe"
if exist "%~dp0platform-tools\adb.exe" set "ADB=%~dp0platform-tools\adb.exe"
if not defined ADB for %%A in (adb.exe) do if not "%%~$PATH:A"=="" set "ADB=%%~$PATH:A"
if not defined ADB if exist "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" set "ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
if not defined ADB (
  echo adb was not found. Download "SDK Platform-Tools for Windows" from
  echo   https://developer.android.com/tools/releases/platform-tools
  echo and unzip it next to this file.
  goto :end
)

rem --- the phone. An emulator is only used when it is named: "Start Newzuku.bat" SERIAL
set "SERIAL=%~1"
if defined SERIAL goto :have
echo Looking for the phone...
"%ADB%" start-server >nul 2>&1
set /a TRIES=0
:find
set "STATE="
for /f "skip=1 tokens=1,2" %%A in ('""%ADB%" devices"') do (
  set "S=%%A"
  if not "!S:~0,9!"=="emulator-" if not "!STATE!"=="device" (
    set "SERIAL=%%A"
    set "STATE=%%B"
  )
)
if "%STATE%"=="device" goto :have
set /a TRIES+=1
if %TRIES%==1 if "%STATE%"=="unauthorized" echo Unlock the phone and tap "Allow" on the USB debugging question.
if %TRIES%==1 if not defined STATE echo Connect the phone by USB, with USB debugging on in Developer options.
if %TRIES% lss 60 (
  ping -n 2 127.0.0.1 >nul
  goto :find
)
echo No phone was found.
goto :end

:have
rem --- the starter's path is looked up, so this keeps working after updates
set "APK="
for /f "tokens=2 delims=:" %%P in ('""%ADB%" -s %SERIAL% shell pm path %PKG%"') do if not defined APK set "APK=%%P"
if not defined APK (
  echo Newzuku is not installed on this phone.
  goto :end
)
"%ADB%" -s %SERIAL% shell "p=%APK%; for s in ${p%%/*}/lib/*/libshizuku.so; do $s --apk=$p; done" >nul
"%ADB%" -s %SERIAL% shell "i=0; while [ $i -lt 10 ]; do pidof shizuku_server >/dev/null && exit 0; sleep 1; i=$((i+1)); done; exit 1"
if errorlevel 1 (
  echo Newzuku did not start. Open the app on the phone, look at Settings ^> Log, and try again.
) else (
  echo.
  echo   Newzuku is running. You can unplug the phone.
  echo   It stays on until the phone restarts. Leave USB debugging switched on.
)

:end
echo.
if not defined NEWZUKU_NO_PAUSE pause
