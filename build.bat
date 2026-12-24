@echo off
rem Builds Flashlight-<version>.jar with plain javac + jar (no Gradle needed).
rem Needs a Java 25 JDK (javac + jar on PATH, or JAVA_HOME set).
rem Uses the HytaleServer.jar from your Hytale install, or libs\HytaleServer.jar if you put one there.
rem The version is read from src\main\resources\manifest.json.
setlocal
cd /d "%~dp0"
for /f "tokens=2 delims=:," %%A in ('findstr /c:"\"Version\"" src\main\resources\manifest.json') do set "VERSION=%%~A"
set "VERSION=%VERSION: =%"
set "VERSION=%VERSION:"=%"
set "SERVER_JAR=%APPDATA%\Hytale\install\release\package\game\latest\Server\HytaleServer.jar"
if exist libs\HytaleServer.jar set "SERVER_JAR=libs\HytaleServer.jar"
if not exist "%SERVER_JAR%" (
  echo Could not find HytaleServer.jar. Install Hytale with the launcher, or copy the jar into libs\.
  pause & exit /b 1
)
set JAVAC=javac
set JAR=jar
if defined JAVA_HOME (
  set "JAVAC=%JAVA_HOME%\bin\javac"
  set "JAR=%JAVA_HOME%\bin\jar"
)
"%JAVAC%" -version >nul 2>nul || (
  echo Java 25 JDK not found. Install a JDK 25 ^(e.g. Adoptium Temurin 25^) or set JAVA_HOME.
  pause & exit /b 1
)
rem 0.1.3: the old off items were renamed (DEL_Flashlight is now the off one); take the old files out if they are still here
if exist "src\main\resources\Server\Item\Items\DEL_Flashlight_Off.json" del "src\main\resources\Server\Item\Items\DEL_Flashlight_Off.json"
if exist "src\main\resources\Server\Item\Items\DEL_Flashlight_Pixel_Off.json" del "src\main\resources\Server\Item\Items\DEL_Flashlight_Pixel_Off.json"
if exist build rmdir /s /q build
mkdir build\classes
echo Compiling Flashlight %VERSION% against %SERVER_JAR% ...
"%JAVAC%" --release 25 -nowarn -d build\classes -cp "%SERVER_JAR%" src\main\java\dev\del\flashlight\*.java
if errorlevel 1 ( echo Compile failed. & pause & exit /b 1 )
echo Copying assets...
xcopy /e /i /q /y src\main\resources build\classes >nul
if not exist dist mkdir dist
echo Packing jar...
"%JAR%" --create --file dist\Flashlight-%VERSION%.jar -C build\classes .
if errorlevel 1 ( echo Packing failed. & pause & exit /b 1 )
rmdir /s /q build
echo.
echo Built dist\Flashlight-%VERSION%.jar - copy it into your Mods folder (or a world's mods folder).
pause
