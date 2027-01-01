# Builds dist/Typographust4J.jar using JDK javac + jar (no Gradle/Maven required).
# Usage: .\build-jar.ps1

$ErrorActionPreference = 'Stop'

$projectRoot = $PSScriptRoot
$srcDir = Join-Path $projectRoot 'src'
$outDir = Join-Path $projectRoot 'out\production\Typographust4J'
$distDir = Join-Path $projectRoot 'dist'
$manifest = Join-Path $projectRoot 'META-INF\MANIFEST.MF'
$jarFile = Join-Path $distDir 'Typographust4J.jar'

function Find-JdkBin {
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\javac.exe'))) {
        return (Join-Path $env:JAVA_HOME 'bin')
    }
    $javacCmd = Get-Command javac.exe -ErrorAction SilentlyContinue
    if ($javacCmd) {
        return (Split-Path $javacCmd.Source -Parent)
    }
    $jdksRoot = Join-Path $env:USERPROFILE '.jdks'
    if (Test-Path $jdksRoot) {
        $found = Get-ChildItem $jdksRoot -Directory |
            Where-Object { Test-Path (Join-Path $_.FullName 'bin\javac.exe') } |
            Sort-Object Name -Descending |
            Select-Object -First 1
        if ($found) {
            return (Join-Path $found.FullName 'bin')
        }
    }
    throw 'Could not locate JDK (javac.exe). Set JAVA_HOME or add JDK bin to PATH.'
}

$jdkBin = Find-JdkBin
$javac = Join-Path $jdkBin 'javac.exe'
$jar = Join-Path $jdkBin 'jar.exe'

Write-Host "Using JDK: $jdkBin"

if (Test-Path $outDir) {
    Remove-Item -Recurse -Force $outDir
}
New-Item -ItemType Directory -Force $outDir | Out-Null
New-Item -ItemType Directory -Force $distDir | Out-Null

$sources = Get-ChildItem -Recurse $srcDir -Filter '*.java' | Select-Object -ExpandProperty FullName
if (-not $sources -or $sources.Count -eq 0) {
    throw "No Java source files found under $srcDir"
}

Write-Host "Compiling $($sources.Count) source files..."
$argFile = Join-Path $env:TEMP "typographust4j-sources-$PID.txt"
try {
    # UTF-8 argfile avoids Windows command-line length limits
    $quoted = $sources | ForEach-Object { '"' + ($_ -replace '\\', '/') + '"' }
    [System.IO.File]::WriteAllLines($argFile, $quoted, [System.Text.UTF8Encoding]::new($false))
    & $javac -Xlint:all,-serial -encoding UTF-8 -d $outDir "@$argFile"
    if ($LASTEXITCODE -ne 0) {
        throw "javac failed with exit code $LASTEXITCODE"
    }
} finally {
    Remove-Item -Force $argFile -ErrorAction SilentlyContinue
}

Write-Host "Packaging $jarFile..."
& $jar --create --file $jarFile --manifest $manifest -C $outDir .
if ($LASTEXITCODE -ne 0) {
    throw "jar failed with exit code $LASTEXITCODE"
}

$info = Get-Item $jarFile
Write-Host ("Done: {0} ({1:N0} bytes)" -f $info.FullName, $info.Length)
