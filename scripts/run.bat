@echo off
rem Starts the local stack (mysql, migrate, api, admin, worker, mcp, web, mailpit, objectstore) with Docker Compose.
rem Same behavior as scripts/run.sh.
rem   scripts\run.bat [up] [--build]   start and wait until ready (default). --build rebuilds the images
rem   scripts\run.bat down             stop and remove containers (data volumes are kept)
rem   scripts\run.bat status           service status
rem   scripts\run.bat logs [service]   follow logs (Ctrl+C to stop)
rem If .env is missing it is created from .env.example with random secrets. Existing .env is never overwritten.
setlocal EnableExtensions EnableDelayedExpansion

pushd "%~dp0.." || exit /b 1

set "COMMAND=up"
set "BUILD=0"
set "SERVICE="

:parse
if "%~1"=="" goto parsed
set "ARG=%~1"
if /i "%ARG%"=="up" (set "COMMAND=up" & shift & goto parse)
if /i "%ARG%"=="down" (set "COMMAND=down" & shift & goto parse)
if /i "%ARG%"=="status" (set "COMMAND=status" & shift & goto parse)
if /i "%ARG%"=="logs" (set "COMMAND=logs" & shift & goto parse)
if /i "%ARG%"=="--build" (set "BUILD=1" & shift & goto parse)
if /i "%ARG%"=="--help" goto usage
if /i "%ARG%"=="-h" goto usage
if "%ARG:~0,1%"=="-" (
    echo Unknown option: %ARG% ^(--build, --help^) 1>&2
    popd
    exit /b 2
)
if "%COMMAND%"=="logs" if not defined SERVICE (set "SERVICE=%ARG%" & shift & goto parse)
echo Unknown command: %ARG% ^(up, down, status, logs^) 1>&2
popd
exit /b 2

:usage
echo scripts\run.bat [up] [--build]   start and wait until ready ^(default^). --build rebuilds the images
echo scripts\run.bat down             stop and remove containers ^(data volumes are kept^)
echo scripts\run.bat status           service status
echo scripts\run.bat logs [service]   follow logs ^(Ctrl+C to stop^)
popd
exit /b 0

:parsed
docker compose version >nul 2>nul
if errorlevel 1 (
    echo docker compose ^(v2^) is required. 1>&2
    goto fail
)
docker info >nul 2>nul
if errorlevel 1 (
    echo Docker is not running. Start Docker and run this again. 1>&2
    goto fail
)

if not exist .env (
    rem Fill every __GENERATE__ placeholder with 48 random hex characters. Values are not printed.
    powershell -NoProfile -ExecutionPolicy Bypass -Command "$ErrorActionPreference='Stop'; $rng=[Security.Cryptography.RandomNumberGenerator]::Create(); $out=foreach($line in [IO.File]::ReadAllLines('.env.example')){ if($line -match '^([A-Za-z0-9_]+)=__GENERATE__$'){ $b=New-Object byte[] 24; $rng.GetBytes($b); $Matches[1]+'='+(-join($b|ForEach-Object{$_.ToString('x2')})) } else { $line } }; [IO.File]::WriteAllText('.env', (($out -join [char]10)+[char]10), (New-Object Text.UTF8Encoding($false)))"
    if errorlevel 1 (
        echo Could not create .env from .env.example. 1>&2
        goto fail
    )
    echo Created .env with random secrets.
) else (
    rem Append only the entries that are new in .env.example. Existing values are never changed.
    powershell -NoProfile -ExecutionPolicy Bypass -Command "$ErrorActionPreference='Stop'; $have=@{}; foreach($l in [IO.File]::ReadAllLines('.env')){ if($l -match '^([A-Za-z0-9_]+)='){ $have[$Matches[1]]=1 } }; $rng=[Security.Cryptography.RandomNumberGenerator]::Create(); $add=foreach($l in [IO.File]::ReadAllLines('.env.example')){ if($l -match '^([A-Za-z0-9_]+)=(.*)$' -and -not $have[$Matches[1]]){ if($Matches[2] -eq '__GENERATE__'){ $n=$Matches[1]; $b=New-Object byte[] 24; $rng.GetBytes($b); $n+'='+(-join($b|ForEach-Object{$_.ToString('x2')})) } else { $l } } }; if($add){ [IO.File]::AppendAllText('.env', [string][char]10+(($add -join [char]10)+[char]10), (New-Object Text.UTF8Encoding($false))); 'Added new .env entries: '+(($add|ForEach-Object{$_.Split('=')[0]}) -join ' ') }"
    if errorlevel 1 (
        echo Could not update .env. 1>&2
        goto fail
    )
)

set "WEB_PORT=8088"
set "API_PORT=8080"
set "ADMIN_PORT=8081"
set "MAIL_PORT=8025"
for /f "usebackq eol=# tokens=1,* delims==" %%A in (".env") do (
    if "%%A"=="WEB_HOST_PORT" set "WEB_PORT=%%B"
    if "%%A"=="API_HOST_PORT" set "API_PORT=%%B"
    if "%%A"=="ADMIN_HOST_PORT" set "ADMIN_PORT=%%B"
    if "%%A"=="MAILPIT_UI_HOST_PORT" set "MAIL_PORT=%%B"
)

if "%COMMAND%"=="up" goto do_up
if "%COMMAND%"=="down" goto do_down
if "%COMMAND%"=="status" goto do_status
if "%COMMAND%"=="logs" goto do_logs
goto fail

:do_up
set "UP_ARGS=--detach --wait"
if "%BUILD%"=="1" set "UP_ARGS=%UP_ARGS% --build"
docker compose --profile dev up %UP_ARGS%
if errorlevel 1 goto up_failed
echo.
echo Ready.
echo   web           http://localhost:%WEB_PORT%
echo   api health    http://localhost:%API_PORT%/actuator/health
echo   admin health  http://localhost:%ADMIN_PORT%/actuator/health
echo   mailbox       http://localhost:%MAIL_PORT%
echo Stop with: scripts\run.bat down
popd
exit /b 0

:up_failed
rem Show why a one-shot step (migrate, seed) failed.
echo. 1>&2
echo Startup failed. Reason reported by the migrate and seed steps: 1>&2
docker compose --profile dev logs --no-log-prefix migrate seed 2>nul | findstr /c:"DomainException: " /c:"IllegalStateException: " 1>&2
echo Check BOOTSTRAP_ADMIN_* in .env (nickname 2-20 chars, password 12-128 chars, fill all three or none) 1>&2
echo and DEV_SEED_USER_PASSWORD (12+ chars), then run this again. 1>&2
echo Full log: docker compose --profile dev logs seed 1>&2
goto fail

:do_down
docker compose --profile dev down
if errorlevel 1 goto fail
echo Stopped. Data volumes are kept.
popd
exit /b 0

:do_status
docker compose --profile dev ps --all
if errorlevel 1 goto fail
popd
exit /b 0

:do_logs
if defined SERVICE (
    docker compose --profile dev logs --follow --tail 100 %SERVICE%
) else (
    docker compose --profile dev logs --follow --tail 100
)
popd
exit /b 0

:fail
echo.
echo Failed. 1>&2
popd
exit /b 1
