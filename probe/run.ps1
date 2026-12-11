$ErrorActionPreference = 'Continue'
foreach ($rev in 'base', 'fix') {
  $exe = "arb-$rev\target\release\examples\pr16_probe.exe"
  Write-Host "=================== $rev ==================="
  foreach ($c in 'rgba', 'png', 'both', 'transparent') {
    Write-Host "----- [$rev] set $c"
    & $exe set $c
    python probe\qt_read.py
    powershell.exe -NoProfile -STA -File probe\winforms.ps1
    & $exe get
  }
  Write-Host "----- [$rev] dibonly"
  & $exe dibonly
  Write-Host "----- [$rev] pngonly"
  & $exe pngonly
  Write-Host "----- [$rev] leak"
  & $exe leak
}
