@echo off
rem Compila la version para publicar y la firma con la clave propia, que se guarda fuera del proyecto.
rem La contrasena se lee del valor "code" de password.json, en la carpeta de la clave. Si no esta, se pide al firmar.
rem
rem   firmar             para telefonos: dist\BlakeStickerAudio-(version).apk
rem   firmar emulador    la misma, que tambien arranca en un emulador x86_64
setlocal
cd /d "%~dp0"
if not defined BSA_CLAVE set "BSA_CLAVE=%~dp0..\BlakeStickerAudio-clave"
if not defined JAVA_HOME set "JAVA_HOME=%ProgramFiles%\Android\Android Studio\jbr"
if not defined ANDROID_HOME set "ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk"
if not exist "%BSA_CLAVE%\blakestickeraudio.jks" (
    echo No se encuentra la clave en "%BSA_CLAVE%".
    exit /b 1
)
set "TOOLS="
for /f "delims=" %%d in ('dir /b /ad /on "%ANDROID_HOME%\build-tools"') do set "TOOLS=%ANDROID_HOME%\build-tools\%%d"
if not defined TOOLS (
    echo No se encuentra el SDK de Android en "%ANDROID_HOME%".
    exit /b 1
)
for /f "tokens=2 delims==" %%v in ('findstr /b "version=" version.properties') do set "VERSION=%%v"

set "OPTION="
set "SUFFIX="
if /i "%~1"=="emulador" (
    set "OPTION=-Pemulator"
    set "SUFFIX=-emulador"
)
set "APK=dist\BlakeStickerAudio-%VERSION%%SUFFIX%.apk"
set "NEW=%APK%.tmp"
set "LOG=%TEMP%\bsa-firma.txt"
if not exist dist mkdir dist

echo Compilando la version %VERSION%. Puede tardar un par de minutos. No cierres esta ventana.
call "%~dp0gradlew.bat" :app:assembleRelease %OPTION% --console=plain -q < nul || exit /b 1

echo.
echo Compilada.
rem Pasa a apksigner por una variable de entorno: ni se muestra ni aparece en la linea de comandos.
set "BSA_PASS="
set "PASS="
if exist "%BSA_CLAVE%\password.json" for /f usebackq^ delims^=^ eol^= %%p in (`powershell -NoProfile -Command "[string](Get-Content -Raw -Encoding UTF8 -LiteralPath (Join-Path $env:BSA_CLAVE 'password.json') | ConvertFrom-Json).code" 2^>nul`) do set "BSA_PASS=%%p"
if defined BSA_PASS (
    set "PASS=--ks-pass env:BSA_PASS"
    echo Firmando con la contrasena guardada.
) else (
    echo Escribe la contrasena de la clave. No se vera al escribirla.
)
:sign
rem El historial (lineage) demuestra que esta clave sustituye a la de las versiones 0.1.0 y 0.2.0. Sin el, Android no
rem dejaria actualizarlas.
call "%TOOLS%\apksigner.bat" sign --ks "%BSA_CLAVE%\blakestickeraudio.jks" --ks-key-alias blakestickeraudio %PASS% ^
    --lineage "%BSA_CLAVE%\blakestickeraudio.lineage" --rotation-min-sdk-version 30 ^
    --v1-signing-enabled false --v2-signing-enabled false --v3-signing-enabled true --v4-signing-enabled false ^
    --in "app\build\outputs\apk\release\BlakeStickerAudio-%VERSION%-prueba%SUFFIX%.apk" --out "%NEW%" 2> "%LOG%"
set "FAILED=%ERRORLEVEL%"
if not "%FAILED%"=="0" if defined BSA_PASS (
    set "BSA_PASS="
    set "PASS="
    echo.
    echo No se pudo firmar con la contrasena guardada en password.json. Corrige ese archivo, o escribela ahora.
    echo No se vera al escribirla.
    goto sign
)
set "BSA_PASS="
if not "%FAILED%"=="0" (
    echo.
    echo No se pudo firmar. Comprueba la contrasena. El error completo esta en "%LOG%".
    if exist "%NEW%" del "%NEW%"
    exit /b 1
)
call "%TOOLS%\apksigner.bat" verify "%NEW%" 2> nul || (
    echo La firma no es valida.
    del "%NEW%"
    exit /b 1
)
move /y "%NEW%" "%APK%" > nul || exit /b 1
echo Lista para publicar: %APK%
