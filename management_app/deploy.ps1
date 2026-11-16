# Builds a release and copies it with the Qt runtime into .\dist so it runs without Qt installed.
$ErrorActionPreference = "Stop"
$qt = if ($env:QT_DIR) { $env:QT_DIR } else { "D:\Qt\6.8.3\msvc2022_64" }
$env:QMAKE = "$qt\bin\qmake.exe"
$env:PATH = "$qt\bin;$env:USERPROFILE\.cargo\bin;$env:PATH"
Set-Location $PSScriptRoot
cargo build --release
New-Item -ItemType Directory -Force dist | Out-Null
Copy-Item target\release\caving-manager.exe dist\ -Force
& "$qt\bin\windeployqt.exe" --release --qmldir qml dist\caving-manager.exe
Write-Host "Done: dist\caving-manager.exe"
