$ErrorActionPreference='Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
New-Item -ItemType Directory -Force -Path .work\probe | Out-Null
dotnet build tests -c Release
if ($LASTEXITCODE) { throw 'Test build failed' }
$androidJar = if (Test-Path .tools\android-35\android.jar) {".tools\android-35\android.jar"} else {"$env:ANDROID_HOME\platforms\android-35\android.jar"}
javac -encoding UTF-8 -cp $androidJar -d .work\probe android\src\cn\myremote\Channel.java android\src\cn\myremote\PersonalPassword.java android\src\cn\myremote\Wake.java tests\Probe.java tests\RecoveryProbe.java tests\PersonalProbe.java tests\AddressCodeProbe.java tests\DiscoveryProbe.java android\src\cn\myremote\Discovery.java android\src\cn\myremote\ReturnPath.java android\src\cn\myremote\PersonalIdentity.java android\src\cn\myremote\DirectPath.java
if ($LASTEXITCODE) { throw 'Probe build failed' }
& ./tests/bin/Release/net10.0-windows/Tests.exe security
if ($LASTEXITCODE) {throw 'Security checks failed'}
$log="$pwd\.work\probe\personal"
$p=Start-Process -FilePath "$pwd\tests\bin\Release\net10.0-windows\Tests.exe" -ArgumentList @('personal','jvm') -WindowStyle Hidden -PassThru -RedirectStandardOutput "$log.txt" -RedirectStandardError "$log.err"
try {
    for ($i=0;$i -lt 100 -and !$p.HasExited;$i++) {
        if ((Get-Content "$log.txt" -Raw) -match 'READY') {break}
        Start-Sleep -Milliseconds 100
    }
    java -cp ".work\probe;$androidJar" cn.myremote.PersonalProbe
    if ($LASTEXITCODE -or !$p.WaitForExit(8000) -or $p.ExitCode) {
        Get-Content "$log.txt","$log.err"
        throw "Personal login test failed"
    }
    Get-Content "$log.txt" | Where-Object {$_ -match '^PASS'}
} finally {if (!$p.HasExited) {$p.Kill()}}
foreach ($mode in 'factory','custom','locked','cancel','expired') {
    $log="$pwd\.work\probe\recovery-$mode"
    $p=Start-Process -FilePath "$pwd\tests\bin\Release\net10.0-windows\Tests.exe" -ArgumentList @('recovery',$mode) -WindowStyle Hidden -PassThru -RedirectStandardOutput "$log.txt" -RedirectStandardError "$log.err"
    try {
        for ($i=0;$i -lt 100 -and !$p.HasExited;$i++) {
            if ((Get-Content "$log.txt" -Raw) -match 'Ready') {break}
            Start-Sleep -Milliseconds 100
        }
        if (!$p.HasExited) {java -cp ".work\probe;$androidJar" cn.myremote.RecoveryProbe $mode}
        if ($LASTEXITCODE -or !$p.WaitForExit(8000) -or $p.ExitCode) {
            Get-Content "$log.txt","$log.err"
            throw "Recovery failed ($mode)"
        }
        Get-Content "$log.txt" | Where-Object {$_ -match '^PASS'}
    } finally {if (!$p.HasExited) {$p.Kill()}}
}
foreach ($mode in 'ok','wrong','wrongpc','proof','alter','replay','input') {
    $log="$pwd\.work\probe\$mode"
    $p=Start-Process -FilePath "$pwd\tests\bin\Release\net10.0-windows\Tests.exe" -WindowStyle Hidden -PassThru -RedirectStandardOutput "$log.txt" -RedirectStandardError "$log.err"
    try {
        for ($i=0;$i -lt 60;$i++) {
            if ((Get-Content "$log.txt" -Raw) -match 'Ready') {break}
            Start-Sleep -Milliseconds 100
        }
        java -cp .work\probe cn.myremote.Probe $mode
        if ($LASTEXITCODE -or !$p.WaitForExit(8000)) {throw "Probe failed ($mode)"}
        $want = if ($mode -eq 'ok') {0} else {2}
        if ($p.ExitCode -ne $want) {Get-Content "$log.err";throw "Unexpected response ($mode): $($p.ExitCode)"}
        if ($mode -eq 'ok' -and (Get-Content "$log.txt" -Raw) -notmatch 'Event 13 \(10 bytes\)') {throw 'Unicode echo missing'}
        if ($mode -ne 'ok' -and (Get-Content "$log.txt" -Raw) -match 'Event ') {throw 'Invalid input reached the event sink'}
        if ($mode -in 'wrong','wrongpc','proof','alter' -and (Get-Content "$log.txt" -Raw) -match 'Paired') {throw 'Invalid peer paired'}
    }
    finally {if (!$p.HasExited) {$p.Kill()}}
}
openssl req -x509 -newkey rsa:2048 -nodes -keyout .work/test.key -out .work/test.crt -days 1 -subj '/CN=localhost' -addext 'subjectAltName=DNS:localhost' 2> .work/test-key.log
if ($LASTEXITCODE) {throw 'OpenSSL failed. Check OPENSSL_CONF'}
try {
    $env:MR_ANDROID_JAR=$androidJar
    node --test tests/relay.test.mjs
    if ($LASTEXITCODE) {throw 'Relay test failed'}
} finally {
    Remove-Item -LiteralPath Env:MR_ANDROID_JAR -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath .work/test.key,.work/test.crt -ErrorAction SilentlyContinue
}
