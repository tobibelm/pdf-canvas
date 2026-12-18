#!/bin/bash
# Fertige Pakete bauen (nach `gradlew installDist`):
#   Windows (Git-Bash):  packaging/package.sh windows   -> build/dist/PDF Canvas-<v>.msi (Installer) und pdf-canvas-<v>-windows.zip (ohne Installation)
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
    # MSI (braucht WiX 3 im PATH): für den eigenen Benutzer, ohne Admin; Startmenü, Desktop-Verknüpfung, „Öffnen mit“ für PDFs.
    # Feste Upgrade-ID: eine neuere MSI ersetzt die alte (Notizen liegen in %APPDATA% und bleiben).
    "$JP" --type msi "${COMMON[@]}" --icon packaging/pdf-canvas.ico --dest "$OUT"       --win-per-user-install --win-menu --win-menu-group "PDF Canvas" --win-shortcut --win-dir-chooser       --win-upgrade-uuid 6f1c2b7e-4d3a-4e8b-9a51-2c7d0e5f8a13 --file-associations packaging/pdf.properties
    "$JP" --type app-image "${COMMON[@]}" --icon packaging/pdf-canvas.ico --dest build/jp
    rm -f "$OUT/pdf-canvas-$V-windows.zip"
    (cd build/jp && powershell.exe -NoProfile -Command "Compress-Archive -Path 'PDF Canvas' -DestinationPath '../dist/pdf-canvas-$V-windows.zip'")
    ;;
  linux)
    "$JP" --type deb "${COMMON[@]}" --icon packaging/pdf-canvas.png --dest "$OUT" \
      --linux-package-name pdf-canvas --linux-shortcut --linux-menu-group "Office" --linux-app-category "office" \
      --file-associations packaging/pdf.properties
    "$JP" --type app-image "${COMMON[@]}" --icon packaging/pdf-canvas.png --dest build/jp
    tar -C build/jp -czf "$OUT/pdf-canvas-$V-linux.tar.gz" "PDF Canvas"
    ;;
  *) echo "windows | linux"; exit 1 ;;
esac
ls -la "$OUT"
