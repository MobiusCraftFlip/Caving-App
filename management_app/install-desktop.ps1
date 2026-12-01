# Windows: adds Caving Manager to the Start menu (for this user only). Builds the standalone
# release in .\dist first (deploy.ps1) unless -NoBuild is given. Usage: .\install-desktop.ps1 [-NoBuild]
param([switch]$NoBuild)
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot
if (-not $NoBuild) { & "$PSScriptRoot\deploy.ps1" }
$exe = Join-Path $PSScriptRoot "dist\caving-manager.exe"
if (-not (Test-Path $exe)) { throw "$exe not found; run .\deploy.ps1 first" }

# Start in the project folder so the manager finds local.properties, the APK and tools\.
$project = Split-Path $PSScriptRoot -Parent
$programs = [Environment]::GetFolderPath("Programs")
$link = Join-Path $programs "Caving Manager.lnk"
$shell = New-Object -ComObject WScript.Shell
$shortcut = $shell.CreateShortcut($link)
$shortcut.TargetPath = $exe
$shortcut.WorkingDirectory = $project
$shortcut.IconLocation = "$exe,0"
$shortcut.Description = "Install the Caving app and manage its library over USB"
$shortcut.Save()
Write-Host "Installed: $link -> $exe"
