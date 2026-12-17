<#
.SYNOPSIS
    Sets every Starship Android build path to D:\ and keeps tool caches off C:\.

.DESCRIPTION
    Run this on the Windows build machine before running Cargo, rustup, sdkmanager,
    Gradle, adb or an emulator. Dot-source it so the variables stay in the current shell:

        Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
        . .\scripts\android-env.ps1

    When the toolchain is installed on D:\, check it with:

        . .\scripts\android-env.ps1 -RequireTools

    The default root is D:\StarshipAndroid. Set SB4_ANDROID_ROOT to another folder
    below D:\ before dot-sourcing if needed. Any other drive is rejected.
#>
[CmdletBinding()]
param(
    [string]$Root = '',
    [switch]$RequireTools
)

$ErrorActionPreference = 'Stop'

if (-not $Root) {
    $Root = if ($env:SB4_ANDROID_ROOT) { $env:SB4_ANDROID_ROOT } else { 'D:\StarshipAndroid' }
}

try {
    $Root = [System.IO.Path]::GetFullPath($Root)
} catch {
    throw "Invalid Android root '$Root': $($_.Exception.Message)"
}

$driveRoot = [System.IO.Path]::GetPathRoot($Root)
if ($driveRoot -notmatch '^[Dd]:\\$') {
    throw "Refusing to use '$Root'. Set SB4_ANDROID_ROOT to a folder on D:\ (for example D:\StarshipAndroid)."
}

$Root = $Root.TrimEnd([char]'\')
if ($Root.Length -le 2) {
    throw 'SB4_ANDROID_ROOT must be a folder below D:\, not the drive root itself.'
}
$Root = 'D:' + $Root.Substring(2)

$dirs = @(
    $Root,
    "$Root\tools",
    "$Root\tools\cargo",
    "$Root\tools\downloads",
    "$Root\tools\jdk",
    "$Root\tools\rustup",
    "$Root\tools\android-sdk",
    "$Root\tools\android-user",
    "$Root\work",
    "$Root\work\avd",
    "$Root\work\emulator",
    "$Root\work\gradle-home",
    "$Root\work\target",
    "$Root\work\temp",
    "$Root\game-data",
    "$Root\artifacts"
)
foreach ($dir in $dirs) {
    if (-not (Test-Path -LiteralPath $dir)) {
        New-Item -ItemType Directory -Path $dir -Force | Out-Null
    }
}

$env:SB4_ANDROID_ROOT = $Root
$env:CARGO_HOME = "$Root\tools\cargo"
$env:RUSTUP_HOME = "$Root\tools\rustup"
$env:CARGO_TARGET_DIR = "$Root\work\target"
$env:JAVA_HOME = "$Root\tools\jdk"
$env:ANDROID_HOME = "$Root\tools\android-sdk"
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:ANDROID_USER_HOME = "$Root\tools\android-user"
$env:ANDROID_PREFS_ROOT = $env:ANDROID_USER_HOME
$env:ANDROID_EMULATOR_HOME = "$Root\work\emulator"
$env:ANDROID_AVD_HOME = "$Root\work\avd"
$env:GRADLE_USER_HOME = "$Root\work\gradle-home"
$env:TEMP = "$Root\work\temp"
$env:TMP = $env:TEMP

# The NDK is either installed by sdkmanager under android-sdk\ndk\<version> or
# extracted by hand into tools\android-ndk.
$ndk = $null
$ndkRoot = Join-Path $env:ANDROID_HOME 'ndk'
if (Test-Path -LiteralPath $ndkRoot) {
    $latestNdk = Get-ChildItem -LiteralPath $ndkRoot -Directory -ErrorAction SilentlyContinue | Sort-Object -Property Name -Descending | Select-Object -First 1
    if ($latestNdk) { $ndk = $latestNdk.FullName }
}
if (-not $ndk) {
    $standaloneNdk = "$Root\tools\android-ndk"
    if (Test-Path -LiteralPath (Join-Path $standaloneNdk 'source.properties')) {
        $ndk = $standaloneNdk
    }
}
if (-not $ndk) {
    # Placeholder so the variable is always complete; -RequireTools reports it as missing.
    $ndk = "$Root\tools\android-ndk"
}
$env:ANDROID_NDK_HOME = $ndk
$env:ANDROID_NDK_ROOT = $ndk
$env:NDK_HOME = $ndk

# Put the D:\ tools ahead of anything already on PATH. System folders on C:\ stay
# on PATH because Windows itself needs them; nothing is installed or written there.
$toolPath = @(
    (Join-Path $env:JAVA_HOME 'bin'),
    (Join-Path $env:CARGO_HOME 'bin'),
    (Join-Path $env:ANDROID_HOME 'platform-tools'),
    (Join-Path $env:ANDROID_HOME 'cmdline-tools\latest\bin'),
    (Join-Path $env:ANDROID_HOME 'emulator')
)
$oldPath = @($env:Path -split ';' | Where-Object { $_ })
$keptPath = @($oldPath | Where-Object {
    $entry = $_
    -not ($toolPath | Where-Object { $_ -ieq $entry })
})
$env:Path = (@($toolPath + $keptPath) -join ';')

$checks = @(
    [pscustomobject]@{ Name = 'java';       Expected = (Join-Path $env:JAVA_HOME 'bin\java.exe') },
    [pscustomobject]@{ Name = 'cargo';      Expected = (Join-Path $env:CARGO_HOME 'bin\cargo.exe') },
    [pscustomobject]@{ Name = 'rustc';      Expected = (Join-Path $env:CARGO_HOME 'bin\rustc.exe') },
    [pscustomobject]@{ Name = 'rustup';     Expected = (Join-Path $env:CARGO_HOME 'bin\rustup.exe') },
    [pscustomobject]@{ Name = 'cargo-ndk';  Expected = (Join-Path $env:CARGO_HOME 'bin\cargo-ndk.exe') },
    [pscustomobject]@{ Name = 'sdkmanager'; Expected = (Join-Path $env:ANDROID_HOME 'cmdline-tools\latest\bin\sdkmanager.bat') },
    [pscustomobject]@{ Name = 'adb';        Expected = (Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe') }
)

$missing = @()
Write-Host ''
Write-Host 'Starship Android environment (D: only)' -ForegroundColor Cyan
Write-Host "  Root             $Root"
Write-Host "  CARGO_HOME       $env:CARGO_HOME"
Write-Host "  RUSTUP_HOME      $env:RUSTUP_HOME"
Write-Host "  CARGO_TARGET_DIR $env:CARGO_TARGET_DIR"
Write-Host "  JAVA_HOME        $env:JAVA_HOME"
Write-Host "  ANDROID_HOME     $env:ANDROID_HOME"
Write-Host "  ANDROID_NDK_HOME $env:ANDROID_NDK_HOME"
Write-Host "  GRADLE_USER_HOME $env:GRADLE_USER_HOME"
Write-Host "  ANDROID_USER_HOME $env:ANDROID_USER_HOME"
Write-Host "  TEMP / TMP       $env:TEMP"
Write-Host ''
Write-Host 'Tools:'

foreach ($check in $checks) {
    if (Test-Path -LiteralPath $check.Expected) {
        Write-Host ('  {0,-11} {1}' -f $check.Name, $check.Expected) -ForegroundColor Green
        continue
    }
    $missing += $check.Name
    $found = Get-Command $check.Name -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($found) {
        Write-Warning ("{0} is not installed on D:\ yet; PATH currently finds {1}. Do not use that copy for this build." -f $check.Name, $found.Source)
    } else {
        Write-Host ('  {0,-11} missing (expected {1})' -f $check.Name, $check.Expected) -ForegroundColor Yellow
    }
}

$ndkProperties = Join-Path $env:ANDROID_NDK_HOME 'source.properties'
if (Test-Path -LiteralPath $ndkProperties) {
    $revision = (Select-String -LiteralPath $ndkProperties -Pattern '^Pkg\.Revision\s*=' | Select-Object -First 1)
    $ndkLabel = if ($revision) { ($revision.Line -split '=', 2)[1].Trim() } else { 'unknown revision' }
    Write-Host ('  {0,-11} {1} ({2})' -f 'ndk', $env:ANDROID_NDK_HOME, $ndkLabel) -ForegroundColor Green
} else {
    $missing += 'ndk'
    Write-Host ('  {0,-11} missing (expected {1})' -f 'ndk', $ndkProperties) -ForegroundColor Yellow
}

$drive = Get-PSDrive -Name D -PSProvider FileSystem -ErrorAction SilentlyContinue
if ($drive -and $null -ne $drive.Free) {
    $freeGb = [math]::Round($drive.Free / 1GB, 1)
    Write-Host ''
    Write-Host "  D:\ free space: $freeGb GB"
    if ($freeGb -lt 25) {
        Write-Warning 'Less than 25 GB free on D:\. The Android SDK, NDK, Rust target, Gradle caches and game data may not fit.'
    }
} else {
    Write-Warning 'Could not read free space on D:\.'
}

Write-Host ''
if ($missing.Count -gt 0) {
    $message = 'Not installed on D:\ yet: ' + ($missing -join ', ') + '. Follow ANDROID_PORT_PLAN.md, section 4, then run this script again with -RequireTools.'
    if ($RequireTools) {
        throw $message
    }
    Write-Warning $message
} else {
    Write-Host 'All required tools are present on D:\.' -ForegroundColor Green
}
Write-Host 'Run tools only from this shell, or set the same variables as user environment variables on D:\.' -ForegroundColor Cyan
Write-Host ''
