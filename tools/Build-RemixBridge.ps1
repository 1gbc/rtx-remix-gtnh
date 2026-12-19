<#
.SYNOPSIS
Builds remixbridge.dll and remixbridge.pdb from the pinned NVIDIA rtxremix-java native sources
(upstream commit bf4d8711020e01953bed13fa0eb13122ae79190e, C API 0.19.0) using MSVC.

.DESCRIPTION
Matches upstream rtxremix-java/native/build_native.bat compiler and linker flags for Windows x64.
Supports either a standard Visual Studio installation (discovered via vswhere.exe) or an isolated
portable MSVC + Windows SDK root via -ToolchainRoot (no global PATH or registry edits required).
#>
[CmdletBinding()]
param(
    [string]$ToolchainRoot,
    [string]$JdkHome,
    [string]$OutputDirectory
)

$ErrorActionPreference = 'Stop'

$repoRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).ProviderPath
$nativeDir = Join-Path $repoRoot 'rtxremix-java\native'
$includeDir = Join-Path $nativeDir 'include'
$remixHeader = Join-Path $includeDir 'remix_c.h'
$bridgeSource = Join-Path $nativeDir 'remixbridge.cpp'
$waterSource = Join-Path $nativeDir 'water_normals.cpp'

foreach ($required in @($remixHeader, $bridgeSource, $waterSource)) {
    if (!(Test-Path -LiteralPath $required -PathType Leaf)) {
        throw "Missing required native source file: $required"
    }
}

$headerText = [IO.File]::ReadAllText($remixHeader)
if ($headerText -notmatch '#define\s+REMIXAPI_VERSION_MAJOR\s+0' -or
    $headerText -notmatch '#define\s+REMIXAPI_VERSION_MINOR\s+19' -or
    $headerText -notmatch '#define\s+REMIXAPI_VERSION_PATCH\s+0') {
    throw "Expected C API 0.19.0 in $remixHeader"
}

if (-not $OutputDirectory) {
    $OutputDirectory = Join-Path $repoRoot 'build\native\win64'
}
New-Item -ItemType Directory -Force -Path $OutputDirectory | Out-Null
$outDir = (Resolve-Path -LiteralPath $OutputDirectory).ProviderPath

function Resolve-JdkWithJni([string]$explicit) {
    $candidates = New-Object System.Collections.Generic.List[string]
    if ($explicit) { $candidates.Add($explicit) }
    if ($env:JAVA_HOME) { $candidates.Add($env:JAVA_HOME) }
    $gradleJdks = Join-Path $env:USERPROFILE '.gradle\jdks'
    if (Test-Path -LiteralPath $gradleJdks) {
        Get-ChildItem -LiteralPath $gradleJdks -Directory | Sort-Object Name -Descending | ForEach-Object {
            $candidates.Add($_.FullName)
        }
    }
    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path -LiteralPath (Join-Path $candidate 'include\jni.h') -PathType Leaf) -and
            (Test-Path -LiteralPath (Join-Path $candidate 'include\win32\jni_md.h') -PathType Leaf)) {
            return (Resolve-Path -LiteralPath $candidate).ProviderPath
        }
    }
    throw 'Unable to find a JDK containing include\jni.h and include\win32\jni_md.h. Pass -JdkHome.'
}

$jdk = Resolve-JdkWithJni $JdkHome
$jdkVersionLine = (& cmd /c "`"$jdk\bin\java.exe`" -version 2>&1" | Select-Object -First 1).ToString().Trim()

$msvcVersion = $null
$sdkVersion = $null
$clPath = $null
$includePaths = @()
$libPaths = @()
$binPath = $null

if ($ToolchainRoot) {
    $kit = (Resolve-Path -LiteralPath $ToolchainRoot).ProviderPath
    $msvcDir = Get-ChildItem -LiteralPath (Join-Path $kit 'VC\Tools\MSVC') -Directory | Sort-Object Name -Descending | Select-Object -First 1
    if (-not $msvcDir) { throw "No VC\Tools\MSVC\<ver> directory found under $kit" }
    $sdkIncludeRoot = Join-Path $kit 'Windows Kits\10\Include'
    $sdkDir = Get-ChildItem -LiteralPath $sdkIncludeRoot -Directory | Sort-Object Name -Descending | Select-Object -First 1
    if (-not $sdkDir) { throw "No Windows Kits\10\Include\<ver> directory found under $kit" }

    $msvcVersion = $msvcDir.Name
    $sdkVersion = $sdkDir.Name
    $binPath = Join-Path $msvcDir.FullName 'bin\Hostx64\x64'
    $clPath = Join-Path $binPath 'cl.exe'
    if (!(Test-Path -LiteralPath $clPath -PathType Leaf)) { throw "cl.exe not found at $clPath" }

    $sdkLibDir = Join-Path $kit ("Windows Kits\10\Lib\$sdkVersion")
    $includePaths = @(
        (Join-Path $msvcDir.FullName 'include'),
        (Join-Path $sdkDir.FullName 'ucrt'),
        (Join-Path $sdkDir.FullName 'shared'),
        (Join-Path $sdkDir.FullName 'um')
    )
    $libPaths = @(
        (Join-Path $msvcDir.FullName 'lib\x64'),
        (Join-Path $sdkLibDir 'ucrt\x64'),
        (Join-Path $sdkLibDir 'um\x64')
    )
} else {
    $vswhere = Join-Path ${env:ProgramFiles(x86)} 'Microsoft Visual Studio\Installer\vswhere.exe'
    if (!(Test-Path -LiteralPath $vswhere -PathType Leaf)) {
        throw 'Visual Studio vswhere.exe not found. Install Visual Studio C++ Build Tools or pass -ToolchainRoot.'
    }
    $vsPath = (& $vswhere -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath | Select-Object -First 1).Trim()
    if (-not $vsPath) { throw 'No Visual Studio installation with x64 MSVC tools found.' }

    $envDump = & cmd /c "`"$vsPath\VC\Auxiliary\Build\vcvarsall.bat`" x64 >nul && set"
    if ($LASTEXITCODE -ne 0) { throw 'vcvarsall.bat x64 failed.' }
    $envMap = @{}
    foreach ($line in $envDump) {
        $eq = $line.IndexOf('=')
        if ($eq -gt 0) {
            $envMap[$line.Substring(0, $eq).ToUpperInvariant()] = $line.Substring($eq + 1)
        }
    }
    $msvcVersion = $envMap['VCTOOLSVERSION']
    $sdkVersion = $envMap['WINDOWSSDKVERSION']
    $includePaths = $envMap['INCLUDE'] -split ';' | Where-Object { $_ }
    $libPaths = $envMap['LIB'] -split ';' | Where-Object { $_ }
    foreach ($dir in ($envMap['PATH'] -split ';')) {
        if ($dir -and (Test-Path -LiteralPath (Join-Path $dir 'cl.exe') -PathType Leaf)) {
            $binPath = $dir
            $clPath = Join-Path $dir 'cl.exe'
            break
        }
    }
    if (-not $clPath) { throw 'Unable to resolve cl.exe after vcvarsall.bat x64.' }
}

$dllOut = Join-Path $outDir 'remixbridge.dll'
$pdbOut = Join-Path $outDir 'remixbridge.pdb'
$objDir = Join-Path $outDir 'obj'
New-Item -ItemType Directory -Force -Path $objDir | Out-Null

$prevPath = $env:Path
$prevInclude = $env:INCLUDE
$prevLib = $env:LIB
try {
    $env:Path = "$binPath;$prevPath"
    $env:INCLUDE = ($includePaths -join ';')
    $env:LIB = ($libPaths -join ';')

    $compilerBanner = (& cmd /c "`"$clPath`" 2>&1" | Select-Object -First 1).ToString().Trim()
    Write-Output "Building remixbridge.dll with: $compilerBanner"
    Write-Output "MSVC=$msvcVersion WindowsSDK=$sdkVersion JDK=$jdkVersionLine"

    $prevErrPref = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        & $clPath /nologo /O2 /Z7 /LD /EHsc /std:c++17 `
            "/I$jdk\include" `
            "/I$jdk\include\win32" `
            "/I$includeDir" `
            $bridgeSource `
            $waterSource `
            "/Fe$dllOut" `
            "/Fo$objDir\\" `
            /link /nologo /DEBUG:FULL "/PDB:$pdbOut" dbghelp.lib
        $clExit = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prevErrPref
    }
    if ($clExit -ne 0) {
        throw "MSVC compilation failed with exit code $clExit"
    }
} finally {
    $env:Path = $prevPath
    $env:INCLUDE = $prevInclude
    $env:LIB = $prevLib
}

# Verify PE x64 architecture and required 0.19.0 JNI exports
$peBytes = [IO.File]::ReadAllBytes($dllOut)
$peOffset = [BitConverter]::ToInt32($peBytes, 0x3C)
$machine = [BitConverter]::ToUInt16($peBytes, $peOffset + 4)
if ($machine -ne 0x8664) {
    throw ("Expected AMD64 (0x8664) PE machine for remixbridge.dll, got 0x{0:X4}" -f $machine)
}
$asciiText = [Text.Encoding]::ASCII.GetString($peBytes)
$requiredExports = @(
    'Java_com_nvidia_rtxremix_RemixBridge_initialize',
    'Java_com_nvidia_rtxremix_RemixBridge_setWorldOrigin',
    'Java_com_nvidia_rtxremix_RemixBridge_waterNormalsTextureSize',
    'Java_com_nvidia_rtxremix_RemixBridge_generateWaterNormals',
    'Java_com_nvidia_rtxremix_RemixBridge_processWorkingDirectory',
    'Java_com_nvidia_rtxremix_RemixBridge_setProcessEnvironmentVariable',
    'Java_com_nvidia_rtxremix_RemixBridge_setCrashDirectory',
    'Java_com_nvidia_rtxremix_RemixBridge_dxvkGetInteropInfo'
)
foreach ($sym in $requiredExports) {
    if ($asciiText.IndexOf($sym, [StringComparison]::Ordinal) -lt 0) {
        throw "Built remixbridge.dll is missing expected 0.19.0 export: $sym"
    }
}

$dllHash = (Get-FileHash -LiteralPath $dllOut -Algorithm SHA256).Hash
$pdbHash = (Get-FileHash -LiteralPath $pdbOut -Algorithm SHA256).Hash
$headerHash = (Get-FileHash -LiteralPath $remixHeader -Algorithm SHA256).Hash
$cppHash = (Get-FileHash -LiteralPath $bridgeSource -Algorithm SHA256).Hash
$waterHash = (Get-FileHash -LiteralPath $waterSource -Algorithm SHA256).Hash

$manifest = [ordered]@{
    origin = 'locally_built_from_upstream_source'
    upstreamRepo = 'https://github.com/NVIDIAGameWorks/rtx-remix-minecraft'
    upstreamCommit = 'bf4d8711020e01953bed13fa0eb13122ae79190e'
    targetRuntimePackage = 'minecraft-rtx2-2555bbc3-win64-release'
    cApiVersion = '0.19.0'
    architecture = 'win64'
    builtAtUtc = (Get-Date).ToUniversalTime().ToString('o')
    toolchain = [ordered]@{
        msvcVersion = $msvcVersion
        windowsSdkVersion = $sdkVersion
        jdkVersion = $jdkVersionLine
        compilerFlags = '/nologo /O2 /Z7 /LD /EHsc /std:c++17 /link /nologo /DEBUG:FULL dbghelp.lib'
    }
    sources = [ordered]@{
        'remix_c.h' = $headerHash
        'remixbridge.cpp' = $cppHash
        'water_normals.cpp' = $waterHash
    }
    outputs = [ordered]@{
        'remixbridge.dll' = [ordered]@{
            size = (Get-Item -LiteralPath $dllOut).Length
            sha256 = $dllHash
        }
        'remixbridge.pdb' = [ordered]@{
            size = (Get-Item -LiteralPath $pdbOut).Length
            sha256 = $pdbHash
        }
    }
}

$manifestPath = Join-Path $outDir 'bridge-build-manifest.json'
$manifest | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $manifestPath -Encoding UTF8

Write-Output "SUCCESS: Built $dllOut ($((Get-Item -LiteralPath $dllOut).Length) bytes, SHA-256=$dllHash)"
Write-Output "SUCCESS: Built $pdbOut ($((Get-Item -LiteralPath $pdbOut).Length) bytes, SHA-256=$pdbHash)"
Write-Output "Manifest written to $manifestPath"
