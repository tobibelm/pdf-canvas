// PDF Canvas für Windows und Linux. Eigener Build neben android/ – die Android-App bleibt unberührt.
// Notiz-Format, Zusammenführen und Export sind dieselben Kotlin-Dateien wie in der App (sharedSrc unten),
// damit Tablet und PC garantiert dasselbe lesen und schreiben.
plugins {
    kotlin("jvm") version "2.4.10"
    application
}

val appVersion = "0.46.1"
version = appVersion

kotlin { jvmToolchain(25) }

// Diese Dateien kommen 1:1 aus der Android-App (nur PDFBox heißt am PC org.apache.pdfbox statt com.tom_roush.pdfbox)
val shared = listOf(
    "Model", "FastJson", "Geometry", "NoteMerge", "TextPos", "Errors", "Units", "L", "L10nCalc", "L10nEditor", "L10nLib",
    "L10nMenus", "L10nMisc", "L10nSave", "L10nPc", "MathLayout", "TableStyle", "Syntax", "ToolConfig", "TextLayout", "FontLib",
    "Graph", "Shapes", "PageLink", "Calc", "CasioFmt", "PdfExporter", "AnnotSync", "AnnotImport", "InkGeometry", "Store", "Nextcloud", "QuickConvert", "FormatExport", "PdfTools", "Releases",
)
// Android-Klassen, die es am PC als Nachbau gibt (src/main/kotlin/android); alle anderen android-Importe fallen weg –
// wird so eine Klasse doch benutzt, scheitert der Build sofort (nichts wird still anders)
val shims = setOf("graphics.RectF", "graphics.Paint", "graphics.Typeface", "graphics.Color", "content.Context",
    "content.SharedPreferences", "os.Build", "os.Handler", "os.Looper", "net.Uri", "graphics.Bitmap", "graphics.BitmapFactory", "util.Log", "util.Xml", "os.SystemClock", "provider.OpenableColumns")
val androidSrc = file("../android/app/src/main/java/de/belm/pdfcanvas")
val sharedDir = layout.buildDirectory.dir("shared/de/belm/pdfcanvas")
val sharedSrc by tasks.registering(Sync::class) {
    from(androidSrc) { include(shared.map { "$it.kt" }) }
    into(sharedDir)
    filter { line ->
        val imp = line.removePrefix("import android.")
        if (imp != line && imp.trim() !in shims) "" else line.replace("com.tom_roush.pdfbox", "org.apache.pdfbox").replace("com/tom_roush/pdfbox", "org/apache/pdfbox")
    }
    filteringCharset = "UTF-8"
    // Filter und Liste sind keine erkannten Eingaben: immer neu kopieren (dauert Millisekunden)
    outputs.upToDateWhen { false }
}
sourceSets.main {
    kotlin.srcDir(sharedSrc.map { layout.buildDirectory.dir("shared").get() })
    // Schriften der App (Textfelder sehen gleich aus und messen gleich)
    resources.srcDir("../android/app/src/main/assets")
}
// der WebDAV-Server der Tests ist derselbe wie in den Tests der App
val sharedTest by tasks.registering(Sync::class) {
    from("../android/app/src/test/java/de/belm/pdfcanvas") { include("Dav.kt") }
    into(layout.buildDirectory.dir("sharedTest/de/belm/pdfcanvas"))
}
sourceSets.test { kotlin.srcDir(sharedTest.map { layout.buildDirectory.dir("sharedTest").get() }) }
// Fenster-Symbol; farbige Werkzeug-Symbole der App ([AppIcon])
tasks.processResources { from("packaging/pdf-canvas.png"); from("../android/app/src/main/res/drawable") { include("ic_c_*.xml") } }

dependencies {
    // Apache 2.0 – genau die Version von pdfbox-android (2.0.27): neuere subsetten beim inkrementellen Speichern doppelt
    implementation("org.apache.pdfbox:pdfbox:2.0.27")
    // Apache 2.0 – WebDAV wie in der App
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Apache 2.0 – dunkles, modernes Aussehen (Swing)
    implementation("com.formdev:flatlaf:3.5.4")
    // MIT – derselbe XML-Leser wie in Android (WebDAV-Antworten)
    implementation("net.sf.kxml:kxml2:2.3.0")
    testImplementation(kotlin("test"))
}

application {
    mainClass = "de.belm.pdfcanvas.desktop.MainKt"
    applicationName = "PDF Canvas"
}

// eigene Version für den Hinweis auf neue ([NewVersion])
tasks.jar { manifest { attributes("Implementation-Version" to appVersion) } }

tasks.test {
    useJUnitPlatform()
    // eine Frage, die im Test niemand beantwortet, soll scheitern statt ewig zu warten
    systemProperty("junit.jupiter.execution.timeout.default", "2 m")
    // Kopieren und Einfügen in einer eigenen Zwischenablage testen, nicht in der des Nutzers
    systemProperty("ownClipboard", "1")
    // echte, von der Android-App gespeicherte PDFs mitprüfen: -PappPdfs="a.pdf;b.pdf"
    providers.gradleProperty("appPdfs").orNull?.let { systemProperty("appPdfs", it) }
    providers.gradleProperty("pdfcDebug").orNull?.let { systemProperty("pdfcDebug", it) }
    providers.gradleProperty("davUrl").orNull?.let { systemProperty("davUrl", it) }
    providers.gradleProperty("davRoot").orNull?.let { systemProperty("davRoot", it) }
    providers.gradleProperty("windowPdf").orNull?.let { systemProperty("windowPdf", it) }
    testLogging { showStandardStreams = true }
}
