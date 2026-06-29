@echo off
REM ---------------------------------------------------------------------------
REM  Windows File Indexer - alternative launcher (batch)
REM
REM  Starts the indexer daemon watching a directory. Usage:
REM      start.bat [watch_dir] [port] [db_path]
REM
REM  Defaults:
REM      watch_dir = %USERPROFILE%
REM      port      = 9099
REM      db_path   = %APPDATA%\WindowsFileIndexer\fileindex.db
REM
REM  Examples:
REM      start.bat
REM      start.bat "C:\Users\me\Documents"
REM      start.bat "C:\Data" 9100 "C:\Data\index.db"
REM ---------------------------------------------------------------------------
setlocal

set "WATCH_DIR=%~1"
if "%WATCH_DIR%"=="" set "WATCH_DIR=%USERPROFILE%"

set "PORT=%~2"
if "%PORT%"=="" set "PORT=9099"

set "DB_PATH=%~3"
if "%DB_PATH%"=="" set "DB_PATH=%APPDATA%\WindowsFileIndexer\fileindex.db"

REM Resolve the JAR: prefer the installed copy, fall back to the build output.
set "SCRIPT_DIR=%~dp0"
set "INSTALLED_JAR=%APPDATA%\WindowsFileIndexer\windows-file-indexer.jar"
set "BUILD_JAR=%SCRIPT_DIR%..\target\windows-file-indexer.jar"

if exist "%INSTALLED_JAR%" (
    set "JAR=%INSTALLED_JAR%"
) else (
    set "JAR=%BUILD_JAR%"
)

if not exist "%JAR%" (
    echo ERROR: Could not find windows-file-indexer.jar.
    echo Build it first with:  mvn -DskipTests package
    exit /b 1
)

REM Ensure the data directory for the SQLite snapshot exists.
for %%I in ("%DB_PATH%") do set "DB_DIR=%%~dpI"
if not exist "%DB_DIR%" mkdir "%DB_DIR%"

echo Starting Windows File Indexer...
echo   JAR  : %JAR%
echo   Watch: %WATCH_DIR%
echo   Port : %PORT%
echo   DB   : %DB_PATH%
echo.

java -jar "%JAR%" --watch "%WATCH_DIR%" --port %PORT% --db "%DB_PATH%"

endlocal
