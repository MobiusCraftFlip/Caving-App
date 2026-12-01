# Finds Qt 6 and Cargo for the other .ps1 scripts (dot-source it: . "$PSScriptRoot\qt-env.ps1").
# Qt is taken from, in order: $env:QT_DIR (e.g. C:\Qt\6.8.3\msvc2022_64), $env:QMAKE, qmake6 or
# qmake on PATH, then the newest C:\Qt\6.*\msvc*_64 (the Qt online installer's default folder).
# Sets $qt (the Qt folder), $env:QMAKE and PATH.
$qt = $null
if ($env:QT_DIR) {
    $qt = $env:QT_DIR
} elseif ($env:QMAKE -and (Test-Path $env:QMAKE)) {
    $qt = Split-Path (Split-Path $env:QMAKE -Parent) -Parent
} else {
    $onPath = Get-Command qmake6, qmake -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($onPath) {
        $qt = Split-Path (Split-Path $onPath.Source -Parent) -Parent
    } else {
        $qt = Get-ChildItem "C:\Qt\6.*\msvc*_64" -Directory -ErrorAction SilentlyContinue |
            Sort-Object { try { [version]$_.Parent.Name } catch { [version]"0.0" } } -Descending |
            Select-Object -First 1 -ExpandProperty FullName
    }
}
if (-not $qt -or -not (Test-Path "$qt\bin")) {
    throw "Qt 6 wasn't found. Set QT_DIR to your Qt folder, e.g. C:\Qt\6.8.3\msvc2022_64"
}
$qmake = @("$qt\bin\qmake6.exe", "$qt\bin\qmake.exe") | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $qmake) { throw "No qmake in $qt\bin" }
$env:QMAKE = $qmake
$env:PATH = "$qt\bin;$env:USERPROFILE\.cargo\bin;$env:PATH"
