#requires -Version 7
# Prüft den Installer an einem Testprodukt „PDFC Test“ (eigene Kennungen, Dateiendung .pdfctest); ein installiertes PDF Canvas bleibt unberührt.
# Aufruf: pwsh packaging/msi-test.ps1   Braucht wie package.sh JAVA_HOME und WiX 3 im PATH. Als Administrator gestartet auch den Weg „Für alle Benutzer“.
$ErrorActionPreference = 'Stop'
$W = Join-Path ([IO.Path]::GetTempPath()) 'pdfc-msi-test'; $Bild = "$W\neu\PDFC Test"; $Alt = "$W\alt\PDFC Test"; $z = "$W\ziel"
$Kenn = '22222222-3333-4444-8555-666666666666'; $Code = "{$Kenn}"; $Std = "$env:LOCALAPPDATA\PDFC Test"; $Prog = "$env:ProgramW6432\PDFC Test"; $Dll = 'runtime\bin\java.dll'
$admin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole('Administrators')
function Links([bool]$alle) { $o = if ($alle) { 'CommonPrograms', 'CommonDesktopDirectory' } else { 'Programs', 'DesktopDirectory' }
  "$([Environment]::GetFolderPath($o[0]))\PDFC Test\PDFC Test.lnk", "$([Environment]::GetFolderPath($o[1]))\PDFC Test.lnk" }

$script:rot = 0
function Ok([string]$was, [bool]$gut, $sonst = '') { if ($gut) { "  ok     $was" } else { $script:rot++; "  FEHLER $was   [$sonst]" } }
function Msi([string]$log, [string[]]$a) { (Start-Process msiexec.exe -ArgumentList ($a + @('/qn', '/l*v', "`"$W\$log.log`"")) -PassThru -Wait).ExitCode }
function Neu([string]$name, [string]$log, [string[]]$mehr = @()) { Msi $log (@('/i', "`"$W\$name.msi`"") + $mehr) }
function Codes { $i = New-Object -ComObject WindowsInstaller.Installer; @(foreach ($p in $i.GetType().InvokeMember('RelatedProducts', 'GetProperty', $null, $i, @($Code))) { $p }) }
function Da { $i = New-Object -ComObject WindowsInstaller.Installer; (@(Codes) | ForEach-Object { $i.GetType().InvokeMember('ProductInfo', 'GetProperty', $null, $i, @([string]$_, 'VersionString')) }) -join ',' }
function Weg { foreach ($p in Codes) { [void](Msi 'weg' @('/x', $p)) } }
function Leer([string]$d) { if (Test-Path -LiteralPath $d) { Remove-Item -Recurse -Force -LiteralPath $d } }
function Zahl([string]$d) { if (Test-Path -LiteralPath $d) { @(Get-ChildItem -LiteralPath $d -Recurse -File -Force).Count } else { 0 } }
function Fehlend([string]$d, [string]$von = $Bild) { @(Get-ChildItem -LiteralPath $von -Recurse -File -Force | Where-Object { $f = "$d$($_.FullName.Substring($von.Length))"
  -not (Test-Path -LiteralPath $f) -or (Get-FileHash -LiteralPath $f).Hash -ne (Get-FileHash -LiteralPath $_.FullName).Hash }).Count }
function Eigene([string]$d) { New-Item -ItemType Directory -Force "$d\Uni\Skripte" | Out-Null; 'meine Notizen' | Set-Content "$d\eigene.txt"; 'wichtig' | Set-Content "$d\Uni\Skripte\blatt.txt" }
function EigeneDa([string]$d) { (Get-Content "$d\eigene.txt" -ErrorAction Ignore) -eq 'meine Notizen' -and (Get-Content "$d\Uni\Skripte\blatt.txt" -ErrorAction Ignore) -eq 'wichtig' }
function Reg([string]$k, [string]$n = '(default)', [string]$wo = 'HKCU') { (Get-ItemProperty -LiteralPath "${wo}:\Software\$k" -ErrorAction Ignore).$n }
function Eingetragen([string]$ordner, [bool]$alle) { $wo = if ($alle) { 'HKLM' } else { 'HKCU' }; $sh = New-Object -ComObject WScript.Shell
  (Reg 'PDFC Test' 'InstallDir' $wo) -eq "$ordner\" -and (Reg 'Classes\pdfctest.datei\shell\open\command' -wo $wo) -eq "`"$ordner\PDFC Test.exe`" `"%1`"" -and
  $null -ne (Reg 'Classes\.pdfctest\OpenWithProgids' 'pdfctest.datei' $wo) -and -not (Reg 'Classes\.pdfctest' -wo $wo) -and
  @(Links $alle | Where-Object { (Test-Path $_) -and $sh.CreateShortcut($_).TargetPath -eq "$ordner\PDFC Test.exe" }).Count -eq 2 }
function Spurlos([string]$ordner, [bool]$alle) { $wo = if ($alle) { 'HKLM' } else { 'HKCU' }
  -not (Test-Path -LiteralPath $ordner) -and -not (Test-Path "${wo}:\Software\PDFC Test") -and -not (Test-Path "${wo}:\Software\Classes\pdfctest.datei") -and @(Links $alle | Where-Object { Test-Path $_ }).Count -eq 0 }

# ---- Testpakete: ein leeres Programm als App-Image; die alte Fassung baut jpackage wie bei 0.42.0 und 0.43.0
Weg; if (Da) { throw "PDFC Test ist noch installiert: $(Da)" }; Leer $W; New-Item -ItemType Directory "$W\jar" | Out-Null
$jp = "$env:JAVA_HOME\bin\jpackage.exe"; & "$env:JAVA_HOME\bin\jar.exe" -cfe "$W\jar\leer.jar" Leer -C "$W\jar" . ; if ($LASTEXITCODE) { throw 'jar' }
& $jp --type app-image --name 'PDFC Test' --input "$W\jar" --main-jar leer.jar --add-modules java.base --dest "$W\neu"; if ($LASTEXITCODE) { throw 'jpackage' }
Copy-Item -Recurse "$W\neu" "$W\alt"; Copy-Item "$env:WINDIR\System32\version.dll" "$Alt\$Dll" -Force # steht für „dieselbe Java-Datei in älterer Fassung“
$wxs = [IO.File]::ReadAllText("$PSScriptRoot\pdf-canvas.wxs")
foreach ($p in @(@('0.43.0', '1.0.0'), @('PDF Canvas', 'PDFC Test'), @('6f1c2b7e-4d3a-4e8b-9a51-2c7d0e5f8a13', $Kenn), @('"5d0a2f9b-', '"11110001-'), @('"c3e7b1d4-', '"11110002-'), @('"8b6f4a20-', '"11110003-'),
    @('progid624b3589e3733859b76583f6ec89da11', 'pdfctest.datei'), @('.pdf\OpenWithProgids', '.pdfctest\OpenWithProgids'), @('"canvas"', '"test"'))) {
  if (-not $wxs.Contains($p[0])) { throw "nicht mehr in pdf-canvas.wxs: $($p[0])" }; $wxs = $wxs.Replace($p[0], $p[1]) }
[IO.File]::WriteAllText("$W\test.wxs", $wxs)
$vor = '<Custom Action="KeepForeign" Before="InstallValidate">'; if (-not $wxs.Contains($vor)) { throw 'KeepForeign nicht gefunden' }
[IO.File]::WriteAllText("$W\kaputt.wxs", $wxs.Replace('<Icon Id=', '<CustomAction Id="Bumm" Directory="TARGETDIR" ExeCommand="cmd.exe /c exit 1" Execute="deferred" Return="check" /><Icon Id=').Replace($vor, "<Custom Action=`"Bumm`" After=`"InstallFiles`">1</Custom>$vor"))
$bau = @(@{ n = '1.1.0'; b = $Bild; x = 'test' }, @{ n = '1.2.0'; b = $Bild; x = 'test' }, @{ n = 'kaputt'; b = $Bild; x = 'kaputt' }, @{ n = 'aelter'; b = $Alt; x = 'test' }, @{ n = '1.0.0' }) | ForEach-Object -ThrottleLimit 3 -Parallel {
  if ($_.b) { & "$using:PSScriptRoot\msi.ps1" -V ($_.n -match '^\d' ? $_.n : '1.2.0') -Src $_.b -Out "$using:W\$($_.n).msi" -Wxs "$using:W\$($_.x).wxs" }
  else { & $using:jp --type msi --name 'PDFC Test' --vendor 'PDFC Test' --app-version 1.0.0 --app-image $using:Bild --dest $using:W --win-per-user-install --win-menu --win-menu-group 'PDFC Test' --win-shortcut --win-dir-chooser --win-upgrade-uuid $using:Kenn 2>&1 | Out-Null; Move-Item "$using:W\PDFC Test-1.0.0.msi" "$using:W\1.0.0.msi" } }
foreach ($n in '1.0.0', '1.1.0', '1.2.0', 'kaputt', 'aelter') { if (-not (Test-Path "$W\$n.msi")) { $bau; throw "$n.msi fehlt" } }

'Nur für mich: neu installieren, entfernen'
$r = Neu '1.1.0' 'a1'; Ok 'alle Dateien da, Startmenü, Desktop, „Öffnen mit“; Standardprogramm nicht angetastet' ($r -eq 0 -and (Fehlend $Std) -eq 0 -and (Eingetragen $Std $false)) $r
Weg; Ok 'nichts übrig' (Spurlos $Std $false)
'Umstieg von 0.43.0 in einem Ordner mit eigenen Dateien'
Eigene $z; [void](Neu '1.0.0' 'b0' "INSTALLDIR=`"$z`""); Ok 'alte Fassung liegt dort' ((Da) -eq '1.0.0' -and (Zahl $z) -gt 50) (Da)
$r = Neu '1.1.0' 'b1'; Ok 'ersetzt, im selben Ordner, vollständig' ($r -eq 0 -and (Da) -eq '1.1.0' -and (Fehlend $z) -eq 0 -and (Eingetragen $z $false) -and -not (Test-Path $Std)) "$r $(Da) fehlend $(Fehlend $z)"
Ok 'eigene Dateien überleben, von der alten Fassung bleibt nichts' ((EigeneDa $z) -and (Zahl $z) -eq (Zahl $Bild) + 2) (Zahl $z)
'Aktualisieren'
$r = Neu '1.2.0' 'c1'; Ok 'neuere vollständig' ($r -eq 0 -and (Da) -eq '1.2.0' -and (Fehlend $z) -eq 0 -and (EigeneDa $z)) "$r $(Da) fehlend $(Fehlend $z)"
$r = Neu '1.1.0' 'c2'; Ok 'zurück auf die ältere vollständig' ($r -eq 0 -and (Da) -eq '1.1.0' -and (Fehlend $z) -eq 0 -and (EigeneDa $z)) "$r $(Da) fehlend $(Fehlend $z)"
$r = Neu 'aelter' 'c3'; Ok 'auch mit älterem Java vollständig' ($r -eq 0 -and (Da) -eq '1.2.0' -and (Fehlend $z $Alt) -eq 0) "$r $(Da) fehlend $(Fehlend $z $Alt)"
'Aktualisieren scheitert mittendrin'
$r = Neu 'kaputt' 'd1'; Ok 'gemeldet, abgeräumt, eigene Dateien da' ($r -eq 1603 -and -not (Da) -and (EigeneDa $z) -and (Zahl $z) -eq 2) "$r $(Da) $(Zahl $z) Dateien"
$r = Neu '1.2.0' 'd2' "INSTALLDIR=`"$z`""; Ok 'zweiter Versuch klappt' ($r -eq 0 -and (Da) -eq '1.2.0' -and (Fehlend $z) -eq 0) "$r $(Da)"
Weg; Ok 'entfernt, eigene Dateien da' ((EigeneDa $z) -and (Zahl $z) -eq 2) (Zahl $z)

'Für alle Benutzer'
$alle = 'ALLUSERS=1', 'MSIINSTALLPERUSER=""'
[void](Neu '1.1.0' 'e0'); $eigen = @(Codes)[0]; $r = Neu '1.2.0' 'e1' $alle; $ziel = (Get-Content "$W\e1.log") -match 'Dir \(target\)' -replace '\s+', ' '
Ok 'Ziel ist „Programme“, Startmenü und Desktop für alle' (($ziel -match "Key: INSTALLDIR , Object: $([regex]::Escape("$Prog\"))") -and ($ziel -match [regex]::Escape((Split-Path (Links $true)[0]))) -and ($ziel -match [regex]::Escape((Split-Path (Links $true)[1])))) ($ziel -join ' | ')
if (-not $admin) {
  Ok 'ohne Rechte abgelehnt, die eigene Fassung bleibt unberührt' ($r -ne 0 -and (Da) -eq '1.1.0' -and (Fehlend $Std) -eq 0 -and (Eingetragen $Std $false)) "$r $(Da)"
  '  NICHT geprüft: Installieren, Wechseln und Entfernen mit Rechten (dafür als Administrator starten)'
} else {
  Ok 'neben der eigenen Fassung installiert' ($r -eq 0 -and (Fehlend $Prog) -eq 0 -and (Eingetragen $Prog $true) -and (Fehlend $Std) -eq 0) "$r fehlend $(Fehlend $Prog)"
  [void](Msi 'e2' @('/x', $eigen)) # das tut der Installer mit Fenstern nach dem Wechsel selbst (RemoveOldUser)
  Ok 'eigene Fassung restlos weg, die für alle vollständig' ((Spurlos $Std $false) -and (Fehlend $Prog) -eq 0 -and (Eingetragen $Prog $true)) "$(Zahl $Std) Dateien übrig, fehlend $(Fehlend $Prog)"
  $r = Neu '1.1.0' 'e3' $alle; Ok 'ersetzt' ($r -eq 0 -and (Da) -eq '1.1.0' -and (Fehlend $Prog) -eq 0 -and (Eingetragen $Prog $true)) "$r $(Da)"
}
Weg; Ok 'nichts übrig' ((Spurlos $Std $false) -and (Spurlos $Prog $true) -and -not (Da)) (Da)
if ($script:rot) { "$($script:rot) Fehler, Protokolle in $W"; exit 1 } else { Leer $W; 'Installer: alles in Ordnung' }
