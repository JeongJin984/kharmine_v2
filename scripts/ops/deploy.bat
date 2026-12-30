@echo off
rem Deploy pipeline on Windows (cmd): verify, build images, release. Same behavior as scripts/ops/deploy.sh.
rem The stages are compose files under docker\compose.
rem   scripts\ops\deploy.bat [all]            verify, build, release (default)
rem   scripts\ops\deploy.bat verify           verification only (ci.yaml). No env file needed
rem   scripts\ops\deploy.bat build            build images (build.yaml). Pushes when IMAGE_REGISTRY is set
rem   scripts\ops\deploy.bat release          release images that already exist (deploy.yaml). Use --tag to roll back
rem   scripts\ops\deploy.bat status           status of the deployed services
rem   scripts\ops\deploy.bat logs [service]   follow logs (Ctrl+C to stop)
rem   scripts\ops\deploy.bat down             stop and remove containers (data volumes are kept)
rem   scripts\ops\deploy.bat bootstrap-admin  create the first administrator and show a one-time password link (only while there is none)
rem Options:
rem   --env-file FILE   deploy values (default .env.deploy, example: docker\compose\deploy.env.example)
rem   --tag TAG         image tag (default: git revision, with -dirty when there are uncommitted changes)
rem   --context NAME    Docker context of the deploy target (default: current). Verification always runs here
rem   --with-infra      also start DB, object store and demo data (infra.yaml, rehearsal with APP_ENV=local or test only)
rem   --skip-verify     skip verification in "all" (not allowed for prod)
rem Secrets are never printed. Keys go in the env file as file locations (*_FILE), not as values.
setlocal EnableExtensions EnableDelayedExpansion

pushd "%~dp0..\.." || exit /b 1

set "COMPOSE_DIR=docker/compose"
set "COMMAND=all"
set "ENV_FILE=.env.deploy"
set "TAG="
set "CONTEXT="
set "WITH_INFRA=0"
set "SKIP_VERIFY=0"
set "SERVICE="

:parse
if "%~1"=="" goto parsed
set "ARG=%~1"
for %%C in (all verify build release status logs down bootstrap-admin) do (
    if /i "%ARG%"=="%%C" (set "COMMAND=%%C" & shift & goto parse)
)
if /i "%ARG%"=="--env-file" goto opt_env_file
if /i "%ARG%"=="--tag" goto opt_tag
if /i "%ARG%"=="--context" goto opt_context
if /i "%ARG%"=="--with-infra" (set "WITH_INFRA=1" & shift & goto parse)
if /i "%ARG%"=="--skip-verify" (set "SKIP_VERIFY=1" & shift & goto parse)
if /i "%ARG%"=="--help" goto usage
if /i "%ARG%"=="-h" goto usage
if "%ARG:~0,1%"=="-" (
    echo Unknown option: %ARG% ^(--help^) 1>&2
    popd
    exit /b 2
)
if "%COMMAND%"=="logs" if not defined SERVICE (set "SERVICE=%ARG%" & shift & goto parse)
echo Unknown command: %ARG% ^(all, verify, build, release, status, logs, down, bootstrap-admin^) 1>&2
popd
exit /b 2

:opt_env_file
if "%~2"=="" goto missing_value
set "ENV_FILE=%~2"
shift & shift & goto parse

:opt_tag
if "%~2"=="" goto missing_value
set "TAG=%~2"
shift & shift & goto parse

:opt_context
if "%~2"=="" goto missing_value
set "CONTEXT=%~2"
shift & shift & goto parse

:missing_value
echo %ARG% needs a value. 1>&2
popd
exit /b 2

:usage
echo scripts\ops\deploy.bat [all]            verify, build, release ^(default^)
echo scripts\ops\deploy.bat verify           verification only ^(ci.yaml^). No env file needed
echo scripts\ops\deploy.bat build            build images ^(build.yaml^). Pushes when IMAGE_REGISTRY is set
echo scripts\ops\deploy.bat release          release images that already exist ^(deploy.yaml^). Use --tag to roll back
echo scripts\ops\deploy.bat status           status of the deployed services
echo scripts\ops\deploy.bat logs [service]   follow logs ^(Ctrl+C to stop^)
echo scripts\ops\deploy.bat down             stop and remove containers ^(data volumes are kept^)
echo scripts\ops\deploy.bat bootstrap-admin  create the first administrator and show a one-time password link ^(only while there is none^)
echo Options:
echo   --env-file FILE   deploy values ^(default .env.deploy, example: docker\compose\deploy.env.example^)
echo   --tag TAG         image tag ^(default: git revision, with -dirty when there are uncommitted changes^)
echo   --context NAME    Docker context of the deploy target ^(default: current^). Verification always runs here
echo   --with-infra      also start DB, object store and demo data ^(rehearsal with APP_ENV=local or test only^)
echo   --skip-verify     skip verification in "all" ^(not allowed for prod^)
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

if "%COMMAND%"=="verify" (
    call :run_verify
    if errorlevel 1 goto fail
    popd
    exit /b 0
)

rem ---------- deploy values ----------
if not exist "%ENV_FILE%" (
    echo Deploy env file not found: %ENV_FILE% 1>&2
    echo   Copy %COMPOSE_DIR%/deploy.env.example, fill it in and pass it with --env-file. 1>&2
    goto fail
)
git ls-files --error-unmatch "%ENV_FILE%" >nul 2>nul
if not errorlevel 1 (
    echo The deploy env file is tracked by git: %ENV_FILE% 1>&2
    goto fail
)

set "APP_ENV_VALUE="
set "REGISTRY="
set "PROVIDER="
set "PUBLIC_ORIGIN="
set "TLS_SITE="
set "STORAGE_CREDENTIALS="
set "MYSQL_BUNDLED_VALUE="
rem Only these seven names are read. Passwords in the file are never put in a variable here.
for /f "usebackq eol=# tokens=1,* delims==" %%A in ("%ENV_FILE%") do (
    if "%%A"=="APP_ENV" set "APP_ENV_VALUE=%%B"
    if "%%A"=="IMAGE_REGISTRY" set "REGISTRY=%%B"
    if "%%A"=="MARKET_DATA_PROVIDER" set "PROVIDER=%%B"
    if "%%A"=="APP_PUBLIC_ORIGIN" set "PUBLIC_ORIGIN=%%B"
    if "%%A"=="TLS_SITE_ADDRESS" set "TLS_SITE=%%B"
    if "%%A"=="REPORT_STORAGE_CREDENTIALS_FILE" set "STORAGE_CREDENTIALS=%%B"
    if "%%A"=="MYSQL_BUNDLED" set "MYSQL_BUNDLED_VALUE=%%B"
)

set "ENV_OK=0"
for %%E in (local test stage prod) do if "%APP_ENV_VALUE%"=="%%E" set "ENV_OK=1"
if "%ENV_OK%"=="0" (
    echo APP_ENV in %ENV_FILE% must be local, test, stage or prod. 1>&2
    goto fail
)
set "DEPLOYED_ENV=0"
if "%APP_ENV_VALUE%"=="prod" set "DEPLOYED_ENV=1"
if "%APP_ENV_VALUE%"=="stage" set "DEPLOYED_ENV=1"
if "%DEPLOYED_ENV%"=="1" if "%WITH_INFRA%"=="1" (
    echo --with-infra is for rehearsal only ^(APP_ENV=local or test^) and cannot be used with APP_ENV=%APP_ENV_VALUE%. 1>&2
    goto fail
)
if "%APP_ENV_VALUE%"=="prod" if "%SKIP_VERIFY%"=="1" if "%COMMAND%"=="all" (
    echo A prod deploy cannot skip verification. To roll back use: release --tag ^<previous tag^> 1>&2
    goto fail
)

if defined TAG goto tag_ready
for /f "delims=" %%R in ('git rev-parse --short HEAD 2^>nul') do set "TAG=%%R"
if not defined TAG (
    echo Could not read the git revision. Pass an image tag with --tag. 1>&2
    goto fail
)
set "DIRTY="
for /f "delims=" %%S in ('git status --porcelain 2^>nul') do set "DIRTY=1"
if not defined DIRTY goto tag_ready
set "BUILDS=0"
if "%COMMAND%"=="all" set "BUILDS=1"
if "%COMMAND%"=="build" set "BUILDS=1"
if "%APP_ENV_VALUE%"=="prod" if "%BUILDS%"=="1" (
    echo There are uncommitted changes. Prod images are built from a committed revision only. 1>&2
    goto fail
)
set "TAG=%TAG%-dirty"

:tag_ready
set "IMAGE_TAG=%TAG%"

set "TARGET=docker"
if defined CONTEXT set "TARGET=docker --context %CONTEXT%"

set "RELEASE_FILES=-f %COMPOSE_DIR%/deploy.yaml"
if "%PROVIDER%"=="LS_SEC" set "RELEASE_FILES=%RELEASE_FILES% -f %COMPOSE_DIR%/deploy.market-data.yaml"
if "%WITH_INFRA%"=="1" set "RELEASE_FILES=%RELEASE_FILES% -f %COMPOSE_DIR%/infra.yaml"
rem MYSQL_BUNDLED=true starts MySQL in the same Compose project. It is set in the env file, not by an option,
rem so a release that forgets an option can never remove the DB container. Rehearsal (--with-infra) always starts it.
set "ADD_MYSQL=0"
if /i "%MYSQL_BUNDLED_VALUE%"=="true" set "ADD_MYSQL=1"
if "%WITH_INFRA%"=="1" set "ADD_MYSQL=1"
if "%ADD_MYSQL%"=="1" set "RELEASE_FILES=%RELEASE_FILES% -f %COMPOSE_DIR%/deploy.mysql.yaml"
rem With REPORT_STORAGE_CREDENTIALS_FILE set, the S3 credentials file is mounted into api and worker (servers outside AWS).
if defined STORAGE_CREDENTIALS set "RELEASE_FILES=%RELEASE_FILES% -f %COMPOSE_DIR%/deploy.report-storage.yaml"
rem With TLS_SITE_ADDRESS set, a TLS proxy goes in front of web.
if defined TLS_SITE set "RELEASE_FILES=%RELEASE_FILES% -f %COMPOSE_DIR%/deploy.tls.yaml"
set RELEASE=%TARGET% compose --env-file "%ENV_FILE%" %RELEASE_FILES%
set BUILD_HERE=docker compose --env-file "%ENV_FILE%" -f %COMPOSE_DIR%/build.yaml
set BUILD_ON_TARGET=%TARGET% compose --env-file "%ENV_FILE%" -f %COMPOSE_DIR%/build.yaml

if "%COMMAND%"=="all" goto do_all
if "%COMMAND%"=="build" goto do_build
if "%COMMAND%"=="release" goto do_release
if "%COMMAND%"=="status" goto do_status
if "%COMMAND%"=="logs" goto do_logs
if "%COMMAND%"=="down" goto do_down
if "%COMMAND%"=="bootstrap-admin" goto do_bootstrap_admin
goto fail

:do_all
if "%SKIP_VERIFY%"=="1" (
    echo Warning: verification is skipped ^(not run^). 1>&2
) else (
    call :run_verify
    if errorlevel 1 goto fail
)
call :run_build
if errorlevel 1 goto fail
call :run_release
if errorlevel 1 goto fail
popd
exit /b 0

:do_build
call :run_build
if errorlevel 1 goto fail
echo.
echo Images built (tag %IMAGE_TAG%).
popd
exit /b 0

:do_release
call :run_release
if errorlevel 1 goto fail
popd
exit /b 0

:do_status
%RELEASE% ps --all
if errorlevel 1 goto fail
popd
exit /b 0

:do_logs
if defined SERVICE (
    %RELEASE% logs --follow --tail 100 %SERVICE%
) else (
    %RELEASE% logs --follow --tail 100
)
popd
exit /b 0

:do_down
%RELEASE% down
if errorlevel 1 goto fail
echo Stopped. Data volumes are kept.
popd
exit /b 0

rem There is no sign-up screen, so the first account is created here (ADR 0036). No password is asked for.
rem The deployed stack must be running (DB). Refused when an active administrator who can manage IAM already exists.
:do_bootstrap_admin
set "FIRST_OPERATOR_EMAIL="
set "FIRST_OPERATOR_NICKNAME="
set /p "FIRST_OPERATOR_EMAIL=Administrator email: "
set /p "FIRST_OPERATOR_NICKNAME=Name (1-60 chars): "
set "PASSWORD_LINK="
rem Values are passed as -e NAME so they do not appear on the command line. Only the link line is shown.
for /f "usebackq tokens=1,* delims= " %%A in (`%RELEASE% run --rm --no-deps -T -e SPRING_PROFILES_ACTIVE^=first-operator -e FIRST_OPERATOR_EMAIL -e FIRST_OPERATOR_NICKNAME api 2^>^&1`) do (
    if "%%A"=="PASSWORD_LINK" set "PASSWORD_LINK=%%B"
)
if not defined PASSWORD_LINK (
    echo. 1>&2
    echo Could not create the first administrator. 1>&2
    echo   Check that the stack is running ^(status^), the email format and the nickname ^(2-20 chars, not already taken^). 1>&2
    echo   If an administrator already exists, create accounts in the admin pages instead. 1>&2
    goto fail
)
echo.
echo Administrator (operator) account created. It signs in to the admin pages only. Set the password with the link below, then sign in at %PUBLIC_ORIGIN%/admin/login
echo The link works once within 24 hours and is shown only now. If it is lost, run this command again with the same email.
echo.
echo   %PASSWORD_LINK%
popd
exit /b 0

rem ---------- stage 1: verification ----------
rem The order is the CI order in ARCH chapter 6. The first failure stops the pipeline.
:run_verify
for %%S in (checkout frontend-types backend-check frontend-test frontend-build backend-build dependency-scan secrets-scan) do (
    echo.
    echo == Verify: %%S ==
    docker compose -f %COMPOSE_DIR%/ci.yaml run --rm %%S
    if errorlevel 1 (
        echo. 1>&2
        echo Verification stage '%%S' failed. Nothing is deployed. 1>&2
        exit /b 1
    )
)
echo.
echo Verification finished.
exit /b 0

rem ---------- stage 2: image build ----------
:run_build
echo.
echo == Build images (tag %IMAGE_TAG%) ==
if defined REGISTRY (
    rem With a registry: build here and push, the deploy target pulls.
    %BUILD_HERE% build
    if errorlevel 1 exit /b 1
    echo.
    echo == Push images ^(%REGISTRY%^) ==
    %BUILD_HERE% push
    if errorlevel 1 exit /b 1
) else (
    rem Without a registry: build directly on the deploy target's Docker.
    %BUILD_ON_TARGET% build
    if errorlevel 1 exit /b 1
)
exit /b 0

rem ---------- stage 3: release ----------
:run_release
set "PREV_IMAGE="
set "PREV_TAG="
for /f "usebackq delims=" %%I in (`%RELEASE% ps --format "{{.Image}}" api 2^>nul`) do if not defined PREV_IMAGE set "PREV_IMAGE=%%I"
rem The tag is the part after the last colon.
if not defined PREV_IMAGE goto release_start
rem An image rebuilt under the same tag is left with a hash and no name. There is no tag to roll back to then.
if "%PREV_IMAGE:~0,7%"=="sha256:" goto release_start
for %%T in ("!PREV_IMAGE::=" "!") do set "PREV_TAG=%%~T"
:release_start
echo.
echo == Release (APP_ENV %APP_ENV_VALUE%, tag %IMAGE_TAG%) ==
if defined REGISTRY (
    %RELEASE% pull --quiet
    if errorlevel 1 goto release_failed
)
rem migrate runs first, then api, admin, worker, mcp, then web. Waits until everything is ready.
%RELEASE% up --detach --wait --wait-timeout 600 --no-build --remove-orphans
if errorlevel 1 goto release_failed
echo.
%RELEASE% ps --all --format "table {{.Service}}\t{{.Image}}\t{{.Status}}"
echo.
echo Deployed (tag %IMAGE_TAG%).
echo   address  %PUBLIC_ORIGIN%
if defined PREV_TAG if not "%PREV_TAG%"=="%IMAGE_TAG%" (
    echo   Roll back with: scripts\ops\deploy.bat release --env-file "%ENV_FILE%" --tag %PREV_TAG%
    echo   ^(DB migrations are not rolled back. Check that the earlier revision runs on the new schema first.^)
)
exit /b 0

:release_failed
rem Show why startup was blocked: the readiness guard and the one-shot steps report the reason.
echo. 1>&2
echo Release failed (tag %IMAGE_TAG%). Reported reason: 1>&2
%RELEASE% logs --no-log-prefix 2>nul | findstr /c:"Startup blocked by the readiness guard: " /c:"DomainException: " /c:"IllegalStateException: " 1>&2
echo Full log: scripts\ops\deploy.bat logs --env-file "%ENV_FILE%" 1>&2
exit /b 1

:fail
echo.
echo Failed. 1>&2
popd
exit /b 1
