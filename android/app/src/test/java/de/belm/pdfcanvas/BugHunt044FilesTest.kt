package de.belm.pdfcanvas

import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Ordner-Anbieter wie Androids Dateiverwaltung (Kennung = Pfad unter [root]). Schlichter ContentProvider: Robolectric fragt nur auf die alte Art. */
class TestDocs : ContentProvider() {
    companion object {
        const val AUTH = "test.docs"; lateinit var root: File
        val tree: Uri = DocumentsContract.buildTreeDocumentUri(AUTH, "r:")
        /** Diesen Anbieter für den Ordner [dir] anmelden. */
        fun install(ctx: Context, dir: File) {
            root = dir
            val info = ProviderInfo().apply {
                authority = AUTH; name = TestDocs::class.java.name; packageName = ctx.packageName; exported = true; grantUriPermissions = true
                readPermission = android.Manifest.permission.MANAGE_DOCUMENTS; writePermission = readPermission
            }
            Robolectric.buildContentProvider(TestDocs::class.java).create(info)
            shadowOf(ctx.packageManager).apply { addOrUpdateProvider(info); addIntentFilterForProvider(ComponentName(info.packageName, info.name), IntentFilter(DocumentsContract.PROVIDER_INTERFACE)) }
        }
        /** Adresse von [f] im verknüpften Ordner. */
        fun uri(f: File): Uri = Folders.docUri(tree, "r:" + f.relativeTo(root).path.replace('\\', '/'))
    }
    private fun f(u: Uri) = File(root, DocumentsContract.getDocumentId(u).removePrefix("r:"))
    private fun id(f: File) = "r:" + f.relativeTo(root).path.replace('\\', '/')
    override fun onCreate() = true
    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? {
        val d = f(u); if (!d.exists()) return null
        return MatrixCursor(p!!).apply { for (x in if (u.lastPathSegment == "children") d.listFiles()!!.toList() else listOf(d)) addRow(p.map { c ->
            when (c) {
                Document.COLUMN_DOCUMENT_ID -> id(x)
                Document.COLUMN_DISPLAY_NAME -> x.name
                Document.COLUMN_MIME_TYPE -> if (x.isDirectory) Document.MIME_TYPE_DIR else "application/pdf"
                Document.COLUMN_SIZE -> x.length()
                Document.COLUMN_LAST_MODIFIED -> x.lastModified()
                else -> null
            }
        }) }
    }
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        @Suppress("DEPRECATION") val u = extras!!.getParcelable<Uri>("uri")!!; val d = f(u); val name = extras.getString(Document.COLUMN_DISPLAY_NAME)
        val n = when (method) {
            "android:createDocument" -> File(d, name!!).also { check(it.createNewFile()) }
            "android:renameDocument" -> File(d.parentFile, name!!).also { check(d.renameTo(it)) }
            "android:deleteDocument" -> { d.deleteRecursively(); return Bundle() }
            else -> throw UnsupportedOperationException(method)
        }
        return Bundle().apply { putParcelable("uri", if (DocumentsContract.isTreeUri(u)) DocumentsContract.buildDocumentUriUsingTree(u, id(n)) else DocumentsContract.buildDocumentUri(AUTH, id(n))) }
    }
    override fun openFile(u: Uri, mode: String): ParcelFileDescriptor {
        // so meldet Android eine fehlende Datei in einem verknüpften Ordner (ExternalStorageProvider.isChildDocument)
        if (DocumentsContract.isTreeUri(u) && !f(u).exists()) throw IllegalArgumentException("Failed to determine if ${DocumentsContract.getDocumentId(u)} is child of r:: java.io.FileNotFoundException: Missing file")
        return ParcelFileDescriptor.open(f(u), ParcelFileDescriptor.parseMode(mode).let { if (mode == "w") it or ParcelFileDescriptor.MODE_TRUNCATE else it })
    }
    override fun getType(u: Uri) = "application/pdf"
    override fun insert(u: Uri, v: ContentValues?) = null
    override fun delete(u: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}

/** Funde der Bugsuche nach 0.43.0 in Bibliothek, Dateien und Abgleich – jeder Test schlägt ohne seinen Fix fehl. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BugHunt044FilesTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val prefs get() = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
    private val tree = TestDocs.tree
    private lateinit var dir: File
    private lateinit var store: Store

    @Before fun setUp() {
        PDFBoxResourceLoader.init(ctx); Fonts.init(ctx)
        dir = File(ctx.cacheDir, "docs").apply { deleteRecursively(); mkdirs() }; TestDocs.install(ctx, dir)
        store = Store(ctx)
    }

    private fun single(id: String) = DocumentsContract.buildDocumentUri(TestDocs.AUTH, "r:$id")
    private fun inTree(id: String) = Folders.docUri(tree, "r:$id")

    /** Skript mit Notizen in der App; [dirty]: seit dem letzten Speichern weitergeschrieben. */
    private fun entry(uri: String, export: String?, dirty: Boolean): Store.Recent {
        val sha = store.importFile(File(ctx.cacheDir, "org.pdf").also { Sample.pdf(it) })
        store.saveInk(Sample.notes(sha), sha); store.touchRecent(uri, "Skript.pdf", sha, export)
        prefs.edit().putBoolean("pdfDirty_$sha", dirty).commit()
        return store.recent(sha)!!
    }
    private fun strokesIn(f: File, sha: String): Int {
        val e = PdfExporter.readEmbedded(ctx, f, ctx.cacheDir, null) { false }
        return if (e.source != sha) -1 else DocState.fromJson(JSONObject(e.notes ?: return 0), 3).page(0).strokes.size
    }

    /** „In Ordner kopieren“: in der Kopie fehlten die Notizen, sobald die gespeicherte PDF nicht in einem verknüpften Ordner lag oder älter war. */
    @Test fun copyCarriesTheNotes() {
        Folders.add(ctx, tree)
        // gespeichert über „Speichern unter“ (Freigabe nur für diese Datei): genau diese Fassung
        File(dir, "Einzeln").mkdirs(); val saved = File(dir, "Einzeln/Skript annotiert.pdf").apply { writeText("gespeicherte Fassung") }
        var r = entry("content://fremd/Skript.pdf", single("Einzeln/Skript annotiert.pdf").toString(), dirty = false)
        File(dir, "A").mkdirs(); EntryFiles.toFolder(ctx, store, r, tree, "r:A", move = false)
        assertArrayEquals(saved.readBytes(), File(dir, "A/Skript.pdf").readBytes())
        assertEquals("Speicherort bleibt", r.exportUri, store.recent(r.sha)!!.exportUri)
        // danach weitergeschrieben: die gespeicherte Fassung ist alt
        prefs.edit().putBoolean("pdfDirty_${r.sha}", true).commit()
        File(dir, "B").mkdirs(); EntryFiles.toFolder(ctx, store, r, tree, "r:B", move = false)
        val want = store.loadInk(r.sha, 3).page(0).strokes.size
        assertTrue(want > 5); assertEquals(want, strokesIn(File(dir, "B/Skript.pdf"), r.sha))
        // noch nie gespeichert: die Kopie wird der Speicherort und trägt die Notizen schon
        r = entry("local:Skript.pdf", null, dirty = true)
        File(dir, "C").mkdirs(); EntryFiles.toFolder(ctx, store, r, tree, "r:C", move = false)
        assertEquals(want, strokesIn(File(dir, "C/Skript.pdf"), r.sha))
        assertEquals(inTree("C/Skript.pdf").toString(), store.recent(r.sha)!!.exportUri)
        // ohne Notizen: das Original, Byte für Byte
        File(ctx.filesDir, "ink/${r.sha}.json").delete(); store.touchRecent("local:Skript.pdf", "Skript.pdf", r.sha, null)
        File(dir, "D").mkdirs(); EntryFiles.toFolder(ctx, store, store.recent(r.sha)!!, tree, "r:D", move = false)
        assertArrayEquals(store.pdfFile(r.sha).readBytes(), File(dir, "D/Skript.pdf").readBytes())
        assertTrue("Zwischendateien aufgeräumt", ctx.cacheDir.listFiles()!!.none { it.name.startsWith("kopie") })
    }

    /** Eigenes Heft verschieben: die gespeicherte Datei blieb am alten Ort liegen, am neuen lag ein leeres. */
    @Test fun moveTakesTheSavedFile() {
        Folders.add(ctx, tree); File(dir, "Alt").mkdirs(); File(dir, "Neu").mkdirs()
        File(dir, "Alt/Skript.pdf").writeText("gespeicherte Fassung")
        val r = entry("local:Skript.pdf", inTree("Alt/Skript.pdf").toString(), dirty = false)
        EntryFiles.toFolder(ctx, store, r, tree, "r:Neu", move = true)
        assertEquals("gespeicherte Fassung", File(dir, "Neu/Skript.pdf").readText())
        assertFalse(File(dir, "Alt/Skript.pdf").exists())
        assertEquals(inTree("Neu/Skript.pdf").toString(), store.recent(r.sha)!!.exportUri)
        // in den Ordner, in dem sie schon liegt: melden statt „Skript (1).pdf“
        assertThrows(IllegalStateException::class.java) { EntryFiles.toFolder(ctx, store, store.recent(r.sha)!!, tree, "r:Neu", move = true) }
        assertEquals(listOf("Skript.pdf"), File(dir, "Neu").list()!!.toList())
    }

    /** Neuere Notizen als in der gespeicherten PDF bzw. auf dem Server: beim Entfernen kam keine Warnung. */
    @Test fun removingWarnsAboutNewerNotes() {
        val r = entry("content://x/a.pdf", "content://x/a annotiert.pdf", dirty = false)
        assertFalse(store.newerHere(r)); assertFalse(store.notesOnlyHere(r))
        prefs.edit().putBoolean("pdfDirty_${r.sha}", true).commit(); assertTrue(store.newerHere(r))
        val saved = store.inkSavedAt(r.sha); assertTrue(saved > 0)
        Nextcloud.setLink(ctx, r.sha, Nextcloud.Link("/Uni/a.pdf", Nextcloud.Mode.COPY, "p", "i", saved)); assertFalse("alles oben", store.newerHere(r))
        Nextcloud.setLink(ctx, r.sha, Nextcloud.Link("/Uni/a.pdf", Nextcloud.Mode.COPY, "p", "i", saved - 1)); assertTrue(store.newerHere(r))
    }

    /** Datei umbenannt: die Freigabe galt nur für die alte Adresse – nach dem nächsten Neustart ließ sich nicht mehr speichern. */
    @Test fun renamedFileStaysWritable() {
        File(dir, "a.pdf").writeText("x"); val cr = ctx.contentResolver
        cr.takePersistableUriPermission(single("a.pdf"), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val nu = Folders.rename(ctx, single("a.pdf"), "b.pdf")
        assertEquals(single("b.pdf"), nu)
        assertTrue(cr.persistedUriPermissions.any { it.uri == nu && it.isWritePermission })
        assertTrue(cr.persistedUriPermissions.none { it.uri == single("a.pdf") })
    }

    /** Gelöschter Ordner oder entfernte Karte sah aus wie ein leerer Ordner. */
    @Test fun unreachableFolderIsNotEmpty() {
        File(dir, "leer").mkdirs()
        assertEquals(0, Folders.children(ctx, tree, "r:leer").size)
        assertThrows(IllegalStateException::class.java) { Folders.children(ctx, tree, "r:weg") }
    }

    /** Verknüpften Unterordner umbenannt oder gelöscht: die Einträge zeigten weiter auf die alte Stelle und hießen „gespeichert“. */
    @Test fun entriesFollowTheirFolder() {
        val old = inTree("Mathe").toString()
        val r = entry(inTree("Mathe/a.pdf").toString(), inTree("Mathe/a annotiert.pdf").toString(), dirty = false)
        store.movedFolder(old, inTree("Analysis").toString(), "%2F")
        store.recent(r.sha)!!.let { assertEquals(inTree("Analysis/a.pdf").toString(), it.uri); assertEquals(inTree("Analysis/a annotiert.pdf").toString(), it.exportUri) }
        store.movedFolder(inTree("Ana").toString(), null, "%2F"); assertEquals("anderer Ordner", inTree("Analysis/a annotiert.pdf").toString(), store.recent(r.sha)!!.exportUri)
        store.movedFolder(inTree("Analysis").toString(), null, "%2F")
        // kein „Original überschreiben“ mehr anbieten: das Dokument gibt es nur noch in der App
        store.recent(r.sha)!!.let { assertEquals("local:${it.name}", it.uri); assertEquals(null, it.exportUri) }
        assertTrue("jetzt nur noch hier", store.notesOnlyHere(store.recent(r.sha)!!))
    }

    /** Original in der App gelöscht (Datei, WebDAV): Beim Entfernen des Eintrags warnte sie nicht, und die letzte Kopie war ohne Papierkorb weg. */
    @Test fun lastCopyOfADeletedOriginalIsKept() {
        for ((uri, delete) in listOf<Pair<String, (String) -> Unit>>(inTree("a.pdf").toString() to { store.moved(it, null) },
            Nextcloud.recentUri("k1", "/Uni/b.pdf") to { Nextcloud.deleted(ctx, "/Uni/b.pdf", "k1") }, Nextcloud.recentUri("k1", "/Bio/c.pdf") to { Nextcloud.deleted(ctx, "/Bio", "k1") })) {
            val sha = store.importFile(File(ctx.cacheDir, "org.pdf").also { Sample.pdf(it); it.appendText("%$uri") })
            store.touchRecent(uri, "x.pdf", sha); delete(uri)
            assertTrue(uri, store.notesOnlyHere(store.recent(sha)!!))
            store.forget(sha); assertTrue("$uri im Papierkorb", store.trashed().any { it.sha == sha && it.pdf != null })
        }
    }

    /** Zieldatei im verknüpften Ordner gelöscht oder umbenannt: statt „nicht erreichbar – Speichern unter“ kam eine technische englische Meldung. */
    @Test fun missingFileInALinkedFolderIsRecognised() {
        val tmp = File(ctx.cacheDir, "neu.pdf").apply { writeText("x") }
        assertThrows(TargetLost::class.java) { PendingWrites.write(ctx.contentResolver, inTree("weg.pdf"), tmp) }
        assertEquals("Datei nicht gefunden oder kein Zugriff", assertThrows(Exception::class.java) { ctx.contentResolver.openInputStream(inTree("weg.pdf")) }.deutsch())
    }

    /** Durchsichtiges PNG (Logo, Screenshot-Ausschnitt): der Hintergrund wurde schwarz. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun transparentPictureGetsWhitePaper() {
        val png = File(ctx.cacheDir, "logo.png")
        val b = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888); for (x in 10 until 20) for (y in 10 until 20) b.setPixel(x, y, Color.RED)
        png.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val out = ImageIn.decode(ctx, Uri.fromFile(png), 1000)
        assertEquals(Integer.toHexString(Color.WHITE), Integer.toHexString(out.getPixel(2, 2)))
        assertEquals(Integer.toHexString(Color.RED), Integer.toHexString(out.getPixel(15, 15)))
    }

    /** „Übung 1.pdf“ gibt es in jedem Fach: ohne Netz öffnete sich das gleichnamige andere Dokument. */
    @Test fun offlineFallbackIsTheSameFile() {
        val a = Robolectric.buildActivity(EditorActivity::class.java).get().also { it.store = store }
        val r = entry("content://x/Skript.pdf", null, dirty = false); val size = store.pdfFile(r.sha).length()
        assertTrue(a.sizeFits(r, size)); assertFalse(a.sizeFits(r, size + 1)); assertTrue("Größe unbekannt", a.sizeFits(r, -1))
        prefs.edit().putString("exStamp_${r.sha}", "${size + 1}:77").commit(); assertTrue("gespeicherte Fassung", a.sizeFits(r, size + 1))
    }

    /** Passwort am Server geändert: jedes wartende Skript meldete sich neu an – nach vielen Fehlversuchen sperrt der Server das Konto. */
    @Test fun refusedLoginIsNotRepeatedForEveryDocument() {
        var code = 401; val asked = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val srv = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) { while (true) { try { srv.accept().use { s ->
            val i = s.getInputStream(); val head = StringBuilder(); while (!head.endsWith("\r\n\r\n")) head.append(i.read().also { check(it >= 0) }.toChar())
            Regex("(?i)content-length: (\\d+)").find(head)?.let { i.readNBytes(it.groupValues[1].toInt()) }
            Regex("([a-f])\\1{63}").find(head)?.let { asked.add(it.value.take(1)) }
            s.getOutputStream().write("HTTP/1.1 $code x\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        } } catch (e: java.net.SocketException) { if (srv.isClosed) break } catch (e: IllegalStateException) { } } }
        try {
            // angemeldet (den Schlüsselspeicher gibt es hier nicht, darum der schon entschlüsselte Zugang)
            val url = "http://127.0.0.1:${srv.localPort}"; val c = Nextcloud.Config(url, "u", "p", "/", raw = true)
            ctx.getSharedPreferences("nextcloud", Context.MODE_PRIVATE).edit().putString("url", url).putString("user", "u").putString("pass", "x").putString("folder", "/").putBoolean("raw", true).commit()
            @Suppress("UNCHECKED_CAST") (Nextcloud::class.java.getDeclaredField("known").apply { isAccessible = true }.get(Nextcloud) as MutableMap<String, Pair<String, Nextcloud.Config>>)[""] = "$url|u|x|/|true" to c
            for (k in "ab") k.toString().repeat(64).let { File(ctx.filesDir, "ink").apply { mkdirs() }.resolve("$it.json").writeText("""{"saved":5}"""); Nextcloud.setLink(ctx, it, Nextcloud.Link("/$k.pdf")) }
            assertEquals(0, OfflineSync.pushPending(ctx)); assertEquals("abgelehnt: nur ein Versuch", 1, asked.size)
            asked.clear(); code = 500; assertEquals(0, OfflineSync.pushPending(ctx)); assertEquals("anderer Fehler: jedes für sich", 2, asked.size)
        } finally { srv.close() }
    }
}
