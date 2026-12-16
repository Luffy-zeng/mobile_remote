param([Parameter(Mandatory)][ValidateSet(720,1080,1440)][int]$Height,[Parameter(Mandatory)][string]$Serial,[switch]$Recovered,[switch]$Personal,[switch]$Internet,[switch]$Delayed)
Set-Location (Split-Path $PSScriptRoot -Parent)
if ($Recovered -and $Serial -notmatch '^emulator-[0-9]+$'){throw 'Use only a test emulator'}
$name=if($Delayed){"delayed14-$Height"}elseif($Internet){"direct14-$Height"}elseif($Personal){"personal-$Height"}elseif($Recovered){"recovered-$Height"}else{"surface-$Height"}
$layer=adb -s $Serial shell dumpsys SurfaceFlinger --list | Where-Object {$_ -like 'SurfaceView*myremote*BLAST*'} | Select-Object -First 1
if (!$layer){throw 'No active video surface'}
$times=@(for($i=0; $i -lt 28; $i++){
 $latency=adb -s $Serial shell "dumpsys SurfaceFlinger --latency '$layer'"
 $latency | ForEach-Object {if($_ -match '^\d+\s+(\d+)\s+\d+' -and [long]$Matches[1] -gt 0 -and [long]$Matches[1] -lt [long]::MaxValue){[long]$Matches[1]}}
 if ($Recovered -and $i%6 -eq 2) {
    adb -s $Serial shell "input swipe 430 914 689 1096 230; input tap 610 1081; input swipe 477 984 477 984 620" | Out-Null
 } else {Start-Sleep -Milliseconds 1200}
}) | Sort-Object -Unique
$start=$times[0]
$duration=[math]::Floor(($times[-1]-$start)/1e9)
if($duration -lt 20){throw 'Too few samples'}
$times | Set-Content ".work/$name.txt"
$measure=@(for($i=0;$i -lt $duration;$i++){
 $n=@($times | Where-Object {$_ -ge ($start+$i*1e9) -and $_ -lt ($start+($i+1)*1e9)}).Count
 [pscustomobject]@{second=($i+1);presented=$n}
})
$measure | Export-Csv "docs/$name.csv"
$measure | Measure-Object -Property presented -Average -Minimum -Maximum | Format-List Count,Average,Minimum,Maximum
