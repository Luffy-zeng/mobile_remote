param([string]$Folder="$PSScriptRoot\..\docs")
Get-ChildItem -LiteralPath $Folder -Filter 'perf-*.csv' | ForEach-Object {
    $rows = @(Import-Csv -LiteralPath $_.FullName)
    $fps = @($rows | ForEach-Object {1000.0 * [int]$_.updates / [int]$_.elapsed_ms})
    $echo = @($rows | ForEach-Object {[int]$_.echo_ms} | Sort-Object)
    $stats = $fps | Measure-Object -Average -Minimum -Maximum
    [PSCustomObject]@{
        File = $_.Name
        Samples = $stats.Count
        Mean = [math]::Round($stats.Average,2)
        Min = [math]::Round($stats.Minimum,2)
        Max = [math]::Round($stats.Maximum,2)
        BelowTarget = @($fps | Where-Object { $_ -le 30 }).Count
        EchoP50 = $echo[[math]::Ceiling($stats.Count*0.50)-1]
        EchoP95 = $echo[[math]::Ceiling($stats.Count*0.95)-1]
        EchoMax = $echo[-1]
    }
}
