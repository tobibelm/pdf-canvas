package de.belm.pdfcanvas

import android.content.Context
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/**
 * Umrechnen wie bei Raycast, frei getippt im Rechner: „12 $ in €“, „12 dollar to euro“, „5 km in mi“, „100 °F in °C“,
 * „3 h in min“, „20 % von 80“. Einheiten aus [CONVERSIONS] samt deutschen/englischen Namen; Währungen mit EZB-Kursen.
 */
object QuickConvert {
    sealed class Answer {
        class Done(val text: String) : Answer()
        /** Währung erkannt, aber noch keine Kurse da: erst [Fx.load], dann noch einmal. */
        object NeedRates : Answer()
        class Fail(val msg: String) : Answer()
    }

    /**
     * Ganze Sätze auf „Zahl Einheit in Einheit“ bringen, deutsch und englisch: „rechne 5 km in meilen um“,
     * „wie viele Meilen sind 5 km?“, „convert 5 km to miles“, „how many miles is 5 km“, „was sind 5 km in m“.
     */
    internal fun sentence(raw: String): String {
        var t = raw.trim().trimEnd('?', '!', '.').trim()
        t = Regex("""^(?:bitte\s+)?(?:rechne|umrechnen|konvertiere|convert|was\s+(?:sind|ist)|what\s+(?:is|are)|wie\s*viel\s+(?:sind|ist))\s+""", RegexOption.IGNORE_CASE).replace(t, "")
        t = Regex("""\s+(?:um|umrechnen|bitte)$""", RegexOption.IGNORE_CASE).replace(t, "")
        // „wie viele Meilen sind 5 km“ / „how many miles (are|is|in) 5 km“: Ziel steht vorne
        Regex("""^(?:wie\s*viele?|how\s+many|how\s+much)\s+(.+?)\s+(?:sind|ist|hat|haben|are|is|in|make|per)\s+(.+)$""", RegexOption.IGNORE_CASE)
            .matchEntire(t)?.let { return "${it.groupValues[2]} in ${it.groupValues[1]}" }
        return t
    }

    private val SEP = Regex("""\s+(?:in|to|into|nach|zu|als|auf|umgerechnet in|in einheit)\s+|\s*(?:→|->|=>)\s*""", RegexOption.IGNORE_CASE)
    private val PERCENT = Regex("""^\s*([-\d.,]+)\s*%\s*(?:von|of)\s*([-\d.,]+)\s*$""", RegexOption.IGNORE_CASE)
    private val LEADING_SYMBOL = Regex("""^\s*([$€£¥])\s*([-\d.,]+)\s*(.*)$""")
    private val AMOUNT = Regex("""^\s*([-+\d.,\s*/×÷:()^]*\d[\d.,)]*)\s*([^\d\s.,+*/×÷:()^-].*?)\s*$""")

    /** null = keine Umrechnung (dann rechnet der Rechner normal). [rates]: Kurse je 1 EUR, null = noch keine geladen. */
    fun answer(input0: String, rates: Map<String, Double>?): Answer? {
        val input = sentence(input0)
        PERCENT.matchEntire(input)?.let { m ->
            val p = num(m.groupValues[1]) ?: return null; val of = num(m.groupValues[2]) ?: return null
            return Answer.Done(L.t("{0} % von {1} = {2}", m.groupValues[1].trim(), m.groupValues[2].trim(), fmt(p / 100 * of)))
        }
        val parts = input.split(SEP, limit = 2)
        if (parts.size != 2 || parts[1].isBlank()) return null
        // „$12“ wie „12 $“
        val left = LEADING_SYMBOL.matchEntire(parts[0])?.let { "${it.groupValues[2]} ${it.groupValues[1]}${it.groupValues[3]}" } ?: parts[0]
        val m = AMOUNT.matchEntire(left) ?: return null
        val v = num(m.groupValues[1]) ?: amount(m.groupValues[1]) ?: return null
        val fromName = m.groupValues[2]; val toName = parts[1].trim()
        // Währung?
        val fc = currency(fromName); val tc = currency(toName)
        if (fc != null && tc != null) {
            val r = rates ?: return Answer.NeedRates
            val a = if (fc == "EUR") 1.0 else r[fc] ?: return Answer.Fail(L.t("Kein Kurs für {0}", fc))
            val b = if (tc == "EUR") 1.0 else r[tc] ?: return Answer.Fail(L.t("Kein Kurs für {0}", tc))
            return Answer.Done("${fmtMoney(v)} $fc = ${fmtMoney(v / a * b)} $tc")
        }
        // Einheiten: eine Größe, in der beide vorkommen
        for (conv in CONVERSIONS) {
            val f = unit(conv, fromName) ?: continue
            val t = unit(conv, toName) ?: continue
            val out = t.third(f.second(v))
            if (out.isNaN() || out.isInfinite()) return Answer.Fail("Math ERROR")
            return Answer.Done("${fmt(v)} ${f.first} = ${fmt(out)} ${t.first}")
        }
        // beide Seiten sind bekannt, passen aber nicht zusammen („5 km in kg“): sagen, warum (statt „nichts gefunden“)
        val gFrom = CONVERSIONS.firstOrNull { unit(it, fromName) != null }
        val gTo = CONVERSIONS.firstOrNull { unit(it, toName) != null }
        if (fc != null && gTo != null) return Answer.Fail(L.t("Währung und {0} lassen sich nicht umrechnen", L.t(gTo.label)))
        if (gFrom != null && tc != null) return Answer.Fail(L.t("{0} und Währung lassen sich nicht umrechnen", L.t(gFrom.label)))
        if (gFrom != null && gTo != null) return Answer.Fail(L.t("{0} und {1} lassen sich nicht umrechnen", L.t(gFrom.label), L.t(gTo.label)))
        return null
    }

    // ---- Zahlen ----

    /** Betrag als kleine Rechnung („10:4“, „2*3,5“, „(1+2)/3“); null = keine Zahl. */
    private fun amount(s: String): Double? = EtCalc().peek(s.trim())?.takeIf { it.isReal && it.re.isFinite() }?.re

    /** „12“, „12,5“, „1.234,5“, „1,234.5“, „1.500“ (Tausender) – deutsch und englisch; bei Mehrdeutigem gilt die App-Sprache. */
    internal fun num(s: String): Double? {
        val t = s.trim().replace(" ", "")
        if (t.isEmpty()) return null
        val c = t.lastIndexOf(','); val d = t.lastIndexOf('.')
        val norm = when {
            c >= 0 && d >= 0 -> if (c > d) t.replace(".", "").replace(',', '.') else t.replace(",", "")
            // nur Komma: im Deutschen das Dezimalzeichen, im Englischen der Tausendertrenner („1,500“ = 1500)
            c >= 0 -> if (L.en && Regex("""-?[1-9]\d{0,2}(,\d{3})+""").matches(t)) t.replace(",", "") else t.replace(',', '.')
            // nur Punkt: „1.500“ = 1500 (deutsch), „1.5“ = 1,5 – im Englischen ist „1.500“ die 1,5
            d >= 0 -> if (!L.en && Regex("""-?[1-9]\d{0,2}(\.\d{3})+""").matches(t)) t.replace(".", "") else t
            else -> t
        }
        return norm.toDoubleOrNull()
    }

    /** Ergebnis lesbar: bis 6 gültige Stellen, Komma/Punkt je Sprache, ohne überflüssige Nullen; sehr groß/klein als „1,5 × 10⁻⁹“. */
    internal fun fmt(v: Double): String {
        if (v == 0.0) return "0"
        val mag = floor(log10(abs(v))).toInt()
        if (mag >= 12 || mag < -6) {
            var ex = mag
            var ms = String.format(L.locale, "%.5f", v / 10.0.pow(ex)).trimEnd('0').trimEnd(L.dec)
            // Runden kann aus 9,999999 eine 10 machen – dann eine Zehnerpotenz weiter
            if (ms.replace("-", "") == "10") { ex += 1; ms = String.format(L.locale, "%.5f", v / 10.0.pow(ex)).trimEnd('0').trimEnd(L.dec) }
            return (if (ms == "1") "" else "$ms × ") + "10" + EtCalc.sup(ex)
        }
        val dec = max(0, 5 - mag)
        return String.format(L.locale, "%,.${dec}f", v).let { if (it.contains(L.dec)) it.trimEnd('0').trimEnd(L.dec) else it }
    }

    /**
     * Letztes Rechner-Ergebnis als Eingabetext für den Umrechner: „1,2345 × 10⁻⁹“ → „1,2345e-9“.
     * (Vorher fiel die Zahl bei Zehnerpotenzen weg und im Feld stand wieder „1“.)
     */
    internal fun plainText(x: Double): String {
        val s = EtCalc.fmt(x)
        val m = Regex("""^(.*) × 10(.+)$""").matchEntire(s) ?: return s
        return m.groupValues[1] + "e" + EtCalc.unsup(m.groupValues[2])
    }

    private fun fmtMoney(v: Double) = String.format(L.locale, "%,.2f", v)

    // ---- Einheiten ----

    /**
     * Schreibweise vereinheitlichen: klein, „ß“ → „ss“, „μ“ → „µ“, Hochzahlen (m2, m^2, m²), Punkte/Bindestriche weg,
     * Leerzeichen zusammengefasst. So passen „Quadrat-Meter“, „sq. m“, „M2“ und „m²“ auf denselben Eintrag.
     */
    internal fun canon(raw: String): String {
        var s = raw.trim().lowercase().replace('μ', 'µ').replace("ß", "ss").replace('℃', 'c').replace('℉', 'f')
        s = s.replace("^2", "²").replace("^3", "³").replace("**2", "²").replace("**3", "³")
        s = Regex("""(?<=[a-zµ])2(?![0-9])""").replace(s, "²")
        s = Regex("""(?<=[a-zµ])3(?![0-9])""").replace(s, "³")
        s = s.replace('.', ' ').replace('-', ' ').replace('_', ' ')
        return s.replace(Regex("""\s+"""), " ").trim().replace(" /", "/").replace("/ ", "/")
    }

    /** Alle Schreibweisen (vereinheitlicht, siehe [canon]) → Einheit, wie sie in [CONVERSIONS] heißt. */
    private val NAMES: Map<String, String> by lazy {
        val m = HashMap<String, String>()
        val known = CONVERSIONS.flatMap { c -> c.units.map { it.first } }.toSet()
        fun add(sym: String, vararg names: String) { if (sym in known) for (n in names) m.putIfAbsent(canon(n), sym) }
        for (u in known) add(u, u)
        // Länge (auch Grundlage für Fläche und Volumen unten)
        val lengths = listOf(
            "mm" to listOf("millimeter", "millimetre", "millimeters", "millimetres"),
            "cm" to listOf("zentimeter", "centimeter", "centimetre", "centimeters", "centimetres"),
            "dm" to listOf("dezimeter", "decimeter", "decimetre"),
            "m" to listOf("meter", "metre", "meters", "metres", "mtr"),
            "km" to listOf("kilometer", "kilometre", "kilometers", "kilometres", "klick", "klicks"),
            "µm" to listOf("mikrometer", "micrometer", "micrometre", "mikron", "micron", "microns", "um"),
            "nm" to listOf("nanometer", "nanometre"),
            "Zoll" to listOf("zoll", "inch", "inches", "\"", "″"),
            "Fuß" to listOf("fuss", "foot", "feet", "ft", "'", "′"),
        )
        for ((sym, words) in lengths) add(sym, *words.toTypedArray())
        add("Meile", "meile", "meilen", "mile", "miles", "mi", "landmeile")
        add("yd", "yard", "yards", "yd", "yds")
        add("mil", "mil", "mils", "thou")
        add("pm", "pikometer", "picometer", "picometre")
        add("Å", "angström", "angstrom", "ångström", "aa", "a°")
        add("sm", "seemeile", "seemeilen", "nautical mile", "nautical miles", "nmi", "nm (see)")
        add("Lj", "lichtjahr", "lichtjahre", "lichtjahren", "light year", "light years", "lightyear", "lightyears", "ly")
        add("AE", "astronomische einheit", "astronomical unit", "au")
        // Daten (1 kB = 1000 B, 1 KiB = 1024 B)
        add("B", "byte", "bytes")
        add("bit", "bits")
        add("kB", "kb", "kilobyte", "kilobytes", "KB"); add("MB", "mb", "megabyte", "megabytes"); add("GB", "gb", "gigabyte", "gigabytes")
        add("TB", "tb", "terabyte", "terabytes")
        add("KiB", "kibibyte"); add("MiB", "mebibyte"); add("GiB", "gibibyte"); add("TiB", "tebibyte")
        add("kbit", "kbit", "kilobit", "kb/s (bit)"); add("Mbit", "mbit", "megabit", "megabits"); add("Gbit", "gbit", "gigabit", "gigabits")
        // Kraft
        add("N", "newton"); add("kN", "kilonewton")
        add("kp", "kilopond"); add("lbf", "pound force", "pounds force", "pfund kraft")
        // Fläche und Volumen aus den Längen: qm, m2, m^2, sq m, square meter, quadratmeter, meter squared …
        for ((sym, words) in lengths) {
            val a = "$sym²"; val v = "$sym³"
            val metric = sym.length <= 2 && sym != "ft"
            for (w in words + sym) {
                add(a, "${w}²", "sq $w", "sq$w", "square $w", "quadrat$w", "quadrat $w", "$w squared", "$w quadrat")
                add(v, "${w}³", "cu $w", "cubic $w", "kubik$w", "kubik $w", "$w cubed", "$w kubik")
            }
            if (metric) { add(a, "q$sym"); add(v, "k$sym") }
        }
        add("Fuß²", "ft²", "sqft", "sq ft", "square foot", "square feet", "quadratfuss")
        add("Fuß³", "ft³", "cuft", "cu ft", "cubic foot", "cubic feet", "kubikfuss")
        add("Zoll²", "in²", "sq in", "square inch", "square inches", "quadratzoll")
        add("cm³", "ccm", "cc", "kubikzentimeter")
        add("m³", "cbm", "kubikmeter", "kubikmetern", "raummeter", "festmeter")
        add("a", "ar", "are")
        add("ha", "hektar", "hectare", "hectares", "hektare")
        add("acre", "acre", "acres", "morgen (us)")
        // Volumen
        add("ml", "milliliter", "millilitre", "milliliters", "millilitres")
        add("cl", "zentiliter", "centiliter", "centilitre")
        add("dl", "deziliter", "deciliter", "decilitre")
        add("l", "liter", "litre", "liters", "litres", "ltr", "lt")
        add("hl", "hektoliter", "hectoliter", "hectolitre")
        add("gal", "gallone", "gallonen", "gallon", "gallons", "us gallon", "us gal")
        add("fl oz", "floz", "fl oz", "fluid ounce", "fluid ounces", "flüssigunze")
        // Masse
        add("g", "gramm", "gram", "grams", "gramme", "gr")
        add("mg", "milligramm", "milligram", "milligrams")
        add("µg", "mikrogramm", "microgram", "micrograms", "ug", "mcg")
        add("kg", "kilogramm", "kilogram", "kilograms", "kilo", "kilos", "kgs")
        add("t", "tonne", "tonnen", "tonnes", "metric ton", "metric tons")
        add("lb", "pound", "pounds", "lbs", "pfund (us)")
        add("oz", "unze", "unzen", "ounce", "ounces", "oz")
        // Zeit
        add("s", "sek", "sekunde", "sekunden", "sec", "secs", "second", "seconds")
        add("ms", "millisekunde", "millisekunden", "millisecond", "milliseconds", "msec")
        add("µs", "mikrosekunde", "mikrosekunden", "microsecond", "microseconds", "us")
        add("ns", "nanosekunde", "nanosekunden", "nanosecond", "nanoseconds")
        add("min", "minute", "minuten", "minutes", "mins")
        add("h", "std", "stunde", "stunden", "hour", "hours", "hr", "hrs")
        add("d", "tag", "tage", "tagen", "day", "days")
        add("Woche", "woche", "wochen", "week", "weeks", "wk", "wks")
        add("Monat", "monat", "monate", "monaten", "month", "months", "mo")
        add("Jahr", "jahr", "jahre", "jahren", "year", "years", "yr", "yrs", "a (jahr)")
        // Geschwindigkeit: auch „pro“ und „per“
        add("m/s", "meter pro sekunde", "meter je sekunde", "meters per second", "metres per second", "mps", "m/sek", "m/sec")
        add("km/h", "kmh", "kph", "km/std", "kmh", "stundenkilometer", "kilometer pro stunde", "kilometer je stunde",
            "kilometers per hour", "kilometres per hour", "km pro h", "km pro stunde", "kilometer/stunde")
        add("mm/s", "millimeter pro sekunde", "millimeters per second")
        add("mph", "miles per hour", "meilen pro stunde", "mi/h", "meile/h")
        add("Knoten", "knoten", "knot", "knots", "kn", "kt", "kts")
        // Druck
        add("Pa", "pascal"); add("hPa", "hektopascal", "hectopascal"); add("kPa", "kilopascal"); add("MPa", "megapascal")
        add("bar", "bar"); add("mbar", "millibar")
        add("psi", "pound per square inch", "pounds per square inch", "lbf/in²")
        add("atm", "atmosphäre", "atmosphaere", "atmosphere", "atmospheres")
        // Leistung, Energie
        add("W", "watt"); add("mW", "milliwatt"); add("kW", "kilowatt")
        add("PS", "pferdestärke", "pferdestaerke", "pferdestärken"); add("hp", "horsepower", "horse power")
        add("J", "joule"); add("Wh", "wattstunde", "wattstunden", "watt hour", "watt hours")
        add("kWh", "kilowattstunde", "kilowattstunden", "kilowatt hour", "kilowatt hours", "kwh")
        add("eV", "elektronenvolt", "electronvolt", "electron volt")
        add("cal", "kalorie", "kalorien", "calorie", "calories"); add("kcal", "kilokalorie", "kilokalorien", "kilocalorie", "kilocalories")
        // Temperatur, Winkel, Frequenz
        add("°C", "c", "celsius", "grad celsius", "degc", "deg c", "degrees celsius", "° c", "°c")
        add("°F", "f", "fahrenheit", "grad fahrenheit", "degf", "deg f", "degrees fahrenheit", "° f", "°f")
        add("K", "kelvin")
        add("Grad", "grad", "degree", "degrees", "deg", "°", "winkelgrad")
        add("rad", "radiant", "radian", "radians", "bogenmass")
        add("gon", "neugrad", "gradian", "gradians")
        add("Hz", "hertz"); add("kHz", "kilohertz"); add("MHz", "megahertz")
        m
    }

    /** Einheit zu einer beliebigen Schreibweise (auch Mehrzahl), null = unbekannt. */
    internal fun unitName(raw: String): String? {
        val t = raw.trim()
        if (CONVERSIONS.any { c -> c.units.any { it.first == t } }) return t
        val s = canon(t)
        NAMES[s]?.let { return it }
        // Mehrzahl/Fälle: „Metern“, „Kilos“, „Stunden“ …
        for (end in listOf("s", "es", "n", "en", "e")) if (s.length > end.length + 1 && s.endsWith(end)) NAMES[s.dropLast(end.length)]?.let { return it }
        return null
    }

    private fun unit(conv: Umrechnung, raw: String): Triple<String, (Double) -> Double, (Double) -> Double>? {
        val t = raw.trim()
        conv.units.firstOrNull { it.first == t }?.let { return it }
        // mit Großbuchstaben ist die genaue SI-Schreibweise gemeint: „Mm“ = Megameter, nicht mm; „Pm“ = Petameter
        if (t.any { it.isUpperCase() } && t.length <= 4 && !t.contains(' ')) prefixed(conv, t)?.let { return it }
        unitName(t)?.let { name -> conv.units.firstOrNull { it.first == name }?.let { return it } }
        return prefixed(conv, t)
    }

    /** SI-Vorsätze: Zeichen (Groß/klein zählt: „Mm“ ≠ „mm“) und ausgeschrieben, „da“ vor „d“. */
    private val PREFIX = listOf("da" to 1e1, "Y" to 1e24, "Z" to 1e21, "E" to 1e18, "P" to 1e15, "T" to 1e12, "G" to 1e9, "M" to 1e6,
        "k" to 1e3, "h" to 1e2, "d" to 1e-1, "c" to 1e-2, "m" to 1e-3, "µ" to 1e-6, "u" to 1e-6, "n" to 1e-9, "p" to 1e-12,
        "f" to 1e-15, "a" to 1e-18, "z" to 1e-21, "y" to 1e-24)
    private val PREFIX_WORDS = listOf("yotta" to "Y", "zetta" to "Z", "exa" to "E", "peta" to "P", "tera" to "T", "giga" to "G",
        "mega" to "M", "kilo" to "k", "hekto" to "h", "hecto" to "h", "deka" to "da", "deca" to "da", "dezi" to "d", "deci" to "d",
        "zenti" to "c", "centi" to "c", "milli" to "m", "mikro" to "µ", "micro" to "µ", "nano" to "n", "piko" to "p", "pico" to "p",
        "femto" to "f", "atto" to "a", "zepto" to "z", "yokto" to "y", "yocto" to "y")
    /** Grundeinheiten, die einen Vorsatz bekommen dürfen (Zeichen und Namen). */
    private val PREFIX_BASES = setOf("m", "g", "s", "l", "W", "Pa", "Hz", "J", "Wh", "eV", "bar", "B", "bit", "N")
    private val BASE_WORDS = mapOf("meter" to "m", "metre" to "m", "gramm" to "g", "gram" to "g", "sekunde" to "s", "second" to "s",
        "liter" to "l", "litre" to "l", "watt" to "W", "pascal" to "Pa", "hertz" to "Hz", "joule" to "J", "wattstunde" to "Wh",
        "elektronenvolt" to "eV", "electronvolt" to "eV", "bar" to "bar", "byte" to "B", "bit" to "bit", "newton" to "N")

    /** „pm“, „Gm²“, „Pikometer“, „megawatt“, „nanosekunden“ – aus Vorsatz und Grundeinheit der Größe [conv]. */
    private fun prefixed(conv: Umrechnung, raw: String): Triple<String, (Double) -> Double, (Double) -> Double>? {
        var t = raw.trim().replace('μ', 'µ').replace("^2", "²").replace("^3", "³")
        t = Regex("""(?<=[A-Za-zµ])2$""").replace(t, "²"); t = Regex("""(?<=[A-Za-zµ])3$""").replace(t, "³")
        val pow = when { t.endsWith("²") -> 2; t.endsWith("³") -> 3; else -> 1 }
        val core = if (pow > 1) t.dropLast(1).trim() else t
        fun make(p: String, base: String): Triple<String, (Double) -> Double, (Double) -> Double>? {
            val f = PREFIX.firstOrNull { it.first == p }?.second ?: return null
            val sup = when (pow) { 2 -> "²"; 3 -> "³"; else -> "" }
            val b = conv.units.firstOrNull { it.first == base + sup } ?: return null
            val k = f.pow(pow)
            return Triple(p + base + sup, { v -> b.second(v * k) }, { x -> b.third(x) / k })
        }
        for ((p, _) in PREFIX) if (core.startsWith(p) && core.length > p.length) {
            val base = core.substring(p.length).let { if (it == "b") "bit" else it }
            if (base in PREFIX_BASES) make(if (p == "u") "µ" else p, base)?.let { return it }
        }
        val w = canon(core)
        for ((pw, p) in PREFIX_WORDS) if (w.startsWith(pw)) {
            val rest = w.removePrefix(pw).trim()
            val base = BASE_WORDS[rest] ?: listOf("s", "es", "n", "en", "e").firstNotNullOfOrNull { e -> if (rest.endsWith(e)) BASE_WORDS[rest.dropLast(e.length)] else null }
            if (base != null) make(p, base)?.let { return it }
        }
        return null
    }

    /** Vorschläge beim Tippen: Einheiten und Währungen, deren Kürzel oder Name mit [word] beginnt (Kürzel zuerst). */
    fun suggest(word: String, max: Int = 6): List<String> {
        val w = canon(word)
        if (w.isEmpty() || w.any { it.isDigit() }) return emptyList()
        val units = CONVERSIONS.flatMap { c -> c.units.map { it.first } }
        val out = LinkedHashSet<String>()
        units.filter { canon(it).startsWith(w) }.sortedBy { it.length }.forEach { out.add(it) }
        NAMES.entries.filter { it.key.startsWith(w) }.sortedBy { it.key.length }.forEach { out.add(it.value) }
        CUR.filterKeys { it.startsWith(w) }.values.forEach { out.add(it) }
        Fx.CODES.filter { it.lowercase().startsWith(w) }.sorted().forEach { out.add(it) }
        return out.take(max)
    }

    // ---- Währungen ----

    private val CUR = mapOf(
        "€" to "EUR", "eur" to "EUR", "euro" to "EUR", "euros" to "EUR",
        "$" to "USD", "usd" to "USD", "dollar" to "USD", "dollars" to "USD", "us-dollar" to "USD",
        "£" to "GBP", "gbp" to "GBP", "pfund" to "GBP", "britische pfund" to "GBP", "pound sterling" to "GBP", "pfund sterling" to "GBP",
        "¥" to "JPY", "jpy" to "JPY", "yen" to "JPY",
        "chf" to "CHF", "franken" to "CHF", "schweizer franken" to "CHF",
        "yuan" to "CNY", "renminbi" to "CNY", "zloty" to "PLN", "złoty" to "PLN", "kronen" to "SEK", "rubel" to "RUB",
    )

    /** Währungscode zu Symbol/Name/Code, sonst null („pound“ bleibt die Masse, „Pfund“ ist die Währung). */
    internal fun currency(raw: String): String? {
        val s = raw.trim().lowercase()
        CUR[s]?.let { return it }
        return raw.trim().uppercase().takeIf { it.length == 3 && it.all { c -> c in 'A'..'Z' } && it in Fx.CODES }
    }
}

/** Tageskurse der Europäischen Zentralbank (je 1 EUR); einmal am Tag geladen, offline der letzte Stand. */
object Fx {
    /** Codes, die die EZB veröffentlicht. */
    val CODES = setOf("USD", "JPY", "BGN", "CZK", "DKK", "GBP", "HUF", "PLN", "RON", "SEK", "CHF", "ISK", "NOK", "TRY", "AUD", "BRL",
        "CAD", "CNY", "HKD", "IDR", "ILS", "INR", "KRW", "MXN", "MYR", "NZD", "PHP", "SGD", "THB", "ZAR", "EUR")

    /** EZB direkt; ihr Zertifikat kennt Android 10 nicht (MatePad) – dann dieselben EZB-Kurse über frankfurter.dev. */
    private const val URL = "https://www.ecb.europa.eu/stats/eurofxref/eurofxref-daily.xml"
    private const val URL2 = "https://api.frankfurter.dev/v1/latest"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("fx", Context.MODE_PRIVATE)
    /** Läuft gerade ein Abruf? Nur unter [waiting] ändern. */
    private var loading = false
    /** Angestellte Aufrufer, solange ein Abruf läuft. */
    private val waiting = ArrayList<(Boolean) -> Unit>()

    /** Gespeicherte Kurse (auch ältere), null = noch nie geladen. */
    fun rates(ctx: Context): Map<String, Double>? = prefs(ctx).getString("map", null)?.let { parseJson(it) }?.takeIf { it.isNotEmpty() }
    /** Datum der Kurse zum Anzeigen, z. B. „08.12.2026“ (gespeichert ist „2026-12-08“). */
    fun date(ctx: Context): String? = prefs(ctx).getString("date", null)?.let { d ->
        if (L.en) d else Regex("""(\d{4})-(\d{2})-(\d{2})""").matchEntire(d)?.destructured?.let { (y, m, t) -> "$t.$m.$y" } ?: d
    }

    /** Älter als 12 Stunden (oder nie geladen)? */
    fun stale(ctx: Context) = System.currentTimeMillis() - prefs(ctx).getLong("at", 0) > 12 * 3600_000L

    /**
     * Im Hintergrund laden; [done] auf dem Haupt-Thread mit Erfolg ja/nein. Läuft schon ein Abruf, wird [done]
     * angestellt und bekommt dasselbe Ergebnis – vorher ging ein zweiter Aufruf still verloren, seine Anzeige
     * („Wechselkurse werden geladen …“) blieb für immer stehen.
     */
    fun load(ctx: Context, done: (Boolean) -> Unit) {
        val app = ctx.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        synchronized(waiting) {
            if (loading) { waiting.add(done); return }
            loading = true
        }
        Thread({
            fun get(u: String): String {
                val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000
                return try { c.inputStream.bufferedReader().readText() } finally { c.disconnect() }
            }
            var cbs: List<(Boolean) -> Unit> = emptyList()
            val ok = try {
                runCatching {
                    val xml = get(URL)
                    parse(xml).takeIf { it.isNotEmpty() }!! to Regex("""time=['"]([\d-]+)['"]""").find(xml)?.groupValues?.get(1)
                }.recoverCatching { e ->
                    android.util.Log.w("PdfCanvas", "Wechselkurse EZB", e)
                    val json = get(URL2)
                    parseJson(json).takeIf { it.isNotEmpty() }!! to Regex(""""date"\s*:\s*"([\d-]+)"""").find(json)?.groupValues?.get(1)
                }.onSuccess { (r, day) ->
                    val map = org.json.JSONObject().apply { r.forEach { (k, v) -> put(k, v) } }
                    prefs(app).edit().putString("map", map.toString()).putString("date", day).putLong("at", System.currentTimeMillis()).apply()
                }.onFailure { android.util.Log.w("PdfCanvas", "Wechselkurse", it) }.isSuccess
            } finally {
                cbs = synchronized(waiting) { loading = false; (listOf(done) + waiting).also { waiting.clear() } }
            }
            main.post { cbs.forEach { it(ok) } }
        }, "fx-load").start()
    }

    /** {"USD":1.08,…} oder die Antwort von frankfurter.dev ({"rates":{…}}). */
    internal fun parseJson(json: String): Map<String, Double> = runCatching {
        val o = org.json.JSONObject(json).let { it.optJSONObject("rates") ?: it }
        o.keys().asSequence().mapNotNull { k -> o.optDouble(k).takeIf { !it.isNaN() }?.let { k to it } }.toMap()
    }.getOrDefault(emptyMap())

    internal fun parse(xml: String): Map<String, Double> =
        Regex("""currency=['"]([A-Z]{3})['"]\s+rate=['"]([\d.]+)['"]""").findAll(xml)
            .mapNotNull { m -> m.groupValues[2].toDoubleOrNull()?.let { m.groupValues[1] to it } }.toMap()
}
