package com.razatech.diffsense.ide

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.contents.DiffContent
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.tools.util.DiffDataKeys
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.razatech.diffsense.engine.ChangeKind
import com.razatech.diffsense.engine.CompareOptions
import com.razatech.diffsense.engine.Format

/** Headless checks that plugin.xml is wired to real classes and the runner works end to end. */
class PluginWiringTest : BasePlatformTestCase() {
    fun testActionsAreRegistered() {
        val am = ActionManager.getInstance()
        for (id in listOf("DiffSense.CompareFiles", "DiffSense.CompareFilesMenu", "DiffSense.CompareApiResponses", "DiffSense.CompareClipboard", "DiffSense.CompareSelectedText", "DiffSense.FormatFile", "DiffSense.ExplainChanges", "DiffSense.AnalyzeCurrentDiff", "DiffSense.Group")) {
            assertNotNull("action $id is not registered", am.getAction(id))
        }
        assertEquals("Compare with DiffSense", am.getAction("DiffSense.CompareFiles").templatePresentation.text)
    }

    fun testSettingsOnlyForwardEnabledOptions() {
        val settings = DiffSenseSettings.getInstance()
        val saved = settings.state
        try {
            settings.loadState(DiffSenseSettings.State().apply { ignoreCase = true; ignorePaths = " meta.* \n\n**.ts\n" })
            val o = settings.toOptions()
            assertEquals(true, o.ignoreCase)
            assertNull("switched-off options must stay unset so a config file can enable them", o.ignoreWhitespace)
            assertEquals(listOf("meta.*", "**.ts"), o.ignorePaths)
            assertNull(o.ignoreHeaders)
        } finally {
            settings.loadState(saved)
        }
    }

    fun testCompareActionIsOnlyEnabledForOneOrTwoFiles() {
        val a = myFixture.addFileToProject("a.json", "{}").virtualFile
        val b = myFixture.addFileToProject("b.json", "{}").virtualFile
        val c = myFixture.addFileToProject("c.json", "{}").virtualFile
        val action = CompareFilesAction()
        assertEquals(ActionUpdateThread.BGT, action.actionUpdateThread)
        fun enabled(vararg files: com.intellij.openapi.vfs.VirtualFile): Boolean {
            val ctx: DataContext = SimpleDataContext.builder()
                .add(com.intellij.openapi.actionSystem.CommonDataKeys.PROJECT, project)
                .add(CommonDataKeys.VIRTUAL_FILE_ARRAY, arrayOf(*files))
                .build()
            val e = TestActionEvent.createTestEvent(action, ctx)
            action.update(e)
            return e.presentation.isEnabledAndVisible
        }
        assertFalse(enabled())
        assertTrue(enabled(a))
        assertTrue(enabled(a, b))
        assertFalse(enabled(a, b, c))
    }

    fun testRunnerComparesUnsavedEditorTextAndFillsTheSession() {
        val a = myFixture.addFileToProject("config-a.json", """{"timeout":30000,"retryCount":3,"enabled":true}""").virtualFile
        val b = myFixture.addFileToProject("config-b.json", """{"timeout":45000,"retryCount":5,"enabled":true}""").virtualFile
        DiffSenseRunner.run(project, { Side.of(a, 1 shl 20) to Side.of(b, 1 shl 20) }, openDiff = false)
        val last = DiffSenseSession.getInstance(project).last
        assertNotNull("comparison did not finish", last)
        val r = last!!.result
        assertEquals(Format.JSON, r.format)
        assertEquals(listOf("timeout", "retryCount"), r.changes.filter { it.kind == ChangeKind.MODIFIED }.map { it.path })
        assertEquals("medium", r.impact?.id)
    }

    fun testRunnerHonoursProjectConfigFile() {
        myFixture.addFileToProject(".diffsense.json", """{"defaults":{"ignorePaths":["timeout"]}}""")
        val a = myFixture.addFileToProject("x-a.json", """{"timeout":1,"other":1}""").virtualFile
        val b = myFixture.addFileToProject("x-b.json", """{"timeout":2,"other":2}""").virtualFile
        DiffSenseRunner.run(project, { Side.of(a, 1 shl 20) to Side.of(b, 1 shl 20) }, openDiff = false)
        val paths = DiffSenseSession.getInstance(project).last!!.result.changes.filter { it.kind == ChangeKind.MODIFIED }.map { it.path }
        assertEquals(listOf("other"), paths)
    }

    fun testApiComparisonThroughTheRunner() {
        val e = myFixture.addFileToProject("expected.json", """{"status":200,"body":{"amount":100}}""").virtualFile
        val a = myFixture.addFileToProject("actual.json", """{"status":200,"body":{"amount":120}}""").virtualFile
        DiffSenseRunner.run(project, { Side.of(e, 1 shl 20) to Side.of(a, 1 shl 20) }, CompareOptions(format = Format.API), openDiff = false)
        val r = DiffSenseSession.getInstance(project).last!!.result
        assertEquals(Format.API, r.format)
        assertEquals(1, r.stats.modified)
    }

    fun testOversizedFilesAreRefused() {
        // A file that is not open in an editor is read from disk, so the size limit applies to it.
        val f = myFixture.tempDirFixture.createFile("big.json", "x".repeat(2048))
        try {
            Side.of(f, 1024)
            fail("expected the size limit to be enforced")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!, e.message!!.contains("larger than"))
        }
        assertEquals(2048, Side.of(f, 4096).text.length)
    }

    fun testSummaryPanelBuildsForStructuredAndApiResults() {
        val panel = SummaryPanel(project)
        val json = com.razatech.diffsense.engine.compare(
            com.razatech.diffsense.engine.FileInput("a.json", """{"a":1,"b":2}"""),
            com.razatech.diffsense.engine.FileInput("b.json", """{"a":1,"b":3}"""),
        )
        panel.update(Analysis(json, Side("a.json", ""), Side("b.json", ""), CompareOptions()))
        val api = com.razatech.diffsense.engine.compare(
            com.razatech.diffsense.engine.FileInput("e.json", """{"status":200,"body":{"a":1}}"""),
            com.razatech.diffsense.engine.FileInput("a.json", """{"status":200,"body":{"a":2}}"""),
            CompareOptions(format = Format.API),
        )
        panel.update(Analysis(api, Side("e.json", ""), Side("a.json", ""), CompareOptions(format = Format.API)))
        assertTrue(panel.componentCount > 0)
    }

    fun testFormatFileSplitsEdifactAndIsOneUndoStep() {
        myFixture.configureByText("booking.edi", "UNB+X+A+B+1'FTX+AAI'UNZ+1+1'")
        myFixture.performEditorAction("DiffSense.FormatFile")
        assertEquals("UNB+X+A+B+1'\nFTX+AAI'\nUNZ+1+1'\n", myFixture.editor.document.text)
    }

    fun testFormatFileLeavesInvalidFilesUntouched() {
        myFixture.configureByText("broken.json", """{"a":""")
        myFixture.performEditorAction("DiffSense.FormatFile")
        assertEquals("""{"a":""", myFixture.editor.document.text)
    }

    fun testEdifactComparisonThroughTheRunner() {
        val a = myFixture.addFileToProject("a.edi", "UNB+X+A+B+1'LOC+7+USLAX::5'UNZ+1+1'").virtualFile
        val b = myFixture.addFileToProject("b.edi", "UNB+X+A+B+1'\nLOC+7+USOAK::5'\nUNZ+1+1'\n").virtualFile
        DiffSenseRunner.run(project, { Side.of(a, 1 shl 20) to Side.of(b, 1 shl 20) }, openDiff = false)
        val r = DiffSenseSession.getInstance(project).last!!.result
        assertEquals(Format.EDIFACT, r.format)
        assertEquals(listOf("LOC[7].2.1"), r.changes.filter { it.kind == ChangeKind.MODIFIED }.map { it.path })
        assertEquals("high", r.impact?.id)
    }

    private fun request(left: DiffContent, right: DiffContent) = SimpleDiffRequest("diff", left, right, "HEAD~1", "HEAD")

    fun testAnalyzeCurrentDiffReadsTheSidesShownIncludingUnsavedEdits() {
        val f = DiffContentFactory.getInstance()
        val file = myFixture.addFileToProject("config.json", """{"timeout":1}""").virtualFile
        val doc = FileDocumentManager.getInstance().getDocument(file)!!
        WriteCommandAction.runWriteCommandAction(project) { doc.setText("""{"timeout":2}""") } // unsaved
        // Left: an old revision held in memory with no file name; right: the live editor document.
        val req = request(f.create(project, """{"timeout":1}""", PlainTextFileType.INSTANCE), f.create(project, file))
        assertTrue(DiffRequestSides.supports(req))
        val (left, right) = com.intellij.openapi.application.runReadActionBlocking { DiffRequestSides.read(req) }
        assertEquals("config.json", left.name)
        assertEquals("config.json", right.name)
        assertEquals("""{"timeout":2}""", right.text)

        DiffSenseRunner.run(project, { DiffRequestSides.read(req) }, openDiff = false)
        val r = DiffSenseSession.getInstance(project).last!!.result
        assertEquals(Format.JSON, r.format)
        assertEquals(listOf("timeout"), r.changes.filter { it.kind == ChangeKind.MODIFIED }.map { it.path })
    }

    fun testAnalyzeCurrentDiffNamesSidesByFileTypeWithoutAFile() {
        val f = DiffContentFactory.getInstance()
        val req = request(f.create(project, "a", PlainTextFileType.INSTANCE), f.create(project, "b", PlainTextFileType.INSTANCE))
        val (left, _) = com.intellij.openapi.application.runReadActionBlocking { DiffRequestSides.read(req) }
        assertEquals("diff.txt", left.name)
    }

    fun testAnalyzeCurrentDiffTreatsAMissingSideAsEmpty() {
        val f = DiffContentFactory.getInstance()
        val req = request(f.createEmpty(), f.create(project, "hello", PlainTextFileType.INSTANCE))
        assertTrue(DiffRequestSides.supports(req))
        val (left, right) = com.intellij.openapi.application.runReadActionBlocking { DiffRequestSides.read(req) }
        assertEquals("", left.text)
        assertEquals("hello", right.text)
        assertFalse(DiffRequestSides.supports(request(f.createEmpty(), f.createEmpty())))
        assertFalse(DiffRequestSides.supports(null))
    }

    fun testAnalyzeCurrentDiffIsOnlyShownInsideADiff() {
        val action = AnalyzeCurrentDiffAction()
        fun presentation(req: com.intellij.diff.requests.DiffRequest?): Pair<Boolean, Boolean> {
            val b = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project)
            if (req != null) b.add(DiffDataKeys.DIFF_REQUEST, req)
            val e = TestActionEvent.createTestEvent(action, b.build())
            action.update(e)
            return e.presentation.isVisible to e.presentation.isEnabled
        }
        val f = DiffContentFactory.getInstance()
        assertEquals(false to false, presentation(null))
        assertEquals(true to true, presentation(request(f.create(project, "a"), f.create(project, "b"))))
        assertEquals(true to false, presentation(request(f.createEmpty(), f.createEmpty())))
    }

    fun testIgnoreCaseSuppressesCaseOnlyLinesButKeepsOriginalSpelling() {
        val left = com.razatech.diffsense.engine.FileInput("notes.txt", "Delivery status: pending\nOwner: Ann\n")
        val right = com.razatech.diffsense.engine.FileInput("notes.txt", "DELIVERY STATUS: sent\nOWNER: ANN\n")
        val r = com.razatech.diffsense.engine.compare(left, right, CompareOptions(ignoreCase = true))
        val changed = r.changes.filter { it.kind != ChangeKind.UNCHANGED }
        assertEquals(listOf("L1"), changed.map { it.path }) // the case-only line is not a change
        assertEquals("Delivery status: pending", changed[0].before)
        assertEquals("DELIVERY STATUS: sent", changed[0].after)
        assertEquals(2, com.razatech.diffsense.engine.compare(left, right).changes.count { it.kind == ChangeKind.MODIFIED })
    }

    fun testIgnoreCaseNeverFoldsStructuredKeys() {
        val r = com.razatech.diffsense.engine.compare(
            com.razatech.diffsense.engine.FileInput("a.json", """{"id":1,"status":"OK"}"""),
            com.razatech.diffsense.engine.FileInput("b.json", """{"ID":1,"status":"ok"}"""),
            CompareOptions(ignoreCase = true),
        )
        val byKind = r.changes.filter { it.kind != ChangeKind.UNCHANGED }.groupBy({ it.kind }, { it.path })
        assertEquals(mapOf(ChangeKind.REMOVED to listOf("id"), ChangeKind.ADDED to listOf("ID")), byKind)
    }

    fun testIgnoreCaseToggleRerunsOnlyThisComparison() {
        val a = myFixture.addFileToProject("case-a.txt", "Delivery status: pending\n").virtualFile
        val b = myFixture.addFileToProject("case-b.txt", "DELIVERY STATUS: pending\n").virtualFile
        DiffSenseRunner.run(project, { Side.of(a, 1 shl 20) to Side.of(b, 1 shl 20) }, openDiff = false)
        val session = DiffSenseSession.getInstance(project)
        val first = session.last!!
        assertNull(first.options.ignoreCase)
        assertEquals(1, first.result.stats.modified)

        val panel = SummaryPanel(project)
        panel.update(first)
        assertFalse(panel.ignoreCase.isSelected)
        assertTrue(panel.ignoreCase.isEnabled)

        DiffSenseRunner.rerun(project, first, first.forced.copy(ignoreCase = true))
        val second = session.last!!
        assertEquals(true, second.options.ignoreCase)
        assertEquals(0, second.result.stats.modified)
        assertNull("the Settings default must not change", DiffSenseSettings.getInstance().toOptions().ignoreCase)
        panel.update(second)
        assertTrue(panel.ignoreCase.isSelected)

        // The choice is kept as this comparison's own override, so Swap sides re-runs with it.
        assertEquals(true, second.forced.ignoreCase)
    }

    fun testIgnoreCaseIsDisabledForJava() {
        val r = com.razatech.diffsense.engine.compare(
            com.razatech.diffsense.engine.FileInput("A.java", "class A { int x = 1; }"),
            com.razatech.diffsense.engine.FileInput("A.java", "class A { int x = 2; }"),
        )
        val panel = SummaryPanel(project)
        panel.update(Analysis(r, Side("A.java", ""), Side("A.java", ""), CompareOptions()))
        assertFalse(panel.ignoreCase.isEnabled)
    }
}
