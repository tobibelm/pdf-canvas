package android.graphics

/** Nachbau von android.graphics.RectF für die mitbenutzten App-Dateien (gleiches Verhalten, nur was gebraucht wird). */
class RectF(@JvmField var left: Float = 0f, @JvmField var top: Float = 0f, @JvmField var right: Float = 0f, @JvmField var bottom: Float = 0f) {
    constructor(r: RectF) : this(r.left, r.top, r.right, r.bottom)

    fun set(l: Float, t: Float, r: Float, b: Float) { left = l; top = t; right = r; bottom = b }
    fun set(r: RectF) = set(r.left, r.top, r.right, r.bottom)
    fun setEmpty() = set(0f, 0f, 0f, 0f)
    fun width() = right - left
    fun height() = bottom - top
    fun centerX() = (left + right) * 0.5f
    fun centerY() = (top + bottom) * 0.5f
    val isEmpty: Boolean get() = left >= right || top >= bottom
    fun contains(x: Float, y: Float) = left < right && top < bottom && x >= left && x < right && y >= top && y < bottom
    fun contains(r: RectF) = left < right && top < bottom && left <= r.left && top <= r.top && right >= r.right && bottom >= r.bottom
    fun intersects(l: Float, t: Float, r: Float, b: Float) = left < r && l < right && top < b && t < bottom
    fun offset(dx: Float, dy: Float) { left += dx; right += dx; top += dy; bottom += dy }
    fun inset(dx: Float, dy: Float) { left += dx; top += dy; right -= dx; bottom -= dy }

    fun intersect(l: Float, t: Float, r: Float, b: Float): Boolean {
        if (left < r && l < right && top < b && t < bottom) {
            if (left < l) left = l; if (top < t) top = t; if (right > r) right = r; if (bottom > b) bottom = b
            return true
        }
        return false
    }
    fun intersect(r: RectF) = intersect(r.left, r.top, r.right, r.bottom)

    fun union(l: Float, t: Float, r: Float, b: Float) {
        if (l < r && t < b) {
            if (left < right && top < bottom) {
                if (left > l) left = l; if (top > t) top = t; if (right < r) right = r; if (bottom < b) bottom = b
            } else set(l, t, r, b)
        }
    }
    fun union(r: RectF) = union(r.left, r.top, r.right, r.bottom)
    fun union(x: Float, y: Float) {
        if (x < left) left = x else if (x > right) right = x
        if (y < top) top = y else if (y > bottom) bottom = y
    }

    fun sort() { if (left > right) { val t = left; left = right; right = t }; if (top > bottom) { val t = top; top = bottom; bottom = t } }

    override fun equals(other: Any?) = other is RectF && left == other.left && top == other.top && right == other.right && bottom == other.bottom
    override fun hashCode() = arrayOf(left, top, right, bottom).contentHashCode()
    override fun toString() = "RectF($left, $top, $right, $bottom)"
}
