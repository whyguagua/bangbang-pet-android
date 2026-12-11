# =====================================================================
# 邦邦桌宠 · 安卓构建脚本 (v3.5, 2026-11-14)
#
# 用法:
#   powershell -NoProfile -ExecutionPolicy Bypass -File D:\why\10\邦邦桌宠-安卓\build.ps1
#   powershell -NoProfile -ExecutionPolicy Bypass -File ...\build.ps1 -Install   (顺带 adb install)
#
# 为什么要有 $Stage：aapt2 2.19 打不开含中文的目录
#   (D:\why\10\邦邦桌宠-安卓 会报 "failed to open directory"),
#   所以源码留在中文工程目录，构建时整体复制到纯 ASCII 的暂存目录再编译。
#
# 流水线: 复制到暂存 -> aapt2 compile -> aapt2 link(含 assets/manifest)
#         -> javac -> d8 -> jar 打包 classes.dex -> zipalign -> apksigner
#
# 依赖（都在本机）:
#   JDK 17       D:\why\10\安卓开发\jdk17
#   Android SDK  D:\why\10\AndroidSdk   (build-tools 34.0.0 / platforms android-34)
# =====================================================================
param(
    [switch]$Install,
    [string]$Dest = 'D:\why\7\邦邦桌宠发布\apk\邦邦桌宠-v3.37.apk'
)

$ErrorActionPreference = 'Stop'

$Root    = Split-Path -Parent $MyInvocation.MyCommand.Path
$Stage   = 'D:\why\10\bpp-build'
$Sdk     = 'D:\why\10\AndroidSdk'
$Bt      = Join-Path $Sdk 'build-tools\34.0.0'
$Jar     = Join-Path $Sdk 'platforms\android-34\android.jar'
$Jdk     = 'D:\why\10\安卓开发\jdk17'
$Out     = Join-Path $Stage 'build'
$ApkName = 'bangbangpet-v3.37.apk'

$Aapt2     = Join-Path $Bt 'aapt2.exe'
$D8        = Join-Path $Bt 'd8.bat'
$ZipAlign  = Join-Path $Bt 'zipalign.exe'
$ApkSigner = Join-Path $Bt 'apksigner.bat'
$Javac     = Join-Path $Jdk 'bin\javac.exe'
$JarTool   = Join-Path $Jdk 'bin\jar.exe'
$KeyTool   = Join-Path $Jdk 'bin\keytool.exe'

foreach ($p in @($Aapt2, $D8, $ZipAlign, $ApkSigner, $Javac, $JarTool, $KeyTool, $Jar)) {
    if (-not (Test-Path $p)) { throw "missing tool: $p" }
}

# d8.bat / apksigner.bat 需要 JAVA_HOME
$env:JAVA_HOME = $Jdk
$env:PATH = "$Jdk\bin;$env:PATH"

Write-Host '[0/7] stage sources to ASCII path'
if (Test-Path $Stage) { Remove-Item $Stage -Recurse -Force }
New-Item -ItemType Directory $Stage -Force | Out-Null
Copy-Item (Join-Path $Root 'src')     $Stage -Recurse -Force
Copy-Item (Join-Path $Root 'res')     $Stage -Recurse -Force
Copy-Item (Join-Path $Root 'assets')  $Stage -Recurse -Force
Copy-Item (Join-Path $Root 'AndroidManifest.xml') $Stage -Force
foreach ($d in @('gen', 'classes', 'dex')) {
    New-Item -ItemType Directory (Join-Path $Out $d) -Force | Out-Null
}

Write-Host '[1/7] aapt2 compile resources'
$resZip = Join-Path $Out 'res.zip'
& $Aapt2 compile --dir (Join-Path $Stage 'res') -o $resZip
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }

Write-Host '[2/7] aapt2 link'
$unsigned = Join-Path $Out 'app-unsigned.apk'
& $Aapt2 link -o $unsigned -I $Jar --manifest (Join-Path $Stage 'AndroidManifest.xml') `
    --java (Join-Path $Out 'gen') `
    --min-sdk-version 26 --target-sdk-version 34 --auto-add-overlay $resZip
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

Write-Host '[3/7] javac'
$srcFiles = @()
$srcFiles += Get-ChildItem (Join-Path $Stage 'src') -Recurse -Filter *.java | ForEach-Object { $_.FullName }
$srcFiles += Get-ChildItem (Join-Path $Out 'gen') -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& $Javac -encoding UTF-8 -nowarn -source 11 -target 11 -classpath $Jar `
    -d (Join-Path $Out 'classes') $srcFiles
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }

Write-Host '[4/7] d8'
$classFiles = Get-ChildItem (Join-Path $Out 'classes') -Recurse -Filter *.class | ForEach-Object { $_.FullName }
& $D8 --release --min-api 26 --lib $Jar --output (Join-Path $Out 'dex') $classFiles
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }

Write-Host '[5/7] package classes.dex + assets'
Add-Type -AssemblyName System.IO.Compression.FileSystem
Add-Type -AssemblyName System.IO.Compression
$stageAssets = (Join-Path $Stage 'assets')
$zip = [System.IO.Compression.ZipFile]::Open($unsigned, [System.IO.Compression.ZipArchiveMode]::Update)
try {
    # classes.dex（根目录）
    $dexPath = Join-Path (Join-Path $Out 'dex') 'classes.dex'
    [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
        $zip, $dexPath, 'classes.dex', [System.IO.Compression.CompressionLevel]::Optimal)
    # assets/**，路径一律用正斜杠（AssetManager 只认 '/'）
    Get-ChildItem $stageAssets -Recurse -File | ForEach-Object {
        $rel = $_.FullName.Substring($Stage.Length + 1).Replace('\', '/')
        [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
            $zip, $_.FullName, $rel, [System.IO.Compression.CompressionLevel]::Optimal)
    }
} finally {
    $zip.Dispose()
}

Write-Host '[6/7] zipalign'
$aligned = Join-Path $Out 'app-aligned.apk'
& $ZipAlign -f 4 $unsigned $aligned
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed' }

Write-Host '[7/7] apksigner'
$ks = Join-Path $Root 'pet.keystore'   # 证书放源码目录：暂存目录每次构建都会被清空，证书必须稳定，否则每次重打包签名都变
if (-not (Test-Path $ks)) {
    & $KeyTool -genkeypair -keystore $ks -storepass android -keypass android `
        -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 `
        -dname 'CN=Android Debug,O=Android,C=US'
    if ($LASTEXITCODE -ne 0) { throw 'keytool failed' }
}
$final = Join-Path $Out $ApkName
if (Test-Path $final) { Remove-Item $final -Force }
# 必须显式要求 v1+v2+v3：默认按 min-sdk 推断，min 31 时只打 v3，
# 而不少国产 ROM 的安装器/第三方安装器（MT管理器等）仍按 v2 校验，会报「解析包错误 / 应用未安装」
& $ApkSigner sign --ks $ks --ks-pass pass:android --key-pass pass:android `
    --ks-key-alias androiddebugkey --min-sdk-version 21 `
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true `
    --out $final $aligned
if ($LASTEXITCODE -ne 0) { throw 'apksigner failed' }
& $ApkSigner verify $final
if ($LASTEXITCODE -ne 0) { throw 'apksigner verify failed' }

$len = (Get-Item $final).Length
Write-Host ("OK  {0}  {1:N0} bytes" -f $final, $len)

if ($Dest) {
    Copy-Item $final $Dest -Force
    Write-Host ("COPIED -> {0}  {1:N0} bytes" -f $Dest, (Get-Item $Dest).Length)
}

if ($Install) {
    $Adb = Join-Path $Sdk 'platform-tools\adb.exe'
    & $Adb install -r $final
}
