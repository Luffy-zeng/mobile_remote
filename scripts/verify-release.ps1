#requires -Version 7.2
param([string]$BuildTools)
$ErrorActionPreference='Stop'
Push-Location (Split-Path $PSScriptRoot -Parent)
try {
    $v=([xml](Get-Content windows/MyRemote.csproj -Raw)).Project.PropertyGroup.Version
    $out="dist/v$v"
    if($v -notmatch '^\d+\.\d+\.\d+$'){throw 'Invalid product version'}
    $manifest=([xml](Get-Content android/AndroidManifest.xml -Raw)).manifest
    $cargo=(Get-Content internet/Cargo.toml -Raw)
    $lock=Get-Content internet/Cargo.lock -Raw
    if($manifest.versionName -ne $v -or $manifest.versionCode -notmatch '^[1-9]\d*$' -or
       $cargo -notmatch ('(?m)^version = "'+[regex]::Escape($v)+'"') -or
       $lock -notmatch ('name = "mrnet"\s+version = "'+[regex]::Escape($v)+'"')){
        throw 'Windows, Android and Rust versions must match'
    }
    if((Get-Item $out/MyRemote.exe).VersionInfo.ProductVersion.Split('+')[0] -ne $v){throw 'EXE version mismatch'}
    if(!$BuildTools){
        $BuildTools=if(Test-Path .tools/android-15/aapt2.exe){'.tools/android-15'}else{"$env:ANDROID_HOME/build-tools/35.0.0"}
    }
    $badging=& "$BuildTools/aapt2.exe" dump badging $out/MyRemote.apk
    if($LASTEXITCODE -or !$badging[0].Contains("name='cn.myremote' versionCode='$($manifest.versionCode)' versionName='$v'")){throw 'APK metadata mismatch'}
    foreach($abi in 'arm64-v8a','armeabi-v7a','x86_64'){
        if(!($badging -like "native-code:*'$abi'*")){throw "Missing Android ABI $abi"}
    }
    $sign=java -jar "$BuildTools/lib/apksigner.jar" verify --verbose --print-certs $out/MyRemote.apk
    if($LASTEXITCODE -or !($sign -like '*v2 scheme*: true') -or !($sign -like '*v3 scheme*: true')){throw 'APK signature failed'}
    $fingerprint='bc8cec03af690fbf886d4d7eea8fcb00b53976605d879e60562afa883f2646a0'
    if(!($sign -like "Signer #1 certificate SHA-256 digest: $fingerprint")){throw 'APK not signed with the project release key'}
    $expected='MyRemote.exe','MyRemote.apk','MyRemote-Relay.zip','MyRemote-Guide.html','ThirdPartyNotices.txt'
    $readme=Get-Content README.md -Raw
    foreach($file in ($expected+'SHA256SUMS')){
        if(!$readme.Contains("https://github.com/Luffy-zeng/mobile_remote/releases/download/v$v/$file")){throw "Missing v$v download for $file"}
    }
    $rows=Get-Content $out/SHA256SUMS
    if($rows.Count -ne $expected.Count){throw 'Incorrect checksum inventory'}
    foreach($file in $expected){
        $hash=(Get-FileHash -LiteralPath "$out/$file" -Algorithm SHA256).Hash.ToLowerInvariant()
        if($rows -cnotcontains "$hash  $file"){throw "Incorrect hash for $file"}
    }
    $guide=Get-Content $out/MyRemote-Guide.html -Raw
    if(!$guide.Contains("v$v") -or $guide -notmatch 'src="data:image/png;base64,' -or
        $guide -match 'src="(?!data:image/)|href="(?!https?://|#)|<script\b'){throw 'Check offline manual links and images'}
    $zip=[IO.Compression.ZipFile]::OpenRead("$pwd/$out/MyRemote-Relay.zip")
    try {
        if($zip.Entries.Count -ne 3){throw 'Unexpected archive content'}
        foreach($source in 'relay/relay.mjs','relay/wake-bridge.mjs','docs/部署.md'){
            $stream=$zip.GetEntry((Split-Path $source -Leaf)).Open()
            try {if((Get-FileHash -InputStream $stream).Hash -ne (Get-FileHash $source).Hash){throw "Archive mismatch $source"}}
            finally {$stream.Dispose()}
        }
    } finally {$zip.Dispose()}
    "PASS v$v • Android $($manifest.versionCode) • APK signature, 3 ABIs, EXE version, relay, offline guide, downloads and SHA-256"
} finally { Pop-Location }
