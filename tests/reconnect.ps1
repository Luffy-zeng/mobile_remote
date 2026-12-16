# Disposable 1080 x 2280 emulator, 420 dpi, direct address 10.0.2.2 and factory settings.
param([Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
      [switch]$Custom,[switch]$Measure)
$ErrorActionPreference='Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
if ((adb -s $Serial shell wm size) -notmatch '1080x2280' -or (adb -s $Serial shell wm density) -notmatch '420') {
    throw 'Unexpected emulator profile'
}
function Get-TestPage {
    try {
        adb -s $Serial shell uiautomator dump /sdcard/myremote-recovery.xml | Out-Null
        $view=adb -s $Serial shell cat /sdcard/myremote-recovery.xml
        if (!$view.Contains('cn.myremote')) {throw 'Test app not in foreground'}
        return $view
    } finally {adb -s $Serial shell rm -f /sdcard/myremote-recovery.xml}
}
function Get-TestCode($View) {
    return [regex]::Match($View,'text="(\d{4}) (\d{4})"').Value -replace '\D',''
}
function Invoke-ReconnectTap($View) {
    [xml]$xml=$View
    $node=$xml.SelectSingleNode('//node[starts-with(@text,"个人密码重连")]')
    if (!$node) {throw 'Recovery action absent'}
    $b=[regex]::Matches($node.bounds,'\d+')
    adb -s $Serial shell input tap ([int]$b[0].Value+45) ([int]$b[1].Value+45)
}
adb -s $Serial shell am start -W cn.myremote/.MainActivity | Out-Null
$page=Get-TestPage
$phone=Get-TestCode $page
if($phone.Length -ne 8 -or !$page.Contains('text="10.0.2.2"') -or $page.Contains('个人密码重连')) {
    throw 'Start on a fresh direct pairing page'
}
$mode=if($Custom){'android-custom'}else{'android'}
$log="$pwd\.work\$mode"
$p=Start-Process -FilePath "$pwd\tests\bin\Release\net10.0-windows\Tests.exe" -ArgumentList @('recovery',$mode,$phone) -WindowStyle Hidden -PassThru -RedirectStandardOutput "$log.log" -RedirectStandardError "$log.err"
try {
    $x=if($Custom){828}else{465}
    adb -s $Serial shell "input tap $x 1356; input tap 323 1196; sleep 0.6; input text 12345678; input keyevent 4; sleep 0.6; input tap 532 1510"
    if((Get-TestPage).Contains('当前使用移动网络')){adb -s $Serial shell input tap 200 1235}
    for($i=0;$i -lt 45;$i++){
        if((Get-Content "$log.log" -Raw) -match 'Recovery open'){break}
        Start-Sleep -Milliseconds 500
    }
    if((Get-Content "$log.log" -Raw) -notmatch 'Recovery open'){throw 'Failed to pair'}
    Start-Sleep -Seconds 2
    $page=Get-TestPage
    $new=Get-TestCode $page
    if($new.Length -ne 8 -or $phone -eq $new){throw 'Missing fresh pairing code'}
    if($Custom){
        Invoke-ReconnectTap $page
        Start-Sleep -Seconds 3
        $page=Get-TestPage
        if(!$page.Contains('个人密码重连') -or (Get-Content "$log.log" -Raw) -notmatch 'Rejected'){throw 'Expected mismatched password'}
        adb -s $Serial shell input tap 900 151
        Start-Sleep -Seconds 1
        if(!(Get-TestPage).Contains('保存密码')){throw 'Missing password dialog'}
        adb -s $Serial shell "input tap 260 1107; sleep 0.6; input text DemoSession953; input keyevent 4; sleep 0.6; input tap 300 1240; sleep 0.6; input text DemoSession953; input keyevent 4; sleep 0.6; input tap 879 1417"
        Start-Sleep -Seconds 4
        $page=Get-TestPage
        if(!$page.Contains('密码已保存')){throw 'Unable to set matching password'}
    }
    Invoke-ReconnectTap $page
    Start-Sleep -Seconds 6
    $page=Get-TestPage
    if (!$page.Contains(' fps') -or !$page.Contains('断开')){throw 'Missing video after recovery'}
    Write-Output ([regex]::Match($page,'text="([0-9]+p[^"]*fps[^"]*)"').Groups[1].Value)
    if($Measure){
        $height=if($Custom){1440}else{1080}
        & ./tests/surface.ps1 -Height $height -Serial $Serial -Recovered
    }
    adb -s $Serial shell input tap 979 123
    if(!$p.WaitForExit(5000) -or $p.ExitCode) {throw 'Manual stop failed'}
    if ((Get-TestPage).Contains('个人密码重连')){throw 'Manual stop retained recovery permission'}
    Get-Content "$log.log"
    if($Measure -and (Get-Content "$log.log" -Raw) -notmatch 'Recovered events 10,11,12'){ throw 'Missing recovered touch inputs' }
    if($Custom){ & ./tests/gestures/run.ps1 -Serial $Serial -ResetDemo }
} finally {
    if(!$p.HasExited){$p.Kill()}
}
