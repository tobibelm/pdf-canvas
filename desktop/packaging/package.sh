#!/bin/bash
# Fertige Pakete bauen (nach `gradlew installDist`):
#   Windows (Git-Bash):  packaging/package.sh windows   -> build/dist/pdf-canvas-<v>-windows.msi (Installer) und pdf-canvas-<v>-windows.zip (ohne Installation)
#   Linux (WSL/Ubuntu):  packaging/package.sh linux     -> build/dist/pdf-canvas_<v>_amd64.deb und pdf-canvas-<v>-linux.tar.gz
# JAVA_HOME = JDK 25 mit jpackage. Java ist im Paket enthalten – auf dem Rechner muss nichts installiert sein.
set -euo pipefail
cd "$(dirname "$0")/.."
OS="$1"
V=$(sed -n 's/^val appVersion = "\(.*\)"/\1/p' build.gradle.kts)
LIB="build/install/PDF Canvas/lib"
JP="$JAVA_HOME/bin/jpackage"; [ -x "$JP" ] || JP="$JAVA_HOME/bin/jpackage.exe"
# Module laut jdeps + TLS (https zur Nextcloud), deutsche Zahlen-/Datumsformate, Zeichensätze, Bildschirmleser
MODS="java.base,java.desktop,java.logging,jdk.crypto.ec,jdk.localedata,jdk.charsets,jdk.accessibility"
COMMON=(--name "PDF Canvas" --app-version "$V" --vendor "PDF Canvas" --description "PDF-Annotator: Skripte beschriften, Rand dazu, rechnen"
  --input "$LIB" --main-jar "pdf-canvas-desktop-$V.jar" --main-class de.belm.pdfcanvas.desktop.MainKt
  --add-modules "$MODS" --jlink-options "--strip-debug --no-header-files --no-man-pages --include-locales=de,en"
  --java-options "-Xmx2g" --java-options "-Dfile.encoding=UTF-8")
OUT=build/dist; mkdir -p "$OUT"; rm -rf build/jp; mkdir -p build/jp
case "$OS" in
  windows)
    "$JP" --type app-image "${COMMON[@]}" --icon packaging/pdf-canvas.ico --dest build/jp
    rm -f "$OUT/pdf-canvas-$V-windows.zip" "$OUT/pdf-canvas-$V-windows.msi"
    (cd build/jp && powershell.exe -NoProfile -Command "\$ErrorActionPreference = 'Stop'; Compress-Archive -Path 'PDF Canvas' -DestinationPath '../dist/pdf-canvas-$V-windows.zip'")
    # MSI (braucht WiX 3 im PATH): nur für mich oder für alle Benutzer, siehe pdf-canvas.wxs; geprüft mit msi-test.ps1
    powershell.exe -NoProfile -ExecutionPolicy Bypass -File packaging/msi.ps1 -V "$V" -Src "$(cygpath -aw "build/jp/PDF Canvas")" -Out "$(cygpath -aw "$OUT")\\pdf-canvas-$V-windows.msi"
    ;;
  linux)
    # packaging/linux: eigener Menüeintrag – dem von jpackage fehlt %F (dann ein Programmstart je Datei) und die Zuordnung des Fensters
    "$JP" --type deb "${COMMON[@]}" --icon packaging/pdf-canvas.png --dest "$OUT" \
      --linux-package-name pdf-canvas --linux-shortcut --linux-app-category "office" --resource-dir packaging/linux
    "$JP" --type app-image "${COMMON[@]}" --icon packaging/pdf-canvas.png --dest build/jp
    tar -C build/jp -czf "$OUT/pdf-canvas-$V-linux.tar.gz" "PDF Canvas"
    ;;
  *) echo "windows | linux"; exit 1 ;;
esac
ls -la "$OUT"
