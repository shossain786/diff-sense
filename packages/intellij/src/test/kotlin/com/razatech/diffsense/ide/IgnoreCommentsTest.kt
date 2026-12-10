package com.razatech.diffsense.ide

import com.intellij.lang.ASTNode
import com.intellij.lang.Language
import com.intellij.lang.LanguageParserDefinitions
import com.intellij.lang.ParserDefinition
import com.intellij.lexer.LexerBase
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.project.Project
import com.intellij.psi.FileViewProvider
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.TokenSet
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.razatech.diffsense.engine.ChangeKind
import com.razatech.diffsense.engine.CompareOptions
import com.razatech.diffsense.engine.FileInput
import com.razatech.diffsense.engine.compare

private val COMMENT = IElementType("TEST_COMMENT", Language.ANY)
private val STRING = IElementType("TEST_STRING", Language.ANY)
private val CODE = IElementType("TEST_CODE", Language.ANY)

/** A tiny C-style lexer: `//` and `/* */` comments, `"strings"` with escapes, everything else is code. */
private class TestLexer : LexerBase() {
    private var buf: CharSequence = ""
    private var end = 0
    private var start = 0
    private var tokEnd = 0
    private var type: IElementType? = null

    override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int) {
        buf = buffer; end = endOffset; tokEnd = startOffset; advance()
    }
    override fun getState() = 0
    override fun getTokenType() = type
    override fun getTokenStart() = start
    override fun getTokenEnd() = tokEnd
    override fun getBufferSequence() = buf
    override fun getBufferEnd() = end
    override fun advance() {
        start = tokEnd
        if (start >= end) { type = null; return }
        var i = start
        when {
            buf.startsWith("//", i) -> { while (i < end && buf[i] != '\n') i++; type = COMMENT }
            buf.startsWith("/*", i) -> { val k = buf.indexOf("*/", i + 2); i = if (k < 0) end else k + 2; type = COMMENT }
            buf[i] == '"' -> {
                i++
                while (i < end && buf[i] != '"') { if (buf[i] == '\\') i++; i++ }
                i = minOf(i + 1, end); type = STRING
            }
            else -> {
                while (i < end && !buf.startsWith("//", i) && !buf.startsWith("/*", i) && buf[i] != '"') i++
                type = CODE
            }
        }
        tokEnd = i
    }
}

private class TestDefinition : ParserDefinition {
    override fun createLexer(project: Project?) = TestLexer()
    override fun getCommentTokens() = TokenSet.create(COMMENT)
    override fun getStringLiteralElements() = TokenSet.create(STRING)
    override fun createParser(project: Project?) = throw UnsupportedOperationException()
    override fun getFileNodeType() = throw UnsupportedOperationException()
    override fun createElement(node: ASTNode?) = throw UnsupportedOperationException()
    override fun createFile(viewProvider: FileViewProvider) = throw UnsupportedOperationException()
}

/** "Ignore comments" (#23). Plain-text files get the test lexer above, standing in for a real language's. */
class IgnoreCommentsTest : BasePlatformTestCase() {
    override fun setUp() {
        super.setUp()
        LanguageParserDefinitions.INSTANCE.addExplicitExtension(PlainTextLanguage.INSTANCE, TestDefinition(), testRootDisposable)
    }

    private fun lexing() = CommentFilter.lexingFor(project, "code.txt")!!
    private fun modified(r: com.razatech.diffsense.engine.ComparisonResult) =
        r.changes.filter { it.kind != ChangeKind.UNCHANGED }.map { Triple(it.path, it.before, it.after) }

    fun testStripKeepsCodeStringsAndDirectivesAndMapsLines() {
        val text = listOf(
            "val url = \"http://x // not a comment\" // note", // 1
            "// only a comment",                                // 2
            "/* block",                                         // 3
            "   comment */",                                    // 4
            "",                                                 // 5
            "f() // @ts-ignore",                                // 6
            "/* a */ g() /* b */",                              // 7
        ).joinToString("\n")
        val v = CommentFilter.strip(text, lexing())
        assertEquals(
            listOf("val url = \"http://x // not a comment\"", "", "f() // @ts-ignore", " g()"),
            v.text.split("\n"),
        )
        assertEquals(listOf(1, 5, 6, 7), v.lineMap.toList())
    }

    fun testCodeChangeOnACommentedLineStillShows() {
        val r = DiffSenseRunner.compareWithoutComments(project,
            Side("a.txt", "return 1; // old note\n"), Side("a.txt", "return 2; // new note\n"), CompareOptions())
        assertEquals(listOf(Triple("L1", "return 1;", "return 2;")), modified(r))
    }

    fun testCommentOnlyEditsAreNotChanges() {
        val left = "a()\n// old\n/** Doc\n * old */\nb() // x\n"
        val right = "a()\n// new, and longer\n/** Doc\n * rewritten\n * more */\nb() // y\n"
        val r = DiffSenseRunner.compareWithoutComments(project, Side("a.txt", left), Side("a.txt", right), CompareOptions())
        assertEquals(emptyList<Any>(), modified(r))
        assertEquals(2, compare(FileInput("a.txt", "x // 1\n"), FileInput("a.txt", "x // 2\n")).stats.modified +
            compare(FileInput("a.txt", "y // 1\n"), FileInput("a.txt", "y // 2\n")).stats.modified)
    }

    fun testLineNumbersPointAtTheOriginalFiles() {
        val left = "// header\n// more\nfoo(1)\nkeep()\n"
        val right = "// header\nfoo(1)\nkeep()\nadded()\n"
        val r = DiffSenseRunner.compareWithoutComments(project, Side("a.txt", left), Side("a.txt", right), CompareOptions())
        assertEquals(listOf(Triple("L4", com.razatech.diffsense.engine.Absent, "added()")), modified(r))

        val r2 = DiffSenseRunner.compareWithoutComments(project,
            Side("a.txt", "// a\n// b\nfoo(1)\n"), Side("a.txt", "foo(2)\n"), CompareOptions())
        assertEquals(listOf(Triple("L3", "foo(1)", "foo(2)")), modified(r2))
    }

    fun testDirectiveChangesStillShow() {
        val r = DiffSenseRunner.compareWithoutComments(project,
            Side("a.txt", "f() // @ts-ignore\n"), Side("a.txt", "f() // @ts-expect-error\n"), CompareOptions())
        assertEquals(1, r.stats.modified)
    }

    fun testUnsupportedLanguageFallsBackToTheNormalDiff() {
        val r = DiffSenseRunner.compareWithoutComments(project,
            Side("a.unknownext", "x // 1\n"), Side("a.unknownext", "x // 2\n"), CompareOptions())
        assertEquals(1, r.stats.modified)
        assertTrue(r.warnings.joinToString(), r.warnings.any { it.contains("not available") })
    }

    fun testToggleRerunsThroughTheRunnerAndPanel() {
        val a = myFixture.tempDirFixture.createFile("c-a.txt", "run() // old\n")
        val b = myFixture.tempDirFixture.createFile("c-b.txt", "run() // new\n")
        DiffSenseRunner.run(project, { Side.of(a, 1 shl 20) to Side.of(b, 1 shl 20) }, openDiff = false)
        val session = DiffSenseSession.getInstance(project)
        val first = session.last!!
        assertFalse(first.ignoreComments)
        assertEquals(1, first.result.stats.modified)

        val panel = SummaryPanel(project)
        panel.update(first)
        assertTrue(panel.ignoreComments.isEnabled)
        assertFalse(panel.ignoreComments.isSelected)

        DiffSenseRunner.rerun(project, first, first.forced, ignoreComments = true)
        val second = session.last!!
        assertTrue(second.ignoreComments)
        assertEquals(0, second.result.stats.modified)
        assertEquals("run() // new", second.right.text.trim()) // the sides themselves are untouched
        panel.update(second)
        assertTrue(panel.ignoreComments.isSelected)

        // Toggling Ignore case keeps Ignore comments on.
        DiffSenseRunner.rerun(project, second, second.forced.copy(ignoreCase = true))
        assertTrue(session.last!!.ignoreComments)
    }

    fun testPanelStateForJavaAndStructuredFormats() {
        val panel = SummaryPanel(project)
        val java = compare(FileInput("A.java", "class A { int x = 1; }"), FileInput("A.java", "class A { int x = 2; }"))
        panel.update(Analysis(java, Side("A.java", ""), Side("A.java", ""), CompareOptions()))
        assertTrue("Java always ignores comments", panel.ignoreComments.isSelected)
        assertFalse(panel.ignoreComments.isEnabled)

        val json = compare(FileInput("a.json", "{}"), FileInput("b.json", """{"a":1}"""))
        panel.update(Analysis(json, Side("a.json", ""), Side("b.json", ""), CompareOptions()))
        assertFalse(panel.ignoreComments.isEnabled)
        assertFalse(panel.ignoreComments.isSelected)
    }
}
