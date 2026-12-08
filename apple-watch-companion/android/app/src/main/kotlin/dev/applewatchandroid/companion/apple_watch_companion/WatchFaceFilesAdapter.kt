package dev.applewatchandroid.companion.apple_watch_companion

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Android's document picker saves to the user's chosen provider, including cloud storage. */
internal class WatchFaceFilesAdapter(private val activity: Activity, engine: FlutterEngine) {
    private val channel = MethodChannel(engine.dartExecutor.binaryMessenger, "dev.applewatchandroid.companion/face_files")
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var closed = false
    private var pending: MethodChannel.Result? = null
    private var pendingRequest: Int = 0
    private var bytes: ByteArray? = null
    private var activeWrite: ActiveWrite? = null

    private class ActiveWrite(val result: MethodChannel.Result) {
        val completed = AtomicBoolean(false)
    }

    init {
        channel.setMethodCallHandler { call, result ->
            if (closed) {
                result.error("UNAVAILABLE", "File dialog closed", null); return@setMethodCallHandler
            }
            if (pending != null || activeWrite != null) {
                result.error("BUSY", "A file dialog is already open", null); return@setMethodCallHandler
            }
            when (call.method) {
                "save" -> {
                    val payload = call.argument<ByteArray>("bytes")
                    val name = call.argument<String>("name")
                    val requestedMime = call.argument<String>("mimeType")
                    val mimeType = if (requestedMime in ALLOWED_MIME_TYPES) requestedMime!! else "application/octet-stream"
                    if (payload == null || payload.size > 16 * 1024 * 1024 || name == null || name.isBlank() || name.contains('/') || name.contains('\\')) {
                        result.error("INVALID", "Invalid export file", null); return@setMethodCallHandler
                    }
                    pending = result
                    pendingRequest = REQUEST_SAVE
                    bytes = payload.copyOf()
                    try {
                        activity.startActivityForResult(
                            Intent(Intent.ACTION_CREATE_DOCUMENT)
                                // Defaulting to application/octet-stream avoids DocumentsUI appending .zip to .watchface/.watchlayout.
                                .addCategory(Intent.CATEGORY_OPENABLE)
                                .setType(mimeType)
                                .putExtra(Intent.EXTRA_TITLE, name),
                            REQUEST_SAVE,
                        )
                    } catch (_: Exception) {
                        finishError("Could not open the save dialog")
                    }
                }
                "pickVideo" -> {
                    pending = result
                    pendingRequest = REQUEST_PICK_VIDEO
                    try {
                        activity.startActivityForResult(
                            Intent(Intent.ACTION_OPEN_DOCUMENT)
                                .addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("video/*"),
                            REQUEST_PICK_VIDEO,
                        )
                    } catch (_: Exception) {
                        finishError("Could not open the video picker")
                    }
                }
                else -> result.notImplemented()
            }
        }
    }

    fun activityResult(request: Int, status: Int, data: Intent?): Boolean {
        if (request != REQUEST_SAVE && request != REQUEST_PICK_VIDEO) return false
        val result = pending ?: return true
        val expected = pendingRequest
        val payload = bytes
        pending = null
        pendingRequest = 0
        bytes = null
        if (request != expected) {
            payload?.fill(0)
            result.error("UNAVAILABLE", "Unexpected file picker response", null)
            return true
        }
        val uri = data?.data
        if (request == REQUEST_PICK_VIDEO) {
            if (status != Activity.RESULT_OK || uri == null) {
                result.success(null)
                return true
            }
            val size = queryDocumentSize(uri)
            if (size != null && size > MAX_VIDEO_INPUT_BYTES) {
                result.error("OVERSIZED", "Video exceeds 80 MiB.", null)
                return true
            }
            result.success(uri.toString())
            return true
        }
        if (status != Activity.RESULT_OK || uri == null || payload == null) {
            payload?.fill(0)
            result.success(false)
            return true
        }
        val write = ActiveWrite(result)
        activeWrite = write
        try {
            io.execute {
                var saved = false
                try {
                    activity.contentResolver.openOutputStream(uri, "wt")?.use { it.write(payload) }
                        ?: error("Cannot write selected document")
                    saved = true
                } catch (_: Exception) {
                    saved = false
                } finally {
                    payload.fill(0)
                }
                main.post {
                    if (activeWrite === write) activeWrite = null
                    if (write.completed.compareAndSet(false, true)) {
                        if (saved) result.success(true)
                        else result.error("SAVE_FAILED", "Could not save the Watch face file", null)
                    }
                }
            }
        } catch (_: Exception) {
            payload.fill(0)
            if (activeWrite === write) activeWrite = null
            if (write.completed.compareAndSet(false, true)) {
                result.error("SAVE_FAILED", "Could not save the Watch face file", null)
            }
        }
        return true
    }

    private fun queryDocumentSize(uri: Uri): Long? {
        return try {
            activity.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && cursor.moveToFirst() && !cursor.isNull(idx)) {
                    cursor.getLong(idx)
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun finishError(message: String) {
        pending?.error("UNAVAILABLE", message, null)
        bytes?.fill(0)
        bytes = null
        pending = null
        pendingRequest = 0
        val write = activeWrite
        activeWrite = null
        if (write != null && write.completed.compareAndSet(false, true)) {
            write.result.error("UNAVAILABLE", message, null)
        }
    }

    fun close() {
        if (closed) return
        closed = true
        finishError("File dialog closed")
        channel.setMethodCallHandler(null)
        main.removeCallbacksAndMessages(null)
        io.shutdownNow()
    }

    companion object {
        private const val REQUEST_SAVE = 4817
        private const val REQUEST_PICK_VIDEO = 4818
        private const val MAX_VIDEO_INPUT_BYTES = 80L * 1024L * 1024L
        private val ALLOWED_MIME_TYPES = setOf(
            "application/octet-stream",
            "application/json",
            "text/csv",
            "application/gpx+xml",
        )
    }
}
