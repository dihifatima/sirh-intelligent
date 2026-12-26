@echo off
@REM Licensed to the Apache Software Foundation (ASF) under one or more
@REM contributor license agreements.  See the NOTICE file distributed with
@REM this work for additional information regarding copyright ownership.
@REM Lightweight Maven Wrapper (only-script) for Windows.

setlocal EnableExtensions

set "SCRIPT_DIR=%~dp0"
set "PROPS_FILE=%SCRIPT_DIR%.mvn\wrapper\maven-wrapper.properties"

if not exist "%PROPS_FILE%" (
  echo [ERROR] Missing "%PROPS_FILE%" >&2
  exit /b 1
)

set "DISTRIBUTION_URL="
for /f "usebackq tokens=1,* delims==" %%A in ("%PROPS_FILE%") do (
  if /i "%%A"=="distributionUrl" set "DISTRIBUTION_URL=%%B"
)

if "%DISTRIBUTION_URL%"=="" (
  echo [ERROR] distributionUrl not defined in "%PROPS_FILE%" >&2
  exit /b 1
)

for %%F in ("%DISTRIBUTION_URL%") do set "ZIP_NAME=%%~nxF"
set "DIST_NAME=%ZIP_NAME:-bin.zip=%"
set "DIST_NAME=%DIST_NAME:.zip=%"

if defined MAVEN_USER_HOME (
  set "WRAPPER_HOME=%MAVEN_USER_HOME%\wrapper\dists"
) else (
  set "WRAPPER_HOME=%USERPROFILE%\.m2\wrapper\dists"
)

set "DIST_DIR=%WRAPPER_HOME%\%DIST_NAME%"
set "MVN_CMD=%DIST_DIR%\%DIST_NAME%\bin\mvn.cmd"

if not exist "%MVN_CMD%" (
  echo Downloading %DISTRIBUTION_URL% ...
  powershell -NoProfile -ExecutionPolicy Bypass -Command ^
    "$ErrorActionPreference = 'Stop';" ^
    "[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12;" ^
    "$url = '%DISTRIBUTION_URL%';" ^
    "$dest = '%DIST_DIR%';" ^
    "$tmp = Join-Path $env:TEMP ('mvnw-' + [guid]::NewGuid().ToString());" ^
    "New-Item -ItemType Directory -Force -Path $tmp | Out-Null;" ^
    "$zip = Join-Path $tmp '%ZIP_NAME%';" ^
    "Invoke-WebRequest -Uri $url -OutFile $zip -UseBasicParsing;" ^
    "Expand-Archive -Path $zip -DestinationPath $tmp -Force;" ^
    "New-Item -ItemType Directory -Force -Path $dest | Out-Null;" ^
    "$inner = Join-Path $tmp '%DIST_NAME%';" ^
    "$target = Join-Path $dest '%DIST_NAME%';" ^
    "if (Test-Path $target) { Remove-Item -Recurse -Force $target };" ^
    "Move-Item -Path $inner -Destination $target;" ^
    "Remove-Item -Recurse -Force $tmp"
  if errorlevel 1 (
    echo [ERROR] Failed to download or extract Maven from "%DISTRIBUTION_URL%" >&2
    exit /b 1
  )
)

if not exist "%MVN_CMD%" (
  echo [ERROR] Maven executable not found at "%MVN_CMD%" >&2
  exit /b 1
)

call "%MVN_CMD%" %*
exit /b %ERRORLEVEL%
