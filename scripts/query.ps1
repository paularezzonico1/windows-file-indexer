<#
.SYNOPSIS
    Queries a running Windows File Indexer daemon over TCP from PowerShell,
    without needing netcat or curl.

.DESCRIPTION
    Wraps the newline-delimited JSON query protocol: opens a TCP socket to the
    indexer, sends one JSON request line, reads the JSON response line, and (by
    default) pretty-prints the matched files. Use -Raw to get the raw JSON object.

.PARAMETER Pattern
    Name pattern to search for (glob by default, e.g. '*.pdf'). Use -Regex to
    treat it as a regular expression.

.PARAMETER Type
    Filter by file type / extension (e.g. 'pdf').

.PARAMETER Rank
    Ranking strategy: size | recency | name. Default recency.

.PARAMETER Limit
    Maximum number of results.

.PARAMETER Regex
    Treat -Pattern as a regular expression instead of a glob.

.PARAMETER Stats
    Ignore the search parameters and request indexer statistics instead.

.PARAMETER Host
    Host running the daemon. Default localhost.

.PARAMETER Port
    Query server port. Default 9099.

.PARAMETER Raw
    Emit the raw parsed JSON response object instead of a formatted table.

.EXAMPLE
    scripts\query.ps1 -Pattern '*.pdf' -Rank size -Limit 10

.EXAMPLE
    scripts\query.ps1 -Stats
#>

[CmdletBinding()]
param(
    [string]$Pattern = '*',
    [string]$Type,
    [ValidateSet('size', 'recency', 'name')]
    [string]$Rank = 'recency',
    [int]$Limit = 0,
    [switch]$Regex,
    [switch]$Stats,
    [string]$Host = 'localhost',
    [int]$Port = 9099,
    [switch]$Raw
)

$ErrorActionPreference = 'Stop'

# --- Build the request object --------------------------------------------
if ($Stats) {
    $request = @{ action = 'stats' }
} else {
    $request = @{
        action = 'search'
        name   = $Pattern
        rank   = $Rank
    }
    if ($Regex) { $request.regex = $true }
    if ($Type) { $request.type = $Type }
    if ($Limit -gt 0) { $request.limit = $Limit }
}

$json = ($request | ConvertTo-Json -Compress)

# --- Send over a raw TCP socket ------------------------------------------
$client = New-Object System.Net.Sockets.TcpClient
try {
    $client.Connect($Host, $Port)
    $stream = $client.GetStream()
    $writer = New-Object System.IO.StreamWriter($stream)
    $writer.NewLine = "`n"
    $writer.AutoFlush = $true
    $writer.WriteLine($json)

    $reader = New-Object System.IO.StreamReader($stream)
    $responseLine = $reader.ReadLine()
} finally {
    $client.Close()
}

if (-not $responseLine) {
    throw "No response from indexer at ${Host}:${Port}. Is the daemon running?"
}

$response = $responseLine | ConvertFrom-Json

if ($Raw) {
    $response
    return
}

if ($response.status -ne 'ok') {
    Write-Error "Indexer error: $($response.message)"
    return
}

if ($Stats) {
    $response.stats
    return
}

Write-Host "Matched $($response.count) file(s):" -ForegroundColor Cyan
$response.results | ForEach-Object {
    [PSCustomObject]@{
        Size       = $_.size
        Modified   = ([DateTimeOffset]::FromUnixTimeMilliseconds($_.modifiedAt)).LocalDateTime
        Type       = $_.type
        Path       = $_.path
    }
} | Format-Table -AutoSize
