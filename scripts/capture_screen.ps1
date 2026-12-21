param(
    [Parameter(Mandatory = $true)][string]$Name,
    [string]$Folder = 'screenshots_port'
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$targetDir = Join-Path $projectRoot $Folder
New-Item -ItemType Directory -Force -Path $targetDir | Out-Null

# Дамп accessibility-дерева: нужен, чтобы имя скрина соответствовало реальному экрану.
adb shell uiautomator dump /data/local/tmp/ui.xml | Out-Null
$xml = (adb shell cat /data/local/tmp/ui.xml) -join "`n"
$texts = [regex]::Matches($xml, 'text="([^"]+)"') |
    ForEach-Object { [System.Net.WebUtility]::HtmlDecode($_.Groups[1].Value) } |
    Where-Object { $_ -and $_.Trim() -ne '' } |
    Select-Object -Unique

adb shell screencap -p /data/local/tmp/capture.png | Out-Null
$destination = Join-Path $targetDir ($Name + '.png')
adb pull /data/local/tmp/capture.png $destination | Out-Null

$manifestLine = "$Name`t" + ($texts -join ' | ')
Add-Content -LiteralPath (Join-Path $targetDir 'manifest.tsv') -Value $manifestLine -Encoding UTF8
Write-Output ("CAPTURED {0} :: {1}" -f $Name, (($texts | Select-Object -First 6) -join ' | '))
