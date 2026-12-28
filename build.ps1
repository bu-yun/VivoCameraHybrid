[CmdletBinding()]
param(
    [string]$Jdk = $env:JAVA_HOME,
    [string]$AndroidSdk = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }),
    [string]$Keystore = (Join-Path $PSScriptRoot 'debug.keystore'),
    [string]$KeyAlias = 'debug',
    [string]$StorePass = 'android'
)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot

if (-not $Jdk -or -not (Test-Path (Join-Path $Jdk 'bin\javac.exe'))) {
    throw "找不到 JDK 21。请设置 JAVA_HOME，或传入 -Jdk 'C:\path\to\jdk-21'。"
}
if (-not (Test-Path (Join-Path $AndroidSdk 'build-tools'))) {
    throw "找不到 Android SDK。请设置 ANDROID_HOME，或传入 -AndroidSdk 'C:\path\to\Android\Sdk'。"
}

$btDir = Get-ChildItem (Join-Path $AndroidSdk 'build-tools') -Directory |
    Where-Object { $_.Name -match '^\d+(\.\d+)+$' } |
    Sort-Object { [version]$_.Name } -Descending |
    Select-Object -First 1
$platformDir = Get-ChildItem (Join-Path $AndroidSdk 'platforms') -Directory |
    Where-Object { Test-Path (Join-Path $_.FullName 'android.jar') } |
    Sort-Object { if ($_.Name -match '^android-(\d+)$') { [int]$Matches[1] } else { 0 } } -Descending |
    Select-Object -First 1

if (-not $btDir) { throw '未找到 Android SDK build-tools。' }
if (-not $platformDir) { throw '未找到 Android SDK platform（需要 platforms\android-xx\android.jar）。' }

$androidJar = Join-Path $platformDir.FullName 'android.jar'
$apiLevel = if ($platformDir.Name -match '^android-(\d+)$') { [int]$Matches[1] } else { 36 }
$env:JAVA_HOME = $Jdk
$env:Path = "$(Join-Path $Jdk 'bin');$($btDir.FullName);$env:Path"

Write-Host "JDK: $Jdk"
Write-Host "Build tools: $($btDir.FullName)"
Write-Host "Platform: $($platformDir.Name)"

$build = Join-Path $root 'build'
if (Test-Path $build) { Remove-Item $build -Recurse -Force }
New-Item -ItemType Directory -Force (Join-Path $build 'stubclasses'), (Join-Path $build 'classes'), (Join-Path $build 'dex') | Out-Null

$stubFiles = @(Get-ChildItem (Join-Path $root 'stubs') -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$srcFiles = @(Get-ChildItem (Join-Path $root 'src') -Recurse -Filter *.java | ForEach-Object { $_.FullName })

Write-Host '== compile stubs =='
& (Join-Path $Jdk 'bin\javac.exe') -encoding UTF-8 -source 8 -target 8 -Xlint:-options -classpath $androidJar -d (Join-Path $build 'stubclasses') @stubFiles
if ($LASTEXITCODE -ne 0) { throw 'stub javac failed' }

Write-Host '== compile module =='
& (Join-Path $Jdk 'bin\javac.exe') -encoding UTF-8 -source 8 -target 8 -Xlint:-options -classpath "$androidJar;$(Join-Path $build 'stubclasses')" -d (Join-Path $build 'classes') @srcFiles
if ($LASTEXITCODE -ne 0) { throw 'module javac failed' }

Write-Host '== d8 =='
$classFiles = @(Get-ChildItem (Join-Path $build 'classes') -Recurse -Filter *.class | ForEach-Object { $_.FullName })
& (Join-Path $btDir.FullName 'd8.bat') --min-api 29 --lib $androidJar --output (Join-Path $build 'dex') @classFiles
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }

Write-Host '== aapt2 link =='
& (Join-Path $btDir.FullName 'aapt2.exe') link -o (Join-Path $build 'base.apk') -I $androidJar --manifest (Join-Path $root 'AndroidManifest.xml') --min-sdk-version 29 --target-sdk-version $apiLevel -A (Join-Path $root 'assets')
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

Write-Host '== add dex =='
Push-Location $build
try {
    & (Join-Path $Jdk 'bin\jar.exe') --update --file (Join-Path $build 'base.apk') -C (Join-Path $build 'dex') classes.dex
    if ($LASTEXITCODE -ne 0) { throw 'jar update failed' }
} finally {
    Pop-Location
}

Write-Host '== zipalign =='
& (Join-Path $btDir.FullName 'zipalign.exe') -f -p 4 (Join-Path $build 'base.apk') (Join-Path $build 'aligned.apk')
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed' }

Write-Host '== keystore =='
if (-not (Test-Path $Keystore)) {
    & (Join-Path $Jdk 'bin\keytool.exe') -genkeypair -keystore $Keystore -alias $KeyAlias -storepass $StorePass -keypass $StorePass -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=VivoCameraHybrid Debug,O=Local,C=CN' -noprompt | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'keytool failed' }
}

Write-Host '== sign =='
$outApk = Join-Path $build 'VivoCameraHybrid.apk'
& (Join-Path $btDir.FullName 'apksigner.bat') sign --ks $Keystore --ks-pass "pass:$StorePass" --key-pass "pass:$StorePass" --out $outApk (Join-Path $build 'aligned.apk')
if ($LASTEXITCODE -ne 0) { throw 'apksigner sign failed' }

Write-Host '== verify =='
& (Join-Path $btDir.FullName 'apksigner.bat') verify --verbose --print-certs $outApk
if ($LASTEXITCODE -ne 0) { throw 'apksigner verify failed' }

Get-Item $outApk | Select-Object FullName, Length
