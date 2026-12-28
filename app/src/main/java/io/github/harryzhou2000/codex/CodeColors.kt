package io.github.harryzhou2000.codex

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString

private val codeWords = ("abstract as async await break case catch class const continue data def do else enum " +
    "export extends false final finally for from fun function guard if impl import in interface is let match " +
    "new nil None null object override package private protected public raise return self static struct suspend " +
    "switch this throw true try type val var void when where while yield False True fn mut pub use func").split(' ').toSet()
private val hashComments = setOf("python", "py", "ruby", "rb", "bash", "shell", "sh", "zsh", "powershell", "ps1", "yaml", "yml")
private val slashComments = setOf("kt", "kotlin", "java", "js", "jsx", "javascript", "ts", "tsx", "typescript",
    "c", "cpp", "c++", "cs", "csharp", "c#", "go", "rust", "rs", "swift", "dart", "json", "jsonc")

// Keep fenced code byte-for-byte selectable. Bound the work for long logs and generated files.
internal fun highlight(source: String, language: String, dark: Boolean): AnnotatedString {
    val diff = language == "diff" || language == "patch"
    val hash = language in hashComments
    if (source.length > 24_000 || !diff && !hash && language !in slashComments) return AnnotatedString(source)
    val keyword = SpanStyle(color = if (dark) Color(0xffd4acfc) else Color(0xff8241ac))
    val literal = SpanStyle(color = if (dark) Color(0xff90d6ad) else Color(0xff15704b))
    val call = SpanStyle(color = if (dark) Color(0xff93c5ff) else Color(0xff155eac))
    val comment = SpanStyle(color = if (dark) Color(0xffa2a7ae) else Color(0xff64696f))
    val removed = SpanStyle(color = if (dark) Color(0xffffa59d) else Color(0xffad3b34))
    return buildAnnotatedString {
        append(source)
        var i = 0
        while (i < source.length) {
            val start = i
            val c = source[i++]
            val style = when {
                diff -> {
                    i = source.indexOf('\n', start).let { if (it < 0) source.length else it + 1 }
                    when (c) { '+' -> literal; '-' -> removed; '@' -> call; else -> null }
                }
                (hash && c == '#') || (!hash && c == '/' && source.getOrNull(i) == '/') -> {
                    i = source.indexOf('\n', i).let { if (it < 0) source.length else it }
                    comment
                }
                c == '"' || c == '\'' || c == '`' -> {
                    while (i < source.length && source[i] != '\n') {
                        val next = source[i++]
                        if (next == c) break
                        if (next == '\\' && i < source.length) i++
                    }
                    if (source.getOrNull(i) == ':') call else literal
                }
                c.isLetterOrDigit() || c == '_' -> {
                    while (i < source.length && (source[i].isLetterOrDigit() || source[i] == '_')) i++
                    when {
                        c.isDigit() -> removed
                        source.substring(start, i) in codeWords -> keyword
                        source.getOrNull(i) == '(' -> call
                        else -> null
                    }
                }
                else -> null
            }
            if (style != null) addStyle(style, start, i)
        }
    }
}
