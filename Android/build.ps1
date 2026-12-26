param(
    [string]$Sdk = 'C:\Program_files\Android\SDK',
    [string]$BuildToolsVersion = '35.0.0',
    [switch]$TestOnly,
    [switch]$WithDeviceTests
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$Root = $PSScriptRoot
$Build = Join-Path $Root 'build'
$Tools = Join-Path $Sdk "build-tools\$BuildToolsVersion"
$AndroidJar = Join-Path $Sdk 'platforms\android-35\android.jar'
function Run-Tool {
    param([string]$Exe, [string[]]$Arguments)
    & $Exe @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Exe failed with exit code $LASTEXITCODE" }
}
foreach ($Tool in @('java', 'javac', 'jar', 'keytool')) {
    if (-not (Get-Command $Tool -ErrorAction SilentlyContinue)) { throw "Required JDK tool missing: $Tool" }
}
if (Test-Path -LiteralPath "$Build\tests") { Remove-Item -LiteralPath "$Build\tests" -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$Build\tests" | Out-Null
Run-Tool 'javac' @('-encoding', 'UTF-8', '-source', '8', '-target', '8', '-d', "$Build\tests",
    "$Root\src\ro\ecologic\leaf\Protocol.java", "$Root\tests\ProtocolTest.java")
Run-Tool 'java' @('-cp', "$Build\tests", 'ro.ecologic.leaf.ProtocolTest')
if ($TestOnly) { return }
foreach ($File in @($AndroidJar, "$Tools\aapt.exe", "$Tools\d8.bat", "$Tools\zipalign.exe", "$Tools\apksigner.bat")) {
    if (-not (Test-Path -LiteralPath $File)) { throw "Required Android tool missing: $File" }
}
foreach ($Folder in @('gen', 'classes', 'dex', 'generated-res\drawable-nodpi')) {
    $Output = Join-Path $Build $Folder
    if (Test-Path -LiteralPath $Output) { Remove-Item -LiteralPath $Output -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $Output | Out-Null
}

# Original two-leaf artwork, rendered to PNG for Android 4.1 (no vector drawable support).
Add-Type -AssemblyName System.Drawing
$Bitmap = New-Object System.Drawing.Bitmap 192, 192
$Graphics = [System.Drawing.Graphics]::FromImage($Bitmap)
$Graphics.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
$Graphics.Clear([System.Drawing.Color]::FromArgb(24, 87, 65))
$Light = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(166, 218, 112))
$Dark = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(78, 177, 108))
$Vein = New-Object System.Drawing.Pen ([System.Drawing.Color]::FromArgb(232, 247, 215)), 4
$Stem = New-Object System.Drawing.Pen ([System.Drawing.Color]::FromArgb(232, 247, 215)), 7
$Left = New-Object System.Drawing.Drawing2D.GraphicsPath
$Right = New-Object System.Drawing.Drawing2D.GraphicsPath
try {
    $Left.AddBezier(96, 129, 25, 136, 28, 67, 33, 39)
    $Left.AddBezier(33, 39, 93, 47, 109, 77, 96, 129)
    $Right.AddBezier(99, 110, 82, 60, 124, 26, 163, 30)
    $Right.AddBezier(163, 30, 169, 80, 146, 117, 99, 110)
    $Graphics.FillPath($Dark, $Left)
    $Graphics.FillPath($Light, $Right)
    $Graphics.DrawBezier($Stem, 91, 159, 93, 125, 103, 99, 128, 69)
    $Graphics.DrawLine($Vein, 95, 128, 53, 65)
    $Bitmap.Save("$Build\generated-res\drawable-nodpi\ic_leaf.png", [System.Drawing.Imaging.ImageFormat]::Png)
} finally {
    $Left.Dispose(); $Right.Dispose(); $Light.Dispose(); $Dark.Dispose()
    $Vein.Dispose(); $Stem.Dispose(); $Graphics.Dispose(); $Bitmap.Dispose()
}

Run-Tool "$Tools\aapt.exe" @('package', '-f', '--auto-add-overlay', '-M', "$Root\AndroidManifest.xml",
    '-S', "$Root\res", '-S', "$Build\generated-res", '-I', $AndroidJar,
    '-J', "$Build\gen", '-F', "$Build\unsigned.apk")
$Sources = @(Get-ChildItem "$Root\src", "$Build\gen" -Recurse -Filter '*.java' |
    ForEach-Object { '"' + $_.FullName.Replace('\', '\\') + '"' })
$Sources | Set-Content "$Build\sources.txt" -Encoding ASCII
Run-Tool 'javac' @('-encoding', 'UTF-8', '-source', '8', '-target', '8', '-bootclasspath', $AndroidJar,
    '-d', "$Build\classes", "@$Build\sources.txt")
Run-Tool 'jar' @('cf', "$Build\classes.jar", '-C', "$Build\classes", '.')
Run-Tool "$Tools\d8.bat" @('--min-api', '16', '--lib', $AndroidJar, '--output', "$Build\dex", "$Build\classes.jar")
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$Archive = [System.IO.Compression.ZipFile]::Open("$Build\unsigned.apk", [System.IO.Compression.ZipArchiveMode]::Update)
try {
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($Archive, "$Build\dex\classes.dex", 'classes.dex') | Out-Null
} finally { $Archive.Dispose() }
Run-Tool "$Tools\zipalign.exe" @('-f', '4', "$Build\unsigned.apk", "$Build\aligned.apk")
$Keystore = Join-Path $env:USERPROFILE '.android\debug.keystore'
if (-not (Test-Path -LiteralPath $Keystore)) {
    New-Item -ItemType Directory -Force -Path (Split-Path $Keystore -Parent) | Out-Null
    Run-Tool 'keytool' @('-genkeypair', '-keystore', $Keystore, '-storepass', 'android',
        '-keypass', 'android', '-alias', 'androiddebugkey', '-dname', 'CN=Android Debug,O=Android,C=US',
        '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000')
}
$Apk = "$Build\EcoLogic-Leaf-debug.apk"
Run-Tool "$Tools\apksigner.bat" @('sign', '--ks', $Keystore, '--ks-key-alias', 'androiddebugkey',
    '--ks-pass', 'pass:android', '--key-pass', 'pass:android', '--min-sdk-version', '16', '--out', $Apk, "$Build\aligned.apk")
Run-Tool "$Tools\apksigner.bat" @('verify', '--verbose', '--min-sdk-version', '16', $Apk)
Write-Host "Built: $Apk"
if ($WithDeviceTests) {
    foreach ($Folder in @('device-tests\classes', 'device-tests\dex')) {
        $Output = Join-Path $Build $Folder
        if (Test-Path -LiteralPath $Output) { Remove-Item -LiteralPath $Output -Recurse -Force }
        New-Item -ItemType Directory -Force -Path $Output | Out-Null
    }
    $TestBuild = "$Build\device-tests"
    Run-Tool "$Tools\aapt.exe" @('package', '-f', '-M', "$Root\tests\AndroidManifest.xml",
        '-I', $AndroidJar, '-F', "$TestBuild\unsigned.apk")
    Run-Tool 'javac' @('-encoding', 'UTF-8', '-source', '8', '-target', '8', '-bootclasspath', $AndroidJar,
        '-cp', "$Build\classes", '-d', "$TestBuild\classes", "$Root\tests\DeviceTests.java")
    Run-Tool 'jar' @('cf', "$TestBuild\classes.jar", '-C', "$TestBuild\classes", '.')
    Run-Tool "$Tools\d8.bat" @('--min-api', '16', '--lib', $AndroidJar, '--classpath', "$Build\classes.jar",
        '--output', "$TestBuild\dex", "$TestBuild\classes.jar")
    $Archive = [System.IO.Compression.ZipFile]::Open("$TestBuild\unsigned.apk", [System.IO.Compression.ZipArchiveMode]::Update)
    try {
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($Archive, "$TestBuild\dex\classes.dex", 'classes.dex') | Out-Null
    } finally { $Archive.Dispose() }
    Run-Tool "$Tools\zipalign.exe" @('-f', '4', "$TestBuild\unsigned.apk", "$TestBuild\aligned.apk")
    Run-Tool "$Tools\apksigner.bat" @('sign', '--ks', $Keystore, '--ks-key-alias', 'androiddebugkey',
        '--ks-pass', 'pass:android', '--key-pass', 'pass:android', '--min-sdk-version', '16',
        '--out', "$Build\EcoLogic-Leaf-tests.apk", "$TestBuild\aligned.apk")
    Write-Host "Built: $Build\EcoLogic-Leaf-tests.apk"
}
