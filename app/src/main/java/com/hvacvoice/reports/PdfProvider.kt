package com.hvacvoice.reports

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * Serves generated PDFs from internal storage to share/preview intents.
 * Written with framework classes only, so the app needs no AndroidX
 * FileProvider dependency. Only files inside filesDir/pdfs are served.
 */
class PdfProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException("No context")
        val name = uri.lastPathSegment ?: throw FileNotFoundException("No file name")
        // Never allow path traversal outside the pdf folder.
        val safeName = File(name).name
        val file = File(File(ctx.filesDir, "pdfs"), safeName)
        if (!file.exists()) {
            throw FileNotFoundException(safeName)
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "application/pdf"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    companion object {
        const val AUTHORITY = "com.hvacvoice.reports.pdfprovider"

        fun uriFor(file: File): Uri =
            Uri.parse("content://$AUTHORITY/${Uri.encode(file.name)}")
    }
}
