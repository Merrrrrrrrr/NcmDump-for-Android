package com.ncmdump.app.source

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.documentfile.provider.DocumentFile
import com.ncmdump.app.ncm.NcmException

/** Index the directory with one SAF query, rather than rescanning it for every output. */
internal class SafOutputDirectory(
    private val resolver: ContentResolver,
    private val root: DocumentFile
) {
    private data class Entry(val uri: Uri, val isDirectory: Boolean)

    private var entries = readEntries()
    private val activeOutputs = mutableSetOf<Uri>()

    fun writeFile(name: String, mimeType: String, write: (Uri) -> Unit) {
        val created = synchronized(this) {
            val index = entries
            val previous = if (index == null) {
                root.findFile(name)?.let { Entry(it.uri, it.isDirectory) }
            } else {
                index[name]?.firstOrNull()
            }
            if (previous != null) {
                if (previous.isDirectory || previous.uri in activeOutputs) {
                    throw NcmException("无法覆盖同名输出：$name")
                }
                if (!DocumentsContract.deleteDocument(resolver, previous.uri)) {
                    throw NcmException("无法覆盖旧文件：$name")
                }
                index?.get(name)?.removeAt(0)
            }

            val doc = root.createFile(mimeType, name)
                ?: throw NcmException("无法创建输出文件：$name")
            if (index != null) {
                // Some providers change the name when creating a file.
                val actualName = doc.name
                if (actualName == null) entries = null
                else index.getOrPut(actualName) { mutableListOf() }.add(Entry(doc.uri, false))
            }
            activeOutputs.add(doc.uri)
            doc
        }

        try {
            write(created.uri)
        } finally {
            synchronized(this) { activeOutputs.remove(created.uri) }
        }
    }

    private fun readEntries(): MutableMap<String, MutableList<Entry>>? = try {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            root.uri, DocumentsContract.getDocumentId(root.uri)
        )
        resolver.query(children, arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE
        ), null, null, null)?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
            val nameColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
            val mimeColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
            if (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) return null
            val index = mutableMapOf<String, MutableList<Entry>>()
            while (cursor.moveToNext()) {
                val id = cursor.getString(idColumn) ?: return null
                val name = cursor.getString(nameColumn) ?: continue
                val uri = DocumentsContract.buildDocumentUriUsingTree(root.uri, id)
                val isDirectory = cursor.getString(mimeColumn) == Document.MIME_TYPE_DIR
                index.getOrPut(name) { mutableListOf() }.add(Entry(uri, isDirectory))
            }
            index
        }
    } catch (_: Exception) {
        // A provider that can't return the full projection still supports DocumentFile lookup.
        null
    }
}
