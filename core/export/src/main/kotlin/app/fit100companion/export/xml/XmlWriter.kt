package app.fit100companion.export.xml

import java.math.BigDecimal
import java.math.RoundingMode

/** A minimal, dependency-free streaming XML writer with indentation and escaping. */
class XmlWriter {
    private val out = StringBuilder("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
    private val open = ArrayDeque<String>()
    private var childrenWritten = ArrayDeque<Boolean>()

    fun element(name: String, vararg attributes: Pair<String, String?>, body: XmlWriter.() -> Unit) {
        startTag(name, attributes)
        open.addLast(name)
        childrenWritten.addLast(false)
        body()
        open.removeLast()
        val hadChildren = childrenWritten.removeLast()
        if (hadChildren) indent()
        out.append("</").append(name).append(">\n")
    }

    /** A leaf element with text content; skipped when [text] is null. */
    fun text(name: String, text: String?, vararg attributes: Pair<String, String?>) {
        if (text == null) return
        markChild()
        indent()
        out.append('<').append(name)
        appendAttributes(attributes)
        out.append('>').append(escape(text)).append("</").append(name).append(">\n")
    }

    override fun toString(): String {
        check(open.isEmpty()) { "unclosed elements: $open" }
        return out.toString()
    }

    private fun startTag(name: String, attributes: Array<out Pair<String, String?>>) {
        markChild()
        indent()
        out.append('<').append(name)
        appendAttributes(attributes)
        out.append(">\n")
    }

    private fun appendAttributes(attributes: Array<out Pair<String, String?>>) {
        for ((key, value) in attributes) {
            if (value != null) out.append(' ').append(key).append("=\"").append(escape(value)).append('"')
        }
    }

    private fun markChild() {
        if (childrenWritten.isNotEmpty()) {
            childrenWritten.removeLast()
            childrenWritten.addLast(true)
        }
    }

    private fun indent() {
        repeat(open.size) { out.append("  ") }
    }

    companion object {
        fun escape(text: String): String = buildString(text.length) {
            for (c in text) {
                when (c) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&apos;")
                    else -> if (c < ' ' && c != '\n' && c != '\t' && c != '\r') append(' ') else append(c)
                }
            }
        }

        /** Formats a number without exponent and without trailing zeros. */
        fun decimal(value: Double, maxFractionDigits: Int): String =
            BigDecimal.valueOf(value).setScale(maxFractionDigits, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    }
}
