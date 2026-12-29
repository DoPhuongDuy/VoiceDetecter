# Run with the phone connected. Stop with Ctrl+C or close this window.
param([string]$Serial, [switch]$Check)
$ErrorActionPreference = 'Stop'
$sdk = $env:ANDROID_HOME
$local = Join-Path $PSScriptRoot '../android/local.properties'
if (Test-Path $local) {
    $line = Get-Content $local | Where-Object { $_ -like 'sdk.dir=*' } | Select-Object -First 1
    if ($line) { $sdk = $line.Substring(8).Replace('\\','\').Replace('\:', ':') }
}
$adb = if ($sdk) { Join-Path $sdk 'platform-tools/adb.exe' } else { 'adb' }
$target = @()
if ($Serial) { $target = @('-s', $Serial) }
# Only the aggregate counters leave the shell. The app receives a timestamp and a percentage.
$script = @'
set -e
test -r /proc/stat
run-as com.example.project_1 sh -c 'test -w cache'
if [ "$1" = check ]; then echo "ADB ready"; exit; fi
echo "CPU monitor active. Ctrl+C to stop."
(
    prev=0
    while true; do
        read tag user nice sys idle wait irq soft steal rest < /proc/stat
        read up rest < /proc/uptime
        busy=$((user+nice+sys+irq+soft+steal))
        total=$((busy+idle+wait))
        if [ "$prev" -gt 0 ] && [ "$total" -gt "$prev" ]; then
            echo "$up $((10000*(busy-last)/(total-prev)))"
        fi
        last=$busy
        prev=$total
        sleep 1
    done
) | run-as com.example.project_1 sh -c '
    while read up value; do
        echo "$up $value" > cache/device-cpu || exit 1
    done
'
'@
$mode = if ($Check) { 'check' } else { 'monitor' }
# Pass a single quoted script to Android sh, independent of Windows line endings.
$quoted = $script.Replace("`r", '').Replace("'", "'\''")
& $adb @target shell -tt "sh -c '$quoted' sh $mode"
if ($LASTEXITCODE) { throw 'Check ADB, the selected phone, and the installed debug build.' }
