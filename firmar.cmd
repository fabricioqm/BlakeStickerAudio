@echo off
rem Compila la version para el telefono, la firma y la deja en la carpeta dist.
rem
rem   firmar             para telefonos: dist\BlakeStickerAudio-(version).apk
rem   firmar emulador    la misma, que tambien arranca en un emulador x86_64
setlocal
cd /d "%~dp0"
if not defined JAVA_HOME set "JAVA_HOME=%ProgramFiles%\Android\Android Studio\jbr"
if not defined ANDROID_HOME set "ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk"
rem La firma que Android Studio crea en cada PC. Su contrasena es la misma en todas: android.
set "FIRMA=%USERPROFILE%\.android\debug.keystore"
if not exist "%FIRMA%" (
    echo Falta "%FIRMA%". Copialo desde la PC donde compilabas antes.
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

echo Compilada. Firmando.
rem El historial de gradle\firma.lineage permite actualizar desde cualquier version anterior.
call "%TOOLS%\apksigner.bat" sign --ks "%FIRMA%" --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android ^
    --lineage gradle\firma.lineage --rotation-min-sdk-version 30 ^
    --v1-signing-enabled false --v2-signing-enabled false --v3-signing-enabled true --v4-signing-enabled false ^
    --in "app\build\outputs\apk\release\BlakeStickerAudio-%VERSION%-prueba%SUFFIX%.apk" --out "%NEW%" 2> "%LOG%"
if errorlevel 1 (
    echo.
    echo No se pudo firmar. Comprueba que "%FIRMA%" sea el de la PC donde compilabas antes.
    echo El error completo esta en "%LOG%".
    if exist "%NEW%" del "%NEW%"
    exit /b 1
)
call "%TOOLS%\apksigner.bat" verify "%NEW%" 2> nul || (
    echo La firma no es valida.
    del "%NEW%"
    exit /b 1
)
move /y "%NEW%" "%APK%" > nul || exit /b 1
echo Lista: %APK%
