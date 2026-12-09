[CmdletBinding()]
param(
    [string]$JdkPath,
    [string]$SdkPath,
    [string]$OutDir,
    [string]$ApkPath,
    [string]$BuildToolsVersion = '34.0.0',
    [string]$D8Path,
    [string]$KeystorePath,
    [string]$PasswordFile,
    [string]$KeyAlias = 'bp-player-test'
)

# Uses only tools in the workspace. Every build gets a new directory; no recursive cleanup.
# Example:
# .\build-windows.ps1 -JdkPath <jdk-root> -SdkPath <android-sdk-root>
$ErrorActionPreference = 'Stop'
$repoRoot = [IO.Path]::GetFullPath($PSScriptRoot)
$workspaceRoot = [IO.Path]::GetFullPath((Join-Path $repoRoot '..\..'))
if (-not $JdkPath) { $JdkPath = Join-Path $workspaceRoot 'work\toolchains\jdk-17.0.21.1+2' }
if (-not $SdkPath) { $SdkPath = Join-Path $workspaceRoot 'work\toolchains\android-sdk' }
if (-not $OutDir) { $OutDir = Join-Path $workspaceRoot 'work\build' }
if (-not $ApkPath) { $ApkPath = Join-Path $workspaceRoot 'outputs\BP-PLAYER-2.71.13-Du.apk' }
if (-not $KeystorePath) { $KeystorePath = Join-Path $workspaceRoot 'work\signing\bp-player-test.jks' }
if (-not $PasswordFile) { $PasswordFile = Join-Path $workspaceRoot 'work\signing\password.txt' }
$JdkPath = [IO.Path]::GetFullPath($JdkPath)
$SdkPath = [IO.Path]::GetFullPath($SdkPath)
$OutDir = [IO.Path]::GetFullPath($OutDir)
$ApkPath = [IO.Path]::GetFullPath($ApkPath)
$KeystorePath = [IO.Path]::GetFullPath($KeystorePath)
$PasswordFile = [IO.Path]::GetFullPath($PasswordFile)

$java = Join-Path $JdkPath 'bin\java.exe'
$javac = Join-Path $JdkPath 'bin\javac.exe'
$jar = Join-Path $JdkPath 'bin\jar.exe'
$keytool = Join-Path $JdkPath 'bin\keytool.exe'
$buildTools = Join-Path $SdkPath ('build-tools\' + $BuildToolsVersion)
$aapt2 = Join-Path $buildTools 'aapt2.exe'
$zipalign = Join-Path $buildTools 'zipalign.exe'
if (-not $D8Path) { $D8Path = Join-Path $workspaceRoot 'work\toolchains\r8-9.6.0.jar' }
$d8Jar = [IO.Path]::GetFullPath($D8Path)
$apksignerJar = Join-Path $buildTools 'lib\apksigner.jar'
$androidJar = Join-Path $SdkPath 'platforms\android-34\android.jar'
$manifestPath = Join-Path $repoRoot 'AndroidManifest.xml'
foreach ($required in @($java, $javac, $jar, $keytool, $aapt2, $zipalign, $d8Jar, $apksignerJar, $androidJar, $manifestPath)) {
    if (-not [IO.File]::Exists($required)) { throw "Required build file is missing: $required" }
}

[void][IO.Directory]::CreateDirectory($OutDir)
$runName = (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [Guid]::NewGuid().ToString('N').Substring(0, 8)
$runDir = Join-Path $OutDir $runName
[void][IO.Directory]::CreateDirectory($runDir)
$logPath = Join-Path $runDir 'build.log'
$utf8 = New-Object Text.UTF8Encoding($false)
[IO.File]::WriteAllText($logPath, '', $utf8)

function Write-BuildLog([string]$Message) {
    [IO.File]::AppendAllText($logPath, $Message + [Environment]::NewLine, $utf8)
    Write-Host $Message
}

function Quote-PowerShellArgument([string]$Value) {
    return "'" + $Value.Replace("'", "''") + "'"
}

function Invoke-BuildTool {
    param([string]$File, [string[]]$ToolArguments)
    $rendered = @((Quote-PowerShellArgument $File)) + @($ToolArguments | ForEach-Object { Quote-PowerShellArgument $_ })
    Write-BuildLog ('& ' + ($rendered -join ' '))
    $priorPreference = $ErrorActionPreference
    try {
        # Native tools can write warnings to stderr with a successful exit code.
        $ErrorActionPreference = 'Continue'
        & $File @ToolArguments 2>&1 | ForEach-Object { Write-BuildLog ([string]$_) }
        $toolExitCode = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $priorPreference
    }
    if ($toolExitCode -ne 0) { throw "Build tool exited with code ${toolExitCode}: $File. See $logPath" }
}

Write-BuildLog ('Build directory: ' + $runDir)
Write-BuildLog ('Repository: ' + $repoRoot)
Write-BuildLog ('JDK: ' + $JdkPath)
Write-BuildLog ('SDK: ' + $SdkPath)
Invoke-BuildTool $java @('-version')

$classesDir = Join-Path $runDir 'classes'
$genDir = Join-Path $runDir 'gen'
$dexDir = Join-Path $runDir 'dex'
foreach ($directory in @($classesDir, $genDir, $dexDir)) { [void][IO.Directory]::CreateDirectory($directory) }
$compiledResources = Join-Path $runDir 'compiled-res.zip'
$baseApk = Join-Path $runDir 'base.apk'
$unsignedApk = Join-Path $runDir 'unsigned.apk'
$alignedApk = Join-Path $runDir 'aligned.apk'
$signedApk = Join-Path $runDir 'signed.apk'
$appJar = Join-Path $runDir 'app.jar'

Invoke-BuildTool $aapt2 @('compile', '--dir', (Join-Path $repoRoot 'res'), '-o', $compiledResources)
Invoke-BuildTool $aapt2 @(
    'link', '-I', $androidJar, '--manifest', $manifestPath, '--java', $genDir,
    '--min-sdk-version', '26', '--target-sdk-version', '34',
    '--custom-package', 'com.yamada.embypocket',
    '-o', $baseApk, $compiledResources, '--auto-add-overlay'
)

$libraryJars = @(Get-ChildItem -LiteralPath (Join-Path $repoRoot 'libs') -Filter '*.jar' -File | Sort-Object Name | ForEach-Object { $_.FullName })
if ($libraryJars.Count -eq 0) { throw 'No dependency JARs were found in libs.' }
$sources = @(Get-ChildItem -LiteralPath (Join-Path $repoRoot 'src') -Filter '*.java' -Recurse -File | Sort-Object FullName | ForEach-Object { $_.FullName })
$sources += Join-Path $genDir 'com\yamada\embypocket\R.java'
$sourceList = Join-Path $runDir 'sources.txt'
$sourceLines = @($sources | ForEach-Object { '"' + $_.Replace('\', '/') + '"' })
[IO.File]::WriteAllLines($sourceList, [string[]]$sourceLines, $utf8)
$classPath = (@($androidJar) + $libraryJars) -join ';'
Invoke-BuildTool $javac @('-source', '8', '-target', '8', '-encoding', 'UTF-8', '-nowarn', '-classpath', $classPath, '-d', $classesDir, ('@' + $sourceList))
Invoke-BuildTool $jar @('cf', $appJar, '-C', $classesDir, '.')
$d8Arguments = @('-cp', $d8Jar, 'com.android.tools.r8.D8', '--min-api', '26', '--lib', $androidJar, '--output', $dexDir, $appJar) + $libraryJars
Invoke-BuildTool $java $d8Arguments

Add-Type -AssemblyName System.IO.Compression.FileSystem
[IO.File]::Copy($baseApk, $unsignedApk)
$archive = [IO.Compression.ZipFile]::Open($unsignedApk, [IO.Compression.ZipArchiveMode]::Update)
try {
    $dexFiles = @(Get-ChildItem -LiteralPath $dexDir -Filter '*.dex' -File | Sort-Object Name)
    if ($dexFiles.Count -eq 0) { throw 'D8 produced no DEX files.' }
    foreach ($dexFile in $dexFiles) {
        [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $dexFile.FullName, $dexFile.Name, [IO.Compression.CompressionLevel]::Optimal)
    }
    # Windows aapt2 can write nested asset names with backslashes, which AssetManager
    # cannot open by their Android paths. Add the original assets using ZIP '/' names.
    $assetRoot = Join-Path $repoRoot 'assets'
    $assetFiles = @(Get-ChildItem -LiteralPath $assetRoot -File -Recurse | Sort-Object FullName)
    foreach ($assetFile in $assetFiles) {
        $entryName = 'assets/' + $assetFile.FullName.Substring($assetRoot.Length + 1).Replace('\', '/')
        [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $assetFile.FullName, $entryName, [IO.Compression.CompressionLevel]::Optimal)
    }
    $nativeRoot = Join-Path $repoRoot 'lib'
    $nativeCount = 0
    if ([IO.Directory]::Exists($nativeRoot)) {
        foreach ($nativeFile in @(Get-ChildItem -LiteralPath $nativeRoot -Filter '*.so' -File -Recurse | Sort-Object FullName)) {
            $entryName = 'lib/' + $nativeFile.FullName.Substring($nativeRoot.Length + 1).Replace('\', '/')
            [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $nativeFile.FullName, $entryName, [IO.Compression.CompressionLevel]::Optimal)
            $nativeCount++
        }
    }
    Write-BuildLog ("Packaged $($dexFiles.Count) DEX files, $($assetFiles.Count) assets and $nativeCount native libraries.")
} finally {
    $archive.Dispose()
}
$assetCheck = [IO.Compression.ZipFile]::OpenRead($unsignedApk)
try {
    foreach ($entry in $assetCheck.Entries) {
        if ($entry.FullName.Contains('\')) { throw "Invalid APK ZIP path: $($entry.FullName)" }
    }
    foreach ($assetFile in $assetFiles) {
        $entryName = 'assets/' + $assetFile.FullName.Substring($assetRoot.Length + 1).Replace('\', '/')
        if (-not $assetCheck.GetEntry($entryName)) { throw "Missing APK asset: $entryName" }
    }
    Write-BuildLog 'Verified all asset paths use Android ZIP separators.'
} finally {
    $assetCheck.Dispose()
}
Invoke-BuildTool $zipalign @('-f', '-p', '4', $unsignedApk, $alignedApk)

[void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($KeystorePath))
[void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($PasswordFile))
if ([IO.File]::Exists($KeystorePath) -and -not [IO.File]::Exists($PasswordFile)) {
    throw "Keystore exists but its password file is missing: $PasswordFile"
}
if (-not [IO.File]::Exists($PasswordFile)) {
    $passwordBytes = New-Object byte[] 32
    $random = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $random.GetBytes($passwordBytes) } finally { $random.Dispose() }
    [IO.File]::WriteAllText($PasswordFile, [Convert]::ToBase64String($passwordBytes), [Text.Encoding]::ASCII)
    Write-BuildLog ('Created a local random signing password file: ' + $PasswordFile)
}
if (-not [IO.File]::Exists($KeystorePath)) {
    Invoke-BuildTool $keytool @(
        '-genkeypair', '-keystore', $KeystorePath, '-storetype', 'PKCS12', '-alias', $KeyAlias,
        '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000',
        '-storepass:file', $PasswordFile, '-keypass:file', $PasswordFile,
        '-dname', 'CN=BP Player Local Test'
    )
}
Invoke-BuildTool $java @(
    '-jar', $apksignerJar, 'sign', '--ks', $KeystorePath, '--ks-key-alias', $KeyAlias,
    '--ks-pass', ('file:' + $PasswordFile),
    '--out', $signedApk, $alignedApk
)
Invoke-BuildTool $java @('-jar', $apksignerJar, 'verify', '--verbose', '--print-certs', $signedApk)
Invoke-BuildTool $zipalign @('-c', '-p', '4', $signedApk)
Invoke-BuildTool $aapt2 @('dump', 'badging', $signedApk)

[void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($ApkPath))
[IO.File]::Copy($signedApk, $ApkPath, $true)
$digest = (Get-FileHash -LiteralPath $ApkPath -Algorithm SHA256).Hash
[xml]$manifest = [IO.File]::ReadAllText($manifestPath)
$androidNamespace = 'http://schemas.android.com/apk/res/android'
$metadata = [ordered]@{
    apk = $ApkPath
    sha256 = $digest
    package = $manifest.manifest.GetAttribute('package')
    versionCode = $manifest.manifest.GetAttribute('versionCode', $androidNamespace)
    versionName = $manifest.manifest.GetAttribute('versionName', $androidNamespace)
    jdk = $JdkPath
    sdk = $SdkPath
    buildTools = $BuildToolsVersion
    buildDirectory = $runDir
    log = $logPath
    signingKeystore = $KeystorePath
    completedAt = (Get-Date).ToString('o')
}
[IO.File]::WriteAllText((Join-Path $runDir 'build-result.json'), ($metadata | ConvertTo-Json), $utf8)
Write-BuildLog ('APK: ' + $ApkPath)
Write-BuildLog ('SHA256: ' + $digest)
Write-BuildLog ('Build log: ' + $logPath)
