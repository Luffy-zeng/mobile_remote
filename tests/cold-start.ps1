# Disposable emulator only, default password and an unbound test app.
param([Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
      [int]$RelayPort=0,[switch]$Internet,[switch]$Measure,[ValidateRange(0,150)][int]$WaitSeconds=0,
      [ValidateSet(1080,1440)][int]$InternetHeight=1080,[switch]$Delayed,[switch]$Cellular)
$ErrorActionPreference='Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
if((adb -s $Serial shell wm size) -notmatch '1080x2280' -or (adb -s $Serial shell wm density) -notmatch '420') {
    throw 'Unexpected emulator profile'
}
$package=if($RelayPort){'cn.myremote.testrelay'}else{'cn.myremote'}
if($Internet -and $RelayPort){throw 'Select one route'}
if($Delayed -and !$Internet){throw 'Delay applies to internet tests only'}
if($Cellular -and !$Internet){throw 'Cellular selection requires the Internet tab'}
$mode=if($Delayed){'android-delayed'}elseif($Internet){'android-internet'}elseif($RelayPort){'android-relay'}else{'android-direct'}
$log="$pwd\.work\cold-$mode"
$accept="$pwd\.work\personal.accept"
function Get-MirrorPage {
    # Activity transitions can temporarily leave the accessibility root null.
    for($attempt=1;$attempt -le 4;$attempt++){
        try {
            adb -s $Serial shell rm -f /sdcard/myremote-cold.xml
            adb -s $Serial shell uiautomator dump /sdcard/myremote-cold.xml 2>$null | Out-Null
            $view=(adb -s $Serial shell cat /sdcard/myremote-cold.xml 2>$null) -join ''
            if($view -and $view.Contains('package="'+$package+'"')){return $view}
        } finally {adb -s $Serial shell rm -f /sdcard/myremote-cold.xml}
        Start-Sleep -Milliseconds 450
    }
    throw 'Could not read the foreground test app'
}
function Wait-TestMessage([string]$Pattern){
    $attempts=if($Internet){300}else{120}
    for($i=0;$i -lt $attempts;$i++){
        $buffer=Get-Content "$log.log" -Raw
        if($buffer -match $Pattern){return $buffer}
        if($p.HasExited){break}
        Start-Sleep -Milliseconds 150
    }
    Get-Content "$log.err"
    throw "Test host did not report $Pattern"
}
function Invoke-TestTap($View,[string]$Label){
    [xml]$xml=$View
    $e=$xml.SelectSingleNode("//node[@text='$Label']")
    if(!$e){throw "Missing $Label"}
    $b=[regex]::Matches($e.bounds,'\d+')
    adb -s $Serial shell input tap ([int]$b[0].Value+45) ([int]$b[1].Value+45)
}
function Start-TestPhone {
    adb -s $Serial shell am start -W "$package/cn.myremote.MainActivity" | Out-Null
    return (adb -s $Serial shell pidof $package)
}
if(Test-Path $accept){throw 'Previous test is still pending'}
$pid1=Start-TestPhone
Invoke-TestTap (Get-MirrorPage) '个人密码连接'
$page=Get-MirrorPage
if($page.Contains('已记住电脑')){throw 'Use a clean emulator profile without an existing personal host'}
if(!$page.Contains('用个人密码连接')){throw 'Password mode unavailable'}
if($Internet){
    Invoke-TestTap $page '设置密码'
    Start-Sleep -Seconds 1
    $dialog=Get-MirrorPage
    if(!$dialog.Contains('保存密码') -or !($dialog.Contains('正在使用出厂密码'))){throw 'Clean disposable test app required'}
    adb -s $Serial shell "input tap 260 1107; sleep 0.6; input text DemoSession953; input keyevent 4; sleep 0.6; input tap 300 1240; sleep 0.6; input text DemoSession953; input keyevent 4; sleep 0.6; input tap 879 1417"
    Start-Sleep -Seconds 3
    if(!(Get-MirrorPage).Contains('密码已保存')){throw 'Unable to provision test password'}
}
$original=adb -s $Serial shell getprop log.tag.MyRemotePerf
$p=Start-Process -FilePath "$pwd\tests\bin\Release\net10.0-windows\Tests.exe" -ArgumentList @('personal',$mode,$RelayPort) -WindowStyle Hidden -PassThru -RedirectStandardOutput "$log.log" -RedirectStandardError "$log.err"
try {
    $output=Wait-TestMessage 'READY'
    $id=[regex]::Match($output,'ID ([0-9A-F]{16})').Groups[1].Value
    if($RelayPort){
        adb -s $Serial shell "input tap 760 752; sleep 0.3; input tap 350 970; sleep 0.5; input text 10.0.2.2:$RelayPort; input keyevent 4; sleep 0.4; input tap 300 1100; sleep 0.5; input text $id; input keyevent 4; sleep 0.5; input tap 800 1260"
    }else{
        if(!$page.Contains('10.0.2.2')){
            adb -s $Serial shell "input tap 340 960; sleep 0.5; input text 10.0.2.2; input keyevent 4; sleep 0.5"
        }
        adb -s $Serial shell input tap 434 1110
    }
    $page=Get-MirrorPage
    Invoke-TestTap $page '用个人密码连接'
    if(!$RelayPort){
        $notice=Get-MirrorPage
        if($notice.Contains('当前使用移动网络')){
            if(!$page.Contains('10.0.2.2')){throw 'Unexpected test destination'}
            Invoke-TestTap $notice '仍尝试直连'
        }
    }
    $output=Wait-TestMessage 'CHECK'
    $code=[regex]::Match($output,'CHECK ([0-9A-F]{4} [0-9A-F]{4})').Groups[1].Value
    $view=Get-MirrorPage
    if(!$code -or !$view.Contains($code) -or $view.Contains(' fps') -or (Get-Content "$log.log" -Raw) -match 'SESSION'){
        throw 'Comparison mismatch or premature media'
    }
    if($RelayPort){Start-Sleep -Seconds 14}
    Set-Content -LiteralPath $accept -Value $code -Encoding ascii
    Wait-TestMessage 'VIDEO 1' | Out-Null
    Start-Sleep -Seconds 2
    if(!(Get-MirrorPage).Contains(' fps')){throw 'No rendering on first session'}
    adb -s $Serial shell "input tap 605 1078; sleep 0.7; am force-stop $package"
    if(adb -s $Serial shell pidof $package){throw 'Phone process survived force-stop'}
    Wait-TestMessage 'END 1[\s\S]*READY'|Out-Null
    if($WaitSeconds -gt 0){
        Write-Output "Checking reconnect after $WaitSeconds seconds"
        Start-Sleep -Seconds $WaitSeconds
    }
    $pid2=Start-TestPhone
    if(!$pid1 -or !$pid2 -or $pid1 -eq $pid2){throw 'No fresh process'}
    $page=Get-MirrorPage
    if(!$page.Contains('已记住电脑') -or !$page.Contains('10.0.2.2') -or $page.Contains('电脑配对码') -or
        ($RelayPort -and (!$page.Contains($id) -or !$page.Contains(":$RelayPort")))){throw 'Missing saved computer'}
    Remove-Item -LiteralPath $accept
    adb -s $Serial shell setprop log.tag.MyRemotePerf DEBUG
    $action='用个人密码连接'
    if($Internet){
        $action='通过互联网连接'
        Invoke-TestTap $page '互联网'
        $page=Get-MirrorPage
        if($page.Contains('10.0.2.2') -or !$page.Contains('自动选路')){throw 'Internet mode not active'}
        $quality=if($InternetHeight -eq 1440){'2K'}else{'1080p'}
        Invoke-TestTap $page $quality
    }
    if($Cellular){
        Invoke-TestTap $page '用移动数据直连'
        $consent=Get-MirrorPage
        if(!$consent.Contains('流量费用') -or !$consent.Contains('VPN') -or (Get-Content "$log.log" -Raw) -match 'SESSION 2'){
            throw 'Missing cellular consent or premature session'
        }
        Invoke-TestTap $consent '本次使用'
    }else{Invoke-TestTap $page $action}
    Wait-TestMessage 'VIDEO 2'|Out-Null
    Start-Sleep -Seconds 2
    $view=Get-MirrorPage
    if(!$view.Contains(' fps')){throw 'No rendering on cold start'}
    if($Cellular -and !$view.Contains('移动直连')){throw 'Mobile network not used'}
    if ($Measure){
        $start=(adb -s $Serial shell date '+%m-%d_%H:%M:%S.000').Replace('_',' ')
        $height=if($view.Contains('1440p')){1440}elseif($view.Contains('1080p')){1080}else{throw 'Unknown video size'}
        if($Internet -and ($height -ne $InternetHeight -or !$view.Contains('直连'))){throw 'Unexpected internet resolution'}
        & ./tests/surface.ps1 -Serial $Serial -Height $height -Personal -Internet:$Internet -Delayed:$Delayed
        $lines=adb -s $Serial logcat -T "$start" -s MyRemotePerf:D -v raw -d | Where-Object {$_ -match '^\d+,\d+,\d+,\d+'}
        $lines | Set-Content "$log.csv"
        if($Delayed){
            $lines|Set-Content "docs/decode-delayed14-$height.csv"
            $echo=@($lines|ForEach-Object {[int]($_ -split ',')[3]})
            if($echo.Count -lt 20 -or ($echo|Measure-Object -Average).Average -lt 40){throw 'Delay was not applied'}
        }elseif($Internet){$lines|Set-Content "docs/decode-direct14-$height.csv"}
        $lines | ForEach-Object {$row=$_ -split ','; 1000*$row[1]/[double]$row[2]} | Measure-Object -Average -Minimum -Maximum | Format-List Count,Average,Minimum,Maximum
    }
    adb -s $Serial shell "input tap 605 1078; sleep 0.7; input tap 979 123"
    Wait-TestMessage 'END 2[\s\S]*READY'|Out-Null
    adb -s $Serial shell "am force-stop $package"
    Start-TestPhone|Out-Null
    Invoke-TestTap (Get-MirrorPage) $action
    Wait-TestMessage 'VIDEO 3'|Out-Null
    Start-Sleep -Seconds 2
    if($Cellular){
        $regular=Get-MirrorPage
        if(!$regular.Contains('直连') -or $regular.Contains('移动直连')){throw 'Mobile preference persisted'}
        Write-Output 'PASS one-session cellular consent and return to default route'
    }
    adb -s $Serial shell "input tap 605 1078; sleep 0.7; input tap 979 123"
    if(!$p.WaitForExit(6000) -or $p.ExitCode){throw 'Host did not shut down cleanly'}
    Get-Content "$log.log" | Where-Object {$_ -notmatch '^(ID|CHECK|FPS)'}
    Get-Content "$log.log" | Where-Object {$_ -match '^FPS '} | ForEach-Object {[int]($_ -split ' ')[1]} | Measure-Object -Average -Minimum -Maximum | Format-List Count,Average,Minimum,Maximum
    Write-Output "PASS $mode checked approval, rendered video, touch, force-stop and new process without approval or codes"
} finally {
    adb -s $Serial shell "setprop log.tag.MyRemotePerf '$original'"
    if(Test-Path $accept){Remove-Item -LiteralPath $accept}
    if(!$p.HasExited){$p.Kill()}
}
