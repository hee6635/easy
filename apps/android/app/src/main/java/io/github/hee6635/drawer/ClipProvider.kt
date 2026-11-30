package io.github.hee6635.drawer

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File

/**
 * 받은 사진을 클립보드에 넣으려면 다른 앱이 읽을 수 있는 주소(content://)가 필요하다.
 * 앱 안 임시 폴더(clips)의 파일을 읽기 전용으로 내준다. 오래된 사진은 최근 20장만 남긴다.
 */
class ClipProvider : ContentProvider() {
    companion object {
        const val AUTH = "io.github.hee6635.drawer.clips"

        fun dir(ctx: Context) = File(ctx.cacheDir, "clips").apply { mkdirs() }

        fun save(ctx: Context, name: String, data: ByteArray): File {
            val safe = name.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").ifEmpty { "사진.png" }
            val d = dir(ctx)
            val f = File(d, System.currentTimeMillis().toString() + "-" + safe)
            f.writeBytes(data)
            d.listFiles()?.sortedByDescending { it.lastModified() }?.drop(20)?.forEach { it.delete() }
            return f
        }

        fun uriFor(f: File): Uri = Uri.parse("content://$AUTH/" + Uri.encode(f.name))
    }

    private fun file(uri: Uri): File? {
        val name = uri.lastPathSegment ?: return null
        val f = File(dir(context!!), name)
        return if (f.canonicalPath.startsWith(dir(context!!).canonicalPath) && f.exists()) f else null
    }

    override fun onCreate() = true

    override fun getType(uri: Uri): String {
        val n = (uri.lastPathSegment ?: "").lowercase()
        return when {
            n.endsWith(".png") -> "image/png"
            n.endsWith(".jpg") || n.endsWith(".jpeg") -> "image/jpeg"
            n.endsWith(".gif") -> "image/gif"
            n.endsWith(".webp") -> "image/webp"
            n.endsWith(".heic") || n.endsWith(".heif") -> "image/heic"
            else -> "image/*"
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val f = file(uri) ?: return null
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val f = file(uri) ?: return null
        val c = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
        c.addRow(arrayOf<Any>(f.name.substringAfter('-'), f.length()))
        return c
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
