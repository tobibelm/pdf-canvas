package de.belm.pdfcanvas

/**
 * Einfache Syntax-Hervorhebung für Codeblöcke (zeilenweise Tokenizer, kein Parser).
 * Gleiche Farben auf dem Bildschirm und im PDF.
 */
object Syntax {
    enum class Lang(val key: String, val label: String) {
        NONE("", "ohne"), PYTHON("py", "Python"), C("c", "C"), CPP("cpp", "C++"), JAVA("java", "Java"),
        JS("js", "JavaScript"), MATLAB("m", "MATLAB"), VHDL("vhdl", "VHDL"), BASH("sh", "Bash");

        companion object {
            fun of(k: String?) = entries.firstOrNull { it.key == k } ?: NONE
        }
    }

    const val KEYWORD = 0xFF0033B3.toInt()
    const val TYPE = 0xFF871094.toInt()
    const val STRING = 0xFF067D17.toInt()
    const val COMMENT = 0xFF8C8C8C.toInt()
    const val NUMBER = 0xFF1750EB.toInt()
    const val PREPROC = 0xFF9E880D.toInt()

    private fun set(s: String) = s.split(' ').filter { it.isNotEmpty() }.toHashSet()

    private val kw = mapOf(
        Lang.PYTHON to set("False None True and as assert async await break class continue def del elif else except finally for from global if import in is lambda nonlocal not or pass raise return try while with yield match case self"),
        Lang.C to set("auto break case const continue default do else enum extern for goto if inline register restrict return sizeof static struct switch typedef union volatile while"),
        Lang.CPP to set("alignas alignof auto break case catch class const constexpr const_cast continue decltype default delete do dynamic_cast else enum explicit export extern for friend goto if inline mutable namespace new noexcept nullptr operator private protected public reinterpret_cast return sizeof static static_assert static_cast struct switch template this throw try typedef typeid typename union using virtual volatile while override final true false"),
        Lang.JAVA to set("abstract assert break case catch class const continue default do else enum extends final finally for goto if implements import instanceof interface native new package private protected public return static strictfp super switch synchronized this throw throws transient try volatile while true false null var record"),
        Lang.JS to set("async await break case catch class const continue debugger default delete do else export extends finally for function if import in instanceof let new return super switch this throw try typeof var void while with yield true false null undefined of"),
        Lang.MATLAB to set("break case catch classdef continue else elseif end for function global if otherwise parfor persistent return spmd switch try while true false"),
        Lang.VHDL to set("abs access after alias all and architecture array assert attribute begin block body buffer bus case component configuration constant disconnect downto else elsif end entity exit file for function generate generic group guarded if impure in inertial inout is label library linkage literal loop map mod nand new next nor not null of on open or others out package port postponed procedure process pure range record register reject rem report return rol ror select severity signal shared sla sll sra srl subtype then to transport type unaffected units until use variable wait when while with xnor xor"),
        Lang.BASH to set("if then else elif fi case esac for while until do done in function select return exit local export readonly echo cd source"),
    )
    private val types = mapOf(
        Lang.PYTHON to set("int float str list dict tuple set bool bytes range len print object type"),
        Lang.C to set("void char short int long float double signed unsigned bool size_t uint8_t uint16_t uint32_t uint64_t int8_t int16_t int32_t int64_t FILE"),
        Lang.CPP to set("void char short int long float double signed unsigned bool size_t std string vector map array uint8_t uint16_t uint32_t int32_t unique_ptr shared_ptr"),
        Lang.JAVA to set("void boolean byte char short int long float double String Integer Double List Map Object"),
        Lang.JS to set("Array Object String Number Boolean Math console Promise"),
        Lang.MATLAB to set("zeros ones linspace plot disp size length abs sqrt exp sin cos tan pi inf"),
        Lang.VHDL to set("std_logic std_logic_vector std_ulogic unsigned signed integer natural positive boolean bit bit_vector ieee rising_edge falling_edge"),
        Lang.BASH to set(""),
    )

    private fun lineComment(l: Lang) = when (l) {
        Lang.PYTHON, Lang.BASH -> "#"
        Lang.MATLAB -> "%"
        Lang.VHDL -> "--"
        Lang.NONE -> null
        else -> "//"
    }

    private fun caseInsensitive(l: Lang) = l == Lang.VHDL

    /** Zeile in (Text, Farbe)-Stücke zerlegen; Farbe 0 = Standardfarbe des Textes. [inBlock] für /* … */ über Zeilen. */
    fun tokens(line: String, lang: Lang, inBlock: BooleanArray): List<Pair<String, Int>> {
        if (lang == Lang.NONE) return listOf(line to 0)
        val out = ArrayList<Pair<String, Int>>()
        val kws = kw[lang] ?: emptySet()
        val tys = types[lang] ?: emptySet()
        val lc = lineComment(lang)
        val block = lang in setOf(Lang.C, Lang.CPP, Lang.JAVA, Lang.JS)
        var i = 0
        val plain = StringBuilder()
        fun flush() { if (plain.isNotEmpty()) { out.add(plain.toString() to 0); plain.clear() } }
        fun emit(t: String, c: Int) { flush(); out.add(t to c) }
        while (i < line.length) {
            if (inBlock[0]) {
                val e = line.indexOf("*/", i)
                if (e < 0) { emit(line.substring(i), COMMENT); return out }
                emit(line.substring(i, e + 2), COMMENT); i = e + 2; inBlock[0] = false; continue
            }
            val ch = line[i]
            if (block && line.startsWith("/*", i)) { emit("/*", COMMENT); i += 2; inBlock[0] = true; continue }
            if (lc != null && line.startsWith(lc, i)) { emit(line.substring(i), COMMENT); return out }
            if ((lang == Lang.C || lang == Lang.CPP) && ch == '#' && line.substring(0, i).isBlank()) { emit(line.substring(i), PREPROC); return out }
            if (ch == '"' || ch == '\'' || (ch == '`' && lang == Lang.JS)) {
                // MATLAB: ' ist auch Transponieren – nur als String, wenn davor kein Bezeichner/Klammer steht
                if (ch == '\'' && lang == Lang.MATLAB && i > 0 && (line[i - 1].isLetterOrDigit() || line[i - 1] == ')' || line[i - 1] == ']' || line[i - 1] == '\'')) {
                    plain.append(ch); i++; continue
                }
                // VHDL: ' nur als Zeichen-Literal ('0', 'Z'), sonst Attribut (clk'event)
                if (ch == '\'' && lang == Lang.VHDL) {
                    if (i + 2 < line.length && line[i + 2] == '\'') { emit(line.substring(i, i + 3), STRING); i += 3 }
                    else { plain.append(ch); i++ }
                    continue
                }
                var j = i + 1
                while (j < line.length && line[j] != ch) { if (line[j] == '\\' && lang != Lang.MATLAB && lang != Lang.VHDL) j++; j++ }
                val e = (j + 1).coerceAtMost(line.length)
                emit(line.substring(i, e), STRING); i = e; continue
            }
            if (ch.isDigit() && (i == 0 || !line[i - 1].isLetterOrDigit() && line[i - 1] != '_')) {
                var j = i
                while (j < line.length && (line[j].isLetterOrDigit() || line[j] == '.' || line[j] == '_')) j++
                emit(line.substring(i, j), NUMBER); i = j; continue
            }
            if (ch.isLetter() || ch == '_') {
                var j = i
                while (j < line.length && (line[j].isLetterOrDigit() || line[j] == '_')) j++
                val w = line.substring(i, j)
                val key = if (caseInsensitive(lang)) w.lowercase() else w
                when {
                    key in kws -> emit(w, KEYWORD)
                    key in tys -> emit(w, TYPE)
                    else -> plain.append(w)
                }
                i = j; continue
            }
            plain.append(ch); i++
        }
        flush()
        return out
    }
}
