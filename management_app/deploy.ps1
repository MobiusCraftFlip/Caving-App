# Windows: builds a release and copies it with the Qt runtime into .\dist so it runs without Qt
# installed. Finds Qt as described in qt-env.ps1; set QT_DIR to choose one.
$ErrorActionPreference = "Stop"
. "$PSScriptRoot\qt-env.ps1"
Set-Location $PSScriptRoot
cargo build --release
if ($LASTEXITCODE -ne 0) { throw "cargo build failed" }
New-Item -ItemType Directory -Force dist | Out-Null
Copy-Item target\release\caving-manager.exe dist\ -Force
& "$qt\bin\windeployqt.exe" --release --qmldir qml dist\caving-manager.exe
if ($LASTEXITCODE -ne 0) { throw "windeployqt failed" }
Write-Host "Done: dist\caving-manager.exe"
