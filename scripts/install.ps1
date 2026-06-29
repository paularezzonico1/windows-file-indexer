<#
.SYNOPSIS
    Installs the Windows File Indexer: provisions a data directory, registers a
    PATH entry, and creates a scheduled task that starts the indexer at logon.

.DESCRIPTION
    Run from an elevated *or* normal PowerShell prompt. By default everything is
    installed for the current user (no admin required):

        - Data directory:   %APPDATA%\WindowsFileIndexer
        - Fat JAR copied to: %APPDATA%\WindowsFileIndexer\windows-file-indexer.jar
        - SQLite snapshot:   %APPDATA%\WindowsFileIndexer\fileindex.db
        - PATH entry:        %APPDATA%\WindowsFileIndexer\bin  (holds wrapper .cmd)
        - Scheduled task:    "WindowsFileIndexer" (trigger: AtLogon)

.PARAMETER WatchDir
    Directory tree the indexer should watch. Defaults to the current user's profile.

.PARAMETER Port
    TCP port for the query server. Default 9099.

.PARAMETER JarPath
    Path to the built fat JAR. Defaults to target\windows-file-indexer.jar relative
    to the repository root.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\install.ps1 -WatchDir "C:\Users\me\Documents"
#>

[CmdletBinding()]
param(
    [string]$WatchDir = $env:USERPROFILE,
    [int]$Port = 9099,
    [string]$JarPath
)

$ErrorActionPreference = 'Stop'

# --- Resolve paths --------------------------------------------------------
$RepoRoot = Split-Path -Parent $PSScriptRoot
if (-not $JarPath) {
    $JarPath = Join-Path $RepoRoot 'target\windows-file-indexer.jar'
}
if (-not (Test-Path $JarPath)) {
    throw "Fat JAR not found at '$JarPath'. Build it first with: mvn -DskipTests package"
}

$DataDir = Join-Path $env:APPDATA 'WindowsFileIndexer'
$BinDir = Join-Path $DataDir 'bin'
$InstalledJar = Join-Path $DataDir 'windows-file-indexer.jar'
$DbPath = Join-Path $DataDir 'fileindex.db'

Write-Host "Installing Windows File Indexer..." -ForegroundColor Cyan
Write-Host "  Data directory : $DataDir"
Write-Host "  Watch directory: $WatchDir"
Write-Host "  Query port     : $Port"

# --- 1. Data directory under %APPDATA% ------------------------------------
New-Item -ItemType Directory -Force -Path $DataDir | Out-Null
New-Item -ItemType Directory -Force -Path $BinDir | Out-Null
Copy-Item -Force -Path $JarPath -Destination $InstalledJar
Write-Host "  [ok] Provisioned data directory and copied JAR." -ForegroundColor Green

# --- 2. PATH entry (a wrapper .cmd so 'fileindexer' works anywhere) --------
$Wrapper = Join-Path $BinDir 'fileindexer.cmd'
@"
@echo off
java -jar "$InstalledJar" %*
"@ | Set-Content -Encoding ASCII -Path $Wrapper

$userPath = [Environment]::GetEnvironmentVariable('Path', 'User')
if ($userPath -notlike "*$BinDir*") {
    $newPath = if ([string]::IsNullOrEmpty($userPath)) { $BinDir } else { "$userPath;$BinDir" }
    [Environment]::SetEnvironmentVariable('Path', $newPath, 'User')
    Write-Host "  [ok] Added $BinDir to the user PATH (restart shells to pick it up)." -ForegroundColor Green
} else {
    Write-Host "  [skip] PATH already contains $BinDir." -ForegroundColor Yellow
}

# --- 3. Scheduled task: start indexer at logon ----------------------------
$TaskName = 'WindowsFileIndexer'
$Action = New-ScheduledTaskAction -Execute 'java.exe' `
    -Argument "-jar `"$InstalledJar`" --watch `"$WatchDir`" --port $Port --db `"$DbPath`""
$Trigger = New-ScheduledTaskTrigger -AtLogon
$Settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable

if (Get-ScheduledTask -TaskName $TaskName -ErrorAction SilentlyContinue) {
    Unregister-ScheduledTask -TaskName $TaskName -Confirm:$false
    Write-Host "  [info] Replaced existing scheduled task." -ForegroundColor Yellow
}

Register-ScheduledTask -TaskName $TaskName -Action $Action -Trigger $Trigger `
    -Settings $Settings -Description 'Starts the Windows File Indexer at logon.' | Out-Null
Write-Host "  [ok] Registered scheduled task '$TaskName' (trigger: AtLogon)." -ForegroundColor Green

Write-Host ""
Write-Host "Installation complete." -ForegroundColor Cyan
Write-Host "Start it now without logging out:  Start-ScheduledTask -TaskName $TaskName"
Write-Host "Query it from PowerShell:          scripts\query.ps1 -Pattern '*.pdf' -Port $Port"
