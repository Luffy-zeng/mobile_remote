param([Parameter(Mandatory)][string]$Serial,[switch]$ResetDemo,[switch]$Cellular)
$ErrorActionPreference='Stop'
if(($ResetDemo -or $Cellular) -and $Serial -notmatch '^emulator-[0-9]+$'){throw 'Use only with a disposable emulator'}
Set-Location (Split-Path (Split-Path $PSScriptRoot -Parent) -Parent)
$tools = "$pwd\.tools\android-15"
$jar = "$pwd\.tools\android-35\android.jar"
if (!(Test-Path $jar)) {$jar = "$env:ANDROID_HOME\platforms\android-35\android.jar"}
if (!(Test-Path $tools)) {$tools = "$env:ANDROID_HOME\build-tools\35.0.0"}
$folder = "$pwd\.work\gestures"
New-Item -ItemType Directory -Path "$folder\classes" -Force | Out-Null
& "$tools\aapt2.exe" link -I $jar --manifest tests\gestures\AndroidManifest.xml -o "$folder\test.apk"
javac --release 8 -encoding UTF-8 -Xlint:-options -cp $jar -d "$folder\classes" tests\gestures\GestureTest.java android\src\cn\myremote\Touch.java android\src\cn\myremote\Channel.java android\src\cn\myremote\Wake.java android\src\cn\myremote\PersonalPassword.java android\src\cn\myremote\PersonalIdentity.java android\src\cn\myremote\DirectPath.java android\src\cn\myremote\CellularRoute.java android\src\cn\myremote\ReturnPath.java
if($LASTEXITCODE){throw 'Gesture test compilation failed'}
jar cf "$folder\test.jar" -C "$folder\classes" .
java -cp "$tools\lib\d8.jar" com.android.tools.r8.D8 --min-api 26 --lib $jar --output $folder "$folder\test.jar"
jar uf "$folder\test.apk" -C $folder classes.dex
try {
    $env:MR_SIGNING_PASSWORD = Get-Content -LiteralPath .tools\local-signing.dpapi | ConvertTo-SecureString | ConvertFrom-SecureString -AsPlainText
    java -jar "$tools\lib\apksigner.jar" sign --ks .tools\local-signing.p12 --ks-pass env:MR_SIGNING_PASSWORD "$folder\test.apk"
} finally {
    Remove-Item -LiteralPath Env:MR_SIGNING_PASSWORD -ErrorAction SilentlyContinue
}
if ($LASTEXITCODE) {throw 'Build the app first'}
adb -s $Serial install -r "$folder\test.apk"
if ($LASTEXITCODE) {throw 'Test APK install failed'}
try {
    $mode=if($ResetDemo){'true'}else{'false'}
    $mobile=if($Cellular){'true'}else{'false'}
    $response=adb -s $Serial shell am instrument -w -e resetDemo $mode -e cellular $mobile cn.myremote.tests/cn.myremote.GestureTest
    Write-Output $response
    if (!($response -match 'result=PASS')) { throw 'Gesture test failed' }
} finally {adb -s $Serial uninstall cn.myremote.tests}
