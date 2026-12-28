# Builds the Windows installers in installer\dist:
#   BackupManager-<version>-Setup.exe        standard edition
#   BackupManager-<version>-Demo-Setup.exe   demo edition (subscription, 1 month trial)
# Usage: .\installer\build.ps1        Guide: docs\installer.md
$app = 'BackupManager'

# ---------------------------------------------------------------------------
# Same in every Shard project: copy a change here to the other ones too.
# Files are packaged outside the repository, where VS Code can't lock them.
# ---------------------------------------------------------------------------
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$dist = Join-Path $PSScriptRoot 'dist'
$stage = Join-Path ([IO.Path]::GetTempPath()) "shard-build\$app"

# $stepName, not $name: the step would see it instead of its caller's variable
function Invoke-Step([string]$stepName, [scriptblock]$step) {
    Write-Host "-> $stepName"
    $global:LASTEXITCODE = 0
    & $step
    if ($LASTEXITCODE -ne 0) { throw "Failed: $stepName" }
}

function Install-NpmPackages([string]$dir) {
    Push-Location $dir
    try {
        if (Test-Path node_modules) { Invoke-Step 'npm packages' { npm.cmd install --no-save --no-audit --no-fund } }
        else { Invoke-Step 'npm packages' { npm.cmd ci --no-audit --no-fund } }
    } finally { Pop-Location }
}

# Stops unless every file is there and the exe (first one) has the version being released
function Assert-Package([string]$dir, [string]$version, [string[]]$files) {
    $missing = @($files | Where-Object { -not (Test-Path (Join-Path $dir $_)) })
    if ($missing) { throw "Incomplete package in ${dir}, missing: $($missing -join ', ')" }
    $info = (Get-Item (Join-Path $dir $files[0])).VersionInfo
    $found = '{0}.{1}.{2}' -f $info.FileMajorPart, $info.FileMinorPart, $info.FileBuildPart
    if ($found -ne ($version -split '-')[0]) { throw "Wrong package version: $($files[0]) is $found, expected $version" }
}

# Compiles an Inno Setup script; the installer reaches dist\ only if everything went well
function New-Installer([string]$script, [string]$name, [string]$version, [string]$sourceDir) {
    $iscc = @(${env:ProgramFiles(x86)}, $env:ProgramFiles | ForEach-Object { Join-Path $_ 'Inno Setup 6\ISCC.exe' } | Where-Object { Test-Path $_ })[0]
    if (-not $iscc) { throw 'Inno Setup 6 not found: https://jrsoftware.org/isdl.php' }
    Invoke-Step "installer $name" { & $iscc /Qp "/O$stage\out" "/F$name" "/DAppVersion=$version" "/DSourceDir=$sourceDir" (Join-Path $PSScriptRoot $script) }
    New-Item -ItemType Directory -Force $dist | Out-Null
    $file = Copy-Item "$stage\out\$name.exe" $dist -Force -PassThru
    Write-Host ("{0} ({1:N0} MB)" -f $file.FullName, ($file.Length / 1MB))
}

if (Test-Path $stage) { Remove-Item $stage -Recurse -Force }
New-Item -ItemType Directory -Force $stage | Out-Null
# ---------------------------------------------------------------------------

$version = (Get-Content "$root\ui\package.json" -Raw | ConvertFrom-Json).version
# Shown in the app; "npm version" keeps it equal to package.json
$configVersion = (Get-Content "$root\src\main\resources\res\config\config.json" -Raw | ConvertFrom-Json).VERSION
if ($configVersion -ne $version) { throw "Version is $version in ui\package.json but $configVersion in config.json: run 'npm version <x.y.z> --no-git-tag-version' in ui\" }
if (-not (Test-Path "$root\jre\bin\java.exe")) { throw 'jre\ not found: copy a Windows x64 Java 21 runtime there (see docs\installer.md)' }

Push-Location $root
try { Invoke-Step 'backend' { .\mvnw.cmd -B -q clean package -DskipTests } } finally { Pop-Location }

Install-NpmPackages "$root\ui"
Push-Location "$root\ui"
try {
    Invoke-Step 'interface' { npm.cmd run build }
    Invoke-Step 'Electron app' { npx.cmd electron-builder --win dir --publish never "--config.directories.output=$stage" }
} finally { Pop-Location }

$package = "$stage\win-unpacked"
Assert-Package $package $version 'BackupManager.exe', 'resources\app.asar', 'resources\backend.jar', 'resources\jre\bin\java.exe', 'resources\src\main\resources\res\config\config.json'
New-Installer 'BackupManager_installer.iss' "$app-$version-Setup" $version $package
New-Installer 'BackupManager_installer_demo.iss' "$app-$version-Demo-Setup" $version $package

# Unsigned apps are recognised by Shard Control through this hash (ShardPrograms.cs)
Write-Host "SHA-256 of $app.exe ${version}: $((Get-FileHash "$package\$app.exe").Hash)"
Remove-Item $stage -Recurse -Force
