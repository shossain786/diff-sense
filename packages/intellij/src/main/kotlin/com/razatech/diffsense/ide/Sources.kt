package com.razatech.diffsense.ide

import com.intellij.diff.contents.DocumentContent
import com.intellij.diff.contents.EmptyContent
import com.intellij.diff.requests.ContentDiffRequest
import com.intellij.diff.requests.DiffRequest
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VfsUtilCore

/** One side of a comparison: a real file (opened in the diff as such) or in-memory text. */
class Side(val name: String, val text: String, val file: VirtualFile? = null) {
    companion object {
        /** Reads the editor's current (possibly unsaved) text. Call under a read action. */
        fun of(file: VirtualFile, maxBytes: Long): Side {
            val doc = FileDocumentManager.getInstance().getCachedDocument(file)
            if (doc == null && file.length > maxBytes) {
                throw IllegalArgumentException("${file.name} is larger than the ${maxBytes / 1_048_576} MB limit (Settings | Tools | DiffSense)")
            }
            val text = doc?.text ?: VfsUtilCore.loadText(file)
            return Side(file.name, text, file)
        }
    }
}

/** Reads the two sides of a diff that is already open in the IDE's diff viewer. */
object DiffRequestSides {
    /** A two-sided diff whose sides are text (or one side missing, for an added or deleted file). */
    fun supports(request: DiffRequest?): Boolean {
        val contents = (request as? ContentDiffRequest)?.contents ?: return false
        return contents.size == 2 &&
            contents.all { it is DocumentContent || it is EmptyContent } &&
            contents.any { it is DocumentContent }
    }

    /**
     * The text each side shows right now. Call under a read action. Both sides take the file's name (format
     * detection goes by extension); a missing side is empty text.
     */
    fun read(request: DiffRequest): Pair<Side, Side> {
        require(supports(request)) { "DiffSense can only analyze a two-sided text diff." }
        val (left, right) = (request as ContentDiffRequest).contents.map { it as? DocumentContent }
        val name = left?.highlightFile?.name ?: right?.highlightFile?.name
            ?: (left ?: right)!!.contentType?.defaultExtension?.takeIf { it.isNotEmpty() }?.let { "diff.$it" }
            ?: "diff.txt"
        fun side(c: DocumentContent?) = Side(name, c?.document?.text ?: "")
        return side(left) to side(right)
    }
}
