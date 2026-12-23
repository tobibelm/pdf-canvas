package de.belm.pdfcanvas

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Notizen zweier Geräte zusammenführen, die beide seit dem letzten Abgleich geändert wurden.
 *
 * Gearbeitet wird je Seite und je Element (Strich, Text, Markierung, Bild, Link): ein Element ist dasselbe, wenn sein JSON
 * gleich ist. Mit dem zuletzt abgeglichenen Stand ([base]) als Vergleich gilt:
 *  - auf beiden Geräten vorhanden → bleibt,
 *  - nur auf einem Gerät und nicht in der Basis → dort neu hinzugekommen → bleibt,
 *  - nur auf einem Gerät, aber in der Basis → auf dem anderen gelöscht (oder verschoben/geändert) → fällt weg.
 * Ohne Basis (älterer Stand der App) wird nichts gelöscht: es bleibt alles von beiden Seiten.
 * Seitenränder, Papier, Seitenfolge: wer sie geändert hat, gewinnt; beide → dieses Gerät.
 */
object NoteMerge {
    private val LISTS = listOf("strokes", "texts", "highlights", "images", "links")

    private fun dir(ctx: Context) = File(ctx.filesDir, "ncbase").apply { mkdirs() }
    private fun file(ctx: Context, sha: String) = File(dir(ctx), "$sha.json")

    /** Zuletzt mit der Nextcloud abgeglichener Stand (nach Hoch- oder Herunterladen) – Basis fürs Zusammenführen. */
    fun saveBase(ctx: Context, sha: String, json: String) {
        runCatching {
            val f = file(ctx, sha); val tmp = File(f.path + ".tmp")
            tmp.writeText(json)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    fun base(ctx: Context, sha: String): String? = runCatching { file(ctx, sha).takeIf { it.exists() }?.readText() }.getOrNull()

    fun hasBase(ctx: Context, sha: String) = file(ctx, sha).exists()

    /** Schlüssel für den Ausgangsstand der zuletzt gespeicherten PDF (getrennt vom Nextcloud-Stand). */
    fun fileKey(sha: String) = "file-$sha"

    // ---- Herkunft: welche gespeicherten Stände stecken in diesen Notizen? ----

    private val SEEN = Regex("\"seen\"\\s*:\\s*\\[([^\\]]*)\\],?")
    private val SAVED = Regex("\"saved\"\\s*:\\s*-?\\d+,?")

    /** Stempel der Stände, aus denen [o] entstanden ist, samt dem eigenen. */
    fun seen(o: JSONObject): Set<Long> =
        (o.optJSONArray("seen")?.let { a -> (0 until a.length()).map { a.getLong(it) } }.orEmpty() + o.optLong("saved")).filter { it > 0 }.toSet()

    /** Dasselbe aus dem Text, ohne ihn ganz zu parsen; null: von einer App-Version, die das noch nicht mitschreibt. */
    fun seenIn(json: String): Set<Long>? =
        SEEN.find(json)?.let { m -> m.groupValues[1].split(',').mapNotNull { it.trim().toLongOrNull() }.toSet() + inkSavedIn(json) - 0L }

    // shortcut: die neuesten 300 Stände; war ein Gerät länger weg, wird beim Zusammenführen nur nichts gelöscht
    fun seenJson(s: Collection<Long>) = JSONArray(s.sorted().takeLast(300))

    /** [json] mit dieser Herkunft; das Ergebnis endet ohne die schließende Klammer und ohne „saved“ (siehe [Store.restamped]). */
    fun withSeen(open: String, s: Collection<Long>): String {
        val b = open.replace(SEEN, "").trimEnd().removeSuffix(",")
        return b + (if (b.endsWith("{")) "" else ",") + "\"seen\":" + seenJson(s)
    }

    /** Gleiche Notizen (ohne Zeitstempel und Herkunft)? Als Text verglichen; unterscheidet sich nur die Form, gilt es als verschieden – dann wird eben gefragt. */
    fun sameNotes(a: String, b: String) = a.replace(SAVED, "").replace(SEEN, "") == b.replace(SAVED, "").replace(SEEN, "")

    /**
     * Stecken die Notizen [remote] aus einer gespeicherten PDF schon in unseren ([mine] = deren Herkunft)? [last]: zuletzt in die Datei gespeicherter
     * oder aus ihr übernommener Stand. Der Zeitstempel allein sagt das nicht: haben zwei Geräte gleichzeitig geschrieben und das Sync-Programm tauscht
     * eine Fassung gegen die andere, enthält auch die ältere Striche, die hier fehlen.
     */
    fun known(mine: Set<Long>, remote: String, last: Long): Boolean {
        val at = inkSavedIn(remote)
        return at in mine || seenIn(remote) == null && at <= last
    }

    /**
     * Gemeinsamer Ausgangsstand mit den Notizen [remote] aus der gespeicherten PDF: normal der zuletzt dort gespeicherte. Kennt [remote] den nicht, die
     * neueste frühere Fassung, aus der es entstanden ist – sonst gälte alles, was hier seitdem dazukam, als „dort gelöscht“. Keine da: null, dann wird nichts gelöscht.
     */
    fun fileBase(ctx: Context, store: Store, sha: String, remote: String): String? {
        val last = base(ctx, fileKey(sha))
        val seen = seenIn(remote) ?: return last
        return (sequenceOf(last) + store.versions(sha).asSequence().map { (_, f) -> runCatching { f.readText() }.getOrNull() })
            .firstOrNull { it != null && inkSavedIn(it) in seen }
    }

    /** [pdf]: das Original (Seitengröße, falls ein Gerät eine Seite gedreht hat). Ergebnis als Text; [saved] wird als neuer Stand eingetragen (am Ende, wo [Store.inkSavedAt] ihn sucht). */
    fun merge(base: String?, local: String, remote: String, saved: Long, pdf: File? = null): String {
        val b = base?.let { runCatching { JSONObject(it) }.getOrNull() }
        val l = JSONObject(local)
        val r = JSONObject(remote)
        val out = JSONObject(local)
        val count = l.optInt("pageCount", r.optInt("pageCount"))

        // Seitenfolgen (fehlt sie, ist es die des Originals)
        val ll = layoutOf(l, count); val bl = b?.let { layoutOf(it, count) } ?: layoutOf(JSONObject(), count)
        var rl = layoutOf(r, count)
        val rp = JSONObject((r.optJSONObject("pages") ?: JSONObject()).toString())
        val rb = JSONObject((r.optJSONObject("bookmarks") ?: JSONObject()).toString())

        // Auf beiden Geräten neu eingefügte Seiten bekommen unabhängig voneinander dieselbe Nummer – das sind
        // verschiedene Seiten: die des anderen Geräts umnummerieren (samt Notizen und Lesezeichen)
        val lIds = ll.map { it.getInt("id") }.toSet(); val bIds = bl.map { it.getInt("id") }.toSet()
        // … außer beide Fassungen sind dieselbe Seite (gleicher Eintrag, gleicher Inhalt) – z. B. ohne gemeinsamen Stand
        val lpAll = l.optJSONObject("pages") ?: JSONObject()
        val llById = ll.associateBy { it.getInt("id") }
        val clash = rl.filter { o ->
            val id = o.getInt("id")
            id in lIds && id !in bIds &&
                !(same(o, llById[id]) && same(rp.optJSONObject(id.toString()), lpAll.optJSONObject(id.toString())))
        }.map { it.getInt("id") }
        if (clash.isNotEmpty()) {
            val lp0 = l.optJSONObject("pages") ?: JSONObject()
            var next = (lIds + bIds + rl.map { it.getInt("id") } + lp0.keys().asSequence().mapNotNull { it.toIntOrNull() } +
                rp.keys().asSequence().mapNotNull { it.toIntOrNull() }).maxOrNull()?.plus(1) ?: count
            val map = clash.associateWith { next++ }
            rl = rl.map { o -> map[o.getInt("id")]?.let { n -> JSONObject(o.toString()).put("id", n) } ?: o }
            for ((old, n) in map) {
                rp.optJSONObject(old.toString())?.let { rp.remove(old.toString()); rp.put(n.toString(), it) }
                if (rb.has(old.toString())) { val v = rb.get(old.toString()); rb.remove(old.toString()); rb.put(n.toString(), v) }
            }
            // Links des anderen Geräts auf so eine Seite zeigen jetzt auf die neue Nummer (sonst sprängen sie auf die falsche Seite)
            for (pk in rp.keys()) rp.optJSONObject(pk)?.optJSONArray("links")?.let { la ->
                for (i in 0 until la.length()) la.optJSONObject(i)?.let { o ->
                    o.optString("t").takeIf { it.startsWith("page:") }?.substringAfter(':')?.toIntOrNull()?.let { map[it] }?.let { o.put("t", "page:$it") }
                }
            }
        }

        // Dieselbe Seite auf einem Gerät gedreht, auf dem anderen beschrieben: es gilt die gedrehte Seite; was das andere Gerät
        // dort neu geschrieben hat, dreht mit (sonst läge es falsch oder außerhalb der Seite)
        val turned = HashMap<Int, JSONObject>(); val taken = HashMap<String, JSONObject>()
        val rlById = rl.associateBy { it.getInt("id") }; val blById = bl.associateBy { it.getInt("id") }
        for ((id, lo) in llById) {
            val ro = rlById[id] ?: continue
            if (facing(lo) == facing(ro)) continue
            val k = id.toString()
            val mine = lpAll.optJSONObject(k) ?: JSONObject(); val theirs = rp.optJSONObject(k) ?: JSONObject()
            val theirsWins = b != null && blById[id]?.let { facing(it) } == facing(lo)
            turned[id] = if (theirsWins) ro else lo
            taken[k] = if (theirsWins) addTurned(theirs, ro, mine, lo, b.optJSONObject("pages")?.optJSONObject(k), pdf)
                else addTurned(mine, lo, theirs, ro, b?.optJSONObject("pages")?.optJSONObject(k), pdf)
        }

        // Seiteninhalte
        val lp = l.optJSONObject("pages") ?: JSONObject()
        val bp = b?.optJSONObject("pages")
        val ids = LinkedHashSet<String>().apply { lp.keys().forEach { add(it) }; rp.keys().forEach { add(it) } }
        val pages = JSONObject()
        val lLay = ll.map { it.getInt("id").toString() }.toSet(); val rLay = rl.map { it.getInt("id").toString() }.toSet()
        for (id in ids) {
            if (id in taken) continue
            val lo = lp.optJSONObject(id); val ro = rp.optJSONObject(id); val bo = bp?.optJSONObject(id)
            // ganze Seite auf einem Gerät gelöscht, auf dem anderen weiterbeschrieben: die Seite bleibt (siehe mergeLayout) –
            // dann vollständig, nicht nur mit den neuen Strichen
            if (b != null && ro == null && id !in rLay && lo != null && !same(lo, bo)) { pages.put(id, lo); continue }
            if (b != null && lo == null && id !in lLay && ro != null && !same(ro, bo)) { pages.put(id, ro); continue }
            // fehlt eine Seite auf einem Gerät, ist sie dort leer (alles darauf gelöscht)
            pages.put(id, mergePage(bo, lo ?: JSONObject(), ro ?: JSONObject()))
        }
        for ((id, pg) in taken) pages.put(id, pg)
        out.put("pages", pages)

        // Seitenfolge zusammenführen
        val layout = mergeLayout(bl, ll, rl, haveBase = b != null) { id, local ->
            // hat die Seite, die das andere Gerät gelöscht hat, hier (bzw. dort) neue Notizen? Dann bleibt sie – sonst
            // stünden die Notizen nur noch in den Seiten-Daten, die beim nächsten Sichern wegfallen
            val mine = (if (local) lp else rp).optJSONObject(id.toString())
            mine != null && !same(mine, bp?.optJSONObject(id.toString()))
        }
            .map { turned[it.getInt("id")] ?: it }
        if (layout.isEmpty()) {
            // beide zusammen haben alle Seiten gelöscht: ohne Seiten gibt es kein Dokument, dann gilt dieses Gerät
            out.put("pages", lp); if (!l.has("layout")) out.remove("layout")
        } else out.put("layout", JSONArray().apply { layout.forEach { put(it) } })

        // Lesezeichen: Vereinigung (dieses Gerät gewinnt bei gleicher Seite); auf einem Gerät gelöschte fallen weg
        val lb = l.optJSONObject("bookmarks") ?: JSONObject()
        val bb = b?.optJSONObject("bookmarks")
        val bm = JSONObject()
        for (k in lb.keys()) if (rb.has(k) || bb?.has(k) != true) {
            // beide haben es: hier unverändert, dort umbenannt → der neue Name; sonst gewinnt dieses Gerät
            val renamedThere = rb.has(k) && bb?.has(k) == true && lb.opt(k) == bb.opt(k) && rb.opt(k) != bb.opt(k)
            bm.put(k, if (renamedThere) rb.get(k) else lb.get(k))
        }
        for (k in rb.keys()) if (!bm.has(k) && !lb.has(k) && bb?.has(k) != true) bm.put(k, rb.get(k))
        out.put("bookmarks", bm)

        // Papier, Eigenschaften: wer geändert hat, gewinnt
        for (k in listOf("paper", "meta", "annots", "canvas")) pick(b, l, r, k)?.let { out.put(k, it) } ?: out.remove(k)
        out.put("pageCount", count)
        out.put("seen", seenJson(seen(l) + seen(r)))

        out.remove("saved")
        out.put("saved", saved)
        return out.toString()
    }

    private fun layoutOf(o: JSONObject, count: Int): List<JSONObject> =
        o.optJSONArray("layout")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            ?: (0 until count).map { JSONObject().put("id", it).put("src", it).put("rot", 0) }

    /**
     * Reihenfolge dieses Geräts (hat nur das andere umsortiert, dessen); was das andere neu eingefügt hat, kommt hinter dieselbe Vorgängerseite; was dort
     * (gegenüber dem gemeinsamen Stand) gelöscht wurde, fällt weg. Drehung u. Ä.: wer geändert hat, gewinnt.
     */
    private fun mergeLayout(b: List<JSONObject>, l: List<JSONObject>, r: List<JSONObject>, haveBase: Boolean,
                            edited: (id: Int, local: Boolean) -> Boolean): List<JSONObject> {
        val bById = b.associateBy { it.getInt("id") }
        val rById = r.associateBy { it.getInt("id") }
        val lIds = l.map { it.getInt("id") }.toSet()
        // nur dort umsortiert: deren Reihenfolge ist die Grundlage, sonst die von diesem Gerät
        fun order(x: List<JSONObject>) = x.map { it.getInt("id") }.filter { it in bById && it in lIds && it in rById }
        val theirs = haveBase && order(l) == order(b) && order(r) != order(b)
        val first = if (theirs) r else l; val second = if (theirs) l else r
        val firstIds = first.map { it.getInt("id") }.toSet(); val secondIds = second.map { it.getInt("id") }.toSet()
        val lById = l.associateBy { it.getInt("id") }
        val out = ArrayList<JSONObject>()
        for (o in first) {
            val id = o.getInt("id")
            // auf dem anderen gelöscht (war im gemeinsamen Stand, fehlt jetzt) – ohne gemeinsamen Stand nichts löschen
            if (id !in secondIds && haveBase && id in bById && !edited(id, !theirs)) continue
            val bo = bById[id]; val lo = lById[id]; val ro = rById[id]
            out.add(if (lo == null || ro != null && bo != null && same(lo, bo) && !same(ro, bo)) ro!! else lo)
        }
        // neu vom zweiten Gerät: hinter die nächste davorliegende Seite, die es auch hier gibt
        for ((i, o) in second.withIndex()) {
            val id = o.getInt("id")
            if (id in firstIds || (haveBase && id in bById && !edited(id, theirs))) continue
            var at = 0
            for (k in i - 1 downTo 0) {
                val prev = second[k].getInt("id")
                val pos = out.indexOfFirst { it.getInt("id") == prev }
                if (pos >= 0) { at = pos + 1; break }
            }
            out.add(at, o)
        }
        return out
    }

    /** Wert für [k]: hat nur das andere Gerät ihn geändert, dessen; sonst der von diesem Gerät (null = fehlt). */
    private fun pick(b: JSONObject?, l: JSONObject, r: JSONObject, k: String): Any? {
        val lv = l.opt(k); val rv = r.opt(k); val bv = b?.opt(k)
        // ohne gemeinsamen Stand: was hier fehlt, kommt vom anderen Gerät – sonst ginge z. B. ein dort gesetzter Rand verloren
        if (b == null) return lv ?: rv
        return if (same(lv, bv) && !same(rv, bv)) rv else lv
    }

    /** Lage einer Seite: Drehung, bei eingefügten Seiten hoch/quer. Unterscheidet sie sich, passen die Koordinaten nicht zusammen. */
    private fun facing(o: JSONObject) = if (o.optInt("src") >= 0) "${o.optInt("rot")}" else "${o.optDouble("w")}x${o.optDouble("h")}"

    /** Seite [win] (Lage [winRef]) plus alles, was auf [other] (Lage [ref]) gegenüber [base] neu ist – in die Lage von [win] gedreht. */
    private fun addTurned(win: JSONObject, winRef: JSONObject, other: JSONObject, ref: JSONObject, base: JSONObject?, pdf: File?): JSONObject {
        val new = JSONObject(); var any = false
        for (k in LISTS) {
            val seen = keys(base?.optJSONArray(k)).toMutableList()
            val a = other.optJSONArray(k) ?: continue
            val add = JSONArray()
            for (i in 0 until a.length()) if (!seen.remove(a.get(i).toString())) { add.put(a.get(i)); any = true }
            new.put(k, add)
        }
        if (!any) return win
        fun ink(o: JSONObject) = DocState.fromJson(JSONObject().put("sha256", "").put("pages", JSONObject().put("0", o)), 1)
        val d = ink(new); val add = d.page(0)
        val rot = ref.optInt("rot")
        // Größe wie angezeigt
        var (w, h) = if (ref.getInt("src") < 0) ref.optDouble("w").toFloat() to ref.optDouble("h").toFloat()
            else pdfSize(pdf, ref.getInt("src"))?.let { (x, y) -> if (rot % 180 != 0) y to x else x to y } ?: return mergePage(null, win, new)
        val turns = if (ref.getInt("src") < 0) 1 else ((winRef.optInt("rot") - rot + 360) % 360) / 90
        repeat(turns) { add.turn(w, h); val t = w; w = h; h = t }
        val out = ink(win); val pg = out.page(0)
        pg.strokes.addAll(add.strokes); pg.texts.addAll(add.texts); pg.highlights.addAll(add.highlights); pg.images.addAll(add.images); pg.links.addAll(add.links)
        // stand das Neue im Rand, braucht die gedrehte Seite ihn auch
        pg.contentBounds()?.let { c ->
            pg.marginL = maxOf(pg.marginL, -c.left); pg.marginT = maxOf(pg.marginT, -c.top); pg.marginPt = maxOf(pg.marginPt, c.right - w); pg.marginB = maxOf(pg.marginB, c.bottom - h)
        }
        return out.pageJson(0)
    }

    private fun pdfSize(pdf: File?, src: Int): Pair<Float, Float>? = runCatching {
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(pdf!!).use { d -> d.getPage(src).let { p -> val c = p.cropBox; if (p.rotation % 180 != 0) c.height to c.width else c.width to c.height } }
    }.getOrNull()

    private fun same(a: Any?, b: Any?) = (a?.toString() ?: "") == (b?.toString() ?: "")

    private fun mergePage(b: JSONObject?, l: JSONObject, r: JSONObject): JSONObject {
        val out = JSONObject(l.toString())
        for (k in listOf("margin", "ml", "mt", "mb", "paper", "sides")) pick(b, l, r, k)?.let { out.put(k, it) } ?: out.remove(k)
        for (k in LISTS) {
            val la = l.optJSONArray(k) ?: JSONArray()
            val ra = r.optJSONArray(k) ?: JSONArray()
            val ba = b?.optJSONArray(k)
            val merged = mergeList(ba, la, ra, base = b != null)
            if (merged.length() > 0 || k == "strokes" || k == "texts") out.put(k, merged) else out.remove(k)
        }
        return out
    }

    private fun keys(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.get(it).toString() }

    /** Reihenfolge von diesem Gerät, Neues vom anderen dahinter (oben gezeichnet). */
    private fun mergeList(ba: JSONArray?, la: JSONArray, ra: JSONArray, base: Boolean): JSONArray {
        val bk = keys(ba).groupingBy { it }.eachCount()
        val lk = keys(la); val rk = keys(ra)
        val rCount = rk.groupingBy { it }.eachCount()
        val lCount = lk.groupingBy { it }.eachCount()
        val out = JSONArray()
        // eigene: behalten, außer sie stehen in der Basis und das andere Gerät hat sie entfernt
        val seenL = HashMap<String, Int>()
        for ((i, k) in lk.withIndex()) {
            val n = (seenL[k] ?: 0) + 1; seenL[k] = n
            val inRemote = n <= (rCount[k] ?: 0)
            val inBase = n <= (bk[k] ?: 0)
            if (inRemote || !base || !inBase) out.put(la.get(i))
        }
        // vom anderen Gerät: was hier fehlt und nicht in der Basis war (dort neu)
        val seenR = HashMap<String, Int>()
        for ((i, k) in rk.withIndex()) {
            val n = (seenR[k] ?: 0) + 1; seenR[k] = n
            val inLocal = n <= (lCount[k] ?: 0)
            val inBase = n <= (bk[k] ?: 0)
            if (!inLocal && (!base || !inBase)) out.put(ra.get(i))
        }
        return out
    }
}
