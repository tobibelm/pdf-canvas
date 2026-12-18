package de.belm.pdfcanvas.desktop

import java.awt.Container
import java.awt.Dimension
import java.awt.FlowLayout

/** FlowLayout, das bei schmalem Fenster in eine zweite Zeile umbricht und dafür auch die Höhe meldet. */
class WrapLayout(align: Int, hgap: Int, vgap: Int) : FlowLayout(align, hgap, vgap) {
    override fun preferredLayoutSize(target: Container) = size(target, true)
    override fun minimumLayoutSize(target: Container) = size(target, false).also { it.width -= hgap + 1 }

    private fun size(target: Container, preferred: Boolean): Dimension = synchronized(target.treeLock) {
        val avail = (target.parent?.width ?: target.width).takeIf { it > 0 } ?: Int.MAX_VALUE
        val ins = target.insets
        val maxW = avail - ins.left - ins.right - hgap * 2
        var w = 0; var h = 0; var rowW = 0; var rowH = 0
        for (c in target.components) {
            if (!c.isVisible) continue
            val d = if (preferred) c.preferredSize else c.minimumSize
            if (rowW + d.width > maxW && rowW > 0) { w = maxOf(w, rowW); h += rowH + vgap; rowW = 0; rowH = 0 }
            rowW += d.width + hgap; rowH = maxOf(rowH, d.height)
        }
        w = maxOf(w, rowW); h += rowH
        Dimension(w + ins.left + ins.right + hgap * 2, h + ins.top + ins.bottom + vgap * 2)
    }
}
