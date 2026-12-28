# Builds the bundled WASAPI loopback helper (Windows x64) from source.
#
# Reproducible build: every input is pinned below (PortAudio commit, MinGW-w64
# toolchain, 7zr fallback), archives are verified by SHA-256 and the compiler /
# archiver / linker receive deterministic flags, so running this script twice
# (in different folders or on a different machine/CI runner) produces a
# byte-identical rr-audio-capture.exe.
#
# Usage:
#   powershell -ExecutionPolicy Bypass -File .\native\build-audio-helper.ps1
#   powershell -ExecutionPolicy Bypass -File .\native\build-audio-helper.ps1 -OutPath .\out.exe
# Optional: -MinGwBin <path to bin with gcc/g++ 16.2.0> -PortAudioDir <extracted source>
param(
    [string]$OutPath = "",
    [string]$MinGwBin = "",
    [string]$PortAudioDir = ""
)
$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$project = Split-Path -Parent $here

# --- Pinned inputs -----------------------------------------------------------
$PortAudioCommit = "628552cae0e9fefc3d035cc86ad93fa7574928cf"
$PortAudioUrl = "https://github.com/PortAudio/portaudio/archive/$PortAudioCommit.zip"
$PortAudioSha256 = "86cff1747dcb37f62079d11550dbdffc9689f918258749719fd855a58d229f01"

$MinGwUrl = "https://github.com/niXman/mingw-builds-binaries/releases/download/16.2.0-rt_v14-rev1/x86_64-16.2.0-release-posix-seh-ucrt-rt_v14-rev1.7z"
$MinGwSha256 = "26788998d615856a915e1eeacb0854fce87bc608fa9a0c16f96bcbfdcf3415c0"
$SevenZipUrl = "https://www.7-zip.org/a/7zr.exe"
$SevenZipSha256 = "256feca8e274e5da655e2a284fabafd9f554365eb164862089dacd4e8276d282"

$CacheDir = Join-Path $env:TEMP "rr-native-cache"
New-Item -ItemType Directory -Force -Path $CacheDir | Out-Null

[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

function Get-Sha256([string]$Path) {
    return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Assert-Sha256([string]$Path, [string]$Expected) {
    $actual = Get-Sha256 $Path
    if ($actual -ne $Expected.ToLowerInvariant()) {
        throw "SHA-256 mismatch for $Path`n  got:      $actual`n  expected: $($Expected.ToLowerInvariant())"
    }
}

function Get-PinnedFile([string]$Url, [string]$FileName, [string]$Sha256) {
    $dest = Join-Path $CacheDir $FileName
    if (Test-Path $dest) {
        if ((Get-Sha256 $dest) -eq $Sha256.ToLowerInvariant()) { return $dest }
        Remove-Item -Force $dest
    }
    Write-Host "Downloading $Url"
    Invoke-WebRequest -Uri $Url -OutFile $dest -UseBasicParsing
    Assert-Sha256 $dest $Sha256
    return $dest
}

# --- PortAudio (MIT) ----------------------------------------------------------
if (-not $PortAudioDir) {
    $paZip = Get-PinnedFile $PortAudioUrl "portaudio-$PortAudioCommit.zip" $PortAudioSha256
    $paExtract = Join-Path $CacheDir "portaudio-$PortAudioCommit"
    if (-not (Test-Path (Join-Path $paExtract "include\portaudio.h"))) {
        if (Test-Path $paExtract) { Remove-Item -Recurse -Force $paExtract }
        New-Item -ItemType Directory -Force -Path $paExtract | Out-Null
        Expand-Archive -LiteralPath $paZip -DestinationPath $paExtract -Force
    }
    $PortAudioDir = Get-ChildItem -LiteralPath $paExtract -Directory | Select-Object -First 1 -ExpandProperty FullName
}
if (-not (Test-Path (Join-Path $PortAudioDir "include\portaudio.h"))) {
    throw "PortAudio source not found in '$PortAudioDir' (include\portaudio.h is missing)."
}

# --- MinGW-w64 16.2.0 toolchain (pinned archive) -----------------------------
# Always use the pinned toolchain below unless the caller explicitly passes
# -MinGwBin. System MSYS2/MinGW installations (e.g. GCC 15 on CI runners) must
# never be picked up implicitly: a different compiler produces a different exe.
if ($MinGwBin) {
    if (-not (Test-Path (Join-Path $MinGwBin "gcc.exe"))) {
        throw "MinGW bin folder does not contain gcc.exe: $MinGwBin"
    }
} else {
    $sevenZip = ""
    foreach ($c in @("$env:ProgramFiles\7-Zip\7z.exe", "${env:ProgramFiles(x86)}\7-Zip\7z.exe")) {
        if ($c -and (Test-Path $c)) { $sevenZip = $c; break }
    }
    if (-not $sevenZip) {
        $cmd = Get-Command 7z.exe, 7za.exe, 7zr.exe -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($cmd) { $sevenZip = $cmd.Source }
    }
    if (-not $sevenZip) {
        $sevenZip = Get-PinnedFile $SevenZipUrl "7zr.exe" $SevenZipSha256
    }
    $mingwArchive = Get-PinnedFile $MinGwUrl "mingw-16.2.0-rt_v14-rev1.7z" $MinGwSha256
    $mingwExtract = Join-Path $CacheDir "mingw-16.2.0-rt_v14-rev1"
    $gpp = Join-Path $mingwExtract "mingw64\bin\g++.exe"
    if (-not (Test-Path $gpp)) {
        if (Test-Path $mingwExtract) { Remove-Item -Recurse -Force $mingwExtract }
        New-Item -ItemType Directory -Force -Path $mingwExtract | Out-Null
        & $sevenZip x "-o$mingwExtract" -y $mingwArchive | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "Failed to extract MinGW archive ($sevenZip, exit $LASTEXITCODE)" }
    }
    if (-not (Test-Path $gpp)) {
        $found = Get-ChildItem -LiteralPath $mingwExtract -Recurse -Filter "g++.exe" -ErrorAction SilentlyContinue | Select-Object -First 1
        if (-not $found) { throw "g++.exe not found after extracting $mingwArchive" }
        $gpp = $found.FullName
    }
    $MinGwBin = Split-Path -Parent $gpp
}
$gcc = Join-Path $MinGwBin "gcc.exe"
$gpp = Join-Path $MinGwBin "g++.exe"
$ar = Join-Path $MinGwBin "ar.exe"
foreach ($tool in @($gcc, $gpp, $ar)) {
    if (-not (Test-Path $tool)) { throw "MinGW tool not found: $tool (pass -MinGwBin <dir>)" }
}
$gppVersion = (& $gpp --version 2>&1 | Select-Object -First 1)
Write-Host "Toolchain: $gppVersion"

# --- Deterministic build ------------------------------------------------------
$sources = @(
    "src\common\pa_allocation.c", "src\common\pa_converters.c", "src\common\pa_cpuload.c",
    "src\common\pa_debugprint.c", "src\common\pa_dither.c", "src\common\pa_front.c",
    "src\common\pa_process.c", "src\common\pa_ringbuffer.c", "src\common\pa_stream.c",
    "src\common\pa_trace.c", "src\os\win\pa_win_coinitialize.c", "src\os\win\pa_win_hostapis.c",
    "src\os\win\pa_win_util.c", "src\os\win\pa_win_version.c", "src\os\win\pa_win_waveformat.c",
    "src\os\win\pa_win_wdmks_utils.c", "src\os\win\pa_x86_plain_converters.c",
    "src\hostapi\wasapi\pa_win_wasapi.c"
)
$build = Join-Path $env:TEMP ("rr-audio-build-" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $build | Out-Null
try {
    $objs = @()
    $paFlags = @(
        "-ffile-prefix-map=$PortAudioDir=.", "-fno-ident",
        "-I", (Join-Path $PortAudioDir "include"),
        "-I", (Join-Path $PortAudioDir "src\common"),
        "-I", (Join-Path $PortAudioDir "src\os\win"),
        "-I", (Join-Path $PortAudioDir "src\hostapi\wasapi")
    )
    foreach ($rel in $sources) {
        $src = Join-Path $PortAudioDir $rel
        $obj = Join-Path $build ((Split-Path $src -Leaf) -replace '\.c$', '.o')
        $cmdArgs = @("-O2", "-DPA_USE_WASAPI=1", "-DPA_USE_ASIO=0", "-DPA_USE_DS=0", "-DPA_USE_WDMKS=0", "-DPA_USE_WMME=0") + $paFlags + @("-c", $src, "-o", $obj)
        & $gcc @cmdArgs
        if ($LASTEXITCODE -ne 0) { throw "Failed to compile $rel" }
        $objs += $obj
    }
    $lib = Join-Path $build "libportaudio.a"
    & $ar rcsD $lib @objs
    if ($LASTEXITCODE -ne 0) { throw "ar failed" }

    if (-not $OutPath) {
        $resDir = Join-Path $project "src\main\resources\assets\replayrollback\native\win-x64"
        New-Item -ItemType Directory -Force -Path $resDir | Out-Null
        $OutPath = Join-Path $resDir "rr-audio-capture.exe"
    }
    $outDir = Split-Path -Parent $OutPath
    if ($outDir) { New-Item -ItemType Directory -Force -Path $outDir | Out-Null }
    $cpp = Join-Path $here "rr-audio-capture.cpp"
    $linkArgs = @(
        "-O2", "-std=c++17", "-static", "-s", "-fno-ident",
        "-ffile-prefix-map=$here=.", "-Wl,--no-insert-timestamp",
        $cpp, "-o", $OutPath,
        "-I", (Join-Path $PortAudioDir "include"),
        $lib, "-lole32", "-lwinmm", "-luser32", "-luuid", "-lsetupapi", "-lshell32"
    )
    & $gpp @linkArgs
    if ($LASTEXITCODE -ne 0) { throw "Failed to link helper" }
    $hash = Get-Sha256 $OutPath
    Write-Host ("Built {0} ({1} bytes)" -f $OutPath, (Get-Item -LiteralPath $OutPath).Length)
    Write-Host "SHA-256: $hash"
} finally {
    if (Test-Path $build) { Remove-Item -Recurse -Force $build -ErrorAction SilentlyContinue }
}
