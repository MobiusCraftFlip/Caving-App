# Windows: builds and runs Caving Manager. Usage: .\run.ps1 [-Release]
# Finds Qt as described in qt-env.ps1; set QT_DIR to choose one.
param([switch]$Release)
$ErrorActionPreference = "Stop"
. "$PSScriptRoot\qt-env.ps1"
Set-Location $PSScriptRoot
if ($Release) { cargo run --release } else { cargo run }
