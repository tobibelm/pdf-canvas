# Baut aus einem fertigen App-Image die MSI (für package.sh und msi-test.ps1). Braucht WiX 3 im PATH.
param([Parameter(Mandatory)][string]$V, [Parameter(Mandatory)][string]$Src, [Parameter(Mandatory)][string]$Out, [string]$Wxs)
$ErrorActionPreference = 'Stop'; if (-not $Wxs) { $Wxs = "$PSScriptRoot\pdf-canvas.wxs" } # als Vorgabe oben bliebe der Ordner in PowerShell 5 leer
$tmp = "$Out.tmp"; New-Item -ItemType Directory -Force $tmp | Out-Null
function Wix([string]$prog, [string[]]$a) { & $prog @a -nologo; if ($LASTEXITCODE) { throw "$prog ist gescheitert ($LASTEXITCODE)" } }
Wix heat.exe @('dir', $Src, '-ag', '-sfrag', '-sreg', '-scom', '-srd', '-dr', 'INSTALLDIR', '-cg', 'Files', '-var', 'var.Src', '-out', "$tmp\files.wxs")
Wix candle.exe @('-arch', 'x64', "-dV=$V", "-dSrc=$Src", '-ext', 'WixUtilExtension', '-out', "$tmp\files.wixobj", "$tmp\files.wxs")
Wix candle.exe @('-arch', 'x64', "-dV=$V", "-dSrc=$Src", '-ext', 'WixUtilExtension', '-out', "$tmp\main.wixobj", $Wxs)
# ICE57 hält „HKLM oder HKCU je nach Auswahl“ (HKMU) für einen Fehler; ICE40/61 warnen vor gewollten Einstellungen (amus, ältere Fassung erlaubt)
Wix light.exe @('-spdb', '-sice:ICE57', '-sice:ICE40', '-sice:ICE61', '-ext', 'WixUIExtension', '-ext', 'WixUtilExtension', '-cultures:de-DE', '-loc', "$PSScriptRoot\msi-de.wxl", '-b', $PSScriptRoot, '-out', $Out, "$tmp\files.wixobj", "$tmp\main.wixobj")
Remove-Item -Recurse -Force $tmp
