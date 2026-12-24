package de.belm.pdfcanvas

import android.content.Context
import android.graphics.BlendMode
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Picture
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.util.SizeF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.widget.OverScroller
import androidx.input.motionprediction.MotionEventPredictor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Seiten untereinander, frei zoom-/schiebbar, Tinte direkt darauf.
 *
 * Tinte läuft bewusst in einem eigenen View statt Compose (docs/05-STIFT-LATENZ.md §3.4):
 * fertige Striche liegen pro Seite als [Picture] (Display-List, wird nur bei Änderung neu
 * aufgenommen). Der Strich, der gerade entsteht, geht über [InkOverlay] in den Front-Buffer.
 *
 * Seiten kommen aus [DocState.layout] (Reihenfolge, Drehung, eingefügte Karoseiten).
 * „Seite i“ heißt hier immer Anzeige-Position; Notizen hängen an der Seiten-ID ([pid]).
 * Welt-Koordinaten = PDF-Punkte, Seiten untereinander (schmale mittig in der Spalte).
 * Bildschirm = Welt * scale + (tx, ty).
 */
class DocumentView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    interface Listener {
        fun onInkChanged()
        fun onHistoryChanged()
        fun onPageChanged(page: Int, count: Int)
        fun onStylusDetected()
        fun onSelectionChanged(count: Int)
        fun onTextRequest(page: Int, x: Float, y: Float, existing: TextBox?)
        /** Mit dem Stift einen Rahmen aufgezogen: Textfeld mit fester Breite [wrapW] (pt). */
        fun onTextBox(page: Int, x: Float, y: Float, wrapW: Float) {}
        /** Breitengriff am getippten Textfeld gezogen: neue Breite in pt. */
        fun onDraftWidth(w: Float) {}
        fun onActivated() {}
        fun onMessage(msg: String) {}
        /** „+“ an der Seite angetippt: Ränder/Papier für Seite [page] einstellen. */
        fun onMarginRequest(page: Int) {}
        /** Auswahl wird gezogen (Bildschirm-Koordinaten). [done] = losgelassen; true = woanders abgelegt (anderes Fenster). */
        fun onSelectionDrag(rawX: Float, rawY: Float, done: Boolean): Boolean = false
        /** Finger lange auf dem Papier: Menü an (vx, vy) (View-Koordinaten). [onObject] = dort lag etwas, es ist jetzt ausgewählt. */
        fun onLongPress(vx: Float, vy: Float, page: Int, onObject: Boolean) {}
        /** PDF-Text ausgewählt: Leiste über [r] (View-Koordinaten) zeigen; null = weg. */
        fun onTextSelection(r: RectF?) {}
        /** Es wird geschoben oder gezoomt (für die Seitenanzeige). */
        fun onScrolled() {}
        /** Älteres Heft, das sein Papier noch nicht kennt: am Ende trotzdem Seiten anhängen. */
        fun endless(): Boolean = false
        /** Ausschnitt-Werkzeug: [bmp] zeigt die Fläche [area] (Seiten-Koordinaten) der Seite [pageId]; nach dem Ablegen kommt [addSnip]. */
        fun onSnip(pageId: Int, bmp: Bitmap, area: RectF) {}
        /** Beim Tippen auf dem Papier in den eigenen Text getippt: Cursor an diese Stelle. */
        fun onDraftCursor(index: Int) {}
        /** Im Entwurf von [from] bis [to] ausgewählt (gezogen bzw. Wort doppelt angetippt). */
        fun onDraftSelect(from: Int, to: Int) {}
        /** Finger lange auf einer Tabellenzelle im Entwurf: Menü der Zelle an (vx, vy) (View-Koordinaten). */
        fun onDraftCellMenu(index: Int, vx: Float, vy: Float) {}
        /** Tabelle im Entwurf: Spaltengrenze gezogen – Spalte [col] soll [width] pt breit sein. */
        fun onTableColWidth(col: Int, width: Float) {}
        /** Tabelle im Entwurf: Zeilengrenze gezogen – Zeile [row] soll mindestens [height] pt hoch sein. */
        fun onTableRowHeight(row: Int, height: Float) {}
        /** Tabelle im Entwurf: Griff angetippt – [what] 0 = Zeile, 1 = Spalte (Menü an vx, vy), 2 = Zeile anhängen, 3 = Spalte anhängen. */
        fun onTableHandle(what: Int, vx: Float, vy: Float) {}
        /** Entwurf am Griff verschoben (Seiten-Einheiten). */
        fun onDraftMove(dx: Float, dy: Float) {}
        /** Tabelle im Entwurf: Zellen aufziehen – [phase] 0 Anfang, 1 weiter, 2 losgelassen (vx, vy = Finger). */
        fun onDraftCells(index: Int, phase: Int, vx: Float, vy: Float) {}
        /** Kurz mit [count] Fingern (3 oder 4) getippt – nur wenn dafür ein Befehl eingestellt ist ([tap3]/[tap4]). */
        fun onFingerTap(count: Int) {}
        /** Kurz aufs leere Blatt getippt, ohne Werkzeug und ohne etwas zu treffen: Werkzeugleiste aus/ein. */
        fun onBlankTap() {}
        /** Link angetippt bzw. lange gedrückt. */
        fun onLink(page: Int, link: PageLink) {}
        fun onLinkMenu(page: Int, link: PageLink) {}
        /** Ein Stift-Strich ist fertig auf Seite [page] (z. B. für „Rechnen mit =“). */
        fun onStrokeAdded(page: Int) {}
    }

    /** Ausgeschnittene Auswahl, um sie in ein anderes Dokument zu legen. Koordinaten wie auf der Quellseite. */
    /** [highlights]: Markierungen in den Textfeldern – sie wandern mit. */
    class Clip(val strokes: List<Stroke>, val texts: List<TextBox>, val images: List<ImageItem>, val bounds: RectF, val highlights: List<Highlight> = emptyList())

    var listener: Listener? = null
    lateinit var cfg: ToolConfig

    internal var renderer: PageRenderer? = null
    var doc: DocState? = null
        internal set
    var history = History()

    /** Liefert die Zeichenkästen einer Originalseite (asynchron, null = kein Text lesbar). */
    var textSource: ((src: Int, done: (List<CharBox>?) -> Unit) -> Unit)? = null
    internal val charCache = HashMap<Int, List<CharBox>>()
    /** Liest Zeichenkästen dieser Originalseiten schon vorab (für sofortiges „Text markieren“). */
    var textPrefetch: ((srcs: Set<Int>, done: (Int, List<CharBox>) -> Unit) -> Unit)? = null
    internal val charLoading = HashSet<Int>()
    /** Wer auf denselben Seitentext wartet (Seite ist schon im Lesen) – wird benachrichtigt, sobald er da ist. */
    internal val charWaiters = HashMap<Int, MutableList<() -> Unit>>()
    /** Zählt Dokumentwechsel: späte Rückrufe fürs alte Dokument verwerfen. */
    internal var docGen = 0

    /** Nur ansehen (Vorschau einer früheren Fassung): schieben, zoomen, blättern – nichts schreiben, nichts antippen. */
    var previewOnly = false

    /** Eingabe gesperrt (z. B. solange ein Dokument lädt): alle Berührungen werden verschluckt. */
    var inputLocked = false
        set(v) {
            field = v
            if (v && inkPointer != -1) cancelInk()
            if (v) { resetDrags(); mainHandler.removeCallbacks(longPress) }
            invalidate()
        }

    /** Angefangene Zieh-Gesten verwerfen (Eingabe gesperrt: das Loslassen kommt nie an). */
    internal fun resetDrags() {
        panning = false; rulerDrag = false
        tsDrag = 0; draftDrag = -1; colDrag = -1; rowDrag = -1; draftMove = false; draftWidth = false; cellDrag = false
        velocity?.recycle(); velocity = null
    }

    internal var refs: List<PageRef> = emptyList()
    internal var sizes: Array<SizeF> = emptyArray()
    internal var tops = FloatArray(0)
    /** Welt-x der linken Seitenkante: schmale Seiten mittig in der Spalte, Rand wächst nach rechts. */
    internal var lefts = FloatArray(0)
    /** Welt-y der Oberkante inkl. oberem Rand (für die Suche „welche Seite liegt hier“). */
    internal var starts = FloatArray(0)
    internal var contentW = 1f
    internal var contentH = 1f
    internal var maxOrigW = 1f
    /** Seiten nebeneinander (1–3); [coverAlone]: die erste Seite steht allein rechts, wie bei einem Buch. */
    internal var columns = 1
    internal var coverAlone = false
    /** Breitester linker Rand beim letzten [relayout]. */
    internal var layoutL = 0f

    internal var scale = 1f
    internal var tx = 0f
    internal var ty = 0f
    internal var initialized = false
    internal var startPage = 0

    var tool = Tool.PEN
        set(v) { if (field != v) { field = v; if (v != Tool.LASSO && buttonPrev == null) clearSelection() } }
    /** Werkzeug der Stifttasten 1 und 2 (null = normal weiter), gilt nur solange die Taste beim Aufsetzen gehalten wird. */
    var penButtons = arrayOf<Tool?>(Tool.ERASER, Tool.ERASER)
    /** Werkzeug vor dem Halten einer Stifttaste (danach zurück, eine Lasso-Auswahl bleibt). */
    internal var buttonPrev: Tool? = null
    internal var buttonSnip = false
    /** Auswahl-Werkzeug als „Ausschnitt“: das Umrandete wird als Bild abfotografiert statt ausgewählt. */
    var snip = false
    /** Finger zeichnet (sonst: Finger schiebt/zoomt, nur Stift schreibt). */
    var fingerDraws = true
    var night = false
        set(v) { field = v; pictures.clear(); invalidate() }

    /** Front-Buffer-Ebene (null = aus). */
    var overlay: InkOverlay? = null
    var lowLatency = false
        set(v) { field = v; overlay?.wanted = v }
    /** Strich ein Stück vorauszeichnen (nur mit [lowLatency]). */
    var predict = false
        set(v) { field = v; if (v) HuaweiInk.warmUp() }
    internal var predictor: MotionEventPredictor? = null
    @Volatile private var visibleSrc: Set<Int> = emptySet()

    // ---- Zeichen-Material, keine Allokationen im Zeichenpfad ----
    internal val density = resources.displayMetrics.density
    internal val paperPaint = Paint()
    internal val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 }
    internal val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    /** E-Ink: Seiten in Graustufen mit mehr Kontrast (blasse Farben und feine Linien werden kräftiger). */
    internal val einkFilter = ColorMatrixColorFilter(ColorMatrix().apply {
        setSaturation(0f)
        postConcat(ColorMatrix(floatArrayOf(
            1.35f, 0f, 0f, 0f, -45f,
            0f, 1.35f, 0f, 0f, -45f,
            0f, 0f, 1.35f, 0f, -45f,
            0f, 0f, 0f, 1f, 0f)))
    })
    /** Farb-E-Ink: Farben satter und Kontrast höher (die Farben dort sind blass). */
    internal val einkColorFilter = ColorMatrixColorFilter(ColorMatrix().apply {
        setSaturation(1.4f)
        postConcat(ColorMatrix(floatArrayOf(
            1.25f, 0f, 0f, 0f, -32f,
            0f, 1.25f, 0f, 0f, -32f,
            0f, 0f, 1.25f, 0f, -32f,
            0f, 0f, 0f, 1f, 0f)))
    })
    internal fun einkFilterNow() = if (Ui.einkColor) einkColorFilter else einkFilter
    /** Farben/Filter neu anwenden (nach dem Umschalten des E-Ink-Modus). */
    fun refreshInk() { pictures.clear(); invalidate() }
    internal val invertFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
        -1f, 0f, 0f, 0f, 255f,
        0f, -1f, 0f, 0f, 255f,
        0f, 0f, -1f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f,
    )))
    internal val gridPaint = Paint().apply { strokeWidth = 0f }
    internal val sepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0xFF9AA6B8.toInt()
    }
    internal val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    internal val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    internal val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    internal val hiPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    internal val textPaint = TextLayout.paint()
    internal val codeBg = Paint()
    internal val codeBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = CODE_BORDER }
    internal val eraserPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0xAA5F6368.toInt(); strokeWidth = 1.5f * density
    }
    internal val lassoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    internal val selFill = Paint()
    /** Farben für Markierungen auf dem Papier folgen der Akzentfarbe (vor jedem Zeichnen frisch gesetzt). */
    internal fun accentPaints() {
        val a = paperAccent
        lassoPaint.color = a
        selFill.color = (a and 0xFFFFFF) or 0x14000000
    }
    internal val tmpPath = Path()
    internal val tmpRect = RectF()
    internal val extRect = RectF()
    /** Display-Listen der fertigen Tinte, Schlüssel = Seiten-ID. */
    internal val pictures = HashMap<Int, Picture>()
    /**
     * Teil einer Seiten-Tinte hat sich geändert (Radieren, Auswahl, frische Striche einarbeiten): nur die Kacheln
     * dort neu aufbauen statt der ganzen Seite. [r] in Seiten-Koordinaten (Strich-Mittellinien; Breite rechnet drawInk dazu).
     */
    internal val inkDirty = HashMap<Int, RectF>()
    internal fun markInkDirty(id: Int, r: RectF) {
        if (r.isEmpty && r.width() < 0f) return
        inkDirty.getOrPut(id) { RectF(r) }.union(r)
    }
    /** Puffer für gebündelte Strich-Segmente (nur Haupt-Thread). */
    internal var segBuf = FloatArray(512)

    // ---- scharfe Kacheln beim Zoomen (Schlüssel = Anzeige-Position) ----
    internal val tiles = HashMap<Int, PageRenderer.Tile>()
    internal var tileGen = 0
    internal val mainHandler = Handler(Looper.getMainLooper())
    internal val settle = Runnable { snapWhole(); growCanvas(); requestTiles(); invalidate() }

    // ---- Eingabe ----
    internal enum class Mode { NONE, DRAW, ERASE, SHAPE, LASSO, MOVE_SEL, RESIZE_SEL, END_SEL, CROP_SEL, TEXT_TAP, HILITE }

    internal var mode = Mode.NONE
    internal var inkPointer = -1
    internal var inkPage = -1
    internal var inkIsFinger = false
    internal var inkIsStylus = false
    internal var cur: Stroke? = null
    internal var lastW = 0f
    internal var downX = 0f
    internal var downY = 0f
    internal var eraserX = Float.NaN
    internal var eraserY = Float.NaN
    internal var stylusSeen = false

    // Front-Buffer-Zustand des aktuellen Strichs
    internal var frontActive = false
    internal var frontSent = 0
    internal val predRect = RectF()
    internal var hasPred = false

    // Gerade ziehen: kurz am Ende halten
    internal var straight = false
    internal var dwellX = 0f
    /** Weg seit dem letzten Halte-Punkt: kreist der Stift auf der Stelle (dicker Punkt), ist das kein Halten. */
    internal var dwellPath = 0f
    internal var dwellLx = 0f; internal var dwellLy = 0f
    internal var dwellY = 0f
    internal var lastSx = 0f
    internal var lastSy = 0f
    internal val straighten = Runnable { doStraighten() }
    /** Stift steht still: vorausgezeichnetes Stück wieder wegnehmen, sonst ragt die Linie über den Stift hinaus. */
    internal var noPred = false
    internal val predStale = Runnable { if (frontActive && hasPred) { noPred = true; pushFront(); noPred = false } }
    internal var straightX0 = 0f
    internal var straightY0 = 0f
    internal var straightW = 0f
    /** Strich wurde als Form erkannt (Kreis, Rechteck …). */
    internal var shaped = false

    // Form aufziehen
    internal var shapeX0 = 0f
    internal var shapeY0 = 0f

    // Text markieren
    internal var hiChars: List<CharBox> = emptyList()
    /** Zu jedem Zeichen in [hiChars]: -1 = PDF-Text, sonst Nummer des getippten Textfelds – eine Markierung bleibt in einem davon. */
    internal var hiGroup = IntArray(0)
    internal var hiStart = -1
    internal var hiEnd = -1
    internal var hiRects = FloatArray(0)

    // Temporäre Such-Markierung (bleibt sichtbar, bis die Seite bewegt oder anderweitig interagiert wird)
    internal var searchPage = -1
    internal var searchRects = FloatArray(0)
    internal var searchFocus = FloatArray(0)
    internal var searchGen = 0
    internal val searchPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    internal val searchBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    // PDF-Text per langem Drücken ausgewählt, auch über mehrere Seiten: von Zeichen [tsA] auf Seite [tsPage]
    // bis [tsB] auf [tsEnd] (eigene Zeichen je Seite: der Textmarker darf [hiChars] neu belegen)
    internal var tsPage = -1
    internal var tsEnd = -1
    internal var tsA = -1
    internal var tsB = -1
    internal val tsChars = HashMap<Int, Pair<List<CharBox>, IntArray>>()
    internal val tsRects = java.util.TreeMap<Int, FloatArray>()
    /** Griff am Bildschirmrand: mitscrollen */
    internal var tsEdgeV = 0f
    internal var tsLastX = 0f
    internal var tsLastY = 0f
    internal val tsEdgeTick = object : Runnable {
        override fun run() {
            if (tsDrag == 0 || tsEdgeV == 0f) return
            val before = ty
            ty += tsEdgeV
            clamp()
            if (ty != before) { tsDragTo(tsLastX, tsLastY); reportPage(); scheduleSettle(); invalidate() }
            mainHandler.postDelayed(this, 16)
        }
    }
    /** 1/2 = Anfangs-/End-Griff wird gezogen */
    internal var tsDrag = 0
    /** Angetippte Markierung, deren Länge gerade an den Griffen geändert wird (sonst null = normale Textauswahl). */
    internal var tsEdit: Highlight? = null
    internal var tsEditPage = -1
    /** Beim Ziehen schon geändert (Rückgängig-Schritt offen, wird beim Loslassen abgeschlossen). */
    internal var tsEditTouched = false
    /** zuletzt bearbeitete Markierung – nochmal antippen wechselt zur nächsten darunter */
    internal var tsLastEdit: Highlight? = null
    internal var tsLastEditT = 0L
    /** Lage der Leiste (Bildschirm), wie zuletzt gemeldet bzw. demnächst */
    internal var tsBar: RectF? = null
    internal var tsPending: RectF? = null
    internal val tsShow = Runnable { tsPending?.let { tsBar = it; tsPending = null; listener?.onTextSelection(it) } }

    // Lasso + Auswahl
    internal var lasso = FloatArray(256)
    internal var lassoN = 0
    internal class Selection(val page: Int, val strokes: List<Stroke>, val texts: List<TextBox>, val bounds: RectF, val images: List<ImageItem> = emptyList(),
                             /** Markierungen auf PDF-Text (Textmarker/Unterstreichen): lassen sich löschen und umfärben, nicht verschieben. */
                             val highlights: List<Highlight> = emptyList()) {
        val count get() = strokes.size + texts.size + images.size + highlights.size
        /** Gibt es etwas Verschiebbares (Markierungen kleben am PDF-Text)? */
        val movable get() = strokes.isNotEmpty() || texts.isNotEmpty() || images.isNotEmpty()
        /** schnelles „ist ausgewählt?“ beim Zeichnen der Seite (sonst Striche × Auswahl) */
        val strokeSet: Set<Stroke> by lazy { java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Stroke, Boolean>()).apply { addAll(strokes) } }
    }
    internal var sel: Selection? = null
    // Ziehpunkte: Ecken skalieren um die Gegenecke (Anker), Enden von Linie/Pfeil einzeln verschieben
    internal var selAx = 0f; internal var selAy = 0f      // Anker (Seiten-Koordinaten)
    internal var selOx = 0f; internal var selOy = 0f      // gezogene Ecke beim Start
    internal var selK = 1f                               // Vorschau-Faktor
    /** Ziehpunkt an einer Seite: nur in die Breite (1) bzw. Höhe (2) strecken; 0 = Ecke (gleichmäßig). */
    internal var selAxis = 0
    internal var pendingHandle = -1
    internal var endIdx = 0; internal var endX = 0f; internal var endY = 0f
    internal var endX0 = 0f; internal var endY0 = 0f
    // Vorschau beim Ziehen eines Endes – Farbe/Werkzeug kommen vom gezogenen Strich (vorher Farbe 0 = unsichtbar)
    internal var endPreview = Stroke(Tool.PEN, 0)
    /** Achsen beim Ziehen: Ursprung + vier Enden (ox, oy, l, r, t, b). */
    internal var axG = FloatArray(6)
    /** Zuschneiden: welche Kante (0 links, 1 oben, 2 rechts, 3 unten) und Vorschau. */
    internal var cropEdge = 0
    internal var cropPreview: ImageItem? = null
    /** Vorlagen-Hintergrund eingefügter Seiten (eigene PDF), null solange noch nicht gerendert. */
    var templateLoader: ((String) -> Bitmap?)? = null
    internal var dragRawX = 0f
    internal var dragRawY = 0f
    internal val screenLoc = IntArray(2)
    internal var selDx = 0f
    internal var selDy = 0f

    internal var panning = false
    /** Blättern: fortlaufend, seitenweise senkrecht oder waagerecht (siehe PageTurn.kt); [turnPage] = Seite beim Wischbeginn. */
    internal var pageTurn = TURN_SCROLL
    internal var turnPage = -1
    internal var turnDx = 0f
    internal var turnDy = 0f
    /** Blättern: Wischen begann hineingezoomt; Lage (tx bzw. ty) beim Wischbeginn. */
    internal var turnZoomed = false
    /** Blättern: Ziel einer noch laufenden Umblätter-Animation (-1 = keine) – wird sie abgebrochen, gilt das Ziel trotzdem. */
    internal var turnPending = -1
    internal var turnPos0 = 0f
    /** Blättern: die gezeigte Seite (erste ihrer Reihe); nur sie wird gezeichnet, die Ansicht bleibt auf ihr. */
    internal var turnHome = 0
    internal var lastFx = 0f
    internal var lastFy = 0f
    internal var lastSpan = 0f
    internal var velocity: VelocityTracker? = null
    internal val scroller = OverScroller(context)
    internal var lastReportedPage = -1

    internal val minScale get() = (width * 0.25f / maxOrigW).coerceAtMost(fitScale())
    internal val maxScale get() = fitScale() * 8f

    // =====================================================================
    // Dokument & Layout
    // =====================================================================

    fun setDocument(r: PageRenderer, d: DocState, page: Int) {
        // laufende Geste und Auswahl des alten Dokuments beenden (Listener erfährt es)
        mainHandler.removeCallbacks(straighten); mainHandler.removeCallbacks(longPress); stopEdgeScroll()
        if (frontActive) overlay?.cancelStroke()
        resetInk(); panning = false; rulerDrag = false
        // laufendes Umblättern des alten Dokuments: nicht auf dem neuen zu Ende führen
        animate().cancel(); translationX = 0f; translationY = 0f; turnPage = -1; turnPending = -1
        // Leinwand: gewachsener Platz gehört zum Dokument (wird beim ersten Wachsen aus seinen Rändern übernommen)
        canvasMax.fill(0f)
        clearSelection()
        clearSearchHighlight()
        // Lernmodus gilt je Dokument: im neu geladenen nicht schon Markierungen verdecken
        hideMarks = false; hideMarkColor = 0; marksOpen.clear()
        renderer = r
        doc = d
        docGen++
        startPage = page
        initialized = false
        pictures.clear(); fresh.clear(); freshNodes.clear(); tiles.clear(); charCache.clear(); charLoading.clear(); charWaiters.clear()
        visRefs = null
        relayout()
        startPage = page.coerceIn(0, max(0, sizes.size - 1))
        if (width > 0) initView()
        invalidate()
    }

    /** Seiten-ID an Anzeige-Position. */
    fun pid(i: Int) = refs[i].id

    internal fun srcSize(src: Int): SizeF = renderer?.sizes?.getOrNull(src) ?: SizeF(595f, 842f)

    internal fun displaySize(r: PageRef): SizeF {
        if (r.blank) return SizeF(r.w, r.h)
        val s = srcSize(r.src)
        return if (r.rot == 90 || r.rot == 270) SizeF(s.height, s.width) else s
    }

    internal fun pageW(i: Int) = sizes[i].width + (doc?.peek(pid(i))?.marginPt ?: 0f)
    internal fun mL(i: Int) = doc?.peek(pid(i))?.marginL ?: 0f
    internal fun mT(i: Int) = doc?.peek(pid(i))?.marginT ?: 0f
    internal fun mB(i: Int) = doc?.peek(pid(i))?.marginB ?: 0f
    /** Ganze Fläche einer Seite inkl. aller Ränder, in Seiten-Koordinaten (Original oben links = 0,0). */
    fun ext(i: Int, out: RectF = RectF()): RectF = out.apply { set(-mL(i), -mT(i), pageW(i), sizes[i].height + mB(i)) }
    /** Papier für Ränder/eingefügte Seiten. */
    var defaultPaper = Paper.DEFAULT
        set(v) { field = v; pictures.clear(); invalidate() }
    /** Papier für neue Ränder und Seiten: das des Hefts, sonst das Standard-Papier. */
    val basePaper: Paper get() = doc?.paper?.copy(template = null) ?: defaultPaper
    internal fun marginPaper(i: Int) = doc?.peek(pid(i))?.paper ?: basePaper
    internal fun marginPaper(i: Int, side: Int) = doc?.peek(pid(i))?.sidePaper(side, basePaper) ?: basePaper

    internal fun relayout() {
        val d = doc ?: return
        refs = ArrayList(d.layout)
        sizes = Array(refs.size) { displaySize(refs[it]) }
        maxOrigW = sizes.maxOfOrNull { it.width } ?: 1f
        val gap = GAP_PT
        tops = FloatArray(sizes.size)
        starts = FloatArray(sizes.size)
        lefts = FloatArray(sizes.size)
        // Originale bleiben in Spalten; linke Ränder ragen in den Platz davor
        val maxL = sizes.indices.maxOfOrNull { mL(it) } ?: 0f
        // ein neuer linker Rand schiebt die Spalte nach rechts: Ansicht mitnehmen, die Seiten bleiben, wo sie waren
        if (initialized) { tx -= (maxL - layoutL) * scale; ruler.cx += maxL - layoutL }  // das Lineal bleibt mit der Seite stehen
        layoutL = maxL
        val cols = columns.coerceIn(1, 3)
        val off = if (coverAlone && cols > 1) 1 else 0
        // nebeneinander wie in Word: Seiten fast aneinander, oben/unten normaler Abstand
        val colGap = if (cols > 1) COL_GAP_PT else gap
        var slotW = 1f
        for (i in sizes.indices) slotW = max(slotW, (maxOrigW - sizes[i].width) / 2 + pageW(i))
        slotW += maxL
        var y = gap
        var i = 0
        var firstRow = true
        while (i < sizes.size) {
            val startCol = if (firstRow) off else 0
            val end = min(sizes.size, i + cols - startCol)
            var rowH = 0f
            for (k in i until end) {
                val col = startCol + (k - i)
                starts[k] = y
                tops[k] = y + mT(k)
                lefts[k] = gap + col * (slotW + colGap) + maxL + (maxOrigW - sizes[k].width) / 2
                rowH = max(rowH, mT(k) + sizes[k].height + mB(k))
            }
            y += rowH + gap
            i = end; firstRow = false
        }
        contentW = 2 * gap + cols * slotW + (cols - 1) * colGap
        contentH = y
    }

    internal fun fitScale() = if (width == 0) 1f else width / (columns * maxOrigW + 2 * GAP_PT + (columns - 1) * (if (columns > 1) COL_GAP_PT else GAP_PT))

    internal fun initView() {
        if (sizes.isEmpty()) return
        // Startseite inkl. Rand ganz zeigen
        if (columns > 1) {
            // mehrere Seiten nebeneinander: alle Spalten ganz in die Breite
            scale = (width / contentW).coerceIn(minScale, maxScale)
            tx = (width - contentW * scale) / 2
        } else {
            scale = (width / (pageW(startPage) + mL(startPage) + 2 * GAP_PT)).coerceAtMost(fitScale() * 1.5f)
            // Startseite (samt ihren Rändern) mittig; ist sie breiter als der Bildschirm, links anlegen
            val pw = (pageW(startPage) + mL(startPage)) * scale
            tx = (if (pw + 2 * GAP_PT * scale <= width) (width - pw) / 2 else GAP_PT * scale) - (lefts[startPage] - mL(startPage)) * scale
        }
        ty = if (contentH * scale <= height) (height - contentH * scale) / 2 else -(starts[startPage] - GAP_PT) * scale
        if (doc?.canvas == true) {
            // Leinwand (schon weit gewachsen): nicht alles winzig, sondern die Ausgangsseite bildschirmbreit in die Mitte
            scale = fitScale()
            tx = width / 2f - (lefts[0] + sizes[0].width / 2) * scale
            ty = height / 2f - (tops[0] + sizes[0].height / 2) * scale
        }
        initialized = true
        clamp()
        lastReportedPage = -1
        reportPage()
        // seitenweise blättern: gleich die ganze Startseite
        if (pagedOn()) showWholePage(startPage)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (sizes.isEmpty()) return
        if (!initialized) { initView(); return }
        // aus/auf Größe 0 (Fenster ein- und ausgeblendet): w / oldw ergäbe Unsinn oder Null – Zoom behalten
        if (oldw <= 0 || oldh <= 0 || w <= 0 || h <= 0) {
            if (w > 0 && h > 0) { scale = scale.coerceIn(minScale, maxScale); tiles.clear(); scheduleSettle() }
            return
        }
        // die Tastatur des Textfelds geht auf oder zu: die Seite bleibt stehen (beim Tippen rückt [revealDraft] sie zurecht)
        if (w == oldw && draftH > 0) {
            if (draft == null) { if (h >= draftH) draftH = 0; clamp() }
            tiles.clear(); scheduleSettle(); return
        }
        draftH = 0
        // Blättern: war die ganze Seite zu sehen, bleibt sie das (z. B. beim Drehen)
        if (pagedOn() && scale <= wholeScale(turnHome, oldw, oldh) * 1.08f) { tiles.clear(); showWholePage(turnHome); return }
        val (p, off) = anchorAt(oldh / 2f)
        val midX = (oldw / 2f - tx) / scale
        scale *= w.toFloat() / max(oldw, 1)
        scale = scale.coerceIn(minScale, maxScale)
        tx = w / 2f - midX * scale
        restoreAnchor(p, off, h / 2f)
        tiles.clear()
        scheduleSettle()
    }

    internal fun anchorAt(sy: Float): Pair<Int, Float> {
        val wy = (sy - ty) / scale
        val p = pageAtY(wy).coerceAtLeast(0)
        return p to (wy - tops[p])
    }

    internal fun restoreAnchor(p: Int, off: Float, sy: Float) {
        if (tops.isEmpty()) return
        val pp = p.coerceIn(0, tops.size - 1)
        ty = sy - (tops[pp] + off) * scale
        clamp()
    }

    val pageCount get() = sizes.size
    fun hasInk(i: Int) = doc?.peek(pid(i))?.hasContent == true
    fun pageRef(i: Int) = refs[i]

    fun currentPage(): Int = if (sizes.isEmpty()) 0 else if (pagedOn()) homeRow() else pageAtY((height / 2f - ty) / scale).coerceAtLeast(0)

    internal fun pageAtY(wy: Float): Int {
        if (starts.isEmpty()) return -1
        var lo = 0; var hi = starts.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (starts[mid] <= wy) lo = mid else hi = mid - 1
        }
        // nebeneinanderstehende Seiten haben denselben Start: die erste der Reihe
        while (lo > 0 && starts[lo - 1] == starts[lo]) lo--
        return lo
    }

    /** Seite in der Reihe auf Höhe [sy], die dem Bildschirmpunkt seitlich am nächsten liegt (auch daneben). */
    internal fun pageNear(sx: Float, sy: Float): Int {
        // Blättern: nur die gezeigte Reihe ist da
        val p = if (pagedOn() && starts.isNotEmpty()) homeRow() else pageAtY((sy - ty) / scale)
        if (p < 0) return -1
        val wx = (sx - tx) / scale
        var best = p; var bestD = Float.MAX_VALUE
        var q = p
        while (q < starts.size && starts[q] == starts[p]) {
            val e = ext(q, tmpRect)
            val l = lefts[q] + e.left; val r = lefts[q] + e.right
            val d = if (wx < l) l - wx else if (wx > r) wx - r else 0f
            if (d < bestD) { bestD = d; best = q }
            q++
        }
        return best
    }

    /** Seiten nebeneinander anzeigen (1–3) – die aktuelle Seite bleibt im Bild. */
    fun setPageLayout(cols: Int, cover: Boolean) {
        val c = cols.coerceIn(1, 3)
        if (c == columns && cover == coverAlone) return
        columns = c; coverAlone = cover
        if (!initialized || sizes.isEmpty()) return
        scroller.forceFinished(true)
        startPage = currentPage()
        relayout(); initView()
        tiles.clear(); pictures.clear()
        scheduleSettle(); invalidate()
        listener?.onScrolled()
    }

    /** Seite unter Bildschirmpunkt, -1 wenn daneben. */
    internal fun pageAtScreen(sx: Float, sy: Float): Int {
        val wx = (sx - tx) / scale
        val wy = (sy - ty) / scale
        val p = pageNear(sx, sy)
        if (p < 0) return -1
        val ly = wy - tops[p]
        val lx = wx - lefts[p]
        if (!ext(p, tmpRect).contains(lx, ly)) return -1
        return p
    }

    internal fun localX(sx: Float, p: Int) = (sx - tx) / scale - lefts[p]
    internal fun localY(sy: Float, p: Int) = (sy - ty) / scale - tops[p]
    internal fun screenX(lx: Float, p: Int) = (lx + lefts[p]) * scale + tx
    internal fun screenY(ly: Float, p: Int) = (ly + tops[p]) * scale + ty

    /**
     * Das Papier lässt sich frei in alle Richtungen schieben (auch wenn es ganz auf den Bildschirm passt), damit man
     * jede Stelle dorthin holen kann, wo man schreiben will. Die halbe Breite/Höhe (von Inhalt oder Bildschirm) bleibt sichtbar.
     */
    internal fun clamp() {
        if (pagedOn() && starts.isNotEmpty()) { clampHome(); return }
        val cw = contentW * scale
        val keepX = min(cw, width.toFloat()) / 2
        tx = tx.coerceIn(keepX - cw, width - keepX)
        val ch = contentH * scale
        val keepY = min(ch, height.toFloat()) / 2
        val pad = 24 * density
        // Heft, das am Ende weiterwächst: unten bündig – dort zieht man die nächste Seite heran
        val lo = if (canAppend()) min(height - ch - pad - extraBottom, pad) else keepY - ch - extraBottom
        ty = ty.coerceIn(min(lo, height - keepY), homeH() - keepY)
    }

    internal fun reportPage() {
        val p = currentPage()
        if (p != lastReportedPage) {
            lastReportedPage = p
            // erst wenn das Blättern kurz ruht: beim schnellen Durchscrollen nichts lesen
            mainHandler.removeCallbacks(prefetchRun); mainHandler.postDelayed(prefetchRun, 350)
            listener?.onPageChanged(p, sizes.size)
        }
    }

    private val prefetchRun = Runnable { prefetchText() }

    /** Seitentext der aktuellen Seite und ihrer Nachbarn vorab lesen – dann geht Markieren ohne Warten. */
    private fun prefetchText() {
        val pf = textPrefetch ?: return
        if (!initialized) return
        val p = currentPage(); val srcs = LinkedHashSet<Int>()
        for (q in intArrayOf(p, p + 1, p - 1)) refs.getOrNull(q)?.let { if (!it.blank && it.src !in charCache) srcs.add(it.src) }
        val gen = docGen
        pf(srcs) { src, b ->
            if (gen == docGen) {
                charCache[src] = b; charLoading.remove(src)
                charWaiters.remove(src)?.toList()?.forEach { it() }
                if (tsPage >= 0) tsRecompute()
            }
        }
    }

    /** Sichtbarer Teil von Seite [i] (samt Rand) in Seiten-Koordinaten. */
    fun visiblePageRect(i: Int): RectF? {
        if (i !in sizes.indices || width == 0) return null
        return RectF(-tx / scale - lefts[i], -ty / scale - tops[i], (width - tx) / scale - lefts[i], (height - ty) / scale - tops[i])
    }

    /** Leinwand: ist das Geschriebene ganz aus dem Bild? (Leere Leinwand: nein.) */
    fun canvasContentOffscreen(): Boolean {
        val d = doc ?: return false
        val c = d.layout.firstOrNull()?.let { d.peek(it.id)?.contentBounds() } ?: return false
        val vis = visiblePageRect(0) ?: return false
        return !RectF.intersects(vis, c)
    }

    /** Leinwand: alles Geschriebene ins Bild holen (passend gezoomt, mittig). */
    fun showCanvasContent() {
        val d = doc ?: return
        showCanvasRect(d.layout.firstOrNull()?.let { d.peek(it.id)?.contentBounds() } ?: return)
    }

    /** Aus einer anderen App übernommen: kurz aufleuchten lassen (Seiten-Index → Flächen in Seiten-Koordinaten). */
    private var flashRects: Map<Int, List<RectF>> = emptyMap()
    private var flashT0 = 0L
    private val flashPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun flash(rects: Map<Int, List<RectF>>) { flashRects = rects; flashT0 = android.os.SystemClock.uptimeMillis(); invalidate() }

    private fun drawFlash(c: Canvas, rs: List<RectF>) {
        val t = (android.os.SystemClock.uptimeMillis() - flashT0) / 3500f
        if (t >= 1f) { flashRects = emptyMap(); return }
        // ruhig stehen, am Ende ausblenden
        val a = if (t < 0.7f) 1f else (1f - t) / 0.3f
        val pad = 4f
        flashPaint.style = Paint.Style.FILL
        flashPaint.color = (Ui.ACCENT and 0xFFFFFF) or ((0x38 * a).toInt() shl 24)
        for (r in rs) c.drawRoundRect(r.left - pad, r.top - pad, r.right + pad, r.bottom + pad, 4f, 4f, flashPaint)
        flashPaint.style = Paint.Style.STROKE
        flashPaint.strokeWidth = 2f / scale * density
        flashPaint.color = (Ui.ACCENT and 0xFFFFFF) or ((0xDD * a).toInt() shl 24)
        for (r in rs) c.drawRoundRect(r.left - pad, r.top - pad, r.right + pad, r.bottom + pad, 4f, 4f, flashPaint)
        postInvalidateOnAnimation()
    }

    private var groupsKey = 0L
    private var groupsCache: List<RectF> = emptyList()

    /** Leinwand: getrennte Stellen mit Inhalt (für die Pfeile). Zwischengespeichert, solange Inhalt und Lage gleich bleiben. */
    fun canvasGroups(fresh: Boolean = false): List<RectF> {
        val d = doc ?: return emptyList()
        val p = d.layout.firstOrNull()?.let { d.peek(it.id) } ?: return emptyList()
        var k = System.identityHashCode(p).toLong() * 31 + p.strokes.size * 7919L + p.texts.size * 104729L + p.images.size * 1299709L + p.highlights.size
        // Lage mit in den Schlüssel: Verschieben/Skalieren/Umsortieren ändert die Anzahl nicht, wohl aber die Stellen
        fun mix(v: Float) { k = k * 31 + java.lang.Float.floatToIntBits(v) }
        for (s in p.strokes) { mix(s.minX); mix(s.minY); mix(s.maxX); mix(s.maxY) }
        for (t in p.texts) { val b = t.bounds(); mix(b.left); mix(b.top); mix(b.right); mix(b.bottom) }
        for (im in p.images) { mix(im.x); mix(im.y); mix(im.w); mix(im.h) }
        if (fresh || k != groupsKey) { groupsCache = p.contentGroups(); groupsKey = k }
        return groupsCache
    }

    /** Leinwand: zur nächsten ([dir] = 1) bzw. vorigen Stelle mit Inhalt; ist keine im Bild, zur nächstgelegenen. */
    fun canvasStep(dir: Int) {
        val g = canvasGroups(fresh = true)
        val vis = visiblePageRect(0) ?: return
        if (g.isEmpty()) return
        fun overlap(r: RectF) = RectF().let { if (it.setIntersect(r, vis)) it.width() * it.height() else 0f }
        val cur = g.indices.maxByOrNull { overlap(g[it]) }?.takeIf { overlap(g[it]) > 0f }
        val target = if (cur != null) (cur + dir + g.size) % g.size
            else g.indices.minByOrNull { kotlin.math.hypot(g[it].centerX() - vis.centerX(), g[it].centerY() - vis.centerY()) }!!
        showCanvasRect(g[target])
    }

    /** Leinwand: Bereich [c] (Seiten-Koordinaten) ins Bild holen, passend gezoomt, mittig. */
    private fun showCanvasRect(c: RectF) {
        if (!initialized || width == 0 || sizes.isEmpty()) return
        scroller.forceFinished(true)
        val pad = 24f
        val s = minOf(width / (c.width() + 2 * pad), height / (c.height() + 2 * pad)).coerceIn(minScale, maxScale)
        scale = minOf(s, maxOf(fitScale(), minScale))   // nicht stärker vergrößern als beim Öffnen
        tx = width / 2f - (lefts[0] + c.centerX()) * scale
        ty = height / 2f - (tops[0] + c.centerY()) * scale
        zoomT = android.os.SystemClock.uptimeMillis()
        scheduleSettle(); invalidate()
        listener?.onScrolled()
    }

    /** Um die Bildmitte zoomen (wie ein Pinch-Schritt). */
    fun zoomBy(f: Float) {
        if (!initialized) return
        val cx = width / 2f; val cy = height / 2f
        val wx = (cx - tx) / scale; val wy = (cy - ty) / scale
        scale = (scale * f).coerceIn(minScale, maxScale)
        tx = cx - wx * scale; ty = cy - wy * scale
        clamp()
        zoomT = android.os.SystemClock.uptimeMillis()
        scheduleSettle(); invalidate()
    }

    /** Aktuelle Seite wieder ganz in die Breite einpassen (wie beim Öffnen). */
    fun fitWidth() {
        if (!initialized || sizes.isEmpty()) return
        scroller.forceFinished(true)
        startPage = currentPage()
        initView()
        zoomT = android.os.SystemClock.uptimeMillis()
        scheduleSettle(); invalidate()
        listener?.onScrolled()
    }

    /** Ein Stück weiter (Tastatur): [dy] Bildschirm-Pixel nach unten. */
    fun scrollStep(dy: Float) {
        if (sizes.isEmpty()) return
        // Blättern: Pfeiltasten blättern um (hineingezoomt schieben sie innerhalb der Seite)
        if (turnActive()) { goToPage(rowFrom(homeRow(), if (dy > 0) 1 else -1)); return }
        ty -= dy
        clamp(); reportPage(); scheduleSettle(); invalidate()
        listener?.onScrolled()
    }

    /** Erste Seite der nächsten ([dir] > 0) bzw. vorigen Reihe – bei 2–3 Spalten stehen mehrere Seiten auf einer Höhe. */
    fun rowStep(dir: Int): Int {
        val p = currentPage()
        if (p !in starts.indices) return p + dir
        var q = p
        if (dir > 0) {
            while (q < starts.size && starts[q] == starts[p]) q++
            return if (q >= starts.size) p else q   // letzte Reihe: bleiben, nicht ans Ende der Reihe springen
        }
        if (q == 0) return 0
        q--
        while (q > 0 && starts[q - 1] == starts[q]) q--
        return q
    }

    fun goToPage(p: Int) {
        if (sizes.isEmpty()) return
        val idx = p.coerceIn(0, sizes.size - 1)
        if (pagedOn() && width > 0) { showWholePage(idx); return }
        val pageH = sizes[idx].height + mT(idx) + mB(idx)
        ty = if (pageH * scale < height - 2 * GAP_PT * scale) {
            height / 2f - (starts[idx] + pageH / 2f) * scale
        } else {
            -(starts[idx] - GAP_PT) * scale
        }
        clamp(); reportPage(); scheduleSettle(); invalidate()
    }

    fun clearSearchHighlight() {
        searchGen++
        if (searchPage >= 0 || searchRects.isNotEmpty() || searchFocus.isNotEmpty()) {
            searchPage = -1
            searchRects = FloatArray(0)
            searchFocus = FloatArray(0)
            invalidate()
        }
    }

    fun showSearchRects(page: Int, allRects: FloatArray, focusRects: FloatArray, scrollToMatch: Boolean = true) {
        if (page !in sizes.indices) return
        searchPage = page
        searchRects = allRects
        searchFocus = focusRects
        if (scrollToMatch && focusRects.size >= 4) {
            var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
            var k = 0
            while (k + 3 < focusRects.size) {
                x0 = min(x0, focusRects[k]); y0 = min(y0, focusRects[k + 1])
                x1 = max(x1, focusRects[k + 2]); y1 = max(y1, focusRects[k + 3])
                k += 4
            }
            if (x0 <= x1) {
                val cy = (y0 + y1) / 2f
                val cx = (x0 + x1) / 2f
                if (pagedOn()) turnHome = rowStart(page)
                val wantY = height / 2f - (tops[page] + cy) * scale
                // nur scrollen, wenn der Treffer nicht schon gut sichtbar in der Mitte liegt, bzw. immer sauber zentrieren
                ty = wantY
                val sx0 = screenX(x0, page); val sx1 = screenX(x1, page)
                if (contentW * scale > width && (sx0 < 24 * density || sx1 > width - 24 * density)) {
                    tx = width / 2f - (lefts[page] + cx) * scale
                }
                clamp(); reportPage(); scheduleSettle()
            }
        }
        invalidate()
    }

    // ---- Drehung: Quelle (Originalseite) <-> Anzeige ----

    /** Zeichnet ab hier in Quell-Koordinaten (Originalseite) einer gedrehten Seite. */
    internal fun applyRot(c: Canvas, r: PageRef) {
        val s = srcSize(r.src)
        when (r.rot) {
            90 -> { c.translate(s.height, 0f); c.rotate(90f) }
            180 -> { c.translate(s.width, s.height); c.rotate(180f) }
            270 -> { c.translate(0f, s.width); c.rotate(270f) }
        }
    }

    /** Anzeige -> Quelle */
    internal fun toSrc(r: PageRef, dx: Float, dy: Float): Pair<Float, Float> {
        val s = srcSize(r.src)
        return when (r.rot) {
            90 -> dy to (s.height - dx)
            180 -> (s.width - dx) to (s.height - dy)
            270 -> (s.width - dy) to dx
            else -> dx to dy
        }
    }

    /** Quelle -> Anzeige */
    internal fun toDisp(r: PageRef, sx: Float, sy: Float): Pair<Float, Float> {
        val s = srcSize(r.src)
        return when (r.rot) {
            90 -> (s.height - sy) to sx
            180 -> (s.width - sx) to (s.height - sy)
            270 -> sy to (s.width - sx)
            else -> sx to sy
        }
    }

    // ---- Seiten bearbeiten ----

    /** Heft aus „Leeres Heft“ (merkt sich sein Papier). */
    val isNotebook: Boolean get() = doc?.paper != null
    val hasBlankPages: Boolean get() = refs.any { it.blank }
    /** Papier zum Vorbelegen von „Heft-Papier“: das des Hefts, sonst das der ersten eingefügten Seite. */
    val notebookPaper: Paper? get() = doc?.paper ?: refs.firstOrNull { it.blank }?.paper

    fun undo() { endGesture(); clearSelection(); applyEdit(history.undo(doc ?: return)) }
    fun redo() { endGesture(); clearSelection(); applyEdit(history.redo(doc ?: return)) }

    /** Läuft gerade ein Strich (Handballen trifft einen Knopf): erst sauber beenden, sonst gerät die Rückgängig-Folge durcheinander. */
    internal fun endGesture() { if (inkPointer != -1) cancelInk() }

    internal fun applyEdit(e: Edit?) {
        e ?: return
        e.pages.forEach { pictures.remove(it) }
        // Leinwand: Rückgängig nimmt Striche zurück, aber nie den schon gewachsenen Platz (der Rand wächst außerhalb der
        // Rückgängig-Liste, ein Schnappschuss von vorher hätte ihn sonst kleiner)
        val keepCanvas = doc?.canvas == true && sizes.isNotEmpty() && doc?.peek(pid(0))?.let { pg ->
            val m0 = floatArrayOf(pg.marginL, pg.marginT, pg.marginPt, pg.marginB)
            pg.marginL = max(pg.marginL, canvasMax[0]); pg.marginT = max(pg.marginT, canvasMax[1])
            pg.marginPt = max(pg.marginPt, canvasMax[2]); pg.marginB = max(pg.marginB, canvasMax[3])
            !m0.contentEquals(floatArrayOf(pg.marginL, pg.marginT, pg.marginPt, pg.marginB))
        } == true
        if (e.layout != null) layoutChangedKeep()
        else if (e.marginChanged || keepCanvas) {
            val (ap, off) = anchorAt(height / 2f)
            relayout(); restoreAnchor(ap, off, height / 2f)
        }
        listener?.onHistoryChanged(); listener?.onInkChanged()
        invalidate()
    }

    // ---- Auswahl ----

    /** Lädt ein Bild zum Zeichnen (Cache liegt in der Activity). */
    /** Bild zu einem Dateinamen: (Name, sofort nötig) – sonst null und später [imageArrived]. */
    var imageLoader: ((String, Boolean) -> android.graphics.Bitmap?)? = null
    /** Beim Ausschnitt/Vorschau: Bilder sofort laden statt Platzhalter. */
    internal var syncImages = false

    /** Ein im Hintergrund geladenes Bild ist da: dort, wo es liegt, neu zeichnen. */
    fun imageArrived(name: String) {
        val d = doc ?: return
        for (id in inkCells.keys) d.peek(id)?.images?.forEach { if (it.file == name) markInkDirty(id, it.bounds()) }
        for (id in pictures.keys.toList()) if (id !in inkCells) d.peek(id)?.images?.forEach { if (it.file == name) pictures.remove(id) }
        selNode?.node?.discardDisplayList(); selNode = null
        invalidate()
    }

    internal data class PatternKey(val paper: Paper, val l: Float, val t: Float, val r: Float, val b: Float, val scale: Float, val night: Boolean)
    internal val patternNodes = HashMap<PatternKey, android.graphics.RenderNode>()
    /** Stil für Marker-Tinte: mit gehaltener Stifttaste immer der freie Textmarker (nicht der Stil des gewählten Werkzeugs). */
    internal fun inkMarker() = if (buttonPrev != null) cfg.freeMarker else cfg.marker
    /** Leinwand: größte Ränder bisher (links, oben, rechts, unten) – wachsen nur. */
    internal val canvasMax = FloatArray(4)
    /** Der laufende Textmarker-Strich markiert Text (auf Text aufgesetzt). */
    internal var markerHilite = false

    /** Ziel für das nächste eingefügte Bild („Bild hier“: Seite und Stelle darauf), sonst mittig. */
    var imageAt: Pair<Int, android.graphics.PointF>? = null

    // ---- Lineal / Geodreieck ----

    val ruler = Ruler()
    internal var rulerDrag = false
    internal var rulerA = 0f
    internal var rulerFx = 0f
    internal var rulerFy = 0f
    /** Kante, an der der aktuelle Strich entlangläuft (-1 = frei). */
    internal var rulerEdge = -1
    internal val rulerFill = Paint(Paint.ANTI_ALIAS_FLAG)
    internal val rulerLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    internal val rulerText = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setRuler(k: Ruler.Kind) {
        ruler.kind = k
        if (k != Ruler.Kind.NONE && width > 0) {
            // in die Bildmitte legen
            ruler.cx = (width / 2f - tx) / scale; ruler.cy = (height / 2f - ty) / scale
        }
        invalidate()
    }

    // ---- „+“ an den Seiten: Ränder/Papier einstellen ----

    internal val chipBg = Paint(Paint.ANTI_ALIAS_FLAG)
    internal val chipFg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    var showMarginChips = true

    // =====================================================================
    // Zeichnen
    // =====================================================================

    override fun onDraw(canvas: Canvas) {
        val r = renderer ?: return
        val d = doc ?: return
        if (!initialized || sizes.isEmpty()) return
        accentPaints()
        // Striche, die bis jetzt fertig wurden, sind in diesem Bild enthalten: sobald es auf dem Schirm ist,
        // dürfen sie aus der schnellen Ebene verschwinden
        overlay?.let { ov -> val w = ov.waitingNow(); if (w.isNotEmpty()) viewTreeObserver.registerFrameCommitCallback { ov.markShown(w) } }

        val vis = visibleRange()
        val first = vis.first
        val last = vis.last
        // höchstens eine Seiten-Ebene pro Bild nur der Schärfe wegen neu rastern, den Rest in den nächsten Bildern
        cellBudget = CELL_BUDGET; rebuildLater = false; frameNo++

        val basePx = basePxPerPt()
        paperPaint.color = if (night) 0xFF1E1F22.toInt() else Color.WHITE
        bmpPaint.colorFilter = if (night) invertFilter else if (Ui.eink) einkFilterNow() else null
        val showGrid = true
        gridPaint.color = if (night) 0x22FFFFFF else 0x2E3D6FE0
        dashes()
        sepPaint.strokeWidth = 1f / scale
        sepPaint.pathEffect = sepDash

        canvas.save()
        canvas.translate(tx, ty)
        canvas.scale(scale, scale)
        // sichtbare Originalseiten: der Render-Thread überspringt Aufträge für weggescrollte Seiten (nur bei Änderung neu)
        if (first != visFirst || last != visLast || refs !== visRefs) {
            visFirst = first; visLast = last; visRefs = refs
            visibleSrc = (first..last).mapTo(HashSet()) { refs[it].src }
        }
        for (i in first..last) {
            val ref = refs[i]
            val ow = sizes[i].width
            val h = sizes[i].height
            val pw = pageW(i)
            canvas.save()
            canvas.translate(lefts[i], tops[i])
            val e = ext(i, extRect)

            val sh = 2f / scale
            val endless = d.canvas
            if (!endless) canvas.drawRect(e.left + sh, e.top + sh, e.right + sh, e.bottom + sh, shadowPaint)
            // Ränder: Papierfarbe + Muster des Rand-Papiers
            if (endless) {
                // Leinwand: Seite und Rand als ein Papier in einem Stück – sonst Nähte an der Seitenkante
                paperPaint.color = if (night) 0xFF1E1F22.toInt() else ref.paper.bgColor
                canvas.drawRect(e, paperPaint)
                // Muster nur um den sichtbaren Teil (auf ein grobes Raster gerundet, damit der Zwischenspeicher trifft) –
                // über die ganze, metergroße Leinwand wären das Millionen Punkte
                visiblePageRect(i)?.let { v ->
                    val g = CANVAS_PATTERN_CELL
                    val r = RectF(floor(v.left / g) * g, floor(v.top / g) * g, ceil(v.right / g) * g, ceil(v.bottom / g) * g)
                    if (r.intersect(e)) drawPatternCached(canvas, ref.paper, r)
                }
            } else {
            if (e.left < 0f || e.top < 0f || e.right > ow || e.bottom > h) drawMargins(canvas, i, e, ow, h, cached = true)
            paperPaint.color = if (night) 0xFF1E1F22.toInt() else if (ref.blank) ref.paper.bgColor else Color.WHITE
            canvas.drawRect(0f, 0f, ow, h, paperPaint)
            }

            if (endless) Unit else if (ref.blank) {
                tmpRect.set(0f, 0f, ow, h)
                ref.paper.template?.let { t -> templateLoader?.invoke(t)?.let { b -> canvas.drawBitmap(b, null, tmpRect, bmpPaint) } }
                drawPatternCached(canvas, ref.paper, tmpRect)
            } else {
                val base = r.base(ref.src)
                canvas.save()
                applyRot(canvas, ref)
                val ss = srcSize(ref.src)
                if (base != null) {
                    tmpRect.set(0f, 0f, ss.width, ss.height)
                    canvas.drawBitmap(base.bmp, null, tmpRect, bmpPaint)
                }
                if (base == null || base.pxPerPt < basePx * 0.95f) {
                    r.requestBase(ref.src, basePx, { it in visibleSrc }) { invalidate() }
                }
                tiles[i]?.let { t ->
                    if (t.page == ref.src && (base == null || t.pxPerPt > base.pxPerPt * 1.05f)) {
                        canvas.drawBitmap(t.bmp, null, t.rect, bmpPaint)
                    }
                }
                canvas.restore()
            }

            // Trennlinie zum Original (nur Bildschirm)
            if (!endless && (e.left < 0f || e.top < 0f || e.right > ow || e.bottom > h)) canvas.drawRect(0f, 0f, ow, h, sepPaint)

            canvas.clipRect(e)
            d.peek(ref.id)?.let { pg ->
                if (pg.hasContent) drawInk(canvas, i, pg)
            }
            if (mode == Mode.HILITE && inkPage == i && hiRects.isNotEmpty()) drawHiRects(canvas, hiRects, hiliteColor(), hiliteKind())
            if (searchPage == i) {
                if (searchRects.isNotEmpty()) drawSearchRects(canvas, searchRects, focus = false)
                if (searchFocus.isNotEmpty()) drawSearchRects(canvas, searchFocus, focus = true)
            }
            tsRects[i]?.let { drawTextSel(canvas, it) }
            flashRects[i]?.let { drawFlash(canvas, it) }
            val c = cur
            if (c != null && inkPage == i && !frontActive) drawStroke(canvas, liveStroke(c))
            if (mode == Mode.LASSO && inkPage == i && lassoN > 1) drawLasso(canvas)
            if (draftPage == i) draft?.let { drawDraft(canvas, it) }
            canvas.restore()
        }
        // Auswahl über allen Seiten, ohne Seiten-Clip: lässt sich so auf andere Seiten ziehen
        sel?.let { s ->
            if (s.page in refs.indices) { canvas.save(); canvas.translate(lefts[s.page], tops[s.page]); drawSelection(canvas, s); canvas.restore() }
        }
        drawRuler(canvas)
        canvas.restore()
        drawTextRubber(canvas)

        if (tsPage >= 0) drawTextSelHandles(canvas)
        if (mode == Mode.ERASE && !eraserX.isNaN()) {
            canvas.drawCircle(eraserX, eraserY, cfg.eraserDp * density, eraserPaint)
        }
        if (panning && pull > 0f) drawPull(canvas)
        // Display-Listen weggescrollter Seiten schon beim Scrollen freigeben (sonst erst nach dem Stillstand: Speicher beim Durchfliegen)
        run {
            val keepLo = max(0, first - 2); val keepHi = min(refs.size - 1, last + 2)
            if (pictures.size > keepHi - keepLo + 6) pictures.keys.retainAll { id -> (keepLo..keepHi).any { refs[it].id == id } }
        }
        if (rebuildLater) postInvalidateOnAnimation()
    }

    // Strichel-Muster hängen nur vom Zoom ab: einmal pro Zoomstufe anlegen, nicht pro Bild
    internal var visFirst = -1
    internal var visLast = -1
    internal var visRefs: List<PageRef>? = null
    internal var dashScale = 0f
    internal var sepDash: DashPathEffect? = null
    internal var selDash: DashPathEffect? = null
    internal var draftDash: DashPathEffect? = null
    internal val cropRect = RectF()

    internal val imgPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    internal val imgSrc = android.graphics.Rect()

    /** Zuschneide-Modus: statt der Ecken-Punkte Balken an den Kanten. */
    var cropping = false
        set(v) { field = v && singleImageSelected(); invalidate() }

    internal val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    internal val handleRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    // ---- Am Rand mitscrollen, während eine Auswahl gezogen wird ----
    internal var edgeV = 0f
    internal val edgeTick = object : Runnable {
        override fun run() {
            if (mode != Mode.MOVE_SEL || edgeV == 0f) return
            val before = ty
            ty += edgeV
            clamp()
            val d = ty - before
            if (d != 0f) {
                downY += d
                selDy = (lastSy - downY) / scale
                reportPage(); scheduleSettle(); invalidate()
            }
            mainHandler.postDelayed(this, 16)
        }
    }

    // Tinte je Seite als fertige Display-Liste (RenderNode): wird nur bei Änderungen neu aufgebaut. Vorher wurde
    // jedes Bild (auch beim Schieben/Schreiben) die ganze Seiten-Tinte neu abgespielt – bei vollen Seiten Zehntausende Linien.
    internal class InkNode(val src: Any, val node: android.graphics.RenderNode, val px: Float, val area: RectF, val count: Int = 0) {
        var seen = 0
        /**
         * Markierungen und Textmarker als eigene Ebene, abdunkelnd auf die Seite gelegt (wie bei Xodo: die Schrift
         * bleibt darüber lesbar). Innerhalb der Kachel-Ebene ginge das nicht – dort liegt nichts darunter.
         */
        var back: android.graphics.RenderNode? = null
        fun discard() { node.discardDisplayList(); back?.discardDisplayList() }
        /** Inhalt veraltet: beim nächsten Zeichnen neu aufnehmen – in dieselbe Ebene (spart neuen Grafikspeicher). */
        var dirty = false
    }
    /**
     * Tinte einer Seite in Kacheln ([CELL_PT] Punkte groß, am Seiten-Ursprung ausgerichtet): Änderungen bauen nur die
     * betroffenen Kacheln neu auf, und weit hineingezoomt gibt es nur die sichtbaren. [src] = Stand der Seite (pictures).
     */
    internal class InkCells(val src: Any) {
        val cells = HashMap<Int, InkNode>()
        var seen = 0
        fun discard() { cells.values.forEach { it.discard() }; cells.clear() }
    }
    internal val inkCells = HashMap<Int, InkCells>()
    /** Wie viele Kacheln pro Bild nur der Schärfe wegen (nach dem Zoomen) neu gerastert werden dürfen. */
    internal var cellBudget = 0
    /** Fertige Ebene der Auswahl beim Verschieben/Skalieren: sonst würde jeder Strich in jedem Bild neu gezeichnet. */
    internal var selNode: InkNode? = null
    /** Zähler der gezeichneten Bilder: eine Ebene, die im letzten Bild fehlte (Seite war weg), wird neu aufgebaut – sonst bleibt sie nach einem Seitensprung leer. */
    internal var frameNo = 0
    /** Ebene der frischen Striche je Seite (gleiche Lage/Auflösung wie die Seiten-Ebene). */
    internal val freshNodes = HashMap<Int, InkNode>()
    /** Zeitpunkt der letzten Zoom-Änderung: währenddessen werden Ebenen nur gestreckt, nicht neu gerastert. */
    internal var zoomT = 0L
    internal var rebuildLater = false
    internal val visArea = RectF()
    internal val cellRect = RectF()

    /** Gerade geschriebene Striche, die noch nicht in der Seiten-Ebene stecken (je Seite). */
    internal val fresh = HashMap<Int, ArrayList<Stroke>>()
    /** Aufgedeckte Abdeckbänder (nur für diese Sitzung: beim nächsten Öffnen ist wieder alles abgedeckt). */
    internal val tapeOpen: MutableSet<Stroke> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
    /** Lernmodus: Markierungen sind zugedeckt, bis man sie antippt ([marksOpen] = schon aufgedeckt). */
    internal var hideMarks = false
    /** Welche Markierfarbe verdeckt wird (0 = alle). */
    internal var hideMarkColor = 0
    internal val marksOpen: MutableSet<Highlight> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
    internal val mergeFresh = object : Runnable {
        override fun run() {
            if (fresh.isEmpty()) return
            // nicht mitten im Schreiben/Schieben neu aufbauen
            if (mode == Mode.DRAW || panning) { mainHandler.postDelayed(this, MERGE_MS); return }
            // nur die Kacheln unter den frischen Strichen neu aufbauen
            for ((id, list) in fresh) list.forEach { markInkDirty(id, RectF(it.minX, it.minY, it.maxX, it.maxY)) }
            invalidate()
        }
    }

    internal val unrecorded = HashSet<Int>()

    // =====================================================================
    // Eingabe
    // =====================================================================

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // nach Abhängen/Wiederanhängen (Seiten tauschen) frische Striche wie geplant einarbeiten
        if (fresh.isNotEmpty()) mainHandler.postDelayed(mergeFresh, MERGE_MS)
        predictor = runCatching { MotionEventPredictor.newInstance(this) }.getOrNull()
        display?.let { HuaweiInk.setRefreshRate(it.refreshRate) }
    }

    // ---- Handballen: Stift in der Nähe oder gerade abgehoben -> Finger tut nichts ----
    internal var penNear = false
    internal var penDown = false
    internal var penAwayT = 0L

    internal var hoverT = 0L
    internal var hoverX = 0f
    internal var hoverY = 0f
    // ---- Kurzes Tippen mit zwei oder drei Fingern (Befehl aus den Einstellungen) ----
    /** Ob auf dem Tippen mit zwei bzw. drei Fingern ein Befehl liegt. Ohne Befehl bleibt alles wie ohne diese Geste. */
    // Zwei Finger lösten zu oft aus Versehen aus (Zoomen, Handballen) – Tipp-Gesten gibt es mit drei und vier Fingern
    var tap3 = false
    var tap4 = false
    internal var mtOn = false
    internal var mtMax = 0
    internal var mtT = 0L
    /** Zeit, zu der der erste Finger des Mehrfinger-Tipps abhob (0 = noch keiner); Zoom-Maßstab beim Aufsetzen. */
    internal var mtUpT = 0L
    internal var mtScale = 1f
    internal val mtX = FloatArray(MT_IDS)
    internal val mtY = FloatArray(MT_IDS)

    override fun onHoverEvent(e: MotionEvent): Boolean {
        if (e.pointerCount > 0 && isPen(e, 0)) {
            when (e.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                    hoverT = e.eventTime; hoverX = e.x; hoverY = e.y
                    if (!penNear) {
                        penNear = true
                        // Stift kommt, während der Handballen schon liegt: dessen Schieben/Antippen/Menü abbrechen
                        if (panning && !fingerDraws) { panning = false; turnCancel(); tapMoved = true; mtOn = false; mainHandler.removeCallbacks(longPress) }
                    }
                }
                MotionEvent.ACTION_HOVER_EXIT -> { penNear = false; penAwayT = e.eventTime }
            }
            return true
        }
        return super.onHoverEvent(e)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (inputLocked) {
            // Stift-Zustand mitführen und beim Loslassen aufräumen: ein verschlucktes UP ließ „Stift unten“ stehen (Finger tat nichts mehr)
            trackPen(e)
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) resetDrags()
            return true
        }
        if (!initialized) return false
        trackPen(e)
        if (previewOnly) return previewTouch(e)
        if (inkPointer != -1 && mode == Mode.DRAW && cur != null) {
            if (HuaweiInk.available) HuaweiInk.record(e, inkPointer) else runCatching { predictor?.record(e) }
        }
        if (rulerDrag && e.actionMasked != MotionEvent.ACTION_DOWN) { rulerTouch(e); return true }
        if (tsDrag != 0 && e.actionMasked != MotionEvent.ACTION_DOWN) return tsTouch(e)
        if (draftDrag >= 0 && e.actionMasked != MotionEvent.ACTION_DOWN) return draftTouch(e)
        if (draftResizing && e.actionMasked != MotionEvent.ACTION_DOWN) {
            if (colDrag >= 0) colDragTouch(e) else if (rowDrag >= 0) rowDragTouch(e) else if (draftMove) draftMoveTouch(e) else draftWidthTouch(e)
            if (!draftResizing) draftFree.let { revealDraft(it.bottom, it.left, it.right) }
            return true
        }
        if (cellDrag && e.actionMasked != MotionEvent.ACTION_DOWN) return cellDragTouch(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                listener?.onActivated()
                scroller.forceFinished(true)
                velocity?.recycle(); velocity = VelocityTracker.obtain()
                mtOn = (tap3 || tap4) && mtDown(e, 0)
                mtMax = 1; mtT = e.eventTime; mtUpT = 0L; mtScale = scale
                val wx = (e.x - tx) / scale; val wy = (e.y - ty) / scale
                // Handballen: weder schieben noch antippen noch Menü – auch das Lineal nicht verschieben
                if (palm(e, 0)) { panning = false; tapMoved = true; mainHandler.removeCallbacks(longPress); return true }
                if (ruler.kind != Ruler.Kind.NONE && !isPen(e, 0) && !bigTouch(e, 0) && ruler.contains(wx, wy)) {
                    rulerDrag = true; rulerFx = wx; rulerFy = wy; return true
                }
                // Tabelle im Entwurf: Spaltengrenze (oder ihr Griff darüber) anfassen = Breite ziehen
                // Griff oben links am Entwurf: Feld/Tabelle verschieben
                if (e.pointerCount == 1 && draftWidthHit(e.x, e.y)) { draftWidth = true; return true }
                if (e.pointerCount == 1 && draftMoveHit(e.x, e.y)) {
                    draftMove = true; dmX = localX(e.x, draftPage); dmY = localY(e.y, draftPage); return true
                }
                if (e.pointerCount == 1) rowBorderAt(e.x, e.y).let { if (it >= 0) { rowDrag = it; invalidate(); return true } }
                if (e.pointerCount == 1) tableHandleAt(e.x, e.y).let { if (it >= 0) { listener?.onTableHandle(it, e.x, e.y); return true } }
                if (e.pointerCount == 1) colBorderAt(e.x, e.y).let { if (it >= 0) { colDrag = it; invalidate(); return true } }
                // im gerade getippten Text: Stift (oder Maus) zieht eine Auswahl auf
                if (draft != null && e.pointerCount == 1 && !isFinger(e, 0) && draftHit(e.x, e.y)) {
                    draftDrag = draftIndexAtScreen(e.x, e.y); listener?.onDraftCursor(draftDrag); return true
                }
                // ausgewählter PDF-Text: Griff anfassen; Stift/Schreiben hebt die Auswahl auf (Antippen erst beim Loslassen)
                if (tsPage >= 0) {
                    // Griffe auch mit dem Stift ziehbar (Länge einer Markierung / Auswahl ändern)
                    val h = tsHandleAt(e.x, e.y)
                    if (h != 0) { tsDrag = h; panning = false; invalidate(); return true }
                    if (isPen(e, 0) || wantsInk(e, 0)) clearTextSel()
                }
                // nur verschiebbare Auswahl: reine Markierungen kleben am Text – der Finger schiebt dann die Seite
                val grab = sel?.movable == true && e.pointerCount == 1 && (selHandle(e.x, e.y) >= 0 || selectionHit(e.x, e.y))
                if (wantsInk(e, 0) || grab) startInk(e, 0) else startPan(e)
                // Finger auf der Auswahl: lange halten = Menü statt Verschieben
                if (mode == Mode.MOVE_SEL && inkIsFinger) {
                    tapX = e.x; tapY = e.y; tapT = e.eventTime; tapMoved = false
                    mainHandler.removeCallbacks(longPress); mainHandler.postDelayed(longPress, LONG_PRESS_MS)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = e.actionIndex
                // mehrere Finger (Zoomen): kein langes Drücken, kein Antippen
                mainHandler.removeCallbacks(longPress)
                if (mtOn) {
                    val n = e.pointerCount
                    // echte Tipps: alle Finger fast gleichzeitig (Handballen legt sich meist später dazu)
                    mtOn = n <= (if (tap4) 4 else 3) && e.eventTime - mtT <= MT_GAP_MS && mtUpT == 0L && mtDown(e, idx)
                    if (mtOn) mtMax = n
                }
                when {
                    inkPointer != -1 && inkIsFinger && isFinger(e, idx) -> {
                        // zweiter Finger: war doch Zoomen/Schieben, angefangene Aktion verwerfen
                        cancelInk(); startPan(e)
                    }
                    inkPointer != -1 -> Unit // Handballen während der Stift schreibt: ignorieren
                    isPen(e, idx) && wantsInk(e, idx) -> { panning = false; turnCancel(); startInk(e, idx) }
                    panning -> resetPanAnchor(e, -1)
                }
                tapMoved = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (inkPointer != -1) {
                    if (mode == Mode.MOVE_SEL && inkIsFinger && !tapMoved) {
                        val i = e.findPointerIndex(inkPointer)
                        if (i >= 0 && hypot(e.getX(i) - tapX, e.getY(i) - tapY) > 10 * density) { tapMoved = true; mainHandler.removeCallbacks(longPress) }
                    }
                    moveInk(e)
                } else if (panning) {
                    if (hypot(e.x - tapX, e.y - tapY) > 10 * density || e.pointerCount > 1) { tapMoved = true; mainHandler.removeCallbacks(longPress) }
                    mtCheck(e)
                    velocity?.addMovement(e)
                    // mehrere Finger liegen noch still: könnte ein Tipp werden, noch nicht zoomen
                    if (!(mtOn && e.pointerCount > 1)) pan(e)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val id = e.getPointerId(e.actionIndex)
                // auch die Abhebe-Position zählt: ein kurzes Zoomen endet sonst als Tipp
                mtCheck(e)
                if (mtUpT == 0L) mtUpT = e.eventTime
                if (id == inkPointer) { moveInk(e); finishInk() }
                else if (panning) resetPanAnchor(e, e.actionIndex)
            }
            MotionEvent.ACTION_UP -> {
                // ausgewähltes Graph-Objekt nur kurz angetippt (nicht verschoben): im Graph-Werkzeug bearbeiten
                val gs = sel
                val gt = gs?.texts?.singleOrNull()?.takeIf { it.kind == TextKind.GRAPH && gs.strokes.isEmpty() && gs.images.isEmpty() }
                if (inkPointer != -1 && mode == Mode.MOVE_SEL && inkIsFinger && !tapMoved && gt != null && e.eventTime - tapT < 400) {
                    mainHandler.removeCallbacks(longPress)
                    cancelInk(); clearSelection(); listener?.onTextRequest(gs.page, gt.x, gt.y, gt)
                    velocity?.recycle(); velocity = null
                    return true
                }
                // UP trägt die letzte Position -> mitnehmen, sonst fehlt das Strichende
                if (inkPointer != -1) { moveInk(e); finishInk() }
                // kurz mit dem Finger angetippt (nicht geschoben): Objekt darunter auswählen bzw. Auswahl aufheben
                mainHandler.removeCallbacks(longPress)
                if (panning && !tapMoved && e.eventTime - tapT < 350 && (isFinger(e, 0) || panPen)) {
                    panning = false; turnCancel()
                    clearSearchHighlight()
                    if (hideMarks && toggleMarkAt(e.x, e.y)) { if (tsPage >= 0) clearTextSel() }
                    else if (tsPage >= 0) { if (tsEdit == null || !editHighlightAt(e.x, e.y)) clearTextSel() }
                    // im gerade getippten Text: Cursor setzen, doppelt = Wort auswählen
                    else if (draftTap(e.x, e.y)) Unit
                    // Abdeckband: antippen deckt auf bzw. wieder ab
                    else if (toggleMarkAt(e.x, e.y)) Unit
                    else if (toggleTapeAt(e.x, e.y)) Unit
                    // Link: hinspringen (lange drücken: ändern/entfernen)
                    else if (sel == null && linkTapAt(e.x, e.y)) Unit
                    // Kästchen in einer Liste: abhaken
                    else if (toggleBoxAt(e.x, e.y)) Unit
                    else if (tool == Tool.TEXT) textTapAt(pageAtScreen(e.x, e.y), e.x, e.y)
                    else {
                        val had = sel != null
                        // Markierung/Unterstreichung angetippt: Griffe zum Verlängern/Kürzen, Leiste mit Löschen
                        if (!tapSelect(e.x, e.y) && editHighlightAt(e.x, e.y)) Unit
                        else if (tool == Tool.NONE && !had && sel == null) listener?.onBlankTap()
                    }
                }
                mtCheck(e)
                panPen = false
                // Finger heben fast gleichzeitig ab, und gezoomt wurde nicht
                val together = mtUpT == 0L || e.eventTime - mtUpT <= MT_GAP_MS
                val taps = if (mtOn && panning && together && abs(scale - mtScale) < 0.001f * mtScale) mtMax else 0
                mtOn = false
                if (taps == 3 && tap3 || taps == 4 && tap4) {
                    // kein Schwung, kein Blättern: nur der Befehl
                    panning = false; turnCancel()
                    if (pull > 0f) { pull = 0f; invalidate() }
                    listener?.onFingerTap(taps)
                }
                if (panning) {
                    val more = pull >= PULL_DP * density
                    velocity?.let { v ->
                        v.addMovement(e)
                        v.computeCurrentVelocity(1000)
                        // Schwung nach unten/oben bleibt gerade
                        val vx = if (!panFreeX || abs(v.yVelocity) > 3 * abs(v.xVelocity)) 0f else v.xVelocity
                        // seitenweise blättern: statt Schwung zur nächsten/vorigen Seite springen
                        if (!more && !turnEnd(v.xVelocity, v.yVelocity)) fling(vx, v.yVelocity)
                    } ?: turnEnd(0f, 0f)
                    panning = false
                    if (pull > 0f) { pull = 0f; invalidate() }
                    if (more) appendPage()
                }
                velocity?.recycle(); velocity = null
                scheduleSettle()
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelInk(); panning = false; turnCancel(); mtOn = false
                velocity?.recycle(); velocity = null
            }
        }
        return true
    }

    // ---- Schieben / Zoomen mit Fingern ----

    internal var tapX = 0f
    internal var tapY = 0f
    internal var tapT = 0L
    internal var tapMoved = false

    internal val longPress = Runnable {
        if (tapMoved) return@Runnable
        if (mode == Mode.MOVE_SEL && inkIsFinger) {
            // Finger lange auf der Auswahl: nicht verschieben, sondern Menü (Lage zurück, kein Rückgängig-Schritt)
            val s = sel
            stopEdgeScroll(); selDx = 0f; selDy = 0f
            listener?.onSelectionDrag(DRAG_OFF, DRAG_OFF, false)
            resetInk()
            tapMoved = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            listener?.onLongPress(tapX, tapY, pageAtScreen(tapX, tapY).takeIf { it >= 0 } ?: s?.page ?: -1, true)
            return@Runnable
        }
        if (!panning) return@Runnable
        // Stift schwebt schon wieder über dem Papier: das ist der Handballen
        if (!fingerDraws && !panPen && penActive(SystemClock.uptimeMillis())) return@Runnable
        clearSearchHighlight()
        // Finger lange im gerade getippten Text: ab hier zieht er eine Auswahl auf (kurz ziehen bleibt Schieben)
        if (draft != null && draftHit(tapX, tapY)) {
            panning = false; turnCancel(); tapMoved = true
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            // Tabelle: Menü der Zelle (einfügen, verschieben, löschen); sonst Auswahl aufziehen
            // Tabelle: Zelle markieren, weiter ziehen = mehrere Zellen
            if (draft?.kind == TextKind.TABLE) { cellDrag = true; listener?.onDraftCells(draftIndexAtScreen(tapX, tapY), 0, tapX, tapY); return@Runnable }
            draftDrag = draftIndexAtScreen(tapX, tapY); listener?.onDraftCursor(draftDrag)
            return@Runnable
        }
        // Finger lange gehalten: Schieben abbrechen, Objekt darunter auswählen, Menü zeigen
        panning = false; turnCancel(); tapMoved = true
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        // auf einem Link: Menü (öffnen, Ziel ändern, entfernen)
        linkAt(tapX, tapY)?.let { (lp, l) -> listener?.onLinkMenu(lp, l); return@Runnable }
        val hit = tapSelect(tapX, tapY, open = false)
        // auf einer Markierung: diese bearbeiten (Länge, Art, Löschen)
        if (!hit && editHighlightAt(tapX, tapY)) return@Runnable
        // auf PDF-Text: Wort auswählen (wie Xodo); sonst das Menü
        if (!hit && selectWordAt(tapX, tapY)) return@Runnable
        listener?.onLongPress(tapX, tapY, pageAtScreen(tapX, tapY), hit)
    }

    /** Am Heftende weiter nach oben geschoben (px): ab [PULL_DP] kommt beim Loslassen eine neue Seite. */
    internal var pull = 0f
    internal val pullPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    internal val pullText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    internal val pullRect = RectF()

    internal var panFreeX = false
    internal var panLockY = false
    internal var panPen = false
    internal var panAccX = 0f
    internal var panAccY = 0f

    internal var fx = 0f
    internal var fy = 0f
    internal var span = 0f

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            tx = scroller.currX.toFloat()
            ty = scroller.currY.toFloat()
            clamp(); reportPage()
            listener?.onScrolled()
            postInvalidateOnAnimation()
            if (scroller.isFinished) scheduleSettle()
        }
    }

    // =====================================================================
    // Text live tippen: Entwurf wird direkt auf dem Papier gezeichnet
    // =====================================================================

    internal var draftPage = -1
    /** Fürs Tippen verschiebt [revealDraft] die Seite; [draftTx], [draftTy]: wo sie vorher stand, [draftEndX], [draftEnd]: wo das zuletzt endete. */
    internal var draftTx = 0f
    internal var draftTy = 0f
    internal var draftEndX = 0f
    internal var draftEnd = 0f
    /** Höhe der Ansicht ohne die Tastatur des Textfelds (0 = sie ist nicht offen). */
    internal var draftH = 0
    /** Gleich nach dem Tippen geht die Tastatur erst noch zu: die Seite darf schon so tief stehen wie davor. */
    internal fun homeH() = if (draft == null) max(height, draftH) else height
    /** Bleibt die Ansicht nach dem Tippen niedriger (Fenster verkleinert, Tastatur für ein anderes Feld), gilt das ab jetzt. */
    internal val draftDone = Runnable { if (draft == null && draftH > 0) { draftH = 0; clamp(); invalidate() } }
    /** Cursor im Entwurf (Zeichen-Index, -1 = am Ende). */
    internal var draftCursor = -1
    /** Anfang der Auswahl im Entwurf (-1 = keine, nur Cursor). */
    internal var draftSelFrom = -1
    /** Auswahl im Entwurf wird gezogen: fester Anfang (Zeichen-Index), -1 = nein */
    internal var draftDrag = -1
    internal var draftTapT = 0L
    /** Spaltengrenze einer Tabelle im Entwurf wird gezogen: Spalte links davon, -1 = nein */
    internal var colDrag = -1
    /** Zeilengrenze wird gezogen: Zeile darüber, -1 = nein */
    internal var rowDrag = -1
    /** Entwurf wird am Griff verschoben (letzte Lage in Seiten-Einheiten) */
    internal var draftMove = false
    internal var draftWidth = false
    /** Lage oder Größe des Entwurfs wird gerade gezogen */
    internal val draftResizing get() = colDrag >= 0 || rowDrag >= 0 || draftMove || draftWidth
    /** freier Bereich aus dem letzten [revealDraft] */
    internal val draftFree = Rect()
    internal var dmX = 0f
    internal var dmY = 0f
    /** Zellen der Tabelle im Entwurf werden aufgezogen */
    internal var cellDrag = false
    /** markierte Zellen (Zeile, Spalte von – bis) zum Zeichnen, null = keine */
    var cellSel: IntArray? = null
    internal var draftTapIdx = -1
    internal var draft: TextBox? = null
    /** Vorhandener Text, der gerade bearbeitet wird (solange ausgeblendet). */
    internal var draftHides: TextBox? = null
    internal var caretOn = true
    /** Zusätzlicher Scrollweg unten, solange Tastatur + Eingabeleiste die Seite verdecken. */
    internal var extraBottom = 0f
    internal val blink = object : Runnable {
        override fun run() { caretOn = !caretOn; invalidate(); if (draft != null) mainHandler.postDelayed(this, 530) }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        // nach dem Wechsel in eine andere App kann Android den Grafikspeicher der Kacheln geräumt haben – dann fehlte
        // Tinte/Markierung, bis zufällig neu aufgebaut wurde (z. B. beim Zoomen): alles Sichtbare neu aufnehmen
        if (visibility == VISIBLE) {
            inkCells.values.forEach { ic -> ic.cells.values.forEach { it.dirty = true } }
            freshNodes.values.forEach { it.discard() }; freshNodes.clear()
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        // alles Ausstehende dieser Ansicht verwerfen (langes Drücken, Randscrollen, Vorab-Lesen …) – sonst liefe es
        // für ein schon geschlossenes Fenster weiter
        mainHandler.removeCallbacksAndMessages(null)
        velocity?.recycle(); velocity = null
    }

    companion object {
        const val GAP_PT = 10f
        const val COL_GAP_PT = 3f
        /** 90 mm in pt */
        const val MM90 = 90f * MM
        /** Karo 5 mm */
        const val GRID_PT = 5f * MM
        /** Linienseite: 8 mm Zeilenabstand, erste Zeile 25 mm vom oberen Rand */
        const val LINE_PT = 8f * MM
        const val LINE_TOP = 25f * MM
        const val MARKER_ALPHA = 110
        const val MAX_BASE_PX = 1800f
        const val MAX_TILE_SCALE = 12f
        const val CODE_BG = 0xFFF1F3F4.toInt()
        const val CODE_BORDER = 0xFFC4C7CC.toInt()
        internal const val STRAIGHTEN_MS = 550L
        internal const val DWELL_PX = 6f
        internal const val SNAP_RAD = 0.07f
        internal const val REDRAW_SEGS = 8
        internal const val LONG_PRESS_MS = 500L
        /** Mehrfinger-Tipp: längstens so lange vom ersten Aufsetzen bis zum letzten Abheben. */
        internal const val MT_MS = 350L
        /** Mehrfinger-Tipp: größte Auflage einer Fingerkuppe (dp) und größter Abstand der Finger (dp). */
        internal const val MT_FINGER_DP = 45f
        internal const val MT_SPREAD_DP = 420f
        /** Höchstabstand zwischen den Fingern eines Mehrfinger-Tipps beim Aufsetzen und beim Abheben. */
        internal const val MT_GAP_MS = 150L
        internal const val MT_IDS = 4
        /** Nach Stift-Abheben/-Wegschweben so lange keine Finger-Gesten (Handballen). */
        internal const val PALM_MS = 400L
        /** So weit über das Heftende hinaus schieben, bis eine neue Seite kommt. */
        internal const val PULL_DP = 72f
        /** Schreibpause, nach der neue Striche in die Seiten-Ebene eingearbeitet werden. */
        internal const val MERGE_MS = 2500L
        /** Größte Kante der Tinten-Ebene als GPU-Bild; darüber (stark gezoomt) nur als Display-Liste. */
        internal const val LAYER_MAX = 4096f
        /** Kachelgröße der Tinten-Ebenen (pt) und Rand gegen Nähte (Pixel). */
        internal const val CELL_PT = 256f
        internal const val CELL_PAD_PX = 3f
        internal const val CELL_BUDGET = 4
        /** So weit kann Tinte über die Mittellinie hinausreichen (halbe Markerbreite + Rand). */
        internal const val INK_REACH = 10f
        /** Größere Auflagefläche (dp) = Handballen. */
        internal const val PALM_DP = 140f
        /** Trefferradius der Ziehpunkte (dp). */
        internal const val HANDLE_DP = 22f
        /** Auswahl wird beim Skalieren nicht kleiner (dp auf dem Schirm). */
        internal const val MIN_SEL_DP = 8f
        /** Position weit außerhalb: beendet nur die Ablage-Anzeige beim Ziehen, legt nichts ab. */
        internal const val DRAG_OFF = -1e6f
    }
}
