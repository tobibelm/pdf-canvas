package de.belm.pdfcanvas

import android.content.Context
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max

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

    private val SEP = Regex("""\s+(?:in|to|into|nach|zu|als)\s+|\s*(?:→|->|=>)\s*""", RegexOption.IGNORE_CASE)
    private val PERCENT = Regex("""^\s*([-\d.,]+)\s*%\s*(?:von|of)\s*([-\d.,]+)\s*$""", RegexOption.IGNORE_CASE)
    private val LEADING_SYMBOL = Regex("""^\s*([$€£¥])\s*([-\d.,]+)\s*(.*)$""")
    private val AMOUNT = Regex("""^\s*([-\d.,]+)\s*(.+?)\s*$""")

    /** null = keine Umrechnung (dann rechnet der Rechner normal). [rates]: Kurse je 1 EUR, null = noch keine geladen. */
    fun answer(input: String, rates: Map<String, Double>?): Answer? {
        PERCENT.matchEntire(input)?.let { m ->
            val p = num(m.groupValues[1]) ?: return null; val of = num(m.groupValues[2]) ?: return null
            return Answer.Done("${m.groupValues[1].trim()} % von ${m.groupValues[2].trim()} = ${fmt(p / 100 * of)}")
        }
        val parts = input.split(SEP, limit = 2)
        if (parts.size != 2 || parts[1].isBlank()) return null
        // „$12“ wie „12 $“
        val left = LEADING_SYMBOL.matchEntire(parts[0])?.let { "${it.groupValues[2]} ${it.groupValues[1]}${it.groupValues[3]}" } ?: parts[0]
        val m = AMOUNT.matchEntire(left) ?: return null
        val v = num(m.groupValues[1]) ?: return null
        val fromName = m.groupValues[2]; val toName = parts[1].trim()
        // Währung?
        val fc = currency(fromName); val tc = currency(toName)
        if (fc != null && tc != null) {
            val r = rates ?: return Answer.NeedRates
            val a = if (fc == "EUR") 1.0 else r[fc] ?: return Answer.Fail("Kein Kurs für $fc")
            val b = if (tc == "EUR") 1.0 else r[tc] ?: return Answer.Fail("Kein Kurs für $tc")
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
        return null
    }

    // ---- Zahlen ----

    /** „12“, „12,5“, „1.234,5“, „1,234.5“, „1.500“ (Tausender) – deutsch und englisch. */
    internal fun num(s: String): Double? {
        val t = s.trim().replace(" ", "")
        if (t.isEmpty()) return null
        val c = t.lastIndexOf(','); val d = t.lastIndexOf('.')
        val norm = when {
            c >= 0 && d >= 0 -> if (c > d) t.replace(".", "").replace(',', '.') else t.replace(",", "")
            c >= 0 -> if (Regex("""-?\d{1,3}(,\d{3})+""").matches(t) && t.count { it == ',' } > 1) t.replace(",", "") else t.replace(',', '.')
            // „1.500“ = 1500 (deutsch), „1.5“ = 1,5
            d >= 0 && Regex("""-?\d{1,3}(\.\d{3})+""").matches(t) -> t.replace(".", "")
            else -> t
        }
        return norm.toDoubleOrNull()
    }

    /** Ergebnis lesbar: bis 6 gültige Stellen, deutsches Komma, ohne überflüssige Nullen. */
    internal fun fmt(v: Double): String {
        if (v == 0.0) return "0"
        val mag = floor(log10(abs(v))).toInt()
        if (mag >= 12 || mag < -6) return String.format(Locale.GERMANY, "%.5e", v).replace(Regex("0+e"), "e").replace(",e", "e")
        val dec = max(0, 5 - mag)
        return String.format(Locale.GERMANY, "%,.${dec}f", v).let { if (it.contains(',')) it.trimEnd('0').trimEnd(',') else it }
    }

    private fun fmtMoney(v: Double) = String.format(Locale.GERMANY, "%,.2f", v)

    // ---- Einheiten ----

    /** Namen und Kürzel (klein geschrieben) → Einheit, wie sie in [CONVERSIONS] heißt. */
    private val ALIAS = mapOf(
        "meter" to "m", "metre" to "m", "meters" to "m", "metres" to "m", "kilometer" to "km", "kilometre" to "km", "kilometers" to "km",
        "zentimeter" to "cm", "centimeter" to "cm", "millimeter" to "mm", "millimetre" to "mm",
        "meile" to "Meile", "meilen" to "Meile", "mile" to "Meile", "miles" to "Meile", "mi" to "Meile",
        "zoll" to "Zoll", "inch" to "Zoll", "inches" to "Zoll", "\"" to "Zoll",
        "fuß" to "Fuß", "fuss" to "Fuß", "foot" to "Fuß", "feet" to "Fuß", "ft" to "Fuß",
        "gramm" to "g", "gram" to "g", "grams" to "g", "kilogramm" to "kg", "kilogram" to "kg", "kilo" to "kg", "kilos" to "kg",
        "tonne" to "t", "tonnen" to "t", "pound" to "lb", "pounds" to "lb", "lbs" to "lb",
        "liter" to "l", "litre" to "l", "liters" to "l", "milliliter" to "ml", "kubikmeter" to "m³",
        "sekunde" to "s", "sekunden" to "s", "sek" to "s", "sec" to "s", "second" to "s", "seconds" to "s",
        "minute" to "min", "minuten" to "min", "minutes" to "min", "stunde" to "h", "stunden" to "h", "std" to "h", "hour" to "h", "hours" to "h",
        "tag" to "d", "tage" to "d", "tagen" to "d", "day" to "d", "days" to "d",
        "kmh" to "km/h", "kph" to "km/h", "km/std" to "km/h", "knoten" to "Knoten", "knots" to "Knoten", "kn" to "Knoten",
        "celsius" to "°C", "c" to "°C", "grad celsius" to "°C", "fahrenheit" to "°F", "f" to "°F", "kelvin" to "K",
        "degree" to "Grad", "degrees" to "Grad", "°" to "Grad", "radiant" to "rad", "radian" to "rad", "radians" to "rad",
        "watt" to "W", "kilowatt" to "kW", "hp" to "PS", "horsepower" to "PS",
        "hektar" to "ha", "hectare" to "ha", "qm" to "m²", "quadratmeter" to "m²",
    )

    /** Vorschläge beim Tippen: Einheiten und Währungen, deren Kürzel oder Name mit [word] beginnt (Kürzel zuerst). */
    fun suggest(word: String, max: Int = 6): List<String> {
        val w = word.trim().lowercase()
        if (w.isEmpty() || w.any { it.isDigit() }) return emptyList()
        val units = CONVERSIONS.flatMap { c -> c.units.map { it.first } }
        val out = LinkedHashSet<String>()
        units.filter { it.lowercase().startsWith(w) }.sortedBy { it.length }.forEach { out.add(it) }
        ALIAS.filterKeys { it.startsWith(w) }.values.forEach { out.add(it) }
        CUR.filterKeys { it.startsWith(w) }.values.forEach { out.add(it) }
        Fx.CODES.filter { it.lowercase().startsWith(w) }.sorted().forEach { out.add(it) }
        return out.take(max)
    }

    private fun unit(conv: Umrechnung, raw: String): Triple<String, (Double) -> Double, (Double) -> Double>? {
        val s = raw.trim().replace(Regex("""(?<=[a-zA-Zµ])2$"""), "²").replace(Regex("""(?<=[a-zA-Zµ])3$"""), "³")
        conv.units.firstOrNull { it.first == s }?.let { return it }
        val name = ALIAS[s.lowercase()] ?: conv.units.firstOrNull { it.first.equals(s, ignoreCase = true) }?.first ?: return null
        return conv.units.firstOrNull { it.first == name }
    }

    // ---- Währungen ----

    private val CUR = mapOf(
        "€" to "EUR", "eur" to "EUR", "euro" to "EUR", "euros" to "EUR",
        "$" to "USD", "usd" to "USD", "dollar" to "USD", "dollars" to "USD", "us-dollar" to "USD",
        "£" to "GBP", "gbp" to "GBP", "pfund" to "GBP", "britische pfund" to "GBP",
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
    private val loading = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Gespeicherte Kurse (auch ältere), null = noch nie geladen. */
    fun rates(ctx: Context): Map<String, Double>? = prefs(ctx).getString("map", null)?.let { parseJson(it) }?.takeIf { it.isNotEmpty() }
    /** Datum der Kurse zum Anzeigen, z. B. „08.12.2026“ (gespeichert ist „2026-12-08“). */
    fun date(ctx: Context): String? = prefs(ctx).getString("date", null)?.let { d ->
        Regex("""(\d{4})-(\d{2})-(\d{2})""").matchEntire(d)?.destructured?.let { (y, m, t) -> "$t.$m.$y" } ?: d
    }

    /** Älter als 12 Stunden (oder nie geladen)? */
    fun stale(ctx: Context) = System.currentTimeMillis() - prefs(ctx).getLong("at", 0) > 12 * 3600_000L

    /** Im Hintergrund laden; [done] auf dem Haupt-Thread mit Erfolg ja/nein (läuft schon ein Abruf: nur warten lassen = false). */
    fun load(ctx: Context, done: (Boolean) -> Unit) {
        val app = ctx.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        if (!loading.compareAndSet(false, true)) return
        Thread({
            fun get(u: String): String {
                val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000
                return try { c.inputStream.bufferedReader().readText() } finally { c.disconnect() }
            }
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
            } finally { loading.set(false) }
            main.post { done(ok) }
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
