param([switch]$AndroidOnly,[switch]$WindowsOnly,[string]$Platform,[string]$BuildTools)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
function Invoke-BuildTool([string]$Exe, [string[]]$Arguments) {
    & $Exe @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Exe failed ($LASTEXITCODE)" }
}
if ($WindowsOnly -and $AndroidOnly) {throw 'Choose one platform or omit both switches.'}
$v=([xml](Get-Content windows/MyRemote.csproj -Raw)).Project.PropertyGroup.Version
$out=Join-Path $PSScriptRoot "dist/v$v"
New-Item -ItemType Directory -Path $out,.work,.tools -Force | Out-Null
& ./internet/build.ps1 -WindowsOnly:$WindowsOnly -AndroidOnly:$AndroidOnly
if (!$AndroidOnly) {
    Invoke-BuildTool dotnet @('publish','windows','-c','Release','-o',$out,'-p:DebugType=None')
}
if (!$WindowsOnly) {
    if (!$Platform) {
        $Platform = "$env:ANDROID_HOME\platforms\android-35\android.jar"
        if (Test-Path .tools\android-35\android.jar) { $Platform = "$PSScriptRoot\.tools\android-35\android.jar" }
    }
    if (!$BuildTools) {
        $BuildTools = "$env:ANDROID_HOME\build-tools\35.0.0"
        if (Test-Path .tools\android-15\aapt2.exe) { $BuildTools = "$PSScriptRoot\.tools\android-15" }
    }
    if (!(Test-Path -LiteralPath $Platform) -or !(Test-Path "$BuildTools\aapt2.exe")) {throw 'Set ANDROID_HOME or pass -Platform and -BuildTools'}
    if ($env:JAVA_HOME) { $env:Path="$env:JAVA_HOME\bin;$env:Path" }
    $dir = "$PSScriptRoot\.work\apk-$([guid]::NewGuid().ToString('N'))"
    New-Item -ItemType Directory -Path "$dir\classes","$dir\dex" -Force | Out-Null
    Invoke-BuildTool "$BuildTools\aapt2.exe" @('compile','--dir','android\res','-o',"$dir\res.zip")
    Invoke-BuildTool "$BuildTools\aapt2.exe" @('link','-I',$Platform,'--manifest','android\AndroidManifest.xml','--java',"$dir\gen",'-o',"$dir\base.apk","$dir\res.zip")
    $sources = @(Get-ChildItem 'android\src',"$dir\gen" -Recurse -Filter *.java | ForEach-Object FullName)
    Invoke-BuildTool javac (@('-encoding','UTF-8','--release','8','-Xlint:-options','-classpath',$Platform,'-d',"$dir\classes") + $sources)
    Invoke-BuildTool jar @('cf',"$dir\app.jar",'-C',"$dir\classes",'.')
    Invoke-BuildTool java @('-cp',"$BuildTools\lib\d8.jar",'com.android.tools.r8.D8','--min-api','26','--lib',$Platform,'--output',"$dir\dex","$dir\app.jar")
    Invoke-BuildTool jar @('uf',"$dir\base.apk",'-C',"$dir\dex",'classes.dex')
    $abis=@{'arm64-v8a'='aarch64-linux-android';'armeabi-v7a'='armv7-linux-androideabi';'x86_64'='x86_64-linux-android'}
    foreach($entry in $abis.GetEnumerator()){
        $target=$entry.Value
        $folder="$dir/lib/$($entry.Key)"
        New-Item -ItemType Directory -Path $folder -Force|Out-Null
        Copy-Item -LiteralPath ".work/cargo-$target/$target/release/libmrnet.so" -Destination $folder
    }
    Invoke-BuildTool jar @('uf',"$dir\base.apk",'-C',$dir,'lib')
    Invoke-BuildTool "$BuildTools\zipalign.exe" @('-f','4',"$dir\base.apk","$dir\aligned.apk")
    $key = "$PSScriptRoot\.tools\local-signing.p12"
    $password = "$PSScriptRoot\.tools\local-signing.dpapi"
    if (!(Test-Path $key) -and (Test-Path $password)) {throw 'Signing keystore missing. Restore it before building.'}
    if (!(Test-Path $password) -and !(Test-Path $key)) {
        [guid]::NewGuid().ToString('N') | ConvertTo-SecureString -AsPlainText -Force | ConvertFrom-SecureString | Set-Content -LiteralPath $password -Encoding ascii
    }
    $signer = "$BuildTools\lib\apksigner.jar"
    try {
        $env:MR_SIGNING_PASSWORD = Get-Content -LiteralPath $password | ConvertTo-SecureString | ConvertFrom-SecureString -AsPlainText
        if (!(Test-Path $key)) {
            Invoke-BuildTool keytool @('-genkeypair','-alias','myremote','-keystore',$key,'-storepass:env','MR_SIGNING_PASSWORD','-keyalg','RSA','-keysize','3072','-validity','10000','-dname','CN=My Remote Local')
        }
        Invoke-BuildTool java @('-jar',$signer,'sign','--ks',$key,'--ks-pass','env:MR_SIGNING_PASSWORD','--v4-signing-enabled','false','--out',"$out\MyRemote.apk","$dir\aligned.apk")
    } finally {
        Remove-Item -LiteralPath Env:MR_SIGNING_PASSWORD -ErrorAction SilentlyContinue
    }
    Invoke-BuildTool java @('-jar',$signer,'verify','--verbose',"$out\MyRemote.apk")
}
& ./scripts/package.ps1
