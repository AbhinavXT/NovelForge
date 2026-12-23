package com.abhinavxt.novelforge.util

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android's ICU regex engine rejects unescaped `}` and `]` outside a character class (the JVM accepts them), which
 * crashed class initialisers on device. This scans every regex literal in app/src/main for those. Device check:
 * open Make audiobook and press Create.
 */
class RegexPortabilityTest {
    private val call = Regex("""(?:Regex|Pattern\.compile)\(\s*(\"\"\"(.*?)\"\"\"|\"((?:[^\"\\\n]|\\.)*)\")""", RegexOption.DOT_MATCHES_ALL)

    private fun unescapeKotlin(s: String) = s.replace("\\\\", "\u0000").replace("\\\"", "\"").replace("\\t", "\t").replace("\\n", "\n")
        .replace(Regex("""\\u([0-9a-fA-F]{4})""")) { it.groupValues[1].toInt(16).toChar().toString() }.replace("\u0000", "\\")

    /** Returns problems of [p] under ICU rules: a bare `}` or `]` outside a set. */
    private fun problems(p: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        var depth = 0
        var quant = false
        while (i < p.length) {
            val c = p[i]
            when {
                c == '\\' -> {
                    if (i + 2 < p.length && p[i + 1] in "pPxN" && p[i + 2] == '{') i = p.indexOf('}', i).takeIf { it >= 0 } ?: p.length else i++
                }
                c == '[' -> depth++
                c == ']' && depth > 0 -> depth--
                c == ']' -> out += "bare ] at $i"
                depth > 0 -> {}
                c == '{' -> quant = Regex("""\{\d+(,\d*)?\}""").matchesAt(p, i)
                c == '}' && !quant -> out += "bare } at $i"
                c == '}' -> quant = false
            }
            i++
        }
        return out
    }

    @Test fun regexLiteralsAvoidBareBracesAndBrackets() {
        val root = File("src/main/java").takeIf { it.isDirectory } ?: File("app/src/main/java")
        val bad = ArrayList<String>()
        root.walkTopDown().filter { it.extension == "kt" }.forEach { f ->
            for (m in call.findAll(f.readText())) {
                val raw = m.groupValues[2].ifEmpty { m.groupValues[3] }
                val p = (if (m.groupValues[1].startsWith("\"\"\"")) raw else unescapeKotlin(raw)).replace(Regex("""\$\{[^}]*\}"""), "X")
                if (p.contains('$')) { /* templated: check the literal parts only */ }
                problems(p).forEach { bad += "${f.name}: $p -> $it" }
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun namingPatternTokenRegexEscapesItsBrace() {
        val src = File("src/main/java/com/abhinavxt/novelforge/data/tts/export/NamingPattern.kt").readText()
        assertTrue(src.contains("""(?::(0+))?\\}"""))
    }
}
