package com.mindful.app.data.recording.export

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import javax.inject.Inject

/**
 * Android 10 and newer: the phone's shared Download/Mindpulse folder, visible in the Files app,
 * with no storage permission. Android 8-9: the app's own folder Android/data/com.mindful.app/files/exports/csv.
 */
class MediaStorePhoneCsvSaver @Inject constructor(
    @ApplicationContext private val context: Context
) : PhoneCsvSaver {

    override fun save(name: String, write: (OutputStream) -> Unit): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "exports/csv").apply { mkdirs() }
            val file = File(dir, name)
            file.outputStream().use(write)
            return file.absolutePath
        }
        val resolver = context.contentResolver
        val folder = Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        // Saving the same recording again replaces this app's earlier copy instead of adding "name (1).csv".
        resolver.delete(
            collection,
            "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
            arrayOf(name, "$folder/")
        )
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("the phone refused to create $folder/$name")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("cannot write $folder/$name")).use(write)
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return "$folder/$name"
    }

    companion object {
        const val FOLDER = "Mindpulse"
    }
}
