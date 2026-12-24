package de.belm.pdfcanvas

import android.content.Context
import android.graphics.Typeface
import java.io.File

/**
 * Schriftarten für Textfelder: die eingebaute Liberation Sans, eigene Schriften (aus Dateien importiert, liegen im App-Ordner)
 * und ein paar Systemschriften, soweit das Gerät sie hat. Schlüssel: [SANS], "bld:Datei.ttf", "imp:Datei.ttf", "sys:Datei.ttf".
 * "" = Liberation Sans in Feldern aus Fassungen bis 0.43. Android rundete damals jede Buchstabenbreite auf ganze Punkt; diese
 * Felder behalten ihre Zeilen und ihre Breite, sonst passte die Handschrift daneben nicht mehr (siehe [TextLayout.withFont]).
 * Im PDF werden benutzte Zeichen der gewählten Schrift eingebettet.
 */
object FontLib {
    class Entry(val key: String, val label: String)
    /** Liberation Sans für neue Felder: Breiten genau wie in der PDF und am PC. Ältere Fassungen lesen es als Liberation Sans. */
    const val SANS = "std"

    private var appDir: File? = null
    private var appCtx: Context? = null
    private val faces = HashMap<String, Typeface?>()

    /** Mitgelieferte freie Schriften (Dateiname in assets/fonts) und ihre Namen. */
    private val BUNDLED = listOf(
        "OpenDyslexic-Regular.ttf" to "OpenDyslexic (Legasthenie)", "AtkinsonHyperlegible-Regular.ttf" to "Atkinson Hyperlegible",
        "OpenSans-Regular.ttf" to "Open Sans", "Lato-Regular.ttf" to "Lato", "FiraSans-Regular.ttf" to "Fira Sans", "FiraMono-Regular.ttf" to "Fira Mono",
        "EBGaramond-Regular.ttf" to "EB Garamond", "Caveat-Regular.ttf" to "Caveat (Handschrift)", "IndieFlower-Regular.ttf" to "Indie Flower (Handschrift)",
        "Pacifico-Regular.ttf" to "Pacifico (Schreibschrift)",
    )

    /** Systemschriften, die gut lesbar sind (nur wenn vorhanden). */
    private val SYSTEM = listOf(
        "Roboto-Regular.ttf" to "Roboto", "NotoSerif-Regular.ttf" to "Noto Serif", "DroidSansMono.ttf" to "Droid Sans Mono",
        "CutiveMono.ttf" to "Cutive Mono", "DancingScript-Regular.ttf" to "Dancing Script", "ComingSoon.ttf" to "Coming Soon",
        "CarroisGothicSC-Regular.ttf" to "Carrois Gothic", "SourceSansPro-Regular.ttf" to "Source Sans", "GoogleSans-Regular.ttf" to "Google Sans",
        "RobotoCondensed-Regular.ttf" to "Roboto Condensed",
    )

    fun init(ctx: Context) { appCtx = ctx.applicationContext; if (appDir == null) appDir = File(ctx.applicationContext.filesDir, "fonts") }

    fun dir(ctx: Context): File = File(ctx.applicationContext.filesDir, "fonts").also { it.mkdirs(); appDir = it; appCtx = ctx.applicationContext }

    /** Schriftdaten zum Einbetten in die PDF (mitgelieferte aus den Assets, sonst aus der Datei); null = unbekannt. */
    fun stream(key: String): java.io.InputStream? = when {
        key.startsWith("bld:") -> appCtx?.let { c -> runCatching { c.assets.open("fonts/" + key.removePrefix("bld:")) }.getOrNull() }
        else -> file(key)?.inputStream()
    }
    fun exists(key: String) = key.isEmpty() || key == SANS || key.startsWith("bld:") && BUNDLED.any { "bld:" + it.first == key } || file(key) != null

    fun file(key: String): File? = when {
        key.startsWith("imp:") -> appDir?.let { File(it, key.removePrefix("imp:")) }?.takeIf { it.exists() }
        key.startsWith("sys:") -> File("/system/fonts", key.removePrefix("sys:")).takeIf { it.exists() }
        else -> null
    }

    /** Schrift für Bildschirm und Layout; unbekannt/fehlt = Liberation Sans. */
    @Synchronized
    fun typeface(key: String): Typeface {
        if (key.isEmpty() || key == SANS) return Fonts.sans
        return faces.getOrPut(key) {
            if (key.startsWith("bld:")) appCtx?.let { c -> runCatching { Typeface.createFromAsset(c.assets, "fonts/" + key.removePrefix("bld:")) }.getOrNull() }
            else file(key)?.let { f -> runCatching { Typeface.createFromFile(f) }.getOrNull() }
        } ?: Fonts.sans
    }

    fun list(ctx: Context): List<Entry> {
        val out = ArrayList<Entry>()
        out.add(Entry(SANS, "Liberation Sans"))
        for ((f, label) in BUNDLED) out.add(Entry("bld:$f", L.t(label)))
        dir(ctx).listFiles()?.filter { it.extension.lowercase() in setOf("ttf", "otf") }?.sortedBy { it.name.lowercase() }
            ?.forEach { out.add(Entry("imp:" + it.name, it.nameWithoutExtension.replace('_', ' ').replace('-', ' '))) }
        for ((f, label) in SYSTEM) File("/system/fonts", f).takeIf { it.exists() && !isCff(it) }?.let { out.add(Entry("sys:$f", label)) }
        return out
    }

    /** OpenType-Schrift mit CFF-Umrissen (Kennung „OTTO“): kann die PDF-Bibliothek nicht einbetten. */
    private fun isCff(f: File): Boolean = runCatching {
        f.inputStream().use { val b = ByteArray(4); it.read(b) == 4 && String(b, Charsets.ISO_8859_1) == "OTTO" }
    }.getOrDefault(false)

    fun label(ctx: Context, key: String): String = list(ctx).firstOrNull { it.key == key }?.label ?: "Liberation Sans"

    /** Gewählte Datei als eigene Schrift übernehmen. Gibt den Schlüssel zurück oder wirft eine Ausnahme mit lesbarer Meldung. */
    fun import(ctx: Context, uri: android.net.Uri, name: String): String {
        val clean = name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        require(clean.lowercase().endsWith(".ttf") || clean.lowercase().endsWith(".otf")) { L.t("Bitte eine .ttf- oder .otf-Datei wählen") }
        val dst = File(dir(ctx), clean)
        val inp = ctx.contentResolver.openInputStream(uri) ?: throw IllegalArgumentException(L.t("Datei nicht lesbar"))
        // erst vollständig in eine Zwischendatei schreiben: ein Abbruch darf keine leere/halbe Schrift hinterlassen
        val tmp = File(dir(ctx), clean + ".tmp")
        try {
            inp.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) { tmp.copyTo(dst, overwrite = true); tmp.delete() }
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
        if (isCff(dst)) {
            dst.delete()
            throw IllegalArgumentException(L.t("Diese Schrift (OpenType mit CFF-Umrissen) lässt sich nicht in PDFs einbetten. Bitte die .ttf-Fassung wählen."))
        }
        val ok = runCatching { Typeface.createFromFile(dst) }.getOrNull()
        if (ok == null || ok == Typeface.DEFAULT) { dst.delete(); throw IllegalArgumentException(L.t("Diese Schrift lässt sich nicht lesen")) }
        synchronized(this) { faces.remove("imp:$clean") }
        return "imp:$clean"
    }
}
