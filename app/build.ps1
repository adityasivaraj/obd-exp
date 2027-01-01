# Builds the Drive Assist app (app/build/drive-assist.apk) without Gradle, using the Android SDK and the
# JDK that comes with Android Studio. Run from anywhere in PowerShell:
#     powershell -ExecutionPolicy Bypass -File app\build.ps1            build only
#     powershell -ExecutionPolicy Bypass -File app\build.ps1 -Install   build, then install on the phone over adb
param([switch]$Install)
$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$bt = Get-ChildItem (Join-Path $sdk "build-tools") | Sort-Object { [version]($_.Name -replace '[^0-9.]', '') } | Select-Object -Last 1
$plat = Get-ChildItem (Join-Path $sdk "platforms") -Filter "android-*" | Sort-Object Name | Select-Object -Last 1
if (-not $bt -or -not $plat) { throw "Android SDK build-tools/platform not found under $sdk" }
if (-not $env:JAVA_HOME) {
    foreach ($j in @("C:\Program Files\Android\Android Studio\jbr", "C:\Program Files\Android\Android Studio\jre")) {
        if (Test-Path "$j\bin\javac.exe") { $env:JAVA_HOME = $j; break }
    }
}
if (-not $env:JAVA_HOME) { throw "No JDK found. Install Android Studio or set JAVA_HOME." }
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
$androidJar = Join-Path $plat.FullName "android.jar"
$tools = $bt.FullName
$out = Join-Path $here "build"

function Run($exe, [string[]]$a) {
    & $exe @a
    if ($LASTEXITCODE -ne 0) { throw "$([IO.Path]::GetFileName($exe)) failed (exit $LASTEXITCODE)" }
}

Write-Host "Build tools $($bt.Name), platform $($plat.Name), JDK $env:JAVA_HOME"
if (Test-Path $out) { Remove-Item -Recurse -Force $out }
New-Item -ItemType Directory -Force "$out\gen", "$out\classes", "$out\dex" | Out-Null

# version code: minutes since 2026-01-01, so every build installs over the previous one
$code = [int](((Get-Date).ToUniversalTime() - [datetime]'2026-01-01').TotalMinutes)
$name = "1.0." + (Get-Date -Format "yyMMdd.HHmm")

Write-Host "== resources"
Run "$tools\aapt2.exe" @("compile", "--dir", "$here\res", "-o", "$out\res.zip")
Run "$tools\aapt2.exe" @("link", "-o", "$out\unsigned.apk", "-I", $androidJar, "--manifest", "$here\AndroidManifest.xml",
    "-A", "$here\assets", "--java", "$out\gen", "--min-sdk-version", "26", "--target-sdk-version", "36",
    "--version-code", "$code", "--version-name", $name, "--debug-mode", "$out\res.zip")

Write-Host "== java"
$src = @(Get-ChildItem -Recurse "$here\src", "$out\gen" -Filter *.java | ForEach-Object { $_.FullName })
$prev = $ErrorActionPreference; $ErrorActionPreference = "Continue"   # javac prints warnings on stderr
& "$env:JAVA_HOME\bin\javac.exe" -nowarn -Xlint:-options -encoding UTF-8 -source 8 -target 8 `
    -bootclasspath "$androidJar;$tools\core-lambda-stubs.jar" -d "$out\classes" @src 2>&1 | ForEach-Object { "$_" }
$rc = $LASTEXITCODE; $ErrorActionPreference = $prev
if ($rc -ne 0) { throw "javac failed" }

Write-Host "== dex"
$classes = @(Get-ChildItem -Recurse "$out\classes" -Filter *.class | ForEach-Object { $_.FullName })
Run "$tools\d8.bat" (@("--release", "--min-api", "26", "--lib", $androidJar, "--output", "$out\dex") + $classes)

Write-Host "== package and sign"
Push-Location "$out\dex"
try { Run "$tools\aapt.exe" @("add", "$out\unsigned.apk", "classes.dex") | Out-Null } finally { Pop-Location }
# aapt2 on Windows stores files in asset subfolders as "assets/dir\file", which the app can't load.
# Keep assets in one folder; stop here if a subfolder sneaks back in.
$bad = & "$tools\aapt.exe" list "$out\unsigned.apk" | Where-Object { $_ -like "*\*" }
if ($bad) { throw "APK paths with a backslash (put assets in app/assets itself, not a subfolder): $bad" }
Run "$tools\zipalign.exe" @("-p", "-f", "4", "$out\unsigned.apk", "$out\aligned.apk")
$ks = Join-Path $env:USERPROFILE ".android\debug.keystore"
if (-not (Test-Path $ks)) {
    Run "$env:JAVA_HOME\bin\keytool.exe" @("-genkeypair", "-keystore", $ks, "-storepass", "android", "-keypass", "android",
        "-alias", "androiddebugkey", "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000", "-dname", "CN=Android Debug,O=Android,C=US")
}
$apk = "$out\drive-assist.apk"
Run "$tools\apksigner.bat" @("sign", "--ks", $ks, "--ks-pass", "pass:android", "--key-pass", "pass:android",
    "--ks-key-alias", "androiddebugkey", "--out", $apk, "$out\aligned.apk")
Write-Host "Built $apk (version $name)"

if ($Install) {
    $adb = Join-Path $sdk "platform-tools\adb.exe"
    Run $adb @("install", "-r", $apk)
    Run $adb @("shell", "am", "start", "-n", "dev.obdexp.drive/.MainActivity")
}
