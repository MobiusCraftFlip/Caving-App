package com.caving.app.library

/**
 * A document's sidecar file, written by the desktop manager: a TOML file beside a survey with the
 * same name stem (`ExamplePot.jpg` → `ExamplePot.toml`) holding the rigging topos marked on it, routes drawn on
 * it (here or in the manager), and the text found in it (which the app keeps but doesn't use yet).
 * See docs/management-app.md, "Sidecar files".
 *
 * ```toml
 * document = "ExamplePot.jpg"
 *
 * [[topo]]
 * file = "Topos/Pitch 1.pdf"   # relative to the document's folder
 * label = "Pitch 1"
 * x = 0.41235                  # fraction of the width, from the left
 * y = 0.22101                  # fraction of the height, from the top
 * page = 2                     # PDFs only (1 = first page)
 *
 * [[route]]
 * name = "Through trip"
 * colour = "#e53935"
 * points = [[0.1, 0.2], [0.15, 0.26]]   # fractions, like x and y
 * page = 1                     # PDFs only
 * ```
 */
data class Sidecar(
    val document: String,
    val topos: List<TopoMark> = emptyList(),
    val routes: List<Route> = emptyList(),
    val scale: Scale? = null,
    val ocr: Ocr? = null,
) {
    val isEmpty: Boolean get() = topos.isEmpty() && routes.isEmpty() && scale == null && ocr == null
}

/**
 * The survey's scale: two points (fractions, e.g. the ends of its scale bar) and the real distance
 * between them. Distances use the page's shape (fractions times its width and height).
 */
data class Scale(val x1: Double, val y1: Double, val x2: Double, val y2: Double, val metres: Double, val page: Int?)

/** A rigging topo marked on a survey. [x], [y] are fractions of the page as shown (EXIF rotation applied). */
data class TopoMark(val file: String, val label: String, val x: Double, val y: Double, val page: Int?) {
    /** The label, or the file name without its extension. */
    val title: String
        get() = label.ifBlank { file.substringAfterLast('/').let { n -> n.substringBeforeLast('.').ifEmpty { n } } }
}

/** A point as fractions of the page, from the top left. */
data class RoutePoint(val x: Double, val y: Double)

/** A route drawn on a survey: a line through [points]. [colour] is `#rrggbb`, or empty for the default. */
data class Route(val name: String, val colour: String, val points: List<RoutePoint>, val page: Int?)

/** Text found in the document by the manager (one word per line: page x y w h word). */
data class Ocr(val source: String, val date: String, val words: String)

object Sidecars {
    /** Colours offered for routes (the manager offers the same ones); the first is the default. */
    val routeColours = listOf("#e53935", "#1e88e5", "#43a047", "#8e24aa", "#fb8c00", "#00acc1", "#fdd835", "#212121")

    /** The sidecar file for [document]: its name with the extension replaced by `.toml`. */
    fun nameFor(document: String): String {
        val dot = document.lastIndexOf('.')
        return (if (dot > 0) document.substring(0, dot) else document) + ".toml"
    }

    /** Null if it isn't valid TOML or isn't a sidecar. Markers with bad values are left out. */
    fun parse(text: String): Sidecar? {
        val root = runCatching { MiniToml(text).parse() }.getOrNull() ?: return null
        val document = (root["document"] ?: root["survey"]) as? String ?: return null
        val topos = (root["topo"] as? List<*>).orEmpty().mapNotNull { t ->
            val m = t as? Map<*, *> ?: return@mapNotNull null
            val file = (m["file"] as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val x = fraction(m["x"]) ?: return@mapNotNull null
            val y = fraction(m["y"]) ?: return@mapNotNull null
            TopoMark(file, m["label"] as? String ?: "", x, y, page(m))
        }
        val routes = (root["route"] as? List<*>).orEmpty().mapNotNull { t ->
            val m = t as? Map<*, *> ?: return@mapNotNull null
            val points = (m["points"] as? List<*>).orEmpty().map { p ->
                val xy = p as? List<*> ?: return@mapNotNull null
                if (xy.size != 2) return@mapNotNull null
                RoutePoint(fraction(xy[0]) ?: return@mapNotNull null, fraction(xy[1]) ?: return@mapNotNull null)
            }
            if (points.size < 2) return@mapNotNull null
            val colour = (m["colour"] as? String)?.takeIf { isColour(it) } ?: ""
            Route(m["name"] as? String ?: "", colour, points, page(m))
        }
        val scale = (root["scale"] as? Map<*, *>)?.let { m ->
            val metres = (m["metres"] as? Number)?.toDouble()?.takeIf { it > 0 && it.isFinite() } ?: return@let null
            val x1 = fraction(m["x1"]) ?: return@let null
            val y1 = fraction(m["y1"]) ?: return@let null
            val x2 = fraction(m["x2"]) ?: return@let null
            val y2 = fraction(m["y2"]) ?: return@let null
            if (x1 == x2 && y1 == y2) return@let null
            Scale(x1, y1, x2, y2, metres, page(m))
        }
        val ocr = (root["ocr"] as? Map<*, *>)?.let { o ->
            val words = o["words"] as? String ?: return@let null
            Ocr(o["source"] as? String ?: "", o["date"] as? String ?: "", words)
        }
        return Sidecar(document, topos, routes, scale, ocr)
    }

    private fun fraction(v: Any?): Double? = (v as? Number)?.toDouble()?.takeIf { it in 0.0..1.0 }
    private fun page(m: Map<*, *>): Int? = (m["page"] as? Number)?.toInt()?.takeIf { it >= 1 }
    fun isColour(s: String) = s.length == 7 && s[0] == '#' && s.drop(1).all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }

    /**
     * The file's text, in the form the manager writes (which reads it back). Anything it held that
     * the app doesn't know about (other keys, invalid entries) isn't kept.
     */
    fun write(s: Sidecar): String = buildString {
        append("# Written by the Caving app (Caving Manager writes the same form).\n")
        append("# [[topo]]: rigging topos marked on this document. [[route]]: routes drawn on it.\n")
        append("# Positions are fractions of the width and height from the top left; page: for PDFs.\n")
        append("# [scale]: two points on the scale bar (fractions) and the distance between them in metres.\n")
        append("# [ocr]: text found in the document, one word per line: page, x, y, width, height, word.\n\n")
        append("document = ${quote(s.document)}\n")
        for (t in s.topos) {
            append("\n[[topo]]\nfile = ${quote(t.file)}\n")
            if (t.label.isNotEmpty()) append("label = ${quote(t.label)}\n")
            append("x = ${number(t.x)}\ny = ${number(t.y)}\n")
            t.page?.let { append("page = $it\n") }
        }
        for (r in s.routes) {
            append("\n[[route]]\n")
            if (r.name.isNotEmpty()) append("name = ${quote(r.name)}\n")
            if (r.colour.isNotEmpty()) append("colour = ${quote(r.colour)}\n")
            append(r.points.joinToString(", ", "points = [", "]\n") { "[${number(it.x)}, ${number(it.y)}]" })
            r.page?.let { append("page = $it\n") }
        }
        s.scale?.let { c ->
            append("\n[scale]\nx1 = ${number(c.x1)}\ny1 = ${number(c.y1)}\nx2 = ${number(c.x2)}\ny2 = ${number(c.y2)}\n")
            append("metres = ${number(c.metres)}\n")
            c.page?.let { append("page = $it\n") }
        }
        s.ocr?.let { o ->
            append("\n[ocr]\nsource = ${quote(o.source)}\ndate = ${quote(o.date)}\nwords = \"\"\"\n")
            append(o.words.replace("\\", "\\\\").replace("\"", "\\\""))
            append("\"\"\"\n")
        }
    }

    /** Up to 5 decimals (about 0.3 px on a 30000 px scan), always with a decimal point. */
    private fun number(v: Double): String {
        val t = String.format(java.util.Locale.ROOT, "%.5f", v).trimEnd('0')
        return if (t.endsWith('.')) t + "0" else t
    }

    private fun quote(s: String): String = buildString {
        append('"')
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\t' -> append("\\t")
            c == '\r' -> append("\\r")
            c < ' ' || c == '\u007f' -> append(String.format(java.util.Locale.ROOT, "\\u%04x", c.code))
            else -> append(c)
        }
        append('"')
    }

    /** Library path [path] as seen from library folder [dir], e.g. "../Topos/P1.pdf". */
    fun relativeTo(dir: String, path: String): String {
        val d = dir.split('/').filter { it.isNotEmpty() }
        val p = path.split('/').filter { it.isNotEmpty() }
        val common = d.zip(p).takeWhile { (a, b) -> a == b }.size
        return (List(d.size - common) { ".." } + p.drop(common)).joinToString("/")
    }

    /** Resolves [rel] against library folder [dir]; null if it climbs out of the library. */
    fun resolve(dir: String, rel: String): String? {
        val parts = dir.split('/').filter { it.isNotEmpty() }.toMutableList()
        for (c in rel.split('/')) when (c) {
            "", "." -> Unit
            ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.size - 1)
            else -> parts += c
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("/")
    }
}

/**
 * Enough TOML for sidecar files: key/value pairs, `[table]` and `[[array of tables]]` headers,
 * all four string forms, numbers, booleans, arrays and inline tables. Tables are kept by their
 * header text (no nesting of dotted names); dates are kept as strings. Throws on bad input.
 */
internal class MiniToml(private val s: String) {
    private var i = 0

    fun parse(): Map<String, Any> {
        val root = LinkedHashMap<String, Any>()
        var current: MutableMap<String, Any> = root
        while (true) {
            skipBlank()
            if (i >= s.length) return root
            if (s[i] == '[') {
                val array = s.startsWith("[[", i)
                i += if (array) 2 else 1
                val end = s.indexOf(if (array) "]]" else "]", i)
                require(end > i) { "bad table header" }
                val name = s.substring(i, end).trim().removeSurrounding("\"")
                i = end + if (array) 2 else 1
                val table = LinkedHashMap<String, Any>()
                if (array) {
                    @Suppress("UNCHECKED_CAST")
                    val list = root.getOrPut(name) { ArrayList<Any>() } as? MutableList<Any> ?: error("$name isn't an array")
                    list += table
                } else {
                    root[name] = table
                }
                current = table
                endOfLine()
            } else {
                val key = key()
                skipSpaces()
                require(i < s.length && s[i] == '=') { "expected =" }
                i++
                skipSpaces()
                current[key] = value()
                endOfLine()
            }
        }
    }

    private fun key(): String = when (s[i]) {
        '"' -> basic()
        '\'' -> literal()
        else -> {
            val start = i
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] in "_-.")) i++
            require(i > start) { "expected a key" }
            s.substring(start, i)
        }
    }

    private fun value(): Any {
        require(i < s.length) { "expected a value" }
        return when {
            s.startsWith("\"\"\"", i) -> multiline("\"\"\"", escapes = true)
            s.startsWith("'''", i) -> multiline("'''", escapes = false)
            s[i] == '"' -> basic()
            s[i] == '\'' -> literal()
            s[i] == '[' -> array()
            s[i] == '{' -> inlineTable()
            else -> {
                val start = i
                while (i < s.length && s[i] !in ",]}#\r\n" && !(s[i] == ' ' && !looksLikeDateTime(start))) i++
                val raw = s.substring(start, i).trim()
                when (raw) {
                    "true" -> true
                    "false" -> false
                    else -> raw.replace("_", "").let { n -> n.toLongOrNull() ?: n.toDoubleOrNull() } ?: raw.also {
                        require(raw.isNotEmpty() && raw[0].isDigit()) { "bad value $raw" }
                    }
                }
            }
        }
    }

    /** `1979-05-27 07:32:00`: a space inside a date-time. */
    private fun looksLikeDateTime(start: Int) = i - start == 10 && s[start + 4] == '-' && i + 1 < s.length && s[i + 1].isDigit()

    private fun basic(): String {
        i++ // opening quote
        val sb = StringBuilder()
        while (true) {
            require(i < s.length && s[i] != '\n') { "unterminated string" }
            val c = s[i++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> escape(sb)
                else -> sb.append(c)
            }
        }
    }

    private fun literal(): String {
        val end = s.indexOf('\'', i + 1)
        require(end > i && s.substring(i + 1, end).none { it == '\n' }) { "unterminated string" }
        return s.substring(i + 1, end).also { i = end + 1 }
    }

    private fun multiline(quote: String, escapes: Boolean): String {
        i += 3
        if (s.startsWith("\r\n", i)) i += 2 else if (s.startsWith("\n", i)) i++
        val sb = StringBuilder()
        while (true) {
            require(i < s.length) { "unterminated string" }
            if (s.startsWith(quote, i)) {
                i += 3
                return sb.toString()
            }
            val c = s[i++]
            if (escapes && c == '\\') {
                // A backslash at the end of a line joins it to the next non-blank text.
                if (i < s.length && (s[i] == '\n' || s[i] == '\r' || s[i] == ' ')) {
                    while (i < s.length && s[i].isWhitespace()) i++
                } else {
                    escape(sb)
                }
            } else {
                sb.append(c)
            }
        }
    }

    private fun escape(sb: StringBuilder) {
        require(i < s.length) { "bad escape" }
        when (val e = s[i++]) {
            'n' -> sb.append('\n')
            't' -> sb.append('\t')
            'r' -> sb.append('\r')
            'b' -> sb.append('\b')
            'f' -> sb.append('\u000C')
            '"' -> sb.append('"')
            '\\' -> sb.append('\\')
            'u', 'U' -> {
                val n = if (e == 'u') 4 else 8
                require(i + n <= s.length) { "bad escape" }
                sb.appendCodePoint(s.substring(i, i + n).toInt(16))
                i += n
            }
            else -> error("bad escape \\$e")
        }
    }

    private fun array(): List<Any> {
        i++
        val out = ArrayList<Any>()
        while (true) {
            skipBlank()
            require(i < s.length) { "unterminated array" }
            if (s[i] == ']') {
                i++
                return out
            }
            out += value()
            skipBlank()
            if (i < s.length && s[i] == ',') i++
        }
    }

    private fun inlineTable(): Map<String, Any> {
        i++
        val out = LinkedHashMap<String, Any>()
        while (true) {
            skipSpaces()
            require(i < s.length) { "unterminated table" }
            if (s[i] == '}') {
                i++
                return out
            }
            val k = key()
            skipSpaces()
            require(i < s.length && s[i] == '=') { "expected =" }
            i++
            skipSpaces()
            out[k] = value()
            skipSpaces()
            if (i < s.length && s[i] == ',') i++
        }
    }

    private fun skipSpaces() {
        while (i < s.length && (s[i] == ' ' || s[i] == '\t')) i++
    }

    /** Spaces, newlines and comments. */
    private fun skipBlank() {
        while (i < s.length) {
            when (s[i]) {
                ' ', '\t', '\r', '\n' -> i++
                '#' -> while (i < s.length && s[i] != '\n') i++
                else -> return
            }
        }
    }

    /** Only a comment may follow a value or header on its line. */
    private fun endOfLine() {
        skipSpaces()
        if (i < s.length && s[i] == '#') while (i < s.length && s[i] != '\n') i++
        if (i < s.length && s[i] == '\r') i++
        require(i >= s.length || s[i] == '\n') { "unexpected text after a value" }
    }
}
