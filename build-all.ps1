# Builds Replay & Rollback for every supported Minecraft version listed in versions/*.properties.
# Usage: powershell -ExecutionPolicy Bypass -File .\build-all.ps1
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

# The Gradle wrapper needs a JDK 21. If JAVA_HOME is not set, try a few common locations.
if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME "bin\java.exe"))) {
    $candidates = @(
        "D:\All\M.Visual\VisualVault\reverse\jdk-21.0.13.1+2",
        "$env:ProgramFiles\Java\jdk-21",
        "$env:ProgramFiles\Eclipse Adoptium\jdk-21"
    )
    foreach ($c in $candidates) {
        if ($c -and (Test-Path (Join-Path $c "bin\javac.exe"))) {
            $env:JAVA_HOME = $c
            break
        }
    }
}

$releaseDir = Join-Path $PSScriptRoot "release"
New-Item -ItemType Directory -Force -Path $releaseDir | Out-Null

$versions = Get-ChildItem (Join-Path $PSScriptRoot "versions") -Filter "*.properties" |
    ForEach-Object { $_.BaseName } |
    Sort-Object { [version]($_ -replace '[^0-9.].*$', '') } -Descending

# Reproducible native audio helper (pinned PortAudio + MinGW-w64 sources, verified by SHA-256).
Write-Host "== Rebuilding native audio helper (pinned sources, reproducible) =="
& powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $PSScriptRoot "native\build-audio-helper.ps1")
if ($LASTEXITCODE -ne 0) {
    throw "Native audio helper build failed"
}

# Offline tests + benchmarks + localisation/glyph audit (does not launch Minecraft).
Write-Host "== Running offline bench/tests for Minecraft 1.21.11 =="
& .\gradlew.bat bench "-Pmc=1.21.11" --console=plain
if ($LASTEXITCODE -ne 0) {
    throw "Offline bench/tests failed"
}
$benchReport = Join-Path $PSScriptRoot "build\reports\replayrollback-bench.txt"
if (Test-Path $benchReport) {
    Copy-Item -Force $benchReport (Join-Path $releaseDir "benchmark-report.txt")
    Write-Host "Updated release\benchmark-report.txt"
}

foreach ($mc in $versions) {
    Write-Host "== Building Replay & Rollback for Minecraft $mc =="
    & .\gradlew.bat clean build "-Pmc=$mc" --console=plain
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle build failed for Minecraft $mc"
    }
    $jars = Get-ChildItem (Join-Path $PSScriptRoot "build\libs") -Filter "replayrollback-*.jar" |
        Where-Object { $_.Name -notlike "*-sources.jar" -and $_.Name -notlike "*-dev.jar" }
    $jar = $jars | Sort-Object Length -Descending | Select-Object -First 1
    if ($null -eq $jar) {
        throw "Jar not found for Minecraft $mc"
    }
    Copy-Item -Force $jar.FullName (Join-Path $releaseDir $jar.Name)
    $hash = (Get-FileHash (Join-Path $releaseDir $jar.Name) -Algorithm SHA256).Hash
    Write-Host "Built $($jar.Name): $($jar.Length) bytes, SHA-256 $hash"
}

Write-Host "All versions built in $releaseDir"
