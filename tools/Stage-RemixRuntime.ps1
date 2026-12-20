<#
.SYNOPSIS
Stages, verifies, upgrades, or rolls back the Windows x64 RTX Remix Runtime for a GTNH instance.

.DESCRIPTION
Preserves the original v0.1.1 (a00da12a / C API 0.16.1) official release JAR path untouched, and adds
an explicit -RuntimeProfile 2555bbc3 path for NVIDIA Packman runtime minecraft-rtx2-2555bbc3-win64-release
(C API 0.19.0) paired with a verified locally-built remixbridge.dll, plus full backup and -RollbackFrom support.
#>
[CmdletBinding(DefaultParameterSetName = 'LegacyV011')]
param(
    [Parameter(Mandatory)]
    [string]$GameDirectory,

    [Parameter(ParameterSetName = 'LegacyV011', Mandatory)]
    [string]$RemixReleaseJar,

    [Parameter(ParameterSetName = 'LegacyV011')]
    [Parameter(ParameterSetName = 'Profile2555bbc3')]
    [string]$MaterialsZip,

    [Parameter(ParameterSetName = 'Profile2555bbc3', Mandatory)]
    [ValidateSet('2555bbc3')]
    [string]$RuntimeProfile,

    [Parameter(ParameterSetName = 'Profile2555bbc3', Mandatory)]
    [string]$RuntimeArchive,

    [Parameter(ParameterSetName = 'Profile2555bbc3', Mandatory)]
    [string]$BridgeDirectory,

    [Parameter(ParameterSetName = 'Profile2555bbc3')]
    [string]$ModJar,

    [Parameter(ParameterSetName = 'Profile2555bbc3')]
    [string]$BackupDirectory,

    [Parameter(ParameterSetName = 'Profile2555bbc3')]
    [switch]$SkipBackup,

    [Parameter(ParameterSetName = 'Rollback', Mandatory)]
    [string]$RollbackFrom
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem

$game = (Resolve-Path -LiteralPath $GameDirectory).ProviderPath
$runtime = Join-Path $game 'remix-sdk'

# Official pinned hashes (never replace old hashes when adding a new profile)
$V011_RELEASE_JAR_SHA256 = '13E1C2EA214B4156E91AFB8D6034BF76F1A14A117CD59EC166E53C3840C5BD30'
$MATERIALS_061_SHA256 = 'C9C854382DA604CC14148022765F7232D427651C10A82CE8E2049C499FB13255'
$PACKMAN_2555BBC3_ARCHIVE_SHA256 = 'D93A97E95E16DA19D4603D41EBB92EC1866F22779E3073BBE3AFB172FD3C7BFD'
$PACKMAN_2555BBC3_D3D9_SHA256 = '8F3A46719838612388F50E096D687A27748321CE794A4367C71F919A1E8E185A'
$PACKMAN_2555BBC3_USDG_SHA256 = '1259D2C94EEFDBBDDCB319EF7EE58A8926962CA04549F21FE164A99A6A0F4D8B'

function Get-PeMachine([string]$FilePath) {
    $stream = [IO.File]::OpenRead($FilePath)
    try {
        if ($stream.Length -lt 0x40) { throw "File too small to be a valid PE binary: $FilePath" }
        $header = New-Object byte[] 0x40
        $null = $stream.Read($header, 0, 0x40)
        if ($header[0] -ne 0x4D -or $header[1] -ne 0x5A) { throw "Missing MZ header in $FilePath" }
        $peOffset = [BitConverter]::ToInt32($header, 0x3C)
        if ($peOffset -lt 0 -or ($peOffset + 6) -gt $stream.Length) { throw "Invalid PE offset in $FilePath" }
        $stream.Seek($peOffset, [IO.SeekOrigin]::Begin) | Out-Null
        $peSig = New-Object byte[] 6
        $null = $stream.Read($peSig, 0, 6)
        if ($peSig[0] -ne 0x50 -or $peSig[1] -ne 0x45 -or $peSig[2] -ne 0 -or $peSig[3] -ne 0) {
            throw "Missing PE signature in $FilePath"
        }
        return [BitConverter]::ToUInt16($peSig, 4)
    } finally {
        $stream.Dispose()
    }
}

function Assert-PeWin64([string]$FilePath) {
    $machine = Get-PeMachine $FilePath
    if ($machine -ne 0x8664) {
        throw ("Expected Windows x64 (AMD64 / 0x8664) binary at {0}, got machine 0x{1:X4}" -f $FilePath, $machine)
    }
}

function Assert-FileNotLocked([string]$FilePath) {
    if (!(Test-Path -LiteralPath $FilePath -PathType Leaf)) { return }
    try {
        $fs = [IO.File]::Open($FilePath, [IO.FileMode]::Open, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
        $fs.Dispose()
    } catch {
        throw "File is currently locked by a running process: $FilePath. Close the Minecraft instance first."
    }
}

function Assert-RuntimeUnlocked([string]$RuntimeDir) {
    foreach ($name in @('d3d9.dll', 'remixbridge.dll', 'usdg.dll')) {
        Assert-FileNotLocked (Join-Path $RuntimeDir $name)
    }
}

function Get-DirectoryHashInventory([string]$DirPath) {
    $items = New-Object System.Collections.Generic.List[object]
    if (!(Test-Path -LiteralPath $DirPath -PathType Container)) { return $items }
    $baseLen = $DirPath.TrimEnd('\', '/').Length + 1
    Get-ChildItem -LiteralPath $DirPath -Recurse -File | Sort-Object FullName | ForEach-Object {
        $rel = $_.FullName.Substring($baseLen).Replace('\', '/')
        $items.Add([ordered]@{
            path = $rel
            size = $_.Length
            sha256 = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash
        })
    }
    return $items
}

function Assert-Bridge0190([string]$BridgeDllPath) {
    if (!(Test-Path -LiteralPath $BridgeDllPath -PathType Leaf)) {
        throw "Missing remixbridge.dll at $BridgeDllPath"
    }
    Assert-PeWin64 $BridgeDllPath
    $bytes = [IO.File]::ReadAllBytes($BridgeDllPath)
    $ascii = [Text.Encoding]::ASCII.GetString($bytes)
    $requiredExports = @(
        'Java_com_nvidia_rtxremix_RemixBridge_initialize',
        'Java_com_nvidia_rtxremix_RemixBridge_setWorldOrigin',
        'Java_com_nvidia_rtxremix_RemixBridge_waterNormalsTextureSize',
        'Java_com_nvidia_rtxremix_RemixBridge_generateWaterNormals',
        'Java_com_nvidia_rtxremix_RemixBridge_processWorkingDirectory',
        'Java_com_nvidia_rtxremix_RemixBridge_setProcessEnvironmentVariable',
        'Java_com_nvidia_rtxremix_RemixBridge_setCrashDirectory'
    )
    foreach ($sym in $requiredExports) {
        if ($ascii.IndexOf($sym, [StringComparison]::Ordinal) -lt 0) {
            throw "Incompatible remixbridge.dll at ${BridgeDllPath}: missing C API 0.19.0 export $sym (possible v0.1.1 / 0.16.1 bridge mismatch)."
        }
    }
}

function Verify-MaterialsArchive([string]$MaterialsPath) {
    $materialsDestination = Join-Path $game 'rtx-materials.zip'
    if (-not $MaterialsPath) { return $null }
    $materials = (Resolve-Path -LiteralPath $MaterialsPath).ProviderPath
    if ((Get-FileHash -LiteralPath $materials -Algorithm SHA256).Hash -ne $MATERIALS_061_SHA256) {
        throw 'Use the official RTX-Remix-Materials-0.61.0.zip.'
    }
    if ((Test-Path -LiteralPath $materialsDestination) -and
            (Get-FileHash -LiteralPath $materialsDestination -Algorithm SHA256).Hash -ne $MATERIALS_061_SHA256) {
        throw "A different materials archive is installed at $materialsDestination."
    }
    return $materials
}

function Write-ArchiveEntry($entry, [string]$destination) {
    [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($destination)) | Out-Null
    [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $destination, $false)
}

function Copy-DirectoryTree([string]$SourceDir, [string]$DestDir) {
    New-Item -ItemType Directory -Force -Path $DestDir | Out-Null
    $baseLen = $SourceDir.TrimEnd('\', '/').Length + 1
    Get-ChildItem -LiteralPath $SourceDir -Recurse -File | ForEach-Object {
        $rel = $_.FullName.Substring($baseLen)
        $target = Join-Path $DestDir $rel
        New-Item -ItemType Directory -Force -Path (Split-Path $target) | Out-Null
        [IO.File]::Copy($_.FullName, $target, $true)
    }
}

function Backup-InstanceState([string]$BackupRoot) {
    if (Test-Path -LiteralPath $BackupRoot) {
        throw "Backup directory already exists: $BackupRoot"
    }
    New-Item -ItemType Directory -Force -Path $BackupRoot | Out-Null
    $manifest = [ordered]@{
        schemaVersion = 1
        createdAtUtc = (Get-Date).ToUniversalTime().ToString('o')
        gameDirectory = $game
        hadRuntimeDirectory = (Test-Path -LiteralPath $runtime -PathType Container)
        runtimeFiles = @()
        modJars = @()
        configFiles = @()
    }

    if ($manifest.hadRuntimeDirectory) {
        $runtimeBackup = Join-Path $BackupRoot 'remix-sdk'
        Copy-DirectoryTree $runtime $runtimeBackup
        $manifest.runtimeFiles = @(Get-DirectoryHashInventory $runtimeBackup)
    }

    $modsDir = Join-Path $game 'mods'
    $modsBackup = Join-Path $BackupRoot 'mods'
    if (Test-Path -LiteralPath $modsDir -PathType Container) {
        $activeModJars = Get-ChildItem -LiteralPath $modsDir -Filter 'rtxremixgtnh-*.jar' -File
        if ($activeModJars) {
            New-Item -ItemType Directory -Force -Path $modsBackup | Out-Null
            foreach ($jar in $activeModJars) {
                $dst = Join-Path $modsBackup $jar.Name
                [IO.File]::Copy($jar.FullName, $dst, $false)
                $manifest.modJars += [ordered]@{
                    name = $jar.Name
                    size = $jar.Length
                    sha256 = (Get-FileHash -LiteralPath $dst -Algorithm SHA256).Hash
                }
            }
        }
    }

    $cfgBackup = Join-Path $BackupRoot 'configs'
    $configRelPaths = New-Object System.Collections.Generic.List[string]
    foreach ($rel in @('rtx.conf', 'dxvk.conf')) {
        if (Test-Path -LiteralPath (Join-Path $game $rel) -PathType Leaf) { $configRelPaths.Add($rel) }
    }
    $cfgDir = Join-Path $game 'config'
    if (Test-Path -LiteralPath $cfgDir -PathType Container) {
        Get-ChildItem -LiteralPath $cfgDir -Filter 'rtxremixgtnh*.properties' -File | ForEach-Object {
            $configRelPaths.Add('config/' + $_.Name)
        }
    }
    foreach ($rel in $configRelPaths) {
        $src = Join-Path $game $rel
        $dst = Join-Path $cfgBackup $rel
        New-Item -ItemType Directory -Force -Path (Split-Path $dst) | Out-Null
        [IO.File]::Copy($src, $dst, $false)
        $manifest.configFiles += [ordered]@{
            path = $rel
            size = (Get-Item -LiteralPath $dst).Length
            sha256 = (Get-FileHash -LiteralPath $dst -Algorithm SHA256).Hash
        }
    }

    $manifestPath = Join-Path $BackupRoot 'backup-manifest.json'
    $manifest | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $manifestPath -Encoding UTF8
    Write-Output "Backed up existing runtime, mod JARs, and configs to $BackupRoot"
}

function Swap-DirectoryAtomically([string]$StagedDir, [string]$TargetDir) {
    $parent = Split-Path $TargetDir
    $prevDir = Join-Path $parent ("remix-sdk.prev-" + [Guid]::NewGuid().ToString('N'))
    $movedPrev = $false
    try {
        if (Test-Path -LiteralPath $TargetDir) {
            [IO.Directory]::Move($TargetDir, $prevDir)
            $movedPrev = $true
        }
        [IO.Directory]::Move($StagedDir, $TargetDir)
        if ($movedPrev -and (Test-Path -LiteralPath $prevDir)) {
            Remove-Item -LiteralPath $prevDir -Recurse -Force
        }
    } catch {
        if (!(Test-Path -LiteralPath $TargetDir) -and $movedPrev -and (Test-Path -LiteralPath $prevDir)) {
            [IO.Directory]::Move($prevDir, $TargetDir)
        }
        throw
    }
}

# ─────────────────────────────────────────────────────────────────────────────
# Mode 1: Rollback from a verified backup directory
# ─────────────────────────────────────────────────────────────────────────────
if ($PSCmdlet.ParameterSetName -eq 'Rollback') {
    $backupRoot = (Resolve-Path -LiteralPath $RollbackFrom).ProviderPath
    $manifestPath = Join-Path $backupRoot 'backup-manifest.json'
    if (!(Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
        throw "Backup manifest not found: $manifestPath"
    }
    $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
    Assert-RuntimeUnlocked $runtime

    # Verify backup integrity before modifying the instance
    $backupRuntimeDir = Join-Path $backupRoot 'remix-sdk'
    if ($manifest.hadRuntimeDirectory) {
        if (!(Test-Path -LiteralPath $backupRuntimeDir -PathType Container)) {
            throw "Backup is missing remix-sdk directory: $backupRuntimeDir"
        }
        foreach ($entry in $manifest.runtimeFiles) {
            $p = Join-Path $backupRuntimeDir $entry.path
            if (!(Test-Path -LiteralPath $p -PathType Leaf)) { throw "Backup missing runtime file: $($entry.path)" }
            if ((Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash -ne $entry.sha256) {
                throw "Backup hash mismatch for runtime file: $($entry.path)"
            }
        }
    }
    foreach ($jar in $manifest.modJars) {
        $p = Join-Path (Join-Path $backupRoot 'mods') $jar.name
        if (!(Test-Path -LiteralPath $p -PathType Leaf)) { throw "Backup missing mod JAR: $($jar.name)" }
        if ((Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash -ne $jar.sha256) {
            throw "Backup hash mismatch for mod JAR: $($jar.name)"
        }
    }
    foreach ($cfg in $manifest.configFiles) {
        $p = Join-Path (Join-Path $backupRoot 'configs') $cfg.path
        if (!(Test-Path -LiteralPath $p -PathType Leaf)) { throw "Backup missing config file: $($cfg.path)" }
        if ((Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash -ne $cfg.sha256) {
            throw "Backup hash mismatch for config file: $($cfg.path)"
        }
    }

    # Stage restored runtime and swap atomically
    $stage = Join-Path $game ("remix-sdk.stage-" + [Guid]::NewGuid().ToString('N'))
    try {
        if ($manifest.hadRuntimeDirectory) {
            Copy-DirectoryTree $backupRuntimeDir $stage
            Swap-DirectoryAtomically $stage $runtime
            # Re-verify restored runtime hashes
            foreach ($entry in $manifest.runtimeFiles) {
                $p = Join-Path $runtime $entry.path
                if ((Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash -ne $entry.sha256) {
                    throw "Restored runtime hash verification failed at $($entry.path)"
                }
            }
        } elseif (Test-Path -LiteralPath $runtime) {
            Remove-Item -LiteralPath $runtime -Recurse -Force
        }

        # Restore active mod JARs (leave .disabled untouched)
        if ($manifest.modJars.Count -gt 0) {
            $modsDir = Join-Path $game 'mods'
            New-Item -ItemType Directory -Force -Path $modsDir | Out-Null
            Get-ChildItem -LiteralPath $modsDir -Filter 'rtxremixgtnh-*.jar' -File | ForEach-Object {
                Remove-Item -LiteralPath $_.FullName -Force
            }
            foreach ($jar in $manifest.modJars) {
                $src = Join-Path (Join-Path $backupRoot 'mods') $jar.name
                $dst = Join-Path $modsDir $jar.name
                [IO.File]::Copy($src, $dst, $true)
                if ((Get-FileHash -LiteralPath $dst -Algorithm SHA256).Hash -ne $jar.sha256) {
                    throw "Restored mod JAR hash verification failed: $($jar.name)"
                }
            }
        }

        # Restore backed-up config files
        foreach ($cfg in $manifest.configFiles) {
            $src = Join-Path (Join-Path $backupRoot 'configs') $cfg.path
            $dst = Join-Path $game $cfg.path
            New-Item -ItemType Directory -Force -Path (Split-Path $dst) | Out-Null
            [IO.File]::Copy($src, $dst, $true)
            if ((Get-FileHash -LiteralPath $dst -Algorithm SHA256).Hash -ne $cfg.sha256) {
                throw "Restored config hash verification failed: $($cfg.path)"
            }
        }
    } finally {
        if (Test-Path -LiteralPath $stage) { Remove-Item -LiteralPath $stage -Recurse -Force }
    }

    Write-Output "Rolled back and verified RTX Remix runtime, mod JARs, and configs from $backupRoot"
    exit 0
}

# ─────────────────────────────────────────────────────────────────────────────
# Mode 2: Target profile 2555bbc3 (NVIDIA Packman runtime + locally built bridge)
# ─────────────────────────────────────────────────────────────────────────────
if ($PSCmdlet.ParameterSetName -eq 'Profile2555bbc3') {
    $archivePath = (Resolve-Path -LiteralPath $RuntimeArchive).ProviderPath
    $bridgeDir = (Resolve-Path -LiteralPath $BridgeDirectory).ProviderPath
    $materials = Verify-MaterialsArchive $MaterialsZip

    $archiveHash = (Get-FileHash -LiteralPath $archivePath -Algorithm SHA256).Hash
    if ($archiveHash -ne $PACKMAN_2555BBC3_ARCHIVE_SHA256) {
        throw "Invalid 2555bbc3 runtime archive SHA-256: got $archiveHash, expected $PACKMAN_2555BBC3_ARCHIVE_SHA256 (official Packman rtx_remix_runtime@minecraft-rtx2-2555bbc3-win64-release.7z)."
    }

    $bridgeDllSrc = Join-Path $bridgeDir 'remixbridge.dll'
    $bridgePdbSrc = Join-Path $bridgeDir 'remixbridge.pdb'
    $bridgeManifestSrc = Join-Path $bridgeDir 'bridge-build-manifest.json'
    Assert-Bridge0190 $bridgeDllSrc
    $bridgeDllHash = (Get-FileHash -LiteralPath $bridgeDllSrc -Algorithm SHA256).Hash

    $modJarPath = $null
    if ($ModJar) {
        $modJarPath = (Resolve-Path -LiteralPath $ModJar).ProviderPath
        if (!(Test-Path -LiteralPath $modJarPath -PathType Leaf)) { throw "Mod JAR not found: $ModJar" }
    }

    Assert-RuntimeUnlocked $runtime

    $stage = Join-Path $game ("remix-sdk.stage-" + [Guid]::NewGuid().ToString('N'))
    try {
        New-Item -ItemType Directory -Force -Path $stage | Out-Null
        & tar.exe -xf $archivePath -C $stage
        if ($LASTEXITCODE -ne 0) {
            throw "Failed to extract runtime archive $archivePath via tar.exe (exit $LASTEXITCODE)"
        }

        # Validate extracted runtime files, architecture, and version fingerprint before switching
        $requiredRuntimeFiles = @(
            'd3d9.dll', 'usdg.dll', 'usdg-converter.exe',
            'nvngx_dlss.dll', 'nvngx_dlssd.dll', 'nvngx_dlssg.dll', 'nvngx_dlssnr.dll',
            'NRD.dll', 'NRC_Vulkan.dll', 'rtxio.dll', 'tbb12.dll', 'usd_usd.dll'
        )
        foreach ($req in $requiredRuntimeFiles) {
            $p = Join-Path $stage $req
            if (!(Test-Path -LiteralPath $p -PathType Leaf)) {
                throw "Staged 2555bbc3 runtime is missing required file: $req"
            }
        }
        $d3d9Staged = Join-Path $stage 'd3d9.dll'
        $usdgStaged = Join-Path $stage 'usdg.dll'
        Assert-PeWin64 $d3d9Staged
        Assert-PeWin64 $usdgStaged

        $d3d9Hash = (Get-FileHash -LiteralPath $d3d9Staged -Algorithm SHA256).Hash
        if ($d3d9Hash -ne $PACKMAN_2555BBC3_D3D9_SHA256) {
            throw "Extracted d3d9.dll hash mismatch: got $d3d9Hash, expected $PACKMAN_2555BBC3_D3D9_SHA256"
        }
        $usdgHash = (Get-FileHash -LiteralPath $usdgStaged -Algorithm SHA256).Hash
        if ($usdgHash -ne $PACKMAN_2555BBC3_USDG_SHA256) {
            throw "Extracted usdg.dll hash mismatch: got $usdgHash, expected $PACKMAN_2555BBC3_USDG_SHA256"
        }
        $productName = (Get-Item -LiteralPath $d3d9Staged).VersionInfo.ProductName
        if ($productName -notmatch '2555bbc3') {
            throw "Extracted d3d9.dll ProductName does not match 2555bbc3: '$productName'"
        }

        # Stage verified locally built 0.19.0 bridge beside d3d9.dll
        [IO.File]::Copy($bridgeDllSrc, (Join-Path $stage 'remixbridge.dll'), $true)
        if (Test-Path -LiteralPath $bridgePdbSrc -PathType Leaf) {
            [IO.File]::Copy($bridgePdbSrc, (Join-Path $stage 'remixbridge.pdb'), $true)
        }
        $bridgeBuildInfo = $null
        if (Test-Path -LiteralPath $bridgeManifestSrc -PathType Leaf) {
            [IO.File]::Copy($bridgeManifestSrc, (Join-Path $stage 'bridge-build-manifest.json'), $true)
            $bridgeBuildInfo = Get-Content -LiteralPath $bridgeManifestSrc -Raw | ConvertFrom-Json
        }

        # Preserve existing licenses directory if present in current runtime
        $existingLicenses = Join-Path $runtime 'licenses'
        if (Test-Path -LiteralPath $existingLicenses -PathType Container) {
            Copy-DirectoryTree $existingLicenses (Join-Path $stage 'licenses')
        }

        # Write provenance manifest separating official Packman package vs locally built bridge
        $runtimeManifest = [ordered]@{
            profile = '2555bbc3'
            cApiVersion = '0.19.0'
            architecture = 'win64'
            stagedAtUtc = (Get-Date).ToUniversalTime().ToString('o')
            runtimeSource = [ordered]@{
                origin = 'official_packman_archive'
                packageName = 'rtx_remix_runtime'
                packageVersion = 'minecraft-rtx2-2555bbc3-win64-release'
                archiveFileName = [IO.Path]::GetFileName($archivePath)
                archiveSha256 = $archiveHash
                d3d9ProductName = $productName
                d3d9Sha256 = $d3d9Hash
                usdgSha256 = $usdgHash
            }
            bridgeSource = [ordered]@{
                origin = 'locally_built_from_upstream_source'
                upstreamCommit = 'bf4d8711020e01953bed13fa0eb13122ae79190e'
                cApiHeaderVersion = '0.19.0'
                dllSha256 = $bridgeDllHash
                buildManifest = $bridgeBuildInfo
            }
        }
        $runtimeManifest | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $stage 'runtime-manifest.json') -Encoding UTF8

        # Backup existing instance state before atomic switch
        if (-not $SkipBackup) {
            if (-not $BackupDirectory) {
                $stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
                $BackupDirectory = Join-Path $game "remix-runtime-backups\backup-$stamp"
            }
            Backup-InstanceState $BackupDirectory
        }

        # Atomic swap of remix-sdk directory
        Swap-DirectoryAtomically $stage $runtime

        # Ensure dxvk.conf exists without overwriting user edits
        $dxvkConf = Join-Path $game 'dxvk.conf'
        if (!(Test-Path -LiteralPath $dxvkConf)) {
            @(
                '# Managed by RTX Remix for GTNH to allow testing on older NVIDIA drivers.'
                '# Override with -Drtxremix.gtnh.minNvidiaDriver=<ver> (e.g. 535.00, 0.00, or default).'
                'dxvk.nvidiaMinDriver = 535.00'
            ) | Set-Content -LiteralPath $dxvkConf -Encoding UTF8
        }

        # Optional mod JAR swap (preserves .disabled files)
        if ($modJarPath) {
            $modsDir = Join-Path $game 'mods'
            New-Item -ItemType Directory -Force -Path $modsDir | Out-Null
            Get-ChildItem -LiteralPath $modsDir -Filter 'rtxremixgtnh-*.jar' -File | ForEach-Object {
                Remove-Item -LiteralPath $_.FullName -Force
            }
            $dstJar = Join-Path $modsDir ([IO.Path]::GetFileName($modJarPath))
            [IO.File]::Copy($modJarPath, $dstJar, $true)
            Write-Output "Installed mod JAR: $dstJar (SHA-256=$((Get-FileHash -LiteralPath $dstJar -Algorithm SHA256).Hash))"
        }

        $materialsDestination = Join-Path $game 'rtx-materials.zip'
        if ($materials -and !(Test-Path -LiteralPath $materialsDestination)) {
            [IO.File]::Copy($materials, $materialsDestination, $false)
        }
    } finally {
        if (Test-Path -LiteralPath $stage) {
            $resolved = (Resolve-Path -LiteralPath $stage).ProviderPath
            if ([IO.Path]::GetDirectoryName($resolved) -eq $game -and
                    [IO.Path]::GetFileName($resolved) -match '^remix-sdk\.stage-[a-f0-9]{32}$') {
                Remove-Item -LiteralPath $resolved -Recurse -Force
            }
        }
    }

    Write-Output "Verified and staged RTX Remix 2555bbc3 (C API 0.19.0, Windows x64) in $runtime"
    Write-Output "  d3d9.dll        : $d3d9Hash ($productName)"
    Write-Output "  usdg.dll        : $usdgHash"
    Write-Output "  remixbridge.dll : $bridgeDllHash (locally built from bf4d871)"
    if (-not $SkipBackup) {
        Write-Output "  Backup saved to : $BackupDirectory"
    }
    exit 0
}

# ─────────────────────────────────────────────────────────────────────────────
# Mode 3 (Default Legacy): NVIDIA v0.1.1 official release JAR (a00da12a / 0.16.1)
# ─────────────────────────────────────────────────────────────────────────────
$archivePath = (Resolve-Path -LiteralPath $RemixReleaseJar).ProviderPath
if ((Get-FileHash -LiteralPath $archivePath -Algorithm SHA256).Hash -ne $V011_RELEASE_JAR_SHA256) {
    throw 'Use the official RTX Remix Minecraft v0.1.1 release JAR (7d2ba9f).'
}

$materials = Verify-MaterialsArchive $MaterialsZip
$materialsDestination = Join-Path $game 'rtx-materials.zip'

$zip = [IO.Compression.ZipFile]::OpenRead($archivePath)
$stage = Join-Path $game ("remix-sdk.stage-" + [Guid]::NewGuid().ToString('N'))
$existing = Test-Path -LiteralPath $runtime
try {
    foreach ($entry in $zip.Entries) {
        if (!$entry.Name) { continue }
        if ($entry.FullName.StartsWith('native/remix-sdk-win64/', [StringComparison]::Ordinal)) {
            $relative = $entry.FullName.Substring('native/remix-sdk-win64/'.Length)
        } elseif ($entry.FullName.StartsWith('packaging/licenses/remix-runtime/', [StringComparison]::Ordinal)) {
            $relative = 'licenses/' + $entry.FullName.Substring('packaging/licenses/remix-runtime/'.Length)
        } else {
            continue
        }
        if ($existing) {
            $path = Join-Path $runtime $relative
            if (!(Test-Path -LiteralPath $path -PathType Leaf)) { throw "Existing runtime is missing $relative" }
            $stream = $entry.Open()
            try { $expected = (Get-FileHash -InputStream $stream).Hash } finally { $stream.Dispose() }
            if ((Get-FileHash -LiteralPath $path).Hash -ne $expected) { throw "Existing runtime differs at $relative" }
        } else {
            $output = [IO.Path]::GetFullPath((Join-Path $stage $relative))
            if (!$output.StartsWith($stage + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
                throw "Unexpected runtime entry $relative"
            }
            Write-ArchiveEntry $entry $output
        }
    }
    if (!$existing) { [IO.Directory]::Move($stage, $runtime) }
    foreach ($name in @('rtx.conf', 'textures/overcast_thunderstorm_bc6u.dds', 'textures/water_normals_flipbook.dds')) {
        $output = Join-Path $game $name
        if (!(Test-Path -LiteralPath $output)) { Write-ArchiveEntry ($zip.GetEntry("native/$name")) $output }
    }
    $dxvkConf = Join-Path $game 'dxvk.conf'
    if (!(Test-Path -LiteralPath $dxvkConf)) {
        @(
            '# Managed by RTX Remix for GTNH to allow testing on older NVIDIA drivers.'
            '# Override with -Drtxremix.gtnh.minNvidiaDriver=<ver> (e.g. 535.00, 0.00, or default).'
            'dxvk.nvidiaMinDriver = 535.00'
        ) | Set-Content -LiteralPath $dxvkConf -Encoding UTF8
    }
    if ($materials -and !(Test-Path -LiteralPath $materialsDestination)) {
        [IO.File]::Copy($materials, $materialsDestination, $false)
    }
} finally {
    $zip.Dispose()
    if (Test-Path -LiteralPath $stage) {
        $resolved = (Resolve-Path -LiteralPath $stage).ProviderPath
        if ([IO.Path]::GetDirectoryName($resolved) -eq $game -and
                [IO.Path]::GetFileName($resolved) -match '^remix-sdk\.stage-[a-f0-9]{32}$') {
            Remove-Item -LiteralPath $resolved -Recurse -Force
        }
    }
}
Write-Output "Verified RTX Remix v0.1.1 (Windows x64) in $runtime"
