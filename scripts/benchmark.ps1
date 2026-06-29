<#
.SYNOPSIS
    Runs the Windows File Indexer benchmark on Windows and (optionally) reports the
    median across several trials, so the numbers are stable enough to cite.

.DESCRIPTION
    Builds the fat JAR if it is missing, then runs com.fileindexer.bench.Benchmark.
    With -Trials > 1 it runs repeatedly and prints the median files/sec, p50, and p99.

.PARAMETER Files
    Number of files to create and index. Default 10000.

.PARAMETER Queries
    Number of measured query round-trips. Default 100.

.PARAMETER Trials
    How many times to repeat the whole benchmark. Default 1. Use 5-7 for a stable median.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\benchmark.ps1

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\benchmark.ps1 -Files 10000 -Queries 100 -Trials 7
#>

[CmdletBinding()]
param(
    [int]$Files = 10000,
    [int]$Queries = 100,
    [int]$Trials = 1
)

$ErrorActionPreference = 'Stop'

$RepoRoot = Split-Path -Parent $PSScriptRoot
$Jar = Join-Path $RepoRoot 'target\windows-file-indexer.jar'

if (-not (Test-Path $Jar)) {
    Write-Host "Fat JAR not found; building with Maven..." -ForegroundColor Yellow
    Push-Location $RepoRoot
    try { mvn -q -DskipTests package } finally { Pop-Location }
}

$fpsList = New-Object System.Collections.Generic.List[double]
$p50List = New-Object System.Collections.Generic.List[double]
$p99List = New-Object System.Collections.Generic.List[double]

for ($t = 1; $t -le $Trials; $t++) {
    if ($Trials -gt 1) { Write-Host "===== Trial $t / $Trials =====" -ForegroundColor Cyan }
    $output = & java -cp $Jar com.fileindexer.bench.Benchmark $Files $Queries 2>$null
    $output | Write-Host

    foreach ($line in $output) {
        if ($line -match '->\s+([\d,]+)\s+files/sec') { $fpsList.Add([double]($Matches[1] -replace ',', '')) }
        elseif ($line -match 'p50\s+=\s+([\d.]+)\s+ms')  { $p50List.Add([double]$Matches[1]) }
        elseif ($line -match 'p99\s+=\s+([\d.]+)\s+ms')  { $p99List.Add([double]$Matches[1]) }
    }
}

function Get-Median([System.Collections.Generic.List[double]]$values) {
    if ($values.Count -eq 0) { return $null }
    $sorted = $values | Sort-Object
    return $sorted[[int][math]::Floor($sorted.Count / 2)]
}

if ($Trials -gt 1) {
    Write-Host ""
    Write-Host "===== Median across $Trials trials =====" -ForegroundColor Green
    Write-Host ("  files/sec  median = {0:N0}  (min {1:N0}, max {2:N0})" -f `
        (Get-Median $fpsList), ($fpsList | Measure-Object -Minimum).Minimum, ($fpsList | Measure-Object -Maximum).Maximum)
    Write-Host ("  p50 ms     median = {0:N2}" -f (Get-Median $p50List))
    Write-Host ("  p99 ms     median = {0:N2}" -f (Get-Median $p99List))
}
