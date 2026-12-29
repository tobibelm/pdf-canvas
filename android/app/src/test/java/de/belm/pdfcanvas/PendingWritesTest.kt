package de.belm.pdfcanvas

import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Abgebrochenes Überschreiben einer PDF: beim nächsten Start nachholen – aber nie über fremde Änderungen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PendingWritesTest {
    private val sha = "b".repeat(64)
    private val ctx get() = RuntimeEnvironment.getApplication()

    private fun pdf(name: String, pages: Int): File {
        PDFBoxResourceLoader.init(ctx)
        return File(ctx.cacheDir, name).also { f -> PDDocument().use { d -> repeat(pages) { d.addPage(PDPage()) }; d.save(f) } }
    }

    /** Stand nach einem Abbruch: Kopie abgelegt, Merker gesetzt, Ziel danach so wie [after]. */
    private fun interrupted(target: File, neu: File, after: ByteArray) {
        val before = PendingWrites.stamp(ctx.contentResolver, Uri.fromFile(target))
        PendingWrites.begin(ctx, sha, Uri.fromFile(target), neu, before)
        PendingWrites.failed(sha)
        target.writeBytes(after)
    }

    @Test fun halfWrittenTargetIsCompletedOnNextStart() {
        val target = pdf("Ziel.pdf", 1)
        val neu = pdf("neu.pdf", 3)
        interrupted(target, neu, neu.readBytes().copyOf(200))
        PendingWrites.recover(ctx)
        assertArrayEquals(neu.readBytes(), target.readBytes())
        assertFalse(PendingWrites.unfinished(ctx, sha))
        assertFalse(PendingWrites.pdf(ctx, sha).exists())
    }

    /** Skript mit [kb] KB Inhalt; gleiche [seed] = gleiche Bytes am Anfang (so gleichen sich zwei Speicherstände derselben PDF). */
    private fun big(name: String, kb: Int, seed: Int, pages: Int = 2): File {
        PDFBoxResourceLoader.init(ctx)
        return File(ctx.cacheDir, name).also { f -> PDDocument().use { d ->
            repeat(pages) { p ->
                val noise = StringBuilder(); val r = java.util.Random(seed + p.toLong())
                while (noise.length < kb * 1024 / pages) noise.append(r.nextInt(600)).append(' ').append(r.nextInt(800)).append(" l\n")
                val s = com.tom_roush.pdfbox.pdmodel.common.PDStream(d); s.createOutputStream().use { it.write(noise.toString().toByteArray()) }
                d.addPage(PDPage().apply { setContents(s) })
            }
            d.save(f)
        } }
    }

    /** Kurz vor dem Ende abgebrochen: die Datei lässt sich vielleicht noch öffnen, ist aber halb alt, halb neu – sie wird fertig geschrieben. */
    @Test fun almostFinishedWriteIsCompletedToo() {
        val short = big("alt-kurz.pdf", 90, 1).readBytes(); val long = big("alt-lang.pdf", 260, 1).readBytes(); val neu = big("neu4.pdf", 200, 5); val n = neu.readBytes()
        fun half(old: ByteArray, k: Int) = n.copyOf(k) + (if (k < old.size) old.copyOfRange(k, old.size) else ByteArray(0))
        val wrong = ArrayList<String>()
        for ((what, old) in listOf("wächst" to short, "schrumpft" to long)) for (k in listOf(20_000, old.size - 60_000, old.size - 30_000, old.size - 400, n.size - 40_000, n.size - 700, n.size - 20, n.size)) {
            if (k !in 1..n.size) continue
            val target = File(ctx.cacheDir, "Ziel4.pdf").apply { writeBytes(old) }
            interrupted(target, neu, half(old, k)); PendingWrites.recover(ctx)
            if (!n.contentEquals(target.readBytes())) wrong += "$what bei $k von ${n.size} (alt ${old.size})"
        }
        assertTrue(wrong.joinToString("; "), wrong.isEmpty())
    }

    @Test fun targetSavedElsewhereMeanwhileIsLeftAlone() {
        val target = pdf("Ziel2.pdf", 1)
        val neu = pdf("neu2.pdf", 3)
        val vomPc = pdf("pc.pdf", 2).readBytes()
        interrupted(target, neu, vomPc)
        PendingWrites.recover(ctx)
        assertArrayEquals(vomPc, target.readBytes())
        assertFalse(PendingWrites.unfinished(ctx, sha))
    }

    @Test fun unreadableTargetKeepsTheFinishedCopy() {
        // Anbieter gerade nicht erreichbar: die fertige Kopie darf nicht weggeworfen werden
        val target = pdf("Weg.pdf", 1)
        val neu = pdf("neu3.pdf", 3)
        interrupted(target, neu, neu.readBytes().copyOf(200))
        target.delete()
        PendingWrites.recover(ctx)
        assertTrue(PendingWrites.unfinished(ctx, sha))
        assertTrue(PendingWrites.pdf(ctx, sha).exists())
    }

    @Test fun longerOldFileIsCutToTheNewLength() {
        val target = File(ctx.cacheDir, "Lang.pdf").apply { writeBytes(ByteArray(300_000) { 7 }) }
        val tmp = File(ctx.cacheDir, "kurz.pdf").apply { writeBytes(ByteArray(1000) { 1 }) }
        PendingWrites.write(ctx.contentResolver, Uri.fromFile(target), tmp)
        assertArrayEquals(tmp.readBytes(), target.readBytes())
    }
}
