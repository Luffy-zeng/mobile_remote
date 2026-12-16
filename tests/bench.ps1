# Dedicated emulator only. Uses the 1080 x 2280, 420 dpi test layout.
param([Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
      [ValidateSet(1080,1440)][int]$Height=1080)
$ErrorActionPreference='Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
$dir="$pwd\.work"
New-Item -ItemType Directory -Path $dir -Force | Out-Null
$log="$dir\perf$Height"
if ((adb -s $Serial shell wm size) -notmatch '1080x2280') {throw 'The test needs a 1080x2280 emulator'}
if ((adb -s $Serial shell wm density) -notmatch '420') {throw 'The test needs a 420 dpi emulator'}
if (!(Test-Path tests\bin\Release\net10.0-windows\Tests.exe)) {throw 'Build tests first'}
adb -s $Serial shell am start -W cn.myremote/.MainActivity
adb -s $Serial shell uiautomator dump /sdcard/myremote-view.xml | Out-Null
$page=adb -s $Serial shell cat /sdcard/myremote-view.xml
adb -s $Serial shell rm /sdcard/myremote-view.xml
$phone=[regex]::Match($page,'text="(\d{4}) (\d{4})"').Value -replace '\D',''
if($phone.Length -ne 8 -or !$page.Contains('text="10.0.2.2"')){throw 'Open pairing screen with 10.0.2.2 in the address field'}
$start=adb -s $Serial shell date '+%m-%d_%H:%M:%S.000'
$start=$start.Replace('_',' ')
$was=adb -s $Serial shell getprop log.tag.MyRemotePerf
adb -s $Serial shell setprop log.tag.MyRemotePerf DEBUG
$p=Start-Process -FilePath "$pwd\tests\bin\Release\net10.0-windows\Tests.exe" -ArgumentList $phone -RedirectStandardOutput "$log.log" -RedirectStandardError "$log.err" -WindowStyle Hidden -PassThru
try {
    $x=if($Height -eq 1080){456}else{820}
    adb -s $Serial shell "input tap $x 1356; input tap 323 1196; sleep 0.6; input text 12345678; input keyevent 4; sleep 0.5; input tap 532 1510"
    adb -s $Serial shell uiautomator dump /sdcard/myremote-view.xml | Out-Null
    $notice=adb -s $Serial shell cat /sdcard/myremote-view.xml
    adb -s $Serial shell rm /sdcard/myremote-view.xml
    if($notice.Contains('当前使用移动网络')){adb -s $Serial shell input tap 200 1235}
    Start-Sleep -Seconds 5
    if(!((Get-Content "$log.log" -Raw) -match 'Paired')){throw 'Not paired'}
    for($i=0;$i -lt 6;$i++){
        if ($p.HasExited) {throw 'Test host exited'}
        adb -s $Serial shell "input swipe 430 914 689 1096 230; input tap 610 1081; input swipe 477 984 477 984 620"
        Start-Sleep -Seconds 9
    }
    $lines=adb -s $Serial logcat -T "$start" -s MyRemotePerf:D -v raw -d | Where-Object {$_ -match '^\d+,\d+,\d+,\d+'}
    $lines | Set-Content "$log.csv"
    adb -s $Serial shell input tap 979 123
    $stats=$lines | ForEach-Object {$v=$_ -split ',';[math]::Round(1000*$v[1]/[double]$v[2],2)} | Measure-Object -Average -Minimum -Maximum
    $stats | Format-List Count,Average,Minimum,Maximum
    if ($stats.Count -lt 60 -or $stats.Minimum -le 30){throw 'Performance target missed'}
} finally {
    adb -s $Serial shell "setprop log.tag.MyRemotePerf '$was'"
    if (!$p.WaitForExit(2000)) {$p.Kill()}
}
