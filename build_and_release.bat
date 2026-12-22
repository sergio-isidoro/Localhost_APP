@echo off
@rem ##########################################################################
@rem
@rem  LocalHost Android: Build APK + SHA-256 + Git Tag & GitHub Release
@rem  Repository: https://github.com/sergio-isidoro/Localhost_APP
@rem
@rem  Usage:
@rem    build_and_release.bat
@rem    build_and_release.bat v1.1.0
@rem    build_and_release.bat v1.1.0 --clean
@rem    build_and_release.bat v1.1.0 --no-clean --no-publish
@rem    build_and_release.bat v1.0 --no-clean --no-publish --debug --keep-version
@rem
@rem ##########################################################################

setlocal enabledelayedexpansion

set "REPO_OWNER=sergio-isidoro"
set "REPO_NAME=Localhost_APP"
set "REPO_SLUG=%REPO_OWNER%/%REPO_NAME%"
set "REPO_URL=https://github.com/%REPO_SLUG%.git"

set "DIRNAME=%~dp0"
if "%DIRNAME%"=="" set "DIRNAME=."
for %%i in ("%DIRNAME%") do set "APP_HOME=%%~fi"
if "%APP_HOME:~-1%"=="\" set "APP_HOME=%APP_HOME:~0,-1%"

@rem Detect if launched from Explorer / double-click (only pause when no CLI args)
set "INTERACTIVE_PAUSE=0"
if "%~1"=="" set "INTERACTIVE_PAUSE=1"

@rem Default JDK and Android SDK paths (matching SideDeck\gradlew.bat)
if not defined JAVA_HOME if exist "%USERPROFILE%\AndroidBuild\jdk21\bin\java.exe" set "JAVA_HOME=%USERPROFILE%\AndroidBuild\jdk21"
if not defined ANDROID_HOME if exist "%USERPROFILE%\AndroidBuild\sdk" set "ANDROID_HOME=%USERPROFILE%\AndroidBuild\sdk"
if defined ANDROID_HOME if not defined ANDROID_SDK_ROOT set "ANDROID_SDK_ROOT=%ANDROID_HOME%"

set "GRADLE_FILE=%APP_HOME%\app\build.gradle.kts"
set "DIST_DIR=%APP_HOME%\dist"
set "WRAPPER_BAT=%APP_HOME%\gradlew.bat"
set "HELPER_PS1=%APP_HOME%\scripts\release_helper.ps1"

if not exist "%GRADLE_FILE%" goto err_no_gradle
if not exist "%WRAPPER_BAT%" goto err_no_wrapper
if not exist "%HELPER_PS1%" goto err_no_helper

@rem Parse CLI arguments
set "RELEASE_TAG="
set "CLEAN_MODE=ask"
set "PUBLISH_MODE=ask"
set "FORCE_DEBUG=0"
set "KEEP_VERSION=0"

:parse_args
if "%~1"=="" goto args_done
if /i "%~1"=="--help" goto show_help
if /i "%~1"=="-h" goto show_help
if /i "%~1"=="--clean" goto arg_clean
if /i "%~1"=="--no-clean" goto arg_noclean
if /i "%~1"=="--publish" goto arg_publish
if /i "%~1"=="--no-publish" goto arg_nopublish
if /i "%~1"=="--debug" goto arg_debug
if /i "%~1"=="--keep-version" goto arg_keepver
if not defined RELEASE_TAG set "RELEASE_TAG=%~1"
shift
goto parse_args

:arg_clean
set "CLEAN_MODE=yes"
shift
goto parse_args

:arg_noclean
set "CLEAN_MODE=no"
shift
goto parse_args

:arg_publish
set "PUBLISH_MODE=yes"
shift
goto parse_args

:arg_nopublish
set "PUBLISH_MODE=no"
shift
goto parse_args

:arg_debug
set "FORCE_DEBUG=1"
shift
goto parse_args

:arg_keepver
set "KEEP_VERSION=1"
shift
goto parse_args

:show_help
echo.
echo LocalHost Build ^& Release Script
echo Repository: https://github.com/%REPO_SLUG%
echo.
echo Usage:
echo   build_and_release.bat [tag] [--clean^|--no-clean] [--publish^|--no-publish] [--debug] [--keep-version]
echo.
echo Examples:
echo   build_and_release.bat
echo   build_and_release.bat v1.1.0
echo   build_and_release.bat v1.1.0 --clean
echo   build_and_release.bat v1.1.0 --no-clean --no-publish
echo   build_and_release.bat v1.0 --no-clean --no-publish --debug --keep-version
echo.
endlocal
exit /b 0

:args_done
echo ==========================================================================
echo  LocalHost Android - Build APK, SHA-256 ^& GitHub Release
echo  Target Repo: https://github.com/%REPO_SLUG%
echo ==========================================================================
echo.

@rem Read current versionCode and versionName via helper script
set "CURRENT_VERSION_CODE=1"
set "CURRENT_VERSION_NAME=1.0"
set "SUGGESTED_NEXT_TAG=v1.0.1"
for /f "usebackq tokens=1,* delims==" %%A in (`powershell -NoProfile -ExecutionPolicy Bypass -File "%HELPER_PS1%" read-version "%GRADLE_FILE%"`) do (
    set "%%A=%%B"
)
echo Current versionName: %CURRENT_VERSION_NAME%  ^(versionCode: %CURRENT_VERSION_CODE%^)
echo.

if not defined RELEASE_TAG set /p "RELEASE_TAG=Enter new release tag / version [%SUGGESTED_NEXT_TAG%]: "
if not defined RELEASE_TAG set "RELEASE_TAG=%SUGGESTED_NEXT_TAG%"
set "RELEASE_TAG=%RELEASE_TAG: =%"
if not defined RELEASE_TAG set "RELEASE_TAG=%SUGGESTED_NEXT_TAG%"

@rem Normalize: RELEASE_TAG starts with 'v', VERSION_NAME has no leading 'v'
if /i "%RELEASE_TAG:~0,1%"=="v" goto strip_v
set "VERSION_NAME=%RELEASE_TAG%"
set "RELEASE_TAG=v%VERSION_NAME%"
goto validate_ver

:strip_v
set "VERSION_NAME=%RELEASE_TAG:~1%"
set "RELEASE_TAG=v%VERSION_NAME%"

:validate_ver
powershell -NoProfile -ExecutionPolicy Bypass -File "%HELPER_PS1%" validate-version "%VERSION_NAME%"
if %ERRORLEVEL% neq 0 goto err_bad_ver

if "%KEEP_VERSION%"=="1" goto keep_ver_setup
set /a NEW_VERSION_CODE=%CURRENT_VERSION_CODE% + 1
echo.
echo Updating version: %CURRENT_VERSION_NAME% ^(%CURRENT_VERSION_CODE%^) -^> %VERSION_NAME% ^(%NEW_VERSION_CODE%^)  [tag: %RELEASE_TAG%]
echo.
goto select_keystore

:keep_ver_setup
set "NEW_VERSION_CODE=%CURRENT_VERSION_CODE%"
echo.
echo Keeping version in Gradle: %CURRENT_VERSION_NAME% ^(%CURRENT_VERSION_CODE%^)  [artifact tag: %RELEASE_TAG%]
echo.

:select_keystore
set "BUILD_TASK=:app:assembleRelease"
set "APK_OUTPUT_DIR=%APP_HOME%\app\build\outputs\apk\release"
set "DEFAULT_KEYSTORE=%APP_HOME%\my-upload-key.jks"

if "%FORCE_DEBUG%"=="1" goto use_debug_build

if defined KEYSTORE_PATH if exist "%KEYSTORE_PATH%" goto check_release_passwords
set "KS_ENV_TMP=%TEMP%\localhost_ks_%RANDOM%_%RANDOM%.env"
powershell -NoProfile -ExecutionPolicy Bypass -File "%HELPER_PS1%" ensure-release-keystore "%APP_HOME%" "%JAVA_HOME%" >"%KS_ENV_TMP%"
set "KS_RC=%ERRORLEVEL%"
if "%KS_RC%"=="0" goto ks_loaded_from_helper
if exist "%KS_ENV_TMP%" del /q "%KS_ENV_TMP%" >nul 2>&1
if "%KS_RC%"=="2" goto ks_use_existing_default
goto ks_fallback_menu

:ks_loaded_from_helper
for /f "usebackq tokens=1,* delims==" %%A in ("%KS_ENV_TMP%") do set "%%A=%%B"
if exist "%KS_ENV_TMP%" del /q "%KS_ENV_TMP%" >nul 2>&1
if defined KEYSTORE_PATH if defined STORE_PASSWORD if defined KEY_PASSWORD goto check_clean
goto ks_fallback_menu

:ks_use_existing_default
set "KEYSTORE_PATH=%DEFAULT_KEYSTORE%"
goto check_release_passwords

:ks_fallback_menu
if not defined KEYSTORE_PATH if exist "%DEFAULT_KEYSTORE%" set "KEYSTORE_PATH=%DEFAULT_KEYSTORE%"
if defined KEYSTORE_PATH goto check_release_passwords

echo WARNING: No release keystore found ^(KEYSTORE_PATH not set and my-upload-key.jks missing^).
echo.
echo   [1] Enter path to an existing .jks keystore
echo   [2] Generate a new local upload keystore ^(my-upload-key.jks^)
echo   [3] Build debug APK instead ^(:app:assembleDebug^)
echo.
set "KS_CHOICE="
set /p "KS_CHOICE=Choose option (1/2/3) [1]: "
if "%KS_CHOICE%"=="" set "KS_CHOICE=1"
if "%KS_CHOICE%"=="1" goto ks_option_existing
if "%KS_CHOICE%"=="2" goto ks_option_generate
goto use_debug_build

:ks_option_existing
set /p "KEYSTORE_PATH=Keystore path (.jks): "
set "KEYSTORE_PATH=%KEYSTORE_PATH:"=%"
if not exist "%KEYSTORE_PATH%" goto err_no_keystore
goto check_release_passwords

:ks_option_generate
set "KEYTOOL_EXE=%JAVA_HOME%\bin\keytool.exe"
if not exist "%KEYTOOL_EXE%" set "KEYTOOL_EXE=keytool.exe"
for /f "usebackq delims=" %%P in (`powershell -NoProfile -ExecutionPolicy Bypass -File "%HELPER_PS1%" read-secret "New keystore password (min 6 chars)"`) do set "STORE_PASSWORD=%%P"
if not defined STORE_PASSWORD goto err_empty_kspass
set "KEY_PASSWORD=%STORE_PASSWORD%"
"%KEYTOOL_EXE%" -genkeypair -v -keystore "%DEFAULT_KEYSTORE%" -alias upload -keyalg RSA -keysize 2048 -validity 10000 -storepass "%STORE_PASSWORD%" -keypass "%KEY_PASSWORD%" -dname "CN=LocalHost, OU=Android, O=LocalHost, L=Local, ST=Local, C=PT"
if %ERRORLEVEL% neq 0 goto fail
set "KEYSTORE_PATH=%DEFAULT_KEYSTORE%"
>"%APP_HOME%\.release-keystore.env" echo KEYSTORE_PATH=%KEYSTORE_PATH%
>>"%APP_HOME%\.release-keystore.env" echo STORE_PASSWORD=%STORE_PASSWORD%
>>"%APP_HOME%\.release-keystore.env" echo KEY_PASSWORD=%KEY_PASSWORD%
echo Saved release signing configuration to "%APP_HOME%\.release-keystore.env". Back up both files safely.
goto check_release_passwords

:use_debug_build
if exist "%APP_HOME%\debug.keystore" goto debug_ks_ready
set "KEYTOOL_EXE=%JAVA_HOME%\bin\keytool.exe"
if not exist "%KEYTOOL_EXE%" set "KEYTOOL_EXE=keytool.exe"
echo Generating missing debug.keystore for debugConfig...
"%KEYTOOL_EXE%" -genkeypair -v -keystore "%APP_HOME%\debug.keystore" -alias androiddebugkey -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
if %ERRORLEVEL% neq 0 goto fail

:debug_ks_ready
set "BUILD_TASK=:app:assembleDebug"
set "APK_OUTPUT_DIR=%APP_HOME%\app\build\outputs\apk\debug"
goto check_clean

:check_release_passwords
if defined STORE_PASSWORD goto check_key_pass
for /f "usebackq delims=" %%P in (`powershell -NoProfile -ExecutionPolicy Bypass -File "%HELPER_PS1%" read-secret "Keystore store password"`) do set "STORE_PASSWORD=%%P"

:check_key_pass
if not defined KEY_PASSWORD set "KEY_PASSWORD=%STORE_PASSWORD%"

:check_clean
if not "%CLEAN_MODE%"=="ask" goto maybe_bump_version
set "CLEAN_ANSWER="
set /p "CLEAN_ANSWER=Clean build and rebuild? (y/N): "
set "CLEAN_ANSWER=%CLEAN_ANSWER: =%"
set "CLEAN_MODE=no"
if /i "%CLEAN_ANSWER%"=="y" set "CLEAN_MODE=yes"
if /i "%CLEAN_ANSWER%"=="s" set "CLEAN_MODE=yes"

:maybe_bump_version
if "%KEEP_VERSION%"=="1" goto run_gradle
powershell -NoProfile -ExecutionPolicy Bypass -File "%HELPER_PS1%" bump-version "%GRADLE_FILE%" "%NEW_VERSION_CODE%" "%VERSION_NAME%"
if %ERRORLEVEL% neq 0 goto err_bump_ver

:run_gradle
echo.
if /i "%CLEAN_MODE%"=="yes" goto run_gradle_clean
set "GRADLE_ARGS=-p "%APP_HOME%" %BUILD_TASK% --no-configuration-cache --stacktrace"
goto run_gradle_exec

:run_gradle_clean
echo Stopping Gradle daemon to release Windows file locks before clean...
call "%WRAPPER_BAT%" --stop >nul 2>&1
set "GRADLE_ARGS=-p "%APP_HOME%" clean %BUILD_TASK% --rerun-tasks --no-configuration-cache --stacktrace"

:run_gradle_exec
echo Running: gradlew.bat %GRADLE_ARGS%
set "SKIP_WRAPPER_DIST_COPY=1"
call "%WRAPPER_BAT%" %GRADLE_ARGS%
if %ERRORLEVEL% neq 0 goto fail

@rem Locate built APK
set "APK_SRC="
if /i "%BUILD_TASK%"==":app:assembleRelease" goto locate_release_apk
if exist "%APK_OUTPUT_DIR%\app-debug.apk" set "APK_SRC=%APK_OUTPUT_DIR%\app-debug.apk"
goto copy_to_dist

:locate_release_apk
if exist "%APK_OUTPUT_DIR%\app-release.apk" set "APK_SRC=%APK_OUTPUT_DIR%\app-release.apk"
if not defined APK_SRC if exist "%APK_OUTPUT_DIR%\app-release-unsigned.apk" set "APK_SRC=%APK_OUTPUT_DIR%\app-release-unsigned.apk"

:copy_to_dist
if not defined APK_SRC goto err_no_apk
if not exist "%DIST_DIR%" mkdir "%DIST_DIR%"
set "DIST_APK=%DIST_DIR%\LocalHost-%RELEASE_TAG%.apk"
set "DIST_SHA=%DIST_APK%.sha256"
copy /Y "%APK_SRC%" "%DIST_APK%" >nul
if %ERRORLEVEL% neq 0 goto fail

call :write_sha256 "%DIST_APK%"
if %ERRORLEVEL% neq 0 goto fail

if /i "%PUBLISH_MODE%"=="no" goto done_local
if not "%PUBLISH_MODE%"=="ask" goto start_publish

set "PUB_ANS="
set /p "PUB_ANS=Create/update git tag %RELEASE_TAG% and publish GitHub Release to %REPO_SLUG%? (Y/n): "
set "PUB_ANS=%PUB_ANS: =%"
if /i "%PUB_ANS%"=="n" goto done_skipped_publish

:start_publish
where git >nul 2>&1
if %ERRORLEVEL% neq 0 goto err_no_git

if exist "%APP_HOME%\.git" goto check_git_origin
echo.
echo WARNING: "%APP_HOME%" is not yet a git repository.
set "INIT_GIT="
set /p "INIT_GIT=Initialize git and set origin to %REPO_URL%? (y/N): "
if /i not "%INIT_GIT%"=="y" goto done_skipped_publish
git -C "%APP_HOME%" init
if %ERRORLEVEL% neq 0 goto fail
git -C "%APP_HOME%" remote add origin "%REPO_URL%"

:check_git_origin
git -C "%APP_HOME%" remote get-url origin >nul 2>&1
if %ERRORLEVEL% neq 0 git -C "%APP_HOME%" remote add origin "%REPO_URL%"

git -C "%APP_HOME%" add "app/build.gradle.kts"
git -C "%APP_HOME%" diff --cached --quiet
if %ERRORLEVEL% neq 0 (
    git -C "%APP_HOME%" commit -m "chore(release): bump version to %VERSION_NAME% (%RELEASE_TAG%)"
    if !ERRORLEVEL! neq 0 goto fail
)

git -C "%APP_HOME%" tag -l "%RELEASE_TAG%" | findstr /x "%RELEASE_TAG%" >nul
if %ERRORLEVEL% equ 0 goto update_existing_tag
git -C "%APP_HOME%" tag -a "%RELEASE_TAG%" -m "LocalHost %RELEASE_TAG%"
if %ERRORLEVEL% neq 0 goto fail
goto push_git

:update_existing_tag
echo Tag %RELEASE_TAG% already exists locally. Updating tag pointer...
git -C "%APP_HOME%" tag -fa "%RELEASE_TAG%" -m "LocalHost %RELEASE_TAG%"
if %ERRORLEVEL% neq 0 goto fail

:push_git
echo.
echo Pushing commit and tag %RELEASE_TAG% to origin...
git -C "%APP_HOME%" push origin HEAD
if %ERRORLEVEL% neq 0 echo WARNING: Failed to push HEAD branch; attempting to push tag directly...
git -C "%APP_HOME%" push origin "%RELEASE_TAG%" --force
if %ERRORLEVEL% neq 0 goto err_push_tag

@rem Publish GitHub Release: prefer gh CLI if installed and authenticated
set "USE_GH=0"
where gh >nul 2>&1
if %ERRORLEVEL% neq 0 goto publish_via_rest
gh auth status >nul 2>&1
if %ERRORLEVEL% equ 0 set "USE_GH=1"
if "%USE_GH%"=="0" goto publish_via_rest

echo Publishing release %RELEASE_TAG% using GitHub CLI ^(gh^)...
gh release view "%RELEASE_TAG%" --repo "%REPO_SLUG%" >nul 2>&1
if %ERRORLEVEL% equ 0 goto gh_update_release
gh release create "%RELEASE_TAG%" "%DIST_APK%" "%DIST_SHA%" --repo "%REPO_SLUG%" --title "LocalHost %RELEASE_TAG%" --generate-notes
if %ERRORLEVEL% neq 0 goto fail
goto end_ok

:gh_update_release
gh release upload "%RELEASE_TAG%" "%DIST_APK%" "%DIST_SHA%" --repo "%REPO_SLUG%" --clobber
if %ERRORLEVEL% neq 0 goto fail
gh release edit "%RELEASE_TAG%" --repo "%REPO_SLUG%" --title "LocalHost %RELEASE_TAG%"
goto end_ok

:publish_via_rest
echo GitHub CLI ^(gh^) not available or not authenticated. Using GitHub REST API via PowerShell...
if not defined GITHUB_TOKEN if defined GH_TOKEN set "GITHUB_TOKEN=%GH_TOKEN%"
if defined GITHUB_TOKEN goto call_rest_helper
echo Enter a GitHub Personal Access Token with 'repo' / 'contents:write' scope for %REPO_SLUG%:
for /f "usebackq delims=" %%T in (`powershell -NoProfile -ExecutionPolicy Bypass -File "%HELPER_PS1%" read-secret "GitHub Token"`) do set "GITHUB_TOKEN=%%T"
if not defined GITHUB_TOKEN goto err_no_token

:call_rest_helper
powershell -NoProfile -ExecutionPolicy Bypass -File "%HELPER_PS1%" publish-github "%REPO_SLUG%" "%RELEASE_TAG%" "%DIST_APK%" "%DIST_SHA%"
if %ERRORLEVEL% neq 0 goto fail
goto end_ok

:done_local
echo.
echo Local build complete (--no-publish).
goto end_ok

:done_skipped_publish
echo.
echo Skipping GitHub release publish.
goto end_ok

:end_ok
echo.
echo ==========================================================================
echo  Done!
echo  APK:     %DIST_APK%
echo  SHA-256: %DIST_SHA%
echo  Release: https://github.com/%REPO_SLUG%/releases/tag/%RELEASE_TAG%
echo ==========================================================================
set "EXIT_CODE=0"
if "%INTERACTIVE_PAUSE%"=="1" pause
endlocal
exit /b %EXIT_CODE%

:err_no_gradle
echo ERROR: Could not find "%GRADLE_FILE%". 1>&2
goto fail

:err_no_wrapper
echo ERROR: Could not find "%WRAPPER_BAT%". 1>&2
goto fail

:err_no_helper
echo ERROR: Could not find "%HELPER_PS1%". 1>&2
goto fail

:err_empty_tag
echo ERROR: Release tag cannot be empty. 1>&2
goto fail

:err_bad_ver
echo ERROR: Invalid version format "%RELEASE_TAG%". Expected e.g. v1.1.0 or 1.2.3. 1>&2
goto fail

:err_no_keystore
echo ERROR: Keystore not found: %KEYSTORE_PATH% 1>&2
goto fail

:err_empty_kspass
echo ERROR: Keystore password cannot be empty. 1>&2
goto fail

:err_bump_ver
echo ERROR: Failed to update version in "%GRADLE_FILE%". 1>&2
goto fail

:err_no_apk
echo ERROR: Built APK not found in "%APK_OUTPUT_DIR%". 1>&2
goto fail

:err_no_git
echo ERROR: 'git' is not installed or not in PATH. 1>&2
goto fail

:err_push_tag
echo ERROR: Failed to push tag %RELEASE_TAG% to %REPO_URL%. 1>&2
goto fail

:err_no_token
echo ERROR: No GitHub token provided. Cannot publish release. 1>&2
goto fail

:fail
set "EXIT_CODE=%ERRORLEVEL%"
if %EXIT_CODE% equ 0 set "EXIT_CODE=1"
echo.
echo Build/Release failed with exit code %EXIT_CODE%. 1>&2
if "%INTERACTIVE_PAUSE%"=="1" pause
endlocal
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
