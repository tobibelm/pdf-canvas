package de.belm.pdfcanvas

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import de.belm.pdfcanvas.EditorActivity.Companion.REQ_IMAGE
import de.belm.pdfcanvas.EditorActivity.Pane
import de.belm.pdfcanvas.EditorActivity.TextEdit
import java.io.File

// EditorActivity: Bilder einfügen, Auswahl-Leiste, Kontextmenü und Text-Eingabe auf dem Papier.

/**
 * Für die Zeichenfläche: Bild (verkleinert) aus dem Speicher. Fehlt es, wird es im Hintergrund geladen und die
 * Fenster zeichnen es danach ([DocumentView.imageArrived]); nur mit [now] wird sofort gelesen (Ausschnitt, Vorschau).
 */
internal fun EditorActivity.loadImage(name: String, now: Boolean = false): android.graphics.Bitmap? {
    imgCache.get(name)?.let { return it }
    // gerade erst geladen und schon wieder verdrängt (viele große Bilder auf einmal): sofort lesen –
    // sonst verdrängen sich die Bilder gegenseitig und es wird endlos nachgeladen und neu gezeichnet
    val recent = imgArrived[name]?.let { android.os.SystemClock.uptimeMillis() - it < 3000 } == true
    if (now || recent) return decodeImage(name)
    if (isDestroyed) return null
    if (imgLoading.add(name)) {
        try {
            imgExec.execute {
                val b = runCatching { decodeImage(name) }.getOrNull()
                main.post {
                    imgLoading.remove(name)
                    if (b != null && !isDestroyed) {
                        imgArrived[name] = android.os.SystemClock.uptimeMillis()
                        panes.forEach { it.view.imageArrived(name) }
                    }
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            imgLoading.remove(name)   // Activity schon beendet (Bild steht nicht mehr im Fenster)
        }
    }
    return null
}

/** Bild von der Platte lesen (verkleinert) und merken. */
internal fun EditorActivity.decodeImage(name: String): android.graphics.Bitmap? {
    imgCache.get(name)?.let { return it }
    return readImage(File(imgDir, name), 1800)?.also { imgCache.put(name, it) }
}

/** Bild lesen, dabei halbieren, bis es höchstens [max] Pixel breit und hoch ist; fehlt oder kaputt = null. */
internal fun readImage(f: File, max: Int): android.graphics.Bitmap? {
    if (!f.exists()) return null
    val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeFile(f.path, o)
    var sample = 1
    while (maxOf(o.outWidth, o.outHeight) / sample > max) sample *= 2
    return android.graphics.BitmapFactory.decodeFile(f.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
}

/** Bild aus [uri] übernehmen: drehen laut EXIF, auf max. 2400 px verkleinern, als JPEG speichern, auf die Seite setzen. */
internal fun EditorActivity.insertImage(pane: Pane, uri: Uri, temp: File? = null) {
    // für dieses Dokument gewählt – ist inzwischen ein anderes offen, nicht dort hineinsetzen
    val sha0 = pane.s?.sha
    pane.setLoading(true)
    io.execute {
        val r = runCatching { ImageIn.importAsJpeg(this, uri, imgDir, 2400) }
        temp?.delete()
        main.post {
            if (isDestroyed || pane !in panes) return@post
            pane.setLoading(false)
            r.onSuccess { (name, w, h) ->
                val place = place@{
                    if (sha0 != null && pane.s?.sha != sha0) { pane.view.imageAt = null; toast(L.t("Bild nicht eingefügt – inzwischen ist ein anderes Dokument offen"), long = true); return@place }
                    currentTool = Tool.LASSO; cfg.hiliting = false; cfg.smarting = false; snip = false
                    panes.forEach { it.view.buttonPrev = null; it.view.tool = Tool.LASSO }
                    updateToolUi()
                    val p = pane.view.addImage(name, w, h)
                    toast(L.t("Bild auf Seite {0}. Ziehen verschiebt, Lupe skaliert", p + 1), long = true)
                }
                // nach Neustart der App kann das Dokument noch laden
                if (pane.s != null) place() else pane.onLoaded.add(place)
            }.onFailure { pane.view.imageAt = null; toast(L.t("Bild lässt sich nicht laden: {0}", it.deutsch()), long = true) }
        }
    }
}

internal fun EditorActivity.copyTextToSystem(text: String) {
    val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    cm.setPrimaryClip(android.content.ClipData.newPlainText("PDF Canvas", text))
}

/** Bild als Kopie unter cache/share in die Zwischenablage des Geräts (andere Apps lesen es über den FileProvider). Hintergrund. */
internal fun EditorActivity.copyImageToSystem(f: File) {
    if (!f.exists()) return
    val dir = File(cacheDir, "share").apply { mkdirs() }
    val out = File(dir, "Ausschnitt." + f.extension.ifEmpty { "png" })
    f.copyTo(out, overwrite = true)
    val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", out)
    main.post {
        if (isDestroyed) return@post
        val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newUri(contentResolver, "Ausschnitt", uri))
    }
}

/**
 * Aktionsleiste der Auswahl: unten mittig – aber nur dort, wo sie nicht über der Auswahl läge; sonst oben.
 * Liegt die Auswahl so, dass beide Plätze sie verdecken, gilt der mit weniger Überdeckung.
 */
internal fun EditorActivity.placeSelBar() {
    if (selBar.visibility != View.VISIBLE) return
    avoidToolbar()
    val v = active.view
    val s = v.sel ?: return
    if (s.page !in 0 until v.pageCount) return
    val d = ui.d
    val margin = (12 * d).toInt()
    // Auswahl in Koordinaten des Wurzel-Layouts
    val vl = IntArray(2); v.getLocationInWindow(vl)
    val rl = IntArray(2); root.getLocationInWindow(rl)
    val ox = (vl[0] - rl[0]).toFloat(); val oy = (vl[1] - rl[1]).toFloat()
    val pad = 6 * d
    val sel = android.graphics.RectF(
        v.screenX(s.bounds.left, s.page) + ox - pad, v.screenY(s.bounds.top, s.page) + oy - pad,
        v.screenX(s.bounds.right, s.page) + ox + pad, v.screenY(s.bounds.bottom, s.page) + oy + pad,
    )
    val w = selBar.width.toFloat(); val h = selBar.height.toFloat()
    if (w <= 0f || h <= 0f) return
    // waagrecht dort, wo avoidToolbar sie hinsetzt (neben der Werkzeugleiste)
    val x0 = selBar.left.toFloat()
    val bottom = android.graphics.RectF(x0, root.height - margin - h, x0 + w, root.height - margin.toFloat())
    val top = android.graphics.RectF(x0, margin.toFloat(), x0 + w, margin + h)
    fun overlap(a: android.graphics.RectF): Float {
        val r = android.graphics.RectF()
        return if (r.setIntersect(a, sel)) r.width() * r.height() else 0f
    }
    val ob = overlap(bottom); val ot = overlap(top)
    val wantTop = ob > 0f && ot < ob
    val lp = selBar.layoutParams as FrameLayout.LayoutParams
    val g = (if (wantTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.START
    if (lp.gravity != g) { lp.gravity = g; selBar.layoutParams = lp; avoidToolbar() }
}

internal fun EditorActivity.buildSelectionBar() {
    fun b(icon: Int, label: String, f: () -> Unit) = ToolButton(this, icon, label).apply {
        setOnClickListener { f() }
        selItems.addView(this)
    }
    // vorne: auf dem Handy ist die Leiste schmal, hinten Liegendes sieht man erst nach Wischen
    b(R.drawable.ic_recognize, L.t("Erkennen (Text, ausrechnen, plotten)")) { recognizeSelection() }
    b(R.drawable.ic_zoom_out, L.t("Kleiner")) { active.view.scaleSelection(1 / 1.15f) }
    b(R.drawable.ic_zoom_in, L.t("Größer")) { active.view.scaleSelection(1.15f) }
    recolorBtn = b(R.drawable.ic_palette, L.t("Farbe ändern")) { recolorDialog() }
    cropBtn = b(R.drawable.ic_crop, L.t("Zuschneiden")) {
        val v = active.view
        v.cropping = !v.cropping
        cropBtn.isSelected = v.cropping
        if (v.cropping) toast(L.t("An den Kanten ziehen"))
    }
    b(R.drawable.ic_copy, L.t("Kopieren")) { copySel(false) }
    b(R.drawable.ic_cut, L.t("Ausschneiden")) { copySel(true) }
    b(R.drawable.ic_duplicate, L.t("Duplizieren")) { active.view.duplicateSelection() }
    b(R.drawable.ic_elements, L.t("Als Element speichern")) { saveSelectionAsElement() }
    b(R.drawable.ic_link, L.t("Verlinken")) { active.view.sel?.let { s -> linkDialog(active, s.page, s.bounds) } }
    b(R.drawable.ic_delete, L.t("Löschen")) { active.view.deleteSelection() }
    b(R.drawable.ic_check, L.t("Fertig")) { active.view.clearSelection() }
}

/**
 * Auswahl umfärben. Nur eine Art drin (z. B. nur Stift): direkt der Farbwähler.
 * Mehrere Arten (Stift, Marker, Text …): je Art eine Zeile mit ihrer Farbe – einzeln oder alle auf einmal.
 */
internal fun EditorActivity.recolorDialog() {
    val v = active.view
    val kinds = v.selectionKinds()
    if (kinds.isEmpty()) return // nur Bilder
    if (kinds.size == 1) { pickRecolor(kinds[0].first, v.selectionColor() ?: cfg.pen.color) { }; return }
    val names = mapOf("pen" to "Stift", "shape" to "Formen", "marker" to "Textmarker", "text" to "Text", "hilite" to "Markierung", "tape" to "Abdeckband")
    ui.dialog(L.t("Farbe ändern")) { c, close ->
        ui.listRow(c, R.drawable.ic_palette, L.t("Alle")) { close(); pickRecolor(null, v.selectionColor() ?: cfg.pen.color) { recolorDialog() } }
        for ((k, col) in kinds) ui.colorRow(c, col or 0xFF000000.toInt(), L.t(names[k] ?: k)) { close(); pickRecolor(k, col) { recolorDialog() } }
    }
}

/** Farbwähler für eine Art ([kind], null = alles); danach [then] (zurück zur Übersicht). */
internal fun EditorActivity.pickRecolor(kind: String?, initial: Int, then: () -> Unit) {
    var picked = initial
    // Textmarker: die Marker-Farben als Vorschläge
    val presets = if (kind == "marker" || kind == "hilite") ToolConfig.MARKER_COLORS else ToolConfig.PEN_COLORS
    ui.dialog(L.t("Farbe ändern")) { c, close ->
        ui.colorPicker(c, picked, presets) { picked = it }
        ui.buttonRow(c, L.t("Abbrechen"), { close() }, L.t("Übernehmen")) {
            active.view.recolorSelection(picked or 0xFF000000.toInt(), kind); close(); then()
        }
    }
}

internal fun EditorActivity.dragPreview(from: Pane?) {
    if (from == null) { dragImg?.let { root.removeView(it) }; dragImg = null; return }
    // Bild nur einmal malen, danach nur verschieben
    val img = dragImg ?: run {
        val bmp = from.view.selectionPreview(dragRect) ?: return
        android.widget.ImageView(this).apply {
            setImageBitmap(bmp); alpha = 0.85f; isClickable = false; elevation = 12 * ui.d
            root.addView(this, FrameLayout.LayoutParams(-2, -2)); dragImg = this
        }
    }
    from.view.selectionPreview(dragRect, render = false)
    val v = IntArray(2); from.view.getLocationInWindow(v)
    val r = IntArray(2); root.getLocationInWindow(r)
    img.translationX = v[0] - r[0] + dragRect.left
    img.translationY = v[1] - r[1] + dragRect.top
}

internal fun EditorActivity.copySel(cut: Boolean) {
    val v = active.view
    val c = (if (cut) v.cutSelection() else v.copySelection()) ?: return
    clipboard = c
    // nur Text bzw. ein einzelnes Bild auch in die Zwischenablage des Geräts (Striche nicht)
    if (c.strokes.isEmpty() && c.images.isEmpty() && c.texts.isNotEmpty())
        copyTextToSystem(c.texts.sortedWith(compareBy({ it.y }, { it.x })).joinToString(System.lineSeparator()) { it.text })
    else if (c.strokes.isEmpty() && c.texts.isEmpty() && c.images.size == 1) {
        val f = File(imgDir, c.images[0].file.substringAfterLast('/'))
        io.execute { runCatching { copyImageToSystem(f) } }
    }
    if (!cut) v.clearSelection()
    toast(if (cut) L.t("Ausgeschnitten") else L.t("Kopiert"))
}

/** Menü nach langem Drücken, direkt an der Stelle. */
internal fun EditorActivity.contextMenu(pane: Pane, vx: Float, vy: Float, page: Int, onObject: Boolean) {
    popup?.dismiss()
    val v = pane.view
    val card = ui.card(240).apply { setPadding((8 * ui.d).toInt(), (8 * ui.d).toInt(), (8 * ui.d).toInt(), (8 * ui.d).toInt()) }
    var pw: android.widget.PopupWindow? = null
    fun item(icon: Int, label: String, f: () -> Unit) = ui.listRow(card, icon, label) { pw?.dismiss(); f() }
    if (onObject) {
        // ein einzelnes Textfeld/Tabelle/Notiz: bearbeiten
        v.sel?.takeIf { it.count == 1 && it.texts.size == 1 }?.let { s ->
            val t = s.texts[0]
            item(R.drawable.ic_text, L.t("Bearbeiten")) { v.clearSelection(); textEditor(pane, s.page, t.x, t.y, t) }
        }
        item(R.drawable.ic_copy, L.t("Kopieren")) { copySel(false) }
        item(R.drawable.ic_cut, L.t("Ausschneiden")) { copySel(true) }
        if (v.selectionKinds().isNotEmpty()) item(R.drawable.ic_palette, L.t("Farbe ändern")) { recolorDialog() }
        // Formen: gestrichelt ↔ durchgezogen (sind alle schon gestrichelt, wieder durchgezogen)
        v.sel?.strokes?.filter { it.shape != null }?.takeIf { it.isNotEmpty() }?.let { shapes ->
            val on = shapes.any { !it.dash }
            item(R.drawable.ic_shape, if (on) L.t("Gestrichelt") else L.t("Durchgezogen")) { v.dashSelection(on) }
        }
        v.sel?.let { s -> item(R.drawable.ic_link, L.t("Verlinken …")) { linkDialog(pane, s.page, s.bounds) } }
        item(R.drawable.ic_delete, L.t("Löschen")) { v.deleteSelection() }
    } else {
        clipboard?.let { c -> item(R.drawable.ic_paste, L.t("Zwischenablage einfügen")) { v.pasteClip(c, vx, vy) } }
        if (page >= 0) {
            item(R.drawable.ic_text, L.t("Text hier")) {
                val (x, y) = v.localPoint(vx, vy, page).let { it[0] to it[1] }
                textEditor(pane, page, x, y - cfg.textSizePt * 0.6f, null)
            }
            item(R.drawable.ic_note, L.t("Notiz hier")) {
                val (x, y) = v.localPoint(vx, vy, page).let { it[0] to it[1] }
                textEditor(pane, page, x, y, null, TextKind.NOTE)
            }
            item(R.drawable.ic_table, L.t("Tabelle hier")) {
                val (x, y) = v.localPoint(vx, vy, page).let { it[0] to it[1] }
                tablePicker(pane, page, x, y - cfg.textSizePt * 0.6f)
            }
            item(R.drawable.ic_image, L.t("Bild hier")) {
                v.imageAt = page to v.localPoint(vx, vy, page).let { android.graphics.PointF(it[0], it[1]) }; pendingPane = pane
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), REQ_IMAGE)
            }
            item(R.drawable.ic_grid, L.t("Neue Seite danach")) { newPageDialog(page) }
        }
    }
    if (card.childCount == 0) return
    card.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
    val loc = IntArray(2); v.getLocationInWindow(loc)
    val sw = root.width; val sh = root.height
    val x = (loc[0] + vx).toInt().coerceIn(0, maxOf(0, sw - card.measuredWidth))
    val y = (loc[1] + vy).toInt().let { if (it + card.measuredHeight > sh) it - card.measuredHeight else it }.coerceAtLeast(0)
    keepImmersive(card)
    pw = android.widget.PopupWindow(card, -2, -2, true).apply {
        elevation = 8 * ui.d; isOutsideTouchable = true
        setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        animationStyle = R.style.PopupAnimOut
        // langes Drücken auf ein Element: nur dieses Menü – die Auswahlleiste (gleiche Befehle) erst danach wieder zeigen
        if (onObject) setOnDismissListener { if (v.sel != null && v.sel!!.count > 0) { selBar.visibility = View.VISIBLE; selBar.post { placeSelBar() } } }
        showSoft(root, Gravity.NO_GRAVITY, x, y)
    }
    popup = pw
    if (onObject) { selBar.visibility = View.GONE; selBar.post { if (pw?.isShowing == true) selBar.visibility = View.GONE } }
    // wächst aus der Stelle, an der der Finger lag
    card.growFrom((loc[0] + vx - x).coerceIn(0f, card.measuredWidth.toFloat()), (loc[1] + vy - y).coerceIn(0f, card.measuredHeight.toFloat()))
}

internal fun EditorActivity.placeOverlays() {
    // Auswahl-Leiste & Such-Navigation auf die Seite, wo die Werkzeugleiste nicht ist
    val atTop = bar.dock == Dock.BOTTOM
    val topAvoid = (64 * ui.d).toInt()
    val m = (12 * ui.d).toInt()
    val lp = selBar.layoutParams as FrameLayout.LayoutParams
    lp.gravity = (if (atTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.START
    lp.setMargins(m, if (atTop) topAvoid else m, m, m)
    selBar.layoutParams = lp
    val slp = searchBar.layoutParams as FrameLayout.LayoutParams
    slp.gravity = (if (atTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.START
    slp.setMargins(m, if (atTop) topAvoid else m, m, m)
    searchBar.layoutParams = slp
    avoidToolbar()
    // Menü-Knopf immer oben links, Seitenzahl immer unten links; liegt die Werkzeugleiste genau dort, rücken sie daneben
    for (p in panes) {
        (p.label.layoutParams as FrameLayout.LayoutParams).gravity = Gravity.TOP or Gravity.START
        (p.pageInfo.layoutParams as FrameLayout.LayoutParams).gravity = Gravity.BOTTOM or Gravity.START
        p.label.requestLayout(); p.pageInfo.requestLayout()
    }
    window.decorView.post { clearOfBar() }
    val tlp = ttsBar.layoutParams as FrameLayout.LayoutParams
    tlp.gravity = (if (bar.dock == Dock.TOP) Gravity.BOTTOM else Gravity.TOP) or Gravity.CENTER_HORIZONTAL
    tlp.setMargins(m, m, m, m)
    ttsBar.layoutParams = tlp
    panes.firstOrNull()?.let { updateLabel(it) }
    selBar.bringToFront()
    searchBar.bringToFront()
    ttsBar.bringToFront()
}

/** Menü-Knopf und Seitenzahl so weit verschieben, dass die Werkzeugleiste sie nicht verdeckt (z. B. Leiste links oder ganz breit oben). */
internal fun EditorActivity.clearOfBar() {
    val b = bar.screenBounds() ?: return
    val m = (12 * ui.d).toInt()
    for (p in panes) for (v in listOf(p.label, p.pageInfo)) {
        val lp = v.layoutParams as FrameLayout.LayoutParams
        val top = v === p.label
        val base = if (top) m else (16 * ui.d).toInt()
        // auch Start/Ende zurücksetzen: die gehen vor links/rechts
        lp.setMargins(base, base, base, base); lp.marginStart = base; lp.marginEnd = base
        // Grundplatz: Menü oben links, Seitenzahl unten links
        lp.gravity = (if (top) Gravity.TOP else Gravity.BOTTOM) or Gravity.START
        val f = IntArray(2); (v.parent as View).getLocationOnScreen(f)
        val x0 = f[0] + base; val x1 = x0 + v.width
        val y0 = if (top) f[1] + base else f[1] + (v.parent as View).height - base - v.height; val y1 = y0 + v.height
        if (x1 > b.left && x0 < b.right && y1 > b.top && y0 < b.bottom) when (bar.dock) {
            // Leiste links: ganz auf die andere Seite statt halb eingerückt
            Dock.LEFT -> lp.gravity = (if (top) Gravity.TOP else Gravity.BOTTOM) or Gravity.END
            Dock.TOP -> if (top) lp.topMargin = b.bottom - f[1] + m
            Dock.BOTTOM -> if (!top) lp.bottomMargin = f[1] + (v.parent as View).height - b.top + m
            Dock.RIGHT -> Unit
        }
        v.layoutParams = lp
    }
}

/** Kleine Leiste über ausgewähltem PDF-Text (langes Drücken): Kopieren, Markieren. [r]: Auswahl in View-Koordinaten; null = weg. */
internal fun EditorActivity.textSelBar(pane: Pane, r: android.graphics.RectF?) {
    textBar?.dismiss(); textBar = null
    if (r == null) return
    val v = pane.view
    val d = ui.d
    fun px(f: Float) = (f * d).toInt()
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(px(4f), px(4f), px(4f), px(4f))
    }
    val holder = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        background = GradientDrawable().apply { setColor(Ui.PANEL); cornerRadius = 12 * d; setStroke(px(1f), Ui.LINE_STRONG) }
        addView(row)
    }
    fun btn(label: CharSequence, primary: Boolean, f: () -> Unit) = row.addView(TextView(this).apply {
        text = label; textSize = 14f
        setTextColor(if (primary) Ui.ACCENT_TEXT else Ui.TEXT)
        if (primary) paint.isFakeBoldText = true
        // „an“ als Kachel mit Rahmen: auch bei farbigen Symbolen (gelbes A) sichtbar, nicht nur über die Schriftfarbe
        if (primary) background = GradientDrawable().apply { setColor((Ui.ACCENT and 0xFFFFFF) or 0x33000000); cornerRadius = 8 * d; setStroke(px(1.5f), Ui.ACCENT) }
        setPadding(px(12f), px(9f), px(12f), px(9f))
        setOnClickListener { f() }
    }, LinearLayout.LayoutParams(-2, -2).apply { setMargins(px(2f), 0, px(2f), 0) })
    fun styled(s: String, span: Any) = android.text.SpannableString(s).apply { setSpan(span, 0, s.length, 0); setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, s.length, 0) }
    // angetippte Markierung: Länge an den Griffen ändern, hier löschen oder die Art wechseln
    val edit = v.tsEdit
    // welche Arten an der angetippten Stelle schon liegen (hervorgehoben = nochmal tippen nimmt sie weg)
    val has = v.editedStack().map { it.kind }.toSet()
    // Kopieren, Vorlesen, Übersetzen als Symbole (wie bei Objekten); bei einer angetippten Markierung nur Kopieren, links neben dem Löschen
    fun icon(res: Int, desc: String, f: () -> Unit) = row.addView(android.widget.ImageView(this).apply {
        setImageResource(res)
        imageTintList = android.content.res.ColorStateList.valueOf(Ui.TEXT)
        contentDescription = desc; tooltipText = desc
        setPadding(px(9f), px(9f), px(9f), px(9f))
        setOnClickListener { f() }
    }, LinearLayout.LayoutParams(px(40f), px(40f)))
    fun addCopy() = icon(R.drawable.ic_copy, L.t("Kopieren")) { copyTextToSystem(v.textSelText()); v.clearTextSel(); toast(L.t("Kopiert")) }
    if (edit == null) {
        addCopy()
        // nochmal antippen, während vorgelesen wird, hält an
        icon(R.drawable.ic_speaker, if (speaking()) L.t("Stopp") else L.t("Vorlesen")) { speak(v.textSelText()); v.clearTextSel() }
        icon(R.drawable.ic_translate, L.t("Übersetzen")) { val t = v.textSelText(); v.clearTextSel(); textBar?.dismiss(); textBar = null; showTranslate(t) }
    }
    run {
        btn(styled("U", android.text.style.UnderlineSpan()), Highlight.HL_UNDER in has) { v.hiliteTextSel(Highlight.HL_UNDER) }
        btn(android.text.SpannableString("U").apply { setSpan(WavySpan(d), 0, 1, 0) }, Highlight.HL_WAVY in has) { v.hiliteTextSel(Highlight.HL_WAVY) }
        btn(styled("S", android.text.style.StrikethroughSpan()), Highlight.HL_STRIKE in has) { v.hiliteTextSel(Highlight.HL_STRIKE) }
        // wie U und S ein Symbol: „A“ auf Marker-Gelb (E-Ink Schwarz-Weiß: neutrale Kachel statt Gelb)
        btn(android.text.SpannableString("A").apply {
            setSpan(android.text.style.BackgroundColorSpan(if (Ui.mono) Ui.RAISED else 0xFFFFE04D.toInt()), 0, 1, 0)
            setSpan(android.text.style.ForegroundColorSpan(if (Ui.mono) Ui.TEXT else 0xFF141415.toInt()), 0, 1, 0)
            setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, 1, 0)
        }, Highlight.HL_MARK in has) { v.hiliteTextSel() }
    }
    // angetippte Markierung umfärben (Textmarker-Farben bei Flächen, sonst Stiftfarben)
    if (edit != null) row.addView(android.widget.ImageView(this).apply {
        setImageResource(R.drawable.ic_palette)
        imageTintList = android.content.res.ColorStateList.valueOf(Ui.TEXT)
        contentDescription = L.t("Farbe ändern"); tooltipText = L.t("Farbe ändern")
        setPadding(px(9f), px(9f), px(9f), px(9f))
        setOnClickListener {
            var picked = edit.color or 0xFF000000.toInt()
            ui.dialog(L.t("Farbe ändern")) { c, close ->
                ui.colorPicker(c, picked, if (edit.kind == Highlight.HL_MARK) ToolConfig.MARKER_COLORS else ToolConfig.PEN_COLORS) { picked = it }
                ui.buttonRow(c, L.t("Abbrechen"), { close() }, L.t("Übernehmen")) { v.recolorEditedHighlight(picked); close() }
            }
        }
    }, LinearLayout.LayoutParams(px(40f), px(40f)))
    // Löschen wie bei Objekten: Papierkorb-Symbol (rot) ganz rechts
    if (edit != null) addCopy()
    if (edit != null) row.addView(android.widget.ImageView(this).apply {
        setImageResource(R.drawable.ic_delete)
        imageTintList = android.content.res.ColorStateList.valueOf(Ui.NEGATIVE)
        contentDescription = L.t("Löschen"); tooltipText = L.t("Löschen")
        setPadding(px(9f), px(9f), px(9f), px(9f))
        setOnClickListener { v.deleteEditedHighlight(); textBar?.dismiss(); textBar = null }
    }, LinearLayout.LayoutParams(px(40f), px(40f)).apply { marginStart = px(4f) })
    val maxW = (root.width - px(16f)).coerceAtLeast(1)
    holder.measure(View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED)
    val loc = IntArray(2); v.getLocationInWindow(loc)
    val w = holder.measuredWidth; val h = holder.measuredHeight
    val x = (loc[0] + r.centerX() - w / 2f).toInt().coerceIn(loc[0] + px(8f), maxOf(loc[0] + px(8f), loc[0] + v.width - w - px(8f)))
    // über der Auswahl, sonst darunter (unter den Griffen)
    var y = (loc[1] + r.top - h - 10 * d).toInt()
    if (y < loc[1]) y = (loc[1] + r.bottom + 10 * d).toInt().coerceAtMost(loc[1] + v.height - h)
    // erscheint verzögert: ist die App inzwischen weg (Dokument zu, App verlassen), nicht mehr zeigen – sonst Absturz
    if (isFinishing || isDestroyed || root.windowToken == null) return
    textBar = PopupWindow(holder, w, -2, false).apply {
        elevation = 8 * d; isOutsideTouchable = false
        setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
    }
    runCatching { textBar?.showAtLocation(root, Gravity.NO_GRAVITY, x, y) }.onFailure { textBar = null }
}

/** „U“ mit Wellenlinie darunter (Knopf für wellig Unterstreichen). */
private class WavySpan(private val d: Float) : android.text.style.ReplacementSpan() {
    override fun getSize(p: android.graphics.Paint, t: CharSequence, start: Int, end: Int, fm: android.graphics.Paint.FontMetricsInt?): Int {
        fm?.let { p.getFontMetricsInt(it) }
        return p.measureText(t, start, end).toInt()
    }
    override fun draw(c: android.graphics.Canvas, t: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, p: android.graphics.Paint) {
        val bold = p.isFakeBoldText
        p.isFakeBoldText = true
        c.drawText(t, start, end, x, y.toFloat(), p)
        p.isFakeBoldText = bold
        val w = p.measureText(t, start, end)
        val path = android.graphics.Path()
        val amp = 1.2f * d; val y0 = y + 2.5f * d; val n = 4
        path.moveTo(x, y0)
        for (i in 1..n) path.lineTo(x + w * i / n, y0 + if (i % 2 == 1) amp else -amp)
        val old = p.style; val sw = p.strokeWidth
        p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 1.3f * d
        c.drawPath(path, p)
        p.style = old; p.strokeWidth = sw
    }
}
