@rem
@rem Copyright 2015 the original author or authors.
@rem
@rem Licensed under the Apache License, Version 2.0 (the "License");
@rem you may not use this file except in compliance with the License.
@rem You may obtain a copy of the License at
@rem
@rem      https://www.apache.org/licenses/LICENSE-2.0
@rem
@rem Unless required by applicable law or agreed to in writing, software
@rem distributed under the License is distributed on an "AS IS" BASIS,
@rem WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
@rem See the License for the specific language governing permissions and
@rem limitations under the License.
@rem
@rem SPDX-License-Identifier: Apache-2.0
@rem

@if "%DEBUG%"=="" @echo off
@rem ##########################################################################
@rem
@rem  Gradle startup script for Windows
@rem
@rem ##########################################################################

if "%OS%"=="Windows_NT" setlocal enabledelayedexpansion

set "DIRNAME=%~dp0"
if "%DIRNAME%"=="" set "DIRNAME=."
set "APP_BASE_NAME=%~n0"
for %%i in ("%DIRNAME%") do set "APP_HOME=%%~fi"
if "%APP_HOME:~-1%"=="\" set "APP_HOME=%APP_HOME:~0,-1%"

set "ANDROID_DIR=%APP_HOME%"
set "WRAPPER_JAR=%APP_HOME%\gradle\wrapper\gradle-wrapper.jar"
set "DIST_DIR=%APP_HOME%\dist"
set "HELPER_PS1=%APP_HOME%\scripts\release_helper.ps1"

@rem Detect if launched from Explorer / double-click (no arguments)
set "INTERACTIVE_PAUSE=0"
echo %cmdcmdline% | find /i "/c " >nul && set "INTERACTIVE_PAUSE=1"

@rem Default JDK and Android SDK paths (using USERPROFILE to avoid hardcoding username)
if not defined JAVA_HOME if exist "%USERPROFILE%\AndroidBuild\jdk21\bin\java.exe" set "JAVA_HOME=%USERPROFILE%\AndroidBuild\jdk21"
if not defined ANDROID_HOME if exist "%USERPROFILE%\AndroidBuild\sdk" set "ANDROID_HOME=%USERPROFILE%\AndroidBuild\sdk"
if defined ANDROID_HOME if not defined ANDROID_SDK_ROOT set "ANDROID_SDK_ROOT=%ANDROID_HOME%"

set DEFAULT_JVM_OPTS="-Xmx64m" "-Xms64m"

if defined JAVA_HOME goto findJavaFromJavaHome

set "JAVA_EXE=java.exe"
"%JAVA_EXE%" -version >NUL 2>&1
if %ERRORLEVEL% equ 0 goto execute

echo. 1>&2
echo ERROR: JAVA_HOME is not set and no 'java' command could be found in your PATH. 1>&2
goto fail

:findJavaFromJavaHome
set "JAVA_HOME=%JAVA_HOME:"=%"
set "JAVA_EXE=%JAVA_HOME%/bin/java.exe"

if exist "%JAVA_EXE%" goto execute

echo. 1>&2
echo ERROR: JAVA_HOME is set to an invalid directory: %JAVA_HOME% 1>&2
goto fail

:execute
set "GRADLE_ARGS=%*"
set "DID_DEFAULT_RELEASE=0"
if "%GRADLE_ARGS%"=="" goto default_release_args
goto run_wrapper

:default_release_args
set "DID_DEFAULT_RELEASE=1"
set "CLEAN_ANSWER="
set /p "CLEAN_ANSWER=Clean build and rebuild? (y/N): "
set "CLEAN_ANSWER=%CLEAN_ANSWER: =%"
set "GRADLE_ARGS=-p "%ANDROID_DIR%" :app:assembleRelease --no-configuration-cache --stacktrace"
if /i "%CLEAN_ANSWER%"=="y" set "GRADLE_ARGS=-p "%ANDROID_DIR%" clean :app:assembleRelease --rerun-tasks --no-configuration-cache --stacktrace"
if /i "%CLEAN_ANSWER%"=="s" set "GRADLE_ARGS=-p "%ANDROID_DIR%" clean :app:assembleRelease --rerun-tasks --no-configuration-cache --stacktrace"

:run_wrapper
@rem Avoid stopping daemon if the caller itself passed --stop
echo %GRADLE_ARGS% | findstr /i /c:"--stop" >nul
if %ERRORLEVEL% equ 0 goto exec_wrapper_now
echo %GRADLE_ARGS% | findstr /i /r "\<clean\>" >nul
if %ERRORLEVEL% neq 0 goto check_release_signing
echo Stopping Gradle daemon to release Windows file locks before clean...
"%JAVA_EXE%" %DEFAULT_JVM_OPTS% %JAVA_OPTS% %GRADLE_OPTS% "-Dorg.gradle.appname=%APP_BASE_NAME%" -jar "%WRAPPER_JAR%" --stop >nul 2>&1

:check_release_signing
set "NEEDS_RELEASE_KS=0"
if "%DID_DEFAULT_RELEASE%"=="1" set "NEEDS_RELEASE_KS=1"
echo %GRADLE_ARGS% | findstr /i "assembleRelease" >nul
if %ERRORLEVEL% equ 0 set "NEEDS_RELEASE_KS=1"
if "%NEEDS_RELEASE_KS%"=="0" goto exec_wrapper_now
if not exist "%HELPER_PS1%" goto exec_wrapper_now
set "KS_ENV_TMP=%TEMP%\localhost_ks_%RANDOM%_%RANDOM%.env"
powershell -NoProfile -ExecutionPolicy Bypass -File "%HELPER_PS1%" ensure-release-keystore "%APP_HOME%" "%JAVA_HOME%" >"%KS_ENV_TMP%"
set "KS_RC=%ERRORLEVEL%"
if "%KS_RC%"=="0" goto load_release_ks
if exist "%KS_ENV_TMP%" del /q "%KS_ENV_TMP%" >nul 2>&1
if "%KS_RC%"=="2" goto prompt_release_ks_pass
goto fail

:load_release_ks
for /f "usebackq tokens=1,* delims==" %%A in ("%KS_ENV_TMP%") do set "%%A=%%B"
if exist "%KS_ENV_TMP%" del /q "%KS_ENV_TMP%" >nul 2>&1
goto exec_wrapper_now

:prompt_release_ks_pass
if not "%DID_DEFAULT_RELEASE%"=="1" goto fail_missing_ks_env
if not "%INTERACTIVE_PAUSE%"=="1" goto fail_missing_ks_env
set "KEYSTORE_PATH=%APP_HOME%\my-upload-key.jks"
for /f "usebackq delims=" %%P in (`powershell -NoProfile -ExecutionPolicy Bypass -File "%HELPER_PS1%" read-secret "Keystore store password for my-upload-key.jks"`) do set "STORE_PASSWORD=%%P"
if not defined STORE_PASSWORD goto fail_missing_ks_env
set "KEY_PASSWORD=%STORE_PASSWORD%"
goto exec_wrapper_now

:fail_missing_ks_env
echo ERROR: my-upload-key.jks exists but STORE_PASSWORD/KEY_PASSWORD are not set and .release-keystore.env is missing. 1>&2
goto fail

:exec_wrapper_now
"%JAVA_EXE%" %DEFAULT_JVM_OPTS% %JAVA_OPTS% %GRADLE_OPTS% "-Dorg.gradle.appname=%APP_BASE_NAME%" -jar "%WRAPPER_JAR%" %GRADLE_ARGS%
if %ERRORLEVEL% neq 0 goto fail

if "%SKIP_WRAPPER_DIST_COPY%"=="1" goto end

set "BUILD_VER=1.0"
if exist "%HELPER_PS1%" (
    for /f "usebackq tokens=1,* delims==" %%A in (`powershell -NoProfile -ExecutionPolicy Bypass -File "%HELPER_PS1%" read-version "%ANDROID_DIR%\app\build.gradle.kts"`) do (
        if /i "%%A"=="CURRENT_VERSION_NAME" set "BUILD_VER=%%B"
    )
)

set "REL_APK="
if exist "%ANDROID_DIR%\app\build\outputs\apk\release\app-release.apk" set "REL_APK=%ANDROID_DIR%\app\build\outputs\apk\release\app-release.apk"
if not defined REL_APK if exist "%ANDROID_DIR%\app\build\outputs\apk\release\app-release-unsigned.apk" set "REL_APK=%ANDROID_DIR%\app\build\outputs\apk\release\app-release-unsigned.apk"

set "DBG_APK="
if exist "%ANDROID_DIR%\app\build\outputs\apk\debug\app-debug.apk" set "DBG_APK=%ANDROID_DIR%\app\build\outputs\apk\debug\app-debug.apk"

set "HANDLE_RELEASE=0"
set "HANDLE_DEBUG=0"
if "%DID_DEFAULT_RELEASE%"=="1" set "HANDLE_RELEASE=1"
echo %GRADLE_ARGS% | findstr /i "assembleRelease" >nul
if %ERRORLEVEL% equ 0 set "HANDLE_RELEASE=1"
echo %GRADLE_ARGS% | findstr /i "assembleDebug" >nul
if %ERRORLEVEL% equ 0 set "HANDLE_DEBUG=1"

set "HASH_COUNT=0"
if "%HANDLE_RELEASE%"=="1" if defined REL_APK (
    call :write_sha256 "!REL_APK!"
    if !ERRORLEVEL! neq 0 goto fail
    if not exist "%DIST_DIR%" mkdir "%DIST_DIR%"
    set "DIST_REL=%DIST_DIR%\LocalHost-v%BUILD_VER%.apk"
    copy /Y "!REL_APK!" "!DIST_REL!" >nul
    if !ERRORLEVEL! neq 0 goto fail
    call :write_sha256 "!DIST_REL!"
    if !ERRORLEVEL! neq 0 goto fail
    set /a HASH_COUNT+=1
)

if "%HANDLE_DEBUG%"=="1" if defined DBG_APK (
    call :write_sha256 "!DBG_APK!"
    if !ERRORLEVEL! neq 0 goto fail
    if not exist "%DIST_DIR%" mkdir "%DIST_DIR%"
    set "DIST_DBG=%DIST_DIR%\LocalHost-v%BUILD_VER%-debug.apk"
    copy /Y "!DBG_APK!" "!DIST_DBG!" >nul
    if !ERRORLEVEL! neq 0 goto fail
    call :write_sha256 "!DIST_DBG!"
    if !ERRORLEVEL! neq 0 goto fail
    set /a HASH_COUNT+=1
)

if "%DID_DEFAULT_RELEASE%"=="1" if "%HASH_COUNT%"=="0" (
    echo WARNING: No release APK found to copy to dist\ and generate .sha256.
)

:end
set "EXIT_CODE=%ERRORLEVEL%"
if "%DID_DEFAULT_RELEASE%"=="1" if "%INTERACTIVE_PAUSE%"=="1" pause
if "%OS%"=="Windows_NT" (endlocal & exit /b %EXIT_CODE%)
exit /b %EXIT_CODE%

:fail
set "EXIT_CODE=%ERRORLEVEL%"
if %EXIT_CODE% equ 0 set "EXIT_CODE=1"
if "%DID_DEFAULT_RELEASE%"=="1" if "%INTERACTIVE_PAUSE%"=="1" pause
if not ""=="%GRADLE_EXIT_CONSOLE%" exit %EXIT_CODE%
if "%OS%"=="Windows_NT" (endlocal & exit /b %EXIT_CODE%)
exit /b %EXIT_CODE%

:write_sha256
set "TARGET_APK=%~1"
set "TARGET_HASH="
for /f "skip=1 tokens=1" %%H in ('certutil -hashfile "%TARGET_APK%" SHA256') do (
    if not defined TARGET_HASH set "TARGET_HASH=%%H"
)
if not defined TARGET_HASH (
    echo ERROR: Failed to compute SHA-256 for "%TARGET_APK%". 1>&2
    exit /b 1
)
for %%F in ("%TARGET_APK%") do set "TARGET_NAME=%%~nxF"
>"%TARGET_APK%.sha256" echo !TARGET_HASH!  !TARGET_NAME!
echo.
echo APK: %TARGET_APK%
echo SHA-256: !TARGET_HASH!
echo Saved to: %TARGET_APK%.sha256
exit /b 0

:omega
