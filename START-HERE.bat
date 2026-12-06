@echo off
setlocal EnableExtensions
cd /d "%~dp0"
chcp 65001 >nul
title WingDeck

rem ---- Find Android Studio's Java and adb --------------------------------------------
if exist "C:\Program Files\Android\Android Studio\jbr\bin\java.exe" set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr"
set "SDK=%LOCALAPPDATA%\Android\Sdk"
if exist "%SDK%\platform-tools\adb.exe" set "ADB=%SDK%\platform-tools\adb.exe"

rem ---- Find Python --------------------------------------------------------------------
set "PY="
where py >nul 2>&1 && set "PY=py -3"
if not defined PY (
  where python >nul 2>&1 && set "PY=python"
)

if not defined JAVA_HOME (
  echo Android Studio's Java wasn't found in "C:\Program Files\Android\Android Studio".
  echo Install Android Studio with the default options, open it once, then run this again.
  pause
  exit /b 1
)
if not defined ADB (
  echo The Android SDK wasn't found in %SDK%.
  echo Open Android Studio once and finish its first-run setup ^(Standard^), then run this again.
  pause
  exit /b 1
)
if not defined PY (
  echo Python wasn't found. Install Python 3 from python.org or the Microsoft Store, then run this again.
  pause
  exit /b 1
)

rem ---- Tell Gradle where the SDK is (first run only) -----------------------------------
if not exist local.properties (
  >local.properties echo sdk.dir=%SDK:\=/%
)
if not exist "tools\logs" mkdir "tools\logs"

rem ---- Open the button window (START-HERE.bat text = old typed menu) ------------------
if /i "%~1"=="text" goto textmenu
echo Opening the WingDeck window... (you can minimise this black window, but keep it open)
%PY% tools\wingdeck_gui.py
if not errorlevel 1 exit /b 0
echo.
echo The button window couldn't open (details above). Using the typed menu instead.

:textmenu
%PY% tools\wingdeck.py status

:menu
echo.
echo   ==========================================
echo      WingDeck  -  LG Wing launcher toolkit
echo   ==========================================
echo     1   Check the phone connection
echo     D   Deep connection check  (phone not found? use this)
echo     U   Live USB monitor  (watch the connection while changing phone settings)
echo     2   Second-screen test   ^<-- do this first
echo     3   Install the WingDeck launcher
echo     4   Calibrate swivel angles
echo     5   Test all 7 states  (y/n checks)
echo     6   Live posture feed
echo     7   Go back to the LG launcher
echo     S   Show status again  (what's installed, built, on the phone)
echo     R   Force a full rebuild + reinstall  (only if something seems stuck)
echo     G   Get updates
echo     L   Open the logs folder
echo     Q   Quit
echo   Everything shown here is also saved in tools\logs
echo.
set "choice="
set /p "choice=  Type a choice and press Enter: "
if /i "%choice%"=="1" call :run check
if /i "%choice%"=="d" call :run doctor
if /i "%choice%"=="u" call :run usbwatch
if /i "%choice%"=="2" call :run probe
if /i "%choice%"=="3" call :run deploy
if /i "%choice%"=="4" call :run calibrate
if /i "%choice%"=="5" call :run test
if /i "%choice%"=="6" call :run watch
if /i "%choice%"=="7" call :run revert
if /i "%choice%"=="s" call :run status
if /i "%choice%"=="r" call :run deploy --force
if /i "%choice%"=="g" call :run update
if /i "%choice%"=="l" start "" explorer "%~dp0tools\logs"
if /i "%choice%"=="q" exit /b 0
goto menu

:run
echo.
%PY% tools\wingdeck.py %*
echo.
echo   ------------------------------------------
echo   Finished: %*   (scroll up to see everything)
exit /b 0
