package de.belm.pdfcanvas

import android.graphics.Color
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * Rückweg aus anderen Programmen: Der Export schreibt Striche und Texte als echte PDF-Anmerkungen ([PdfExporter]) und
 * merkt sich in einem Anhang, welche Anmerkung (/NM) zu welcher Notiz gehört. Wurde die gespeicherte PDF danach in Xodo & Co.
 * bearbeitet, vergleicht [diff] sie mit den mitgereisten Notizen: verschoben, skaliert, umgefärbt, gelöscht, neu dazugekommen.
 * [apply] trägt genau diese Änderungen in die Notizen ein – was unverändert blieb, behält Druck, Formen und Textart.
 */
object AnnotSync {
    const val PREFIX = "pdfcanvas-"
    /** Luft um einen Text im Rechteck der Anmerkung (wie beim Einlesen fremder Textfelder). */
    const val TEXT_PAD = 2f
    private val INK_LIST = COSName.getPDFName("InkList")
    private const val EPS = 0.03f

    class Swap<T>(val old: List<T>, val new: List<T>)

    class PageChanges {
        val strokes = ArrayList<Swap<Stroke>>()
        val texts = ArrayList<Swap<TextBox>>()
        val highlights = ArrayList<Swap<Highlight>>()
        val added = AnnotImport.Found()
        val isEmpty get() = strokes.isEmpty() && texts.isEmpty() && highlights.isEmpty() && added.isEmpty
    }

    /** [kept]: neue fremde Anmerkungen, die sich nicht in Notizen umwandeln lassen (Kommentar, Stempel …) – Überschreiben entfernte sie. */
    class Changes(val pages: Map<Int, PageChanges>, val kept: Int = 0)

    private fun r2s(v: Float) = (Math.round(v * 100) / 100.0).toString()

    /** Kennzeichen der fremden Anmerkungen einer Seite (Name und Lage) – damit sie später nicht als „neu“ gelten. Bei Formularfeldern zählt der Inhalt: [form]. */
    fun prints(page: PDPage): List<String> {
        val out = ArrayList<String>()
        for (a in AnnotImport.annots(page)) {
            val sub = a.subtype?.takeIf { it != "Widget" } ?: continue
            a.annotationName?.takeIf { it.isNotEmpty() }?.let { out.add("nm:$it") }
            a.rectangle?.let { r -> out.add("g:$sub@${r2s(r.lowerLeftX)},${r2s(r.lowerLeftY)},${r2s(r.upperRightX)},${r2s(r.upperRightY)}") }
        }
        return out
    }

    /** Formularfelder mit dem, was darin steht. (Name und Wert stehen am Feld oder an einem darüber.) */
    private fun fields(doc: PDDocument): List<Pair<String, String>> = doc.pages.flatMap { AnnotImport.annots(it) }.filter { it.subtype == "Widget" }.map { a ->
        fun text(b: COSBase?): String = when (b) {
            null -> ""
            is COSString -> b.string
            is COSName -> b.name.takeIf { it != "Off" }.orEmpty()
            is COSArray -> (0 until b.size()).joinToString { text(b.getObject(it)) }
            else -> "?"
        }
        val up = generateSequence(a.cosObject) { it.getDictionaryObject(COSName.PARENT) as? COSDictionary }.take(32).toList()
        up.joinToString(".") { text(it.getDictionaryObject(COSName.T)) } to text(up.firstNotNullOfOrNull { it.getDictionaryObject(COSName.V) })
    }

    /** Der Inhalt der Formularfelder als eine Zahl: anderswo ausgefüllt, ginge er beim Überschreiben verloren. */
    fun form(doc: PDDocument): Int = fields(doc).map { (name, value) -> "$name=$value" }.sorted().hashCode()

    private class Known(list: List<String>) {
        private val names = HashSet<String>()
        private val rects = ArrayList<Pair<String, FloatArray>>()

        init {
            for (s in list) {
                if (s.startsWith("nm:")) { names.add(s.substring(3)); continue }
                if (!s.startsWith("g:")) continue
                val at = s.lastIndexOf('@')
                val v = s.substring(at + 1).split(',').mapNotNull { it.toFloatOrNull() }
                if (at > 2 && v.size == 4) rects.add(s.substring(2, at) to v.toFloatArray())
            }
        }

        fun has(a: PDAnnotation): Boolean {
            a.annotationName?.let { if (it in names) return true }
            val r = a.rectangle ?: return false
            val sub = a.subtype
            return rects.any { (s, v) -> s == sub && abs(v[0] - r.lowerLeftX) < 0.2f && abs(v[1] - r.lowerLeftY) < 0.2f &&
                abs(v[2] - r.upperRightX) < 0.2f && abs(v[3] - r.upperRightY) < 0.2f }
        }
    }

    private fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }

    /**
     * Was hat sich an den Anmerkungen von [doc] (eine von der App gespeicherte PDF) gegenüber den mitgereisten
     * Notizen [notes] geändert? Leere Änderungen: nichts. null: die Datei passt nicht mehr sicher zu den Notizen (dann bleibt
     * alles, wie es ist – und die Datei darf nicht ungefragt überschrieben werden, siehe [PdfExporter.Embedded.unsafe]).
     */
    fun diff(doc: PDDocument, notes: String, manifest: String): Changes? {
        val man = JSONObject(manifest)
        if (man.optInt("v") != 1 || man.optInt("n") != doc.numberOfPages) return null
        val mp = man.optJSONObject("pages") ?: return null
        val o = runCatching { FastJson.parseObject(notes) }.getOrElse { JSONObject(notes) }
        val emb = DocState.fromJson(o, o.optInt("pageCount", doc.numberOfPages))
        // in dem anderen Programm Seiten gelöscht, eingefügt oder umsortiert? Dann stimmt die Zuordnung nicht mehr
        if (emb.layout.size != doc.numberOfPages) return null
        val out = HashMap<Int, PageChanges>()
        var owned = 0; var missing = 0; var fresh = 0; var kept = 0
        // bis 0.46 stand im Anhang nichts über Links und Formularfelder: unbekannte Links sind dann kein Zeichen, dass jemand etwas dazugeschrieben hat
        val full = man.has("form")
        // eigene Anmerkungen, die (auch) auf einer anderen Seite liegen, und alle, die auf ihrer liegen
        val strays = HashSet<String>(); val home = HashSet<String>()
        for ((pos, ref) in emb.layout.withIndex()) {
            val page = doc.getPage(pos)
            val entry = mp.optJSONObject(ref.id.toString())
            val own = strings(entry?.optJSONArray("own"))
            val list = AnnotImport.annots(page)
            if (own.isEmpty() && list.isEmpty()) continue
            val known = Known(strings(entry?.optJSONArray("other")))
            val pg = emb.peek(ref.id) ?: PageInk()
            // im anderen Programm gedreht: die Lage der Anmerkungen passt nicht mehr zur Seite
            if (entry != null && entry.has("rot") && entry.optInt("rot") != page.rotation) return null
            val f = AnnotImport.Frame(page, 0)
            // die gespeicherte Seite ist um die Ränder größer: Notiz = Lage auf der Seite minus Rand links/oben
            val ox = pg.marginL; val oy = pg.marginT
            val ch = PageChanges()
            val ownSet = own.toHashSet()
            val mine = HashMap<String, PDAnnotation>(); var mixed = false
            for (a in list) {
                val nm = a.annotationName ?: continue
                // eigene Link-Anmerkungen gehören nicht zum Abgleich der Notizen (und stehen nicht im Manifest)
                if (nm.startsWith(PdfExporter.LINK_PREFIX)) continue
                // eine eigene Anmerkung einer anderen Seite liegt hier: Seiten wurden im anderen Programm umsortiert
                // (außer, das Original brachte sie schon mit: es war selbst einmal mit PDF Canvas gespeichert. Oder zwei Seiten teilten sich
                // eine Liste: dann schrieb die App bis 0.46 die Notizen beider auf beide)
                if (nm.startsWith(PREFIX) && nm !in ownSet && !known.has(a)) { if (full) return null; strays += nm; mixed = true; continue }
                // (heißt eine aus dem Original genauso, ist die eigene die hintere)
                if (nm in ownSet && (nm !in mine || known.has(a))) mine[nm] = a
            }
            if (mixed && mine.size < ownSet.size) return null
            home += mine.keys
            val head = "$PREFIX${ref.id}-"
            for (nm in own) {
                if (!nm.startsWith(head) || nm.length < head.length + 2) return null
                val a = mine[nm]
                owned++; if (a == null) missing++
                val nums = nm.substring(head.length + 1).split('-').map { it.toIntOrNull() ?: return null }
                when (nm[head.length]) {
                    's' -> {
                        if (nums.size != 2 || nums[0] < 0 || nums[1] < nums[0] || nums[1] >= pg.strokes.size) return null
                        val old = pg.strokes.subList(nums[0], nums[1] + 1).toList()
                        val new = if (a == null) emptyList() else ink(a, old, f, ox, oy) ?: continue
                        ch.strokes.add(Swap(old, new))
                    }
                    't' -> {
                        if (nums.size != 1 || nums[0] !in pg.texts.indices) return null
                        val old = pg.texts[nums[0]]
                        val new = if (a == null) emptyList() else text(a, old, f, ox, oy) ?: continue
                        ch.texts.add(Swap(listOf(old), new))
                    }
                    'h' -> {
                        if (nums.size != 1 || nums[0] !in pg.highlights.indices) return null
                        val old = pg.highlights[nums[0]]
                        if (a == null) { ch.highlights.add(Swap(listOf(old), emptyList())); continue }
                        val rgb = AnnotImport.color(a.cosObject, old.color)
                        if (!near(rgb, old.color)) ch.highlights.add(Swap(listOf(old), listOf(Highlight(old.rects, recolor(old.color, rgb), old.text, old.kind))))
                    }
                    else -> return null
                }
            }
            // neu dazugekommen: alles, was weder von uns stammt noch beim Speichern schon da war
            val rot = page.rotation
            for (a in list) {
                val nm = a.annotationName
                if (nm != null && nm.startsWith(PdfExporter.LINK_PREFIX)) continue   // Links werden nie zu Notizen
                if (nm != null && (mine[nm] === a || nm in strays)) continue
                if (known.has(a)) continue
                when (a.subtype) {
                    // ohne Art gibt es nichts zu sehen, ein Popup gehört zu einem Kommentar, der selbst zählt, Felder: siehe unten
                    null, "Popup", "Widget" -> continue
                    "Link" -> { if (full && a.rectangle != null) kept++; continue }
                }
                if (AnnotImport.mode(a, rot) != AnnotImport.CONVERT) { kept++; continue }
                val found = AnnotImport.Found()
                runCatching { AnnotImport.convert(a, f, found) }
                if (found.isEmpty) continue
                fresh++
                found.strokes.mapTo(ch.added.strokes) { it.translated(-ox, -oy) }
                found.texts.mapTo(ch.added.texts) { it.translated(-ox, -oy) }
                found.highlights.mapTo(ch.added.highlights) { it.translated(-ox, -oy) }
            }
            if (!ch.isEmpty) out[ref.id] = ch
        }
        if (!home.containsAll(strays)) return null
        if (if (full) man.optInt("form") != form(doc) else fields(doc).any { it.second.isNotEmpty() }) kept++
        // alle Anmerkungen weg und nichts Neues: das war kein Löschen von Hand, sondern ein Programm, das Anmerkungen
        // fest einzeichnet oder verwirft – die Notizen dann auf keinen Fall leeren
        // (auch bei wenigen: lieber eine von Hand gelöschte Anmerkung behalten als Notizen verlieren)
        // (nur wenn auch nichts Fremdes dazukam – sonst würde das Fremde nicht als „nicht überschreiben“ vermerkt)
        if (owned > 0 && missing == owned && fresh == 0 && kept == 0) return null
        return Changes(out, kept)
    }

    private fun near(a: Int, b: Int) = abs(Color.red(a) - Color.red(b)) <= 1 && abs(Color.green(a) - Color.green(b)) <= 1 && abs(Color.blue(a) - Color.blue(b)) <= 1
    /** Neue Farbe, Deckkraft wie bisher. */
    private fun recolor(old: Int, rgb: Int) = (old and 0xFF000000.toInt()) or (rgb and 0xFFFFFF)

    /** Abbildung alt -> neu je Achse: neu = s · alt + t. */
    private class Fit(val sx: Float, val tx: Float, val sy: Float, val ty: Float) {
        val scaled get() = sx != 1f || sy != 1f
        val same get() = !scaled && tx == 0f && ty == 0f
    }

    private fun axis(e: FloatArray, a: FloatArray): Pair<Float, Float>? {
        val n = e.size
        if (n == 0) return null
        var me = 0.0; var ma = 0.0
        for (i in 0 until n) { me += e[i]; ma += a[i] }
        me /= n; ma /= n
        // nur verschoben (oder gar nicht)?
        val shift = (ma - me).toFloat()
        if ((0 until n).all { abs(a[it] - e[it] - shift) <= EPS }) return 1f to if (abs(shift) <= EPS) 0f else shift
        // skaliert: Ausgleichsgerade
        var cov = 0.0; var v = 0.0
        for (i in 0 until n) { cov += (e[i] - me) * (a[i] - ma); v += (e[i] - me) * (e[i] - me) }
        if (v < 1e-3) return null
        val s = cov / v
        if (s < 0.05 || s > 20.0) return null
        val t = ma - s * me
        if ((0 until n).any { abs(a[it] - (s * e[it] + t)) > 0.06 }) return null
        return s.toFloat() to t.toFloat()
    }

    /** Die Striche einer Freihand-Anmerkung, wie sie jetzt in der PDF steht. null = unverändert. */
    private fun ink(a: PDAnnotation, old: List<Stroke>, f: AnnotImport.Frame, ox: Float, oy: Float): List<Stroke>? {
        val d = a.cosObject
        val first = old[0]
        val exp = old.flatMap { PdfExporter.inkPaths(it) }
        val act = AnnotImport.arr(d, INK_LIST)?.let { l -> (0 until l.size()).map { AnnotImport.floats(l.getObject(it) as? COSArray) } }
        var fit: Fit? = null
        if (act != null && act.size == exp.size && act.indices.all { act[it].size == exp[it].size }) {
            val n = exp.sumOf { it.size / 2 }
            val ex = FloatArray(n); val ey = FloatArray(n); val ax = FloatArray(n); val ay = FloatArray(n)
            var k = 0
            for (i in exp.indices) for (j in 0 until exp[i].size / 2) {
                ex[k] = exp[i][2 * j] + ox; ey[k] = exp[i][2 * j + 1] + oy
                ax[k] = f.x(act[i][2 * j], act[i][2 * j + 1]); ay[k] = f.y(act[i][2 * j], act[i][2 * j + 1])
                k++
            }
            val x = axis(ex, ax); val y = axis(ey, ay)
            if (x != null && y != null) fit = Fit(x.first, x.second, y.first, y.second)
        }
        if (fit == null) {
            // Punkte gelöscht oder neu gezeichnet: so übernehmen, wie sie jetzt dastehen (Werkzeug und Deckkraft bleiben)
            val found = AnnotImport.Found()
            runCatching { AnnotImport.convert(a, f, found) }
            return found.strokes.map { s -> s.translated(-ox, -oy).let { Stroke(first.tool, recolor(first.color, s.color), it.pts, it.n) } }
        }
        val rgb = AnnotImport.color(d, first.color)
        val color = if (near(rgb, first.color)) first.color else recolor(first.color, rgb)
        val w0 = Math.round(PdfExporter.inkWidth(old) * 100) / 100f
        val w1 = AnnotImport.borderWidth(d, w0)
        val k = if (w0 > 0f && w1 > 0f && abs(w1 - w0) > 0.02f) w1 / w0 else 1f
        if (fit.same && color == first.color && k == 1f) return null
        return old.map { s ->
            val p = s.pts.copyOf(3 * s.n)
            for (i in 0 until s.n) {
                p[3 * i] = fit.sx * (p[3 * i] + ox) + fit.tx - ox
                p[3 * i + 1] = fit.sy * (p[3 * i + 1] + oy) + fit.ty - oy
                if (p[3 * i + 2] > 0f) p[3 * i + 2] *= k
            }
            Stroke(s.tool, color, p, s.n, if (fit.scaled) null else s.shape, s.fill, s.dash)
        }
    }

    // obere linke Ecke auf der Seite, wie angezeigt: bei gedrehten Seiten ist das nicht (llx, ury) im PDF-Raum
    // (sonst wanderte eine Notiz bei jedem Einlesen um die Symbolgröße)
    private fun left(f: AnnotImport.Frame, r: com.tom_roush.pdfbox.pdmodel.common.PDRectangle) =
        minOf(f.x(r.lowerLeftX, r.lowerLeftY), f.x(r.upperRightX, r.upperRightY))
    private fun top(f: AnnotImport.Frame, r: com.tom_roush.pdfbox.pdmodel.common.PDRectangle) =
        minOf(f.y(r.lowerLeftX, r.lowerLeftY), f.y(r.upperRightX, r.upperRightY))

    private fun norm(s: String) = s.replace("\r\n", "\n").replace('\r', '\n').trimEnd()

    /** Der Text einer Textfeld-Anmerkung, wie sie jetzt in der PDF steht. null = unverändert, leer = Text gelöscht. */
    private fun text(a: PDAnnotation, old: TextBox, f: AnnotImport.Frame, ox: Float, oy: Float): List<TextBox>? {
        val d = a.cosObject
        val r = a.rectangle ?: return null
        if (old.kind == TextKind.NOTE) {
            // Notiz: Wortlaut und Lage übernehmen (Symbolgröße bleibt)
            val raw = norm(d.getString(COSName.CONTENTS) ?: "")
            if (raw.isBlank()) return emptyList()
            // Notiz-Symbol: Programme setzen es auf ihre eigene Größe (z. B. 18 × 20) und halten dabei die obere linke Ecke im
            // PDF-Raum fest – also von dort aus mit der eigenen Symbolgröße rechnen (bei gedrehten Seiten zählt das)
            val sq = com.tom_roush.pdfbox.pdmodel.common.PDRectangle(r.lowerLeftX, r.upperRightY - TextBox.NOTE_ICON_PT, TextBox.NOTE_ICON_PT, TextBox.NOTE_ICON_PT)
            val x = left(f, sq) - ox; val y = top(f, sq) - oy
            val moved = abs(x - old.x) > EPS || abs(y - old.y) > EPS
            if (raw == norm(old.text) && !moved) return null
            return listOf(old.with(text = raw).at(if (moved) x else old.x, if (moved) y else old.y))
        }
        val raw = norm(d.getString(COSName.CONTENTS) ?: "")
        // leere Tabelle ist nicht gelöscht
        if (raw.isBlank() && old.kind != TextKind.TABLE) return emptyList()
        val (size1, col1) = AnnotImport.textStyle(d)
        val size = if (abs(size1 - old.size.coerceIn(4f, 144f)) > 0.01f) size1 else old.size
        val color = if (near(col1, old.color)) old.color else recolor(old.color, col1)
        val x = left(f, r) + TEXT_PAD - ox; val y = top(f, r) + TEXT_PAD - oy
        val moved = abs(x - old.x) > EPS || abs(y - old.y) > EPS
        if (raw == norm(old.text)) {
            if (!moved && size == old.size && color == old.color) return null
            return listOf(TextBox(if (moved) x else old.x, if (moved) y else old.y, size, color, old.text, old.kind, old.lang, old.spans, old.table, old.wrapW, old.font))
        }
        // anderer Wortlaut: wie ein fremdes Textfeld einlesen (bricht auf die Breite des Felds um), Textart bleibt
        val found = AnnotImport.Found()
        runCatching { AnnotImport.convert(a, f, found) }
        val t = found.texts.firstOrNull() ?: return null
        // Formel und Code nicht umbrechen (sonst landen Zeilenumbrüche mitten im Code/in der Formel): Text wie geschrieben
        val text = if (old.kind == TextKind.TEXT) t.text else (d.getString(COSName.CONTENTS) ?: t.text).replace("\r\n", "\n").replace('\r', '\n').trimEnd()
        // Tabellen-Stil und eingestellte Breite bleiben (nur die Formatierung einzelner Zeichen passt nicht mehr zum neuen Wortlaut)
        return listOf(TextBox(t.x - ox, t.y - oy, size, color, text, old.kind, old.lang, TextBox.NO_SPANS, old.table, old.wrapW, old.font))
    }

    // Notizen stehen mit zwei Nachkommastellen in der Datei: Vergleich mit etwas Luft
    private fun eq(a: Float, b: Float) = abs(a - b) <= 0.006f

    private fun same(a: Stroke, b: Stroke): Boolean {
        if (a.tool != b.tool || a.color != b.color || a.n != b.n || a.shape != b.shape) return false
        val p = a.pts; val q = b.pts
        for (i in 0 until 3 * a.n) if (!eq(p[i], q[i])) return false
        return true
    }

    private fun same(a: TextBox, b: TextBox) = eq(a.x, b.x) && eq(a.y, b.y) && a.size == b.size && a.color == b.color && a.text == b.text &&
        a.kind == b.kind && a.lang == b.lang

    private fun same(a: Highlight, b: Highlight) = a.kind == b.kind && a.color == b.color && a.text == b.text && a.rects.size == b.rects.size &&
        a.rects.indices.all { eq(a.rects[it], b.rects[it]) }

    /** Alte Einträge (dem Wert nach gesucht) durch die neuen ersetzen. Fehlt einer – hier schon anders bearbeitet –, bleibt alles stehen. */
    private fun <T> swap(list: MutableList<T>, sw: Swap<T>, eq: (T, T) -> Boolean): Boolean {
        val idx = ArrayList<Int>()
        for (o in sw.old) idx.add(list.indices.firstOrNull { it !in idx && eq(list[it], o) } ?: return false)
        val at = idx.min()
        idx.sortedDescending().forEach { list.removeAt(it) }
        list.addAll(at, sw.new)
        return true
    }

    /** Änderungen in die Notizen [target] eintragen; true, wenn sich dabei etwas geändert hat. Mehrfach anwenden ändert nichts mehr. */
    fun apply(target: DocState, ch: Changes): Boolean {
        var changed = false
        val ids = target.layout.map { it.id }.toSet()
        for ((id, pc) in ch.pages) {
            if (id !in ids) continue
            val pg = target.peek(id) ?: if (pc.added.isEmpty) continue else target.page(id)
            for (sw in pc.strokes) if (swap(pg.strokes, sw, ::same)) changed = true
            for (sw in pc.texts) if (swap(pg.texts, sw, ::same)) changed = true
            for (sw in pc.highlights) if (swap(pg.highlights, sw, ::same)) changed = true
            for (s in pc.added.strokes) if (pg.strokes.none { same(it, s) }) { pg.strokes.add(s); changed = true }
            for (t in pc.added.texts) if (pg.texts.none { same(it, t) }) { pg.texts.add(t); changed = true }
            for (h in pc.added.highlights) if (pg.highlights.none { same(it, h) }) { pg.highlights.add(h); changed = true }
        }
        return changed
    }
}
