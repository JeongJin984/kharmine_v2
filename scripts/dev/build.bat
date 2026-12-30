@echo off
rem Builds deployable artifacts on Windows (cmd). Same behavior as scripts/dev/build.sh.
rem Tests are not run here; use scripts/dev/verify.sh for verification.
rem   scripts\dev\build.bat            three backend runnable JARs + frontend static files
rem   scripts\dev\build.bat --images   container images instead (api, admin, worker, mcp, web)
rem   scripts\dev\build.bat --clean    remove earlier output first (can be combined with --images)
setlocal EnableExtensions EnableDelayedExpansion

set "ROOT=%~dp0..\.."
pushd "%ROOT%" || exit /b 1
set "ROOT=%CD%"

set "IMAGES=0"
set "CLEAN=0"

:parse
if "%~1"=="" goto parsed
if /i "%~1"=="--images" (set "IMAGES=1" & shift & goto parse)
if /i "%~1"=="--clean" (set "CLEAN=1" & shift & goto parse)
if /i "%~1"=="--help" goto usage
if /i "%~1"=="-h" goto usage
echo Unknown option: %~1 ^(--images, --clean, --help^) 1>&2
popd
exit /b 2

:usage
echo scripts\dev\build.bat            three backend runnable JARs + frontend static files
echo scripts\dev\build.bat --images   container images instead ^(api, admin, worker, mcp, web^)
echo scripts\dev\build.bat --clean    remove earlier output first ^(can be combined with --images^)
popd
exit /b 0

:parsed
set "REVISION=unknown"
for /f "delims=" %%R in ('git rev-parse --short HEAD 2^>nul') do set "REVISION=%%R"
set "DIRTY="
for /f "delims=" %%S in ('git status --porcelain 2^>nul') do set "DIRTY=1"
if defined DIRTY set "REVISION=%REVISION%-dirty"

if "%IMAGES%"=="1" goto build_images

echo.
echo == Backend runnable JARs (revision %REVISION%) ==
cd /d "%ROOT%\backend" || goto fail
set "GRADLE_TASKS=:core:bootJar :admin:bootJar :worker:bootJar :mcp:bootJar"
if "%CLEAN%"=="1" set "GRADLE_TASKS=clean %GRADLE_TASKS%"
rem Full path: cmd does not search the current folder when NoDefaultCurrentDirectoryInExePath is set.
call "%ROOT%\backend\gradlew.bat" %GRADLE_TASKS%
if errorlevel 1 goto fail

echo.
echo == Frontend static files ==
cd /d "%ROOT%\frontend" || goto fail
if "%CLEAN%"=="1" if exist dist rmdir /s /q dist
call npm ci
if errorlevel 1 goto fail
call npm run build
if errorlevel 1 goto fail

echo.
echo == Artifacts ==
cd /d "%ROOT%" || goto fail
set "MISSING=0"
for %%F in (
    backend\core\build\libs\app.jar
    backend\admin\build\libs\app.jar
    backend\worker\build\libs\app.jar
    backend\mcp\build\libs\app.jar
    frontend\dist\index.html
) do (
    if exist "%%F" (
        if %%~zF GTR 0 (
            echo   %%~zF bytes  %%F
        ) else (
            echo Empty: %%F 1>&2
            set "MISSING=1"
        )
    ) else (
        echo Missing: %%F 1>&2
        set "MISSING=1"
    )
)
if "%MISSING%"=="1" goto fail

echo.
echo Build finished (revision %REVISION%). Run the JARs with -Duser.timezone=UTC.
popd
exit /b 0

:build_images
where docker >nul 2>nul
if errorlevel 1 (
    echo docker is required. 1>&2
    goto fail
)
echo.
echo == Container images (revision %REVISION%) ==
rem Image builds do not use .env values. Fill placeholders so the compose file validates without it.
for %%V in (DB_URL DB_USERNAME DB_PASSWORD DB_ROOT_PASSWORD DB_MIGRATION_USERNAME DB_MIGRATION_PASSWORD OBJECTSTORE_ACCESS_KEY OBJECTSTORE_SECRET_KEY) do (
    if not defined %%V set "%%V=unused"
)
set "BUILD_ARGS="
if "%CLEAN%"=="1" set "BUILD_ARGS=--no-cache"
docker compose --profile dev build %BUILD_ARGS% api admin worker mcp web
if errorlevel 1 goto fail
echo.
docker image ls --format "{{.Repository}}:{{.Tag}}  {{.Size}}" | findstr /r /c:"^kharmine-api:" /c:"^kharmine-admin:" /c:"^kharmine-worker:" /c:"^kharmine-mcp:" /c:"^kharmine-web:"
echo.
echo Images built (revision %REVISION%).
popd
exit /b 0

:fail
echo.
echo Build failed. 1>&2
popd
exit /b 1
