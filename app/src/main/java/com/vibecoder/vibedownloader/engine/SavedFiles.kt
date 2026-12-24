package com.vibecoder.vibedownloader.engine

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.FileObserver
import android.os.Handler
import android.os.HandlerThread
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.vibecoder.vibedownloader.data.DownloadItem
import com.vibecoder.vibedownloader.data.DownloadRepository
import com.vibecoder.vibedownloader.data.Status
import com.vibecoder.vibedownloader.service.DownloadQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileNotFoundException

/**
 * Keeps the Downloads list equal to what is really on the phone: a finished
 * file deleted in the gallery or a file manager leaves the list by itself.
 *
 * An item is removed only when the phone clearly says the file is gone. When
 * it cannot say (SD card taken out, storage still starting, permission
 * withdrawn) the item stays.
 */
object SavedFiles {
    private enum class Where { Here, Gone, Unknown }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val requests = Channel<Unit>(Channel.CONFLATED)
    // kept here: a FileObserver stops working when it is garbage collected
    private var folderWatch: FileObserver? = null

    fun init(context: Context) {
        val app = context.applicationContext
        val thread = HandlerThread("saved-files").apply { start() }
        runCatching {
            app.contentResolver.registerContentObserver(
                MediaStore.Files.getContentUri("external"), true,
                object : ContentObserver(Handler(thread.looper)) {
                    override fun onChange(selfChange: Boolean) = check()
                },
            )
        }.onFailure { AppLog.w("files", "Cannot watch the phone's files", it) }
        scope.launch {
            DownloadRepository.loaded.first { it }
            for (r in requests) {
                delay(400)   // several changes at once are one check
                runCatching { removeDeleted(app) }.onFailure { AppLog.w("files", "Check failed", it) }
            }
        }
        check()
    }

    /** Something may have been deleted: look soon. Cheap to call often. */
    fun check() { requests.trySend(Unit) }

    private suspend fun removeDeleted(app: Context) {
        watchFolder(app)
        val gone = finished().filter { where(app, it) == Where.Gone }
        if (gone.isEmpty()) return
        // a moved file can be missing for a moment while the phone updates its list
        delay(1200)
        gone.forEach { old ->
            val item = DownloadRepository.get(old.id) ?: return@forEach
            if (item.status == Status.Done && item.savedUri == old.savedUri && where(app, item) == Where.Gone) {
                AppLog.i("files", "Saved file was deleted on the phone, removed from the list: ${item.id}")
                DownloadQueue.remove(item.id, deleteFile = false)
            }
        }
    }

    private fun finished() = DownloadRepository.items.value.filter { it.status == Status.Done && it.savedUri != null }

    private fun where(app: Context, item: DownloadItem): Where = runCatching {
        val uri = Uri.parse(item.savedUri)
        when {
            item.savedPath != null -> inPublicFolder(app, File(item.savedPath))
            DocumentsContract.isDocumentUri(app, uri) -> inChosenFolder(app, uri)
            else -> inMediaStore(app, uri)
        }
    }.getOrDefault(Where.Unknown)

    /** Android 8 and 9: a plain file. After an upgrade to Android 10+ plain paths cannot be trusted. */
    private fun inPublicFolder(app: Context, file: File): Where {
        if (file.exists()) return Where.Here
        val allowed = ContextCompat.checkSelfPermission(app, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        return if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && allowed && storageReady()) Where.Gone else Where.Unknown
    }

    private fun inMediaStore(app: Context, uri: Uri): Where {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !storageReady()) return Where.Unknown
        MediaStore.getVersion(app, MediaStore.VOLUME_EXTERNAL_PRIMARY)   // throws while the storage is not ready
        val trash = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val column = if (trash) MediaStore.MediaColumns.IS_TRASHED else MediaStore.MediaColumns._ID
        val cursor = app.contentResolver.query(uri, arrayOf(column), null, null, null) ?: return Where.Unknown
        cursor.use {
            if (!it.moveToFirst()) return Where.Gone
            if (trash && it.getInt(0) == 1) return Where.Gone   // in the phone's recycle bin
        }
        // Android 10 can keep the entry of a file that another app deleted
        return try {
            app.contentResolver.openFileDescriptor(uri, "r")?.use { Where.Here } ?: Where.Unknown
        } catch (e: FileNotFoundException) {
            Where.Gone
        }
    }

    /** A folder picked in Settings: gone only when that folder can be listed and the file is not in it. */
    private fun inChosenFolder(app: Context, uri: Uri): Where {
        val resolver = app.contentResolver
        if (runCatching { resolver.openFileDescriptor(uri, "r")?.use { true } }.getOrNull() == true) return Where.Here
        val id = DocumentsContract.getDocumentId(uri)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
        val cursor = resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null) ?: return Where.Unknown
        cursor.use {
            if (it.extras?.getBoolean(DocumentsContract.EXTRA_LOADING) == true || it.extras?.getString(DocumentsContract.EXTRA_ERROR) != null) return Where.Unknown
            while (it.moveToNext()) if (it.getString(0) == id) return Where.Here
        }
        return Where.Gone
    }

    private fun storageReady() = Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED

    /** Android 8 and 9 do not always announce a deleted file, so the folder itself is watched too. */
    @Suppress("DEPRECATION")
    private fun watchFolder(app: Context) {
        if (folderWatch != null || Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) return
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), MediaSaver.FOLDER)
        if (!dir.isDirectory) return
        folderWatch = object : FileObserver(dir.path, DELETE or MOVED_FROM) {
            override fun onEvent(event: Int, path: String?) = check()
        }.also { it.startWatching() }
    }
}
