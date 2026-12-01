package de.belm.pdfcanvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Mehrere Seiten gemeinsam verschieben ([moveGroup]). */
class MoveGroupTest {
    private fun list() = mutableListOf("1", "2", "3", "4", "5", "6", "7", "8")

    @Test fun nachHintenVerstreut() {
        val l = list()
        // Seiten 2, 4, 5 hinter Seite 7
        val at = moveGroup(l, listOf(1, 3, 4), 6)
        assertEquals(listOf("1", "3", "6", "7", "2", "4", "5", "8"), l)
        assertEquals(4, at)
    }

    @Test fun nachVorne() {
        val l = list()
        // Seiten 6 und 8 vor Seite 2
        moveGroup(l, listOf(7, 5), 1)
        assertEquals(listOf("1", "6", "8", "2", "3", "4", "5", "7"), l)
    }

    @Test fun einzelneSeiteWieBisher() {
        val l = list(); moveGroup(l, listOf(2), 5)
        val m = list(); m.add(5, m.removeAt(2))
        assertEquals(m, l)
    }

    @Test fun zielInDerAuswahl() {
        assertNull(moveGroup(list(), listOf(1, 2), 2))
    }
}
