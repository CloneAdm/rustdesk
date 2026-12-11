# Starts `rustdesk.exe --server` as the runner user with direct IP access and runs the controller.
param([string] $Exe, [string] $ProbeExe, [string] $Bomb)
$ErrorActionPreference = 'Continue'
$env:RD_PW = 'Rd' + [guid]::NewGuid().ToString('N').Substring(0, 12)
Write-Output "::add-mask::$env:RD_PW"
$cfg = "$env:APPDATA\RustDesk\config"
New-Item -ItemType Directory -Force $cfg | Out-Null
$utf8 = New-Object System.Text.UTF8Encoding($false)
[IO.File]::WriteAllText("$cfg\RustDesk.toml", "password = '$env:RD_PW'`n", $utf8)
[IO.File]::WriteAllText("$cfg\RustDesk2.toml", @"
[options]
direct-server = 'Y'
custom-rendezvous-server = '127.0.0.1'
verification-method = 'use-permanent-password'
approve-mode = 'password'
"@, $utf8)
$server = Start-Process $Exe -ArgumentList '--server' -PassThru
$deadline = (Get-Date).AddSeconds(120)
while (-not (Get-NetTCPConnection -LocalPort 21118 -State Listen -ErrorAction SilentlyContinue)) {
    if ((Get-Date) -gt $deadline) { Write-Output 'RustDesk did not open the direct access port'; exit 1 }
    Start-Sleep 2
}
Start-Sleep 5
$env:BOMB_PNG = $Bomb
python e2e\clip_e2e.py --probe-exe $ProbeExe
$rc = $LASTEXITCODE
Get-CimInstance Win32_Process -Filter "Name='rustdesk.exe'" | ForEach-Object { "pid=$($_.ProcessId) cmd=$($_.CommandLine)" }
Get-ChildItem -Recurse "$env:APPDATA\RustDesk\log" -Filter *.log -ErrorAction SilentlyContinue | ForEach-Object {
    "== $($_.FullName)"
    Select-String -Path $_.FullName -Pattern 'clipboard|arboard|CF_DIBV5|PNG' | Select-Object -Last 40 | ForEach-Object { $_.Line }
}
Get-Process rustdesk -ErrorAction SilentlyContinue | Stop-Process -Force
exit $rc
