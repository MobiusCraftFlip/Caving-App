# Builds and runs Caving Manager. Usage: .\run.ps1 [-Release]
param([switch]$Release)
$ErrorActionPreference = "Stop"
$qt = if ($env:QT_DIR) { $env:QT_DIR } else { "D:\Qt\6.8.3\msvc2022_64" }
$env:QMAKE = "$qt\bin\qmake.exe"
$env:PATH = "$qt\bin;$env:USERPROFILE\.cargo\bin;$env:PATH"
Set-Location $PSScriptRoot
if ($Release) { cargo run --release } else { cargo run }
