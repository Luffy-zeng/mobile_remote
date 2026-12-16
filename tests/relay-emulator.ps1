# Test variant uses the release classes.dex and a one-run CA in a separate app ID.
# No changes are made to the phone or Windows system trust stores.
param([Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,[switch]$Measure,[ValidateRange(0,150)][int]$WaitSeconds=0)
$ErrorActionPreference='Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
$tools="$pwd\.tools\android-15"
$jar="$pwd\.tools\android-35\android.jar"
if(!(Test-Path $jar)){$jar="$env:ANDROID_HOME\platforms\android-35\android.jar"}
if(!(Test-Path $tools)){$tools="$env:ANDROID_HOME\build-tools\35.0.0"}
if((adb -s $Serial shell pm list packages cn.myremote.testrelay) -match 'package:cn.myremote.testrelay'){
    throw 'Test package already exists'
}
$dir="$pwd\.work\test-relay-$([guid]::NewGuid().ToString('N'))"
New-Item -ItemType Directory -Path "$dir\res\xml","$dir\res\raw" -Force|Out-Null
if(Test-Path .work/personal.crt){throw 'Previous relay test fixture still present'}
$installed=$false
$server=$null
try {
    $env:TLS_CERT="$pwd\.work\personal.crt"
    $env:TLS_KEY="$dir\local.key"
    $env:PORT='0'
    $env:BIND='127.0.0.1'
    $env:RELAY_KEY=[System.Convert]::ToHexString([System.Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
    $env:MR_TEST_ACCESS=$env:RELAY_KEY
    openssl req -x509 -newkey rsa:2048 -nodes -keyout $env:TLS_KEY -out $env:TLS_CERT -days 1 -subj '/CN=localhost' -addext 'subjectAltName=DNS:localhost,IP:127.0.0.1,IP:10.0.2.2' -addext 'basicConstraints=critical,CA:TRUE' 2> "$dir\openssl.log"
    if($LASTEXITCODE){throw 'Could not generate test certificate'}
    Copy-Item $env:TLS_CERT "$dir\res\raw\testca.crt"
    '<network-security-config><base-config cleartextTrafficPermitted="false"><trust-anchors><certificates src="@raw/testca"/></trust-anchors></base-config></network-security-config>' | Set-Content "$dir\res\xml\trust.xml" -Encoding utf8
    (Get-Content android/AndroidManifest.xml -Raw).Replace('<application ','<application android:networkSecurityConfig="@xml/trust" ').Replace('android:name=".','android:name="cn.myremote.') | Set-Content "$dir\AndroidManifest.xml" -Encoding utf8
    & "$tools\aapt2.exe" compile --dir android/res -o "$dir\base.zip"
    & "$tools\aapt2.exe" compile --dir "$dir\res" -o "$dir\extra.zip"
    & "$tools\aapt2.exe" link -I $jar --manifest "$dir\AndroidManifest.xml" --rename-manifest-package cn.myremote.testrelay -o "$dir\app.apk" "$dir\base.zip" "$dir\extra.zip"
    if($LASTEXITCODE){throw 'Test resource compilation failed'}
    $version=([xml](Get-Content windows/MyRemote.csproj -Raw)).Project.PropertyGroup.Version
    $zip=[System.IO.Compression.ZipFile]::OpenRead("$pwd\dist\v$version\MyRemote.apk")
    try {[System.IO.Compression.ZipFileExtensions]::ExtractToFile($zip.GetEntry('classes.dex'),"$dir\classes.dex")}
    finally {$zip.Dispose()}
    jar uf "$dir\app.apk" -C $dir classes.dex
    $env:MR_SIGNING_PASSWORD=Get-Content -LiteralPath .tools/local-signing.dpapi | ConvertTo-SecureString | ConvertFrom-SecureString -AsPlainText
    java -jar "$tools\lib\apksigner.jar" sign --ks .tools/local-signing.p12 --ks-pass env:MR_SIGNING_PASSWORD "$dir\app.apk"
    if($LASTEXITCODE){throw 'Test APK signing failed'}
    Remove-Item Env:MR_SIGNING_PASSWORD
    adb -s $Serial install "$dir\app.apk"
    if($LASTEXITCODE){throw 'Test APK installation failed'}
    $installed=$true
    $server=Start-Process -WindowStyle Hidden -PassThru -FilePath (Get-Command node).Source -ArgumentList 'relay/relay.mjs' -RedirectStandardOutput "$dir\node.log" -RedirectStandardError "$dir\node.err"
    for($i=0;$i -lt 50;$i++){
        if ((Get-Content "$dir\node.log" -Raw) -match 'ready on port (\d+)') {break}
        Start-Sleep -Milliseconds 100
    }
    if($server.HasExited -or !$Matches[1]){ throw 'Relay did not start' }
    & ./tests/cold-start.ps1 -Serial $Serial -RelayPort ([int]$Matches[1]) -Measure:$Measure -WaitSeconds $WaitSeconds
} finally {
    if($server -and !$server.HasExited){$server.Kill();$server.WaitForExit()}
    if($installed){adb -s $Serial uninstall cn.myremote.testrelay}
    Remove-Item -LiteralPath "$dir\local.key",".work\personal.crt" -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath Env:MR_SIGNING_PASSWORD,Env:RELAY_KEY,Env:MR_TEST_ACCESS,Env:TLS_CERT,Env:TLS_KEY,Env:PORT,Env:BIND -ErrorAction SilentlyContinue
}
