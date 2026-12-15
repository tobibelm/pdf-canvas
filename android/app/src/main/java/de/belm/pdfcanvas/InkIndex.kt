package de.belm.pdfcanvas

import android.content.Context
import android.graphics.RectF
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.RecognitionContext
import com.google.mlkit.vision.digitalink.WritingArea
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * Handschrift durchsuchbar: je Seite werden die Stift-Striche zu Zeilen gruppiert und im Hintergrund erkannt
 * (ML Kit, auf dem Gerät, nur mit schon geladenem Modell). Ergebnis in files/text/<sha>.ink.json:
 * { "<Seiten-Id>": { "h": Prüfsumme der Striche, "l": [ { "t": Text, "r": [x0, y0, x1, y1] } ] } }.
 * Nur Seiten, deren Striche sich geändert haben, werden neu erkannt.
 */
object InkIndex {
    class Line(val text: String, val r: RectF)
    private class Page(val hash: Long, val lines: List<Line>)

    fun file(ctx: Context, sha: String) = File(File(ctx.filesDir, "text").apply { mkdirs() }, "$sha.ink.json")

    /** Erkannte Zeilen je Seiten-Id (leer, wenn noch nichts erkannt ist). */
    fun load(ctx: Context, sha: String): Map<Int, List<Line>> = read(ctx, sha).mapValues { it.value.lines }

    private fun read(ctx: Context, sha: String): Map<Int, Page> = runCatching {
        val f = file(ctx, sha)
        if (!f.exists()) return emptyMap()
        val o = JSONObject(f.readText())
        o.keys().asSequence().mapNotNull { k ->
            val p = o.getJSONObject(k); val a = p.getJSONArray("l")
            k.toIntOrNull()?.let { id -> id to Page(p.getLong("h"), (0 until a.length()).map { i ->
                val l = a.getJSONObject(i); val r = l.getJSONArray("r")
                Line(l.getString("t"), RectF(r.getDouble(0).toFloat(), r.getDouble(1).toFloat(), r.getDouble(2).toFloat(), r.getDouble(3).toFloat()))
            }) }
        }.toMap()
    }.getOrDefault(emptyMap())

    private fun write(ctx: Context, sha: String, pages: Map<Int, Page>) {
        val o = JSONObject()
        for ((id, p) in pages) o.put(id.toString(), JSONObject().put("h", p.hash).put("l", JSONArray().apply {
            p.lines.forEach { l -> put(JSONObject().put("t", l.text).put("r", JSONArray().put(l.r.left.toDouble()).put(l.r.top.toDouble()).put(l.r.right.toDouble()).put(l.r.bottom.toDouble()))) }
        }))
        val f = file(ctx, sha); val tmp = File(f.path + ".tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    /** Handschrift einer Seite: Stift-Striche (auch zur Linie begradigte). */
    fun handwriting(strokes: List<Stroke>) = strokes.filter { it.tool == Tool.PEN && (it.shape == null || it.shape == Shape.LINE) }

    /** Prüfsumme über Anzahl und Lage der Striche: ändert sich, sobald geschrieben, radiert oder verschoben wurde. */
    fun hash(strokes: List<Stroke>): Long {
        var h = strokes.size.toLong()
        for (s in strokes) h = h * 31 + (s.minX * 10).toLong() * 7 + (s.minY * 10).toLong() * 13 + (s.maxX * 10).toLong() * 17 + (s.maxY * 10).toLong() * 19 + s.n
        return h
    }

    /**
     * Striche zu Zeilen gruppieren: senkrecht überlappend = gleiche Zeile; innerhalb einer Zeile trennt eine große Lücke
     * (mehr als 3 Zeilenhöhen) in eigene Stücke (z. B. Randnotizen neben dem Text).
     */
    fun lines(strokes: List<Stroke>): List<List<Stroke>> {
        if (strokes.isEmpty()) return emptyList()
        val rows = ArrayList<Pair<RectF, ArrayList<Stroke>>>()
        for (s in strokes.sortedBy { (it.minY + it.maxY) / 2 }) {
            val cy = (s.minY + s.maxY) / 2
            // etwas Spielraum (mindestens 6 pt): flache Striche wie „=“ oder „−“ haben fast keine eigene Höhe
            val row = rows.lastOrNull { (r, _) -> val tol = max(6f, r.height() * 0.3f); cy >= r.top - tol && cy <= r.bottom + tol }
            if (row != null) { row.first.union(s.minX, s.minY, s.maxX, s.maxY); row.second.add(s) }
            else rows.add(RectF(s.minX, s.minY, s.maxX, max(s.maxY, s.minY + 1f)) to arrayListOf(s))
        }
        val out = ArrayList<List<Stroke>>()
        for ((r, list) in rows) {
            val gap = max(8f, r.height() * 3f)
            var cur = ArrayList<Stroke>(); var right = -Float.MAX_VALUE
            for (s in list.sortedBy { it.minX }) {
                if (cur.isNotEmpty() && s.minX - right > gap) { out.add(cur); cur = ArrayList() }
                cur.add(s); right = max(right, s.maxX)
            }
            if (cur.isNotEmpty()) out.add(cur)
        }
        return out
    }

    private fun bounds(list: List<Stroke>) = RectF(list.minOf { it.minX }, list.minOf { it.minY }, list.maxOf { it.maxX }, list.maxOf { it.maxY })

    private val running: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
    /** Während eines Laufs noch einmal geändert: danach gleich noch einen Durchgang. */
    private val again: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    /**
     * Geänderte Seiten von [doc] erkennen (läuft nebenher, Ergebnisse kommen über ML Kit asynchron); [done] am Ende auf dem
     * Haupt-Thread. Je Durchgang höchstens [maxLines] Zeilen, damit es das Schreiben nicht bremst – der Rest beim nächsten Mal.
     */
    fun update(ctx: Context, sha: String, doc: DocState, io: java.util.concurrent.Executor, maxLines: Int = 40, done: () -> Unit = {}) {
        if (!running.add(sha)) { again.add(sha); return }
        // Striche jetzt (Haupt-Thread) kopieren: das Dokument ändert sich weiter
        val now = doc.layout.mapNotNull { ref -> doc.peek(ref.id)?.let { ref.id to handwriting(it.strokes) } }
        // Lauf beenden; kam währenddessen noch eine Änderung, gleich noch einen Durchgang (auf dem Haupt-Thread)
        fun end() {
            running.remove(sha)
            if (again.remove(sha)) android.os.Handler(android.os.Looper.getMainLooper()).post { update(ctx, sha, doc, io, maxLines, done) }
        }
        io.execute {
            val old = read(ctx, sha)
            val todo = now.filter { (id, st) -> old[id]?.hash != hash(st) }
            if (todo.isEmpty()) { end(); return@execute }
            val mgr = runCatching { RemoteModelManager.getInstance() }.getOrNull() ?: run { end(); return@execute }
            mgr.isModelDownloaded(InkRecog.model).addOnCompleteListener { t ->
                if (!t.isSuccessful || t.result != true) { end(); return@addOnCompleteListener }
                val rec = DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(InkRecog.model).build())
                val result = HashMap(old)
                // Seiten, die es nicht mehr gibt, fallen weg
                result.keys.retainAll(now.map { it.first }.toSet())
                val jobs = ArrayList<Triple<Int, List<Stroke>, Long>>()
                for ((id, st) in todo) {
                    val h = hash(st)
                    if (st.isEmpty()) { result[id] = Page(h, emptyList()); continue }
                    jobs.add(Triple(id, st, h))
                }
                var budget = maxLines
                fun finish() {
                    runCatching { rec.close() }
                    io.execute { runCatching { write(ctx, sha, result) }; end(); android.os.Handler(android.os.Looper.getMainLooper()).post(done) }
                }
                fun page(j: Int) {
                    if (j >= jobs.size || budget <= 0) { finish(); return }
                    val (id, st, h) = jobs[j]
                    val groups = lines(st)
                    // diese Seite beim nächsten Durchgang – außer sie wäre allein größer als ein Durchgang (sonst käme sie nie dran)
                    if (groups.size > budget && budget < maxLines) { finish(); return }
                    budget -= groups.size
                    val got = ArrayList<Line>()
                    fun line(k: Int) {
                        if (k >= groups.size) { result[id] = Page(h, got); page(j + 1); return }
                        val g = groups[k]; val b = bounds(g)
                        val c = RecognitionContext.builder().setPreContext("").setWritingArea(WritingArea(max(1f, b.width()), max(1f, b.height()))).build()
                        rec.recognize(InkRecog.ink(g), c).addOnCompleteListener { r ->
                            if (r.isSuccessful) r.result?.candidates?.firstOrNull()?.text?.trim()?.takeIf { it.isNotEmpty() }?.let { got.add(Line(it, b)) }
                            line(k + 1)
                        }
                    }
                    line(0)
                }
                page(0)
            }
        }
    }
}

/** Nach Änderungen bzw. beim Öffnen: Handschrift-Index nach einer Pause auffrischen (Einstellung „inkSearch“). */
internal fun EditorActivity.scheduleInkIndex(s: EditorActivity.Session, delayMs: Long = 8000) {
    if (!prefs.getBoolean("inkSearch", true)) return
    // Handler vergleicht Tokens nach Identität: derselbe String je Dokument
    val token = "inkidx-${s.sha}".intern()
    main.removeCallbacksAndMessages(token)
    main.postAtTime({ if (sessions.contains(s)) InkIndex.update(this, s.sha, s.doc, io) }, token, android.os.SystemClock.uptimeMillis() + delayMs)
}

/** Treffer in der Handschrift für die Suche im Dokument: (Seiten-Position, Zeile). */
internal fun EditorActivity.inkHits(s: EditorActivity.Session, words: List<String>): List<Pair<Int, InkIndex.Line>> {
    val idx = InkIndex.load(this, s.sha)
    val out = ArrayList<Pair<Int, InkIndex.Line>>()
    for ((id, lines) in idx) {
        val disp = s.doc.indexOf(id).takeIf { it >= 0 } ?: continue
        for (l in lines) if (searchFold(l.text).let { t -> words.all { t.contains(it, ignoreCase = true) } }) out.add(disp to l)
    }
    return out.sortedWith(compareBy({ it.first }, { it.second.r.top }))
}
