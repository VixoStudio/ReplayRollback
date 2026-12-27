# Rebuilds the bundled WASAPI loopback helper (Windows x64, MinGW-w64 g++).
# PortAudio (MIT) is used for WASAPI loopback negotiation; see portaudio-LICENSE.txt.
# Usage: powershell -ExecutionPolicy Bypass -File .\native\build-audio-helper.ps1
param(
    [string]$PortAudioDir = "",
    [string]$MinGwBin = ""
)
$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$project = Split-Path -Parent $here

if (-not $MinGwBin) {
    $candidates = @(
        "$env:TEMP\opencode\tools\mingw\mingw64\bin",
        "C:\msys64\mingw64\bin",
        "C:\mingw64\bin"
    )
    foreach ($c in $candidates) {
        if (Test-Path (Join-Path $c "g++.exe")) { $MinGwBin = $c; break }
    }
}
if (-not $MinGwBin -or -not (Test-Path (Join-Path $MinGwBin "g++.exe"))) {
    throw "MinGW-w64 g++ not found. Pass -MinGwBin <path to bin>."
}
if (-not $PortAudioDir) {
    $PortAudioDir = Join-Path $env:TEMP "opencode\portaudio\portaudio-master"
}
if (-not (Test-Path (Join-Path $PortAudioDir "include\portaudio.h"))) {
    $dest = Join-Path $env:TEMP "opencode\portaudio"
    New-Item -ItemType Directory -Force -Path $dest | Out-Null
    $zip = Join-Path $env:TEMP "opencode\portaudio.zip"
    Invoke-WebRequest -Uri "https://github.com/PortAudio/portaudio/archive/refs/heads/master.zip" -OutFile $zip -UseBasicParsing
    Expand-Archive -Path $zip -DestinationPath $dest -Force
    $PortAudioDir = Join-Path $dest "portaudio-master"
}

$build = Join-Path $env:TEMP "opencode\pa_build"
New-Item -ItemType Directory -Force -Path $build | Out-Null
$sources = @(
    "src\common\pa_allocation.c", "src\common\pa_converters.c", "src\common\pa_cpuload.c",
    "src\common\pa_debugprint.c", "src\common\pa_dither.c", "src\common\pa_front.c",
    "src\common\pa_process.c", "src\common\pa_ringbuffer.c", "src\common\pa_stream.c",
    "src\common\pa_trace.c", "src\os\win\pa_win_coinitialize.c", "src\os\win\pa_win_hostapis.c",
    "src\os\win\pa_win_util.c", "src\os\win\pa_win_version.c", "src\os\win\pa_win_waveformat.c",
    "src\os\win\pa_win_wdmks_utils.c", "src\os\win\pa_x86_plain_converters.c",
    "src\hostapi\wasapi\pa_win_wasapi.c"
)
$objs = @()
foreach ($rel in $sources) {
    $src = Join-Path $PortAudioDir $rel
    $obj = Join-Path $build ((Split-Path $src -Leaf) -replace '\.c$', '.o')
    & (Join-Path $MinGwBin "gcc.exe") -O2 -DPA_USE_WASAPI=1 -DPA_USE_ASIO=0 -DPA_USE_DS=0 -DPA_USE_WDMKS=0 -DPA_USE_WMME=0 `
        -I (Join-Path $PortAudioDir "include") -I (Join-Path $PortAudioDir "src\common") `
        -I (Join-Path $PortAudioDir "src\os\win") -I (Join-Path $PortAudioDir "src\hostapi\wasapi") `
        -c $src -o $obj
    if ($LASTEXITCODE -ne 0) { throw "Failed to compile $rel" }
    $objs += $obj
}
$lib = Join-Path $build "libportaudio.a"
if (Test-Path $lib) { Remove-Item $lib -Force }
& (Join-Path $MinGwBin "ar.exe") rcs $lib @objs
if ($LASTEXITCODE -ne 0) { throw "ar failed" }

$resDir = Join-Path $project "src\main\resources\assets\replayrollback\native\win-x64"
New-Item -ItemType Directory -Force -Path $resDir | Out-Null
$out = Join-Path $resDir "rr-audio-capture.exe"
& (Join-Path $MinGwBin "g++.exe") -O2 -std=c++17 -static (Join-Path $here "rr-audio-capture.cpp") -o $out `
    -I (Join-Path $PortAudioDir "include") $lib -lole32 -lwinmm -luser32 -luuid -lsetupapi -lshell32
if ($LASTEXITCODE -ne 0) { throw "Failed to link helper" }
Write-Host "Built $out ($((Get-Item $out).Length) bytes)"
