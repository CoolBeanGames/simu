package com.simu.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.FileNotFoundException

/**
 * Lets PPSSPP read one game that Simu opened with it. Not a FileProvider: PPSSPP asks for five columns by position (name, size,
 * flags, type, time) and FileProvider leaves out the ones it doesn't know. Only games in the library can be reached.
 */
class GameProvider : ContentProvider() {
    /** A game, or a video the person hands to another app. */
    private fun file(uri: Uri): File {
        val p = uri.pathSegments
        if (p.firstOrNull() != VIDEOS) return game(uri).file
        val dir = RetroFiles.videos().canonicalFile
        return File(dir, p.drop(1).joinToString("/")).canonicalFile.takeIf { it.startsWith(dir) && it.extension == "mp4" && it.isFile } ?: throw FileNotFoundException(uri.path)
    }
    private fun type(uri: Uri) = if (uri.pathSegments.firstOrNull() == VIDEOS) "video/mp4" else TYPE
    private fun game(uri: Uri): Game {
        val id = uri.pathSegments.joinToString("/")
        return (context!!.applicationContext as App).store.library.value.byId[id]?.takeIf { it.file.isFile } ?: throw FileNotFoundException(id)
    }

    override fun onCreate() = true

    override fun query(uri: Uri, columns: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? {
        val f = try { file(uri) } catch (_: FileNotFoundException) { return null }
        val names = columns ?: arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE)
        return MatrixCursor(names, 1).apply {
            addRow(names.map { when (it) {
                Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME -> f.name
                Document.COLUMN_SIZE -> f.length()
                Document.COLUMN_FLAGS -> 0
                Document.COLUMN_MIME_TYPE -> type(uri)
                Document.COLUMN_LAST_MODIFIED -> f.lastModified()
                else -> null
            } })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("read only")
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri) = type(uri)
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0

    companion object {
        private const val VIDEOS = "~videos"
        fun video(ctx: Context, f: File): Uri = Uri.Builder().scheme("content").authority("${ctx.packageName}.files").appendPath(VIDEOS).apply { f.relativeTo(RetroFiles.videos()).invariantSeparatorsPath.split('/').forEach(::appendPath) }.build()
        private const val TYPE = "application/octet-stream"
        fun uri(ctx: Context, g: Game): Uri = Uri.Builder().scheme("content").authority("${ctx.packageName}.files").apply { g.id.split('/').forEach(::appendPath) }.build()
    }
}
