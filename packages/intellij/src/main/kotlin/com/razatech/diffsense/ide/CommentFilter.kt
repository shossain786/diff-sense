package com.razatech.diffsense.ide

import com.intellij.lang.LanguageParserDefinitions
import com.intellij.lexer.Lexer
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.project.Project
import com.intellij.psi.tree.TokenSet

/**
 * The code of a file with its comments taken out, for "Ignore comments". [lineMap] gives, for each line of
 * [text] (0-based), the 1-based line of the original file it came from, so results can point at real lines.
 */
class CodeView(val text: String, val lineMap: IntArray)

/**
 * Removes comments using the IDE's own lexer for the file's language, so a comment marker inside a string is
 * never mistaken for a comment. Languages without a lexer in this IDE are not supported (no guessing).
 */
object CommentFilter {
    /**
     * Comments that tools act on stay, so changing them still shows up: type-checker and linter suppressions,
     * formatter switches, IDE inspections, Go directives, SQL optimizer hints and shebang lines.
     */
    private val DIRECTIVE = Regex(
        """^\s*(#!|/\*\+|--\+)""" +
            """|\b(type:\s*ignore|noqa|pylint:|mypy:|pyright:|fmt:\s*(off|on|skip)|isort:\s*skip|""" +
            """eslint-(disable|enable)|prettier-ignore|""" +
            """istanbul\s+ignore|c8\s+ignore|noinspection|NOSONAR|nolint|ktlint-disable|language=)""" +
            """|@ts-(ignore|expect-error|nocheck)|^\s*//go:""",
        RegexOption.IGNORE_CASE,
    )

    class Lexing(val lexer: Lexer, val comments: TokenSet)

    /** The lexer and comment tokens for [fileName]'s language, or null when this IDE has none. */
    fun lexingFor(project: Project, fileName: String): Lexing? {
        val language = (FileTypeManager.getInstance().getFileTypeByFileName(fileName) as? LanguageFileType)?.language
            ?: return null
        val definition = LanguageParserDefinitions.INSTANCE.forLanguage(language) ?: return null
        val comments = definition.commentTokens
        if (comments.types.isEmpty()) return null
        return Lexing(definition.createLexer(project), comments)
    }

    fun isDirective(comment: CharSequence) = DIRECTIVE.containsMatchIn(comment)

    /**
     * Takes the comments out of [text]. A line that held only comments is dropped; a line with code keeps its
     * code (trailing spaces left by a removed comment are trimmed). Line breaks inside block comments are kept
     * while scanning, so every remaining line maps back to its original line.
     */
    fun strip(text: String, lexing: Lexing): CodeView {
        val out = StringBuilder(text.length)
        val touched = HashSet<Int>() // original lines (0-based) that lost a comment
        var line = 0
        lexing.lexer.start(text)
        while (lexing.lexer.tokenType != null) {
            val start = lexing.lexer.tokenStart
            val end = lexing.lexer.tokenEnd
            val token = text.subSequence(start, end)
            if (lexing.lexer.tokenType in lexing.comments && !isDirective(token)) {
                touched.add(line)
                for (ch in token) if (ch == '\n') { out.append('\n'); line++; touched.add(line) }
            } else {
                out.append(token)
                for (ch in token) if (ch == '\n') line++
            }
            lexing.lexer.advance()
        }
        val original = text.split('\n')
        val stripped = out.toString().split('\n')
        val keptLines = ArrayList<String>()
        val map = ArrayList<Int>()
        for (i in stripped.indices) {
            val code = if (i in touched) stripped[i].trimEnd() else stripped[i]
            val commentOnly = i in touched && code.isBlank() && original.getOrElse(i) { "" }.isNotBlank()
            if (commentOnly) continue
            keptLines.add(code)
            map.add(i + 1)
        }
        return CodeView(keptLines.joinToString("\n"), map.toIntArray())
    }
}
