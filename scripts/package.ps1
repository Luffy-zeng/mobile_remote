#requires -Version 7.2
# Build a self-contained manual and checksum the public files only.
$ErrorActionPreference='Stop'
Push-Location (Split-Path $PSScriptRoot -Parent)
try {
    $version=([xml](Get-Content windows/MyRemote.csproj -Raw)).Project.PropertyGroup.Version
    $html=(ConvertFrom-Markdown -Path docs/用户手册.md).Html
    $online="https://github.com/Luffy-zeng/mobile_remote/blob/v$version/docs/"
    $html=$html -replace 'href="(?!https?://|#)([^"]+)"',('href="'+$online+'$1"')
    $html=$html -replace 'src="([a-zA-Z0-9_-]+\.png)"',{
        $file=Join-Path $pwd ("docs/"+$_.Groups[1].Value)
        'src="data:image/png;base64,'+[Convert]::ToBase64String([IO.File]::ReadAllBytes($file))+'"'
    }
    $nav=([regex]::Matches($html,'<h2 id="([^"]+)">([^<]+)</h2>') | ForEach-Object {
        '<a href="#'+$_.Groups[1].Value+'">'+$_.Groups[2].Value+'</a>'
    }) -join "`n"
    if(!$nav -or $html -notmatch 'data:image/png;base64,'){throw 'Manual conversion failed'}
    $html=$html.Replace('<table>','<div class="table"><table>').Replace('</table>','</table></div>')
    $manual=@"
<!doctype html>
<html lang="zh-CN"><head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; style-src 'unsafe-inline'; base-uri 'none'">
<title>My Remote · v$version 用户手册</title>
<style>
*{box-sizing:border-box}
body{margin:0;color:#162746;font:16px/1.8 system-ui,"Microsoft YaHei",sans-serif;overflow-wrap:anywhere}
header{background:#153681;color:white;padding:14px 5%;font-weight:650;letter-spacing:.02em}
main{display:grid;max-width:1180px;margin:auto;grid-template-columns:228px minmax(0,1fr);gap:5%;padding:34px 4% 80px}
nav{align-self:start;position:sticky;top:22px;max-height:94vh;overflow:auto;font-size:14px}
nav b{display:block;padding:6px 10px}nav a{display:block;text-decoration:none;padding:6px 10px;border-left:2px solid #dee6f3}
nav a:hover,nav a:focus{background:#eef4ff;border-color:#2657d9}
a{color:#164bc6;text-underline-offset:3px}h1,h2,h3{line-height:1.35}h1{font-size:2em;margin:0 0 14px}h2{font-size:1.45em;border-top:1px solid #dbe3f0;padding-top:26px;margin-top:44px;scroll-margin:20px}h3{margin-top:30px}
img{max-width:100%;height:auto;border:1px solid #e2e8f5;border-radius:12px}
li+li{margin-top:8px}ol,ul{padding-left:1.6em}
.table{overflow:auto}table{width:100%;border-collapse:collapse;font-size:.94em;line-height:1.65}
td,th{padding:10px;border:1px solid #dbe4f1;vertical-align:top;text-align:left}th{background:#eff4ff}td:first-child{min-width:7em}
code{font-family:Consolas,monospace;background:#f0f4fa;padding:2px 4px;border-radius:4px}pre{background:#11264a;color:white;padding:16px;overflow:auto;border-radius:8px}pre code{background:none;padding:0}
@media(max-width:800px){main{display:block;padding:18px 5% 60px}nav{position:static;margin-bottom:22px;font-size:13px}nav a{display:inline-block;padding:4px 8px}h1{font-size:1.65em}body{font-size:15px}}
@media print{nav,header{display:none}main{display:block;padding:0}h2,h3{break-after:avoid}tr,img{break-inside:avoid}pre{white-space:pre-wrap;color:#111}.table{overflow:visible}}
</style></head>
<body><header>My Remote　/　v$version</header><main>
<nav aria-label="章节"><b>手册目录</b>$nav</nav><article>$html</article>
</main></body></html>
"@
    ${out}="dist/v$version"
    New-Item $out -ItemType Directory -Force|Out-Null
    Set-Content $out/MyRemote-Guide.html -Value $manual -Encoding utf8NoBOM
    Compress-Archive -LiteralPath relay/relay.mjs,relay/wake-bridge.mjs,docs/部署.md -DestinationPath $out/MyRemote-Relay.zip -Force
    $files='MyRemote.exe','MyRemote.apk','MyRemote-Relay.zip','MyRemote-Guide.html','ThirdPartyNotices.txt'
    $files | Sort-Object | ForEach-Object {
        if(Test-Path "$out/$_" -PathType Leaf){"$((Get-FileHash -LiteralPath "$out/$_" -Algorithm SHA256).Hash.ToLowerInvariant())  $_"}
    } | Set-Content -Encoding ascii $out/SHA256SUMS
    Get-ChildItem $out | Select-Object Name,Length
} finally { Pop-Location }
