package dev.applewatchandroid.companion.apple_watch_companion

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Android's document picker saves to the user's chosen provider, including cloud storage. */
internal class WatchFaceFilesAdapter(private val activity: Activity, engine: FlutterEngine) {
    private val channel = MethodChannel(engine.dartExecutor.binaryMessenger, "dev.applewatchandroid.companion/face_files")
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile
    private var closed = false
    private var pending: MethodChannel.Result? = null
    private var pendingRequest: Int = 0
    private var bytes: ByteArray? = null
    private var activeWrite: ActiveWrite? = null

    private class ActiveWrite(val result: MethodChannel.Result) {
        val completed = AtomicBoolean(false)
        @Volatile
        var tempFile: File? = null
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
                    launchDocumentPicker(
                        requestCode = REQUEST_SAVE,
                        intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
                            // Defaulting to application/octet-stream avoids DocumentsUI appending .zip to .watchface/.watchlayout.
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType(mimeType)
                            .putExtra(Intent.EXTRA_TITLE, name),
                        result = result,
                        errorMessage = "Could not open the save dialog",
                        payloadBytes = payload.copyOf(),
                    )
                }
                "pickVideo" -> {
                    launchDocumentPicker(
                        requestCode = REQUEST_PICK_VIDEO,
                        intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("video/*"),
                        result = result,
                        errorMessage = "Could not open the video picker",
                    )
                }
                "pickWatchAppPackage" -> {
                    launchDocumentPicker(
                        requestCode = REQUEST_PICK_WATCH_APP,
                        intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("*/*"),
                        result = result,
                        errorMessage = "Could not open the Watch app package picker",
                    )
                }
                "pickWalletPass" -> {
                    launchDocumentPicker(
                        requestCode = REQUEST_PICK_WALLET_PASS,
                        intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("*/*"),
                        result = result,
                        errorMessage = "Could not open the Wallet pass picker",
                    )
                }
                else -> result.notImplemented()
            }
        }
    }

    fun activityResult(request: Int, status: Int, data: Intent?): Boolean {
        if (request != REQUEST_SAVE
            && request != REQUEST_PICK_VIDEO
            && request != REQUEST_PICK_WATCH_APP
            && request != REQUEST_PICK_WALLET_PASS
        ) return false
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
        if (request == REQUEST_PICK_WATCH_APP) {
            if (status != Activity.RESULT_OK || uri == null) {
                result.success(null)
                return true
            }
            val write = ActiveWrite(result)
            activeWrite = write
            try {
                io.execute {
                    streamPickedWatchApp(uri, write)
                }
            } catch (_: Exception) {
                completeActiveWrite(write) {
                    result.error("READ_FAILED", "Could not read the Watch app package", null)
                }
            }
            return true
        }
        if (request == REQUEST_PICK_WALLET_PASS) {
            if (status != Activity.RESULT_OK || uri == null) {
                result.success(null)
                return true
            }
            val write = ActiveWrite(result)
            activeWrite = write
            try {
                io.execute {
                    streamPickedWalletPass(uri, write)
                }
            } catch (_: Exception) {
                completeActiveWrite(write) {
                    result.error("READ_FAILED", "Could not read the Wallet pass", null)
                }
            }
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
                    completeActiveWrite(write) {
                        if (saved) result.success(true)
                        else result.error("SAVE_FAILED", "Could not save the Watch face file", null)
                    }
                }
            }
        } catch (_: Exception) {
            payload.fill(0)
            completeActiveWrite(write) {
                result.error("SAVE_FAILED", "Could not save the Watch face file", null)
            }
        }
        return true
    }

    private fun streamPickedWatchApp(uri: Uri, write: ActiveWrite) {
        var tempFile: File? = null
        var delivered = false
        val buffer = ByteArray(STREAM_COPY_CHUNK_BYTES)
        try {
            if (closed || write.completed.get() || Thread.currentThread().isInterrupted) {
                error("File dialog closed")
            }
            val reportedSize = queryDocumentSize(uri)
            if (reportedSize != null && reportedSize > MAX_WATCH_APP_INPUT_BYTES) {
                postWatchAppError(write, null, "OVERSIZED", "Watch app package exceeds 128 MiB.")
                return
            }
            val pickerDir = File(activity.cacheDir, WATCH_APP_PICKER_DIR)
            if (!pickerDir.exists() && !pickerDir.mkdirs() && !pickerDir.isDirectory) {
                error("Cannot create Watch app cache directory")
            }
            sweepExpiredPickerFiles(pickerDir)
            val displayName = sanitizeDisplayName(queryDocumentDisplayName(uri))
            val outFile = File(pickerDir, "watch-app-${UUID.randomUUID()}.ipa.tmp")
            tempFile = outFile
            write.tempFile = outFile
            val digest = MessageDigest.getInstance("SHA-256")
            var totalBytes = 0L
            activity.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(outFile).use { output ->
                    while (true) {
                        if (closed || write.completed.get() || Thread.currentThread().isInterrupted) {
                            error("File dialog closed")
                        }
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        totalBytes += read.toLong()
                        if (totalBytes > MAX_WATCH_APP_INPUT_BYTES) {
                            postWatchAppError(write, outFile, "OVERSIZED", "Watch app package exceeds 128 MiB.")
                            return
                        }
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                    }
                    output.fd.sync()
                }
            } ?: error("Cannot read selected Watch app package")
            if (totalBytes == 0L) {
                postWatchAppError(write, outFile, "EMPTY", "Selected Watch app package is empty.")
                return
            }
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            val payload = mapOf(
                "path" to outFile.absolutePath,
                "name" to displayName,
                "totalBytes" to totalBytes,
                "sha256" to sha256,
            )
            delivered = true
            main.post {
                completeActiveWrite(
                    write,
                    onComplete = {
                        write.tempFile = null
                        write.result.success(payload)
                    },
                    onAlreadyCompleted = { outFile.delete() },
                )
            }
        } catch (_: Exception) {
            postWatchAppError(write, tempFile, "READ_FAILED", "Could not read the Watch app package")
        } finally {
            buffer.fill(0)
            if (!delivered) {
                tempFile?.delete()
                write.tempFile = null
            }
        }
    }

    private fun streamPickedWalletPass(uri: Uri, write: ActiveWrite) {
        var tempFile: File? = null
        var delivered = false
        val buffer = ByteArray(STREAM_COPY_CHUNK_BYTES)
        try {
            if (closed || write.completed.get() || Thread.currentThread().isInterrupted) {
                error("File dialog closed")
            }
            val reportedSize = queryDocumentSize(uri)
            if (reportedSize != null && reportedSize > MAX_WALLET_PASS_INPUT_BYTES) {
                postWatchAppError(write, null, "OVERSIZED", "Wallet pass exceeds 8 MiB.")
                return
            }
            val pickerDir = File(activity.cacheDir, WALLET_PASS_PICKER_DIR)
            if (!pickerDir.exists() && !pickerDir.mkdirs() && !pickerDir.isDirectory) {
                error("Cannot create Wallet pass cache directory")
            }
            sweepExpiredPickerFiles(pickerDir, ".pkpass.tmp")
            val displayName = sanitizeDisplayName(queryDocumentDisplayName(uri), "pass.pkpass")
            val outFile = File(pickerDir, "wallet-pass-${UUID.randomUUID()}.pkpass.tmp")
            tempFile = outFile
            write.tempFile = outFile
            val digest = MessageDigest.getInstance("SHA-256")
            var totalBytes = 0L
            activity.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(outFile).use { output ->
                    while (true) {
                        if (closed || write.completed.get() || Thread.currentThread().isInterrupted) {
                            error("File dialog closed")
                        }
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        totalBytes += read.toLong()
                        if (totalBytes > MAX_WALLET_PASS_INPUT_BYTES) {
                            postWatchAppError(write, outFile, "OVERSIZED", "Wallet pass exceeds 8 MiB.")
                            return
                        }
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                    }
                    output.fd.sync()
                }
            } ?: error("Cannot read selected Wallet pass")
            if (totalBytes == 0L) {
                postWatchAppError(write, outFile, "EMPTY", "Selected Wallet pass is empty.")
                return
            }
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            val payload = mapOf(
                "path" to outFile.absolutePath,
                "name" to displayName,
                "totalBytes" to totalBytes,
                "sha256" to sha256,
            )
            delivered = true
            main.post {
                completeActiveWrite(
                    write,
                    onComplete = {
                        write.tempFile = null
                        write.result.success(payload)
                    },
                    onAlreadyCompleted = { outFile.delete() },
                )
            }
        } catch (_: Exception) {
            postWatchAppError(write, tempFile, "READ_FAILED", "Could not read the Wallet pass")
        } finally {
            buffer.fill(0)
            if (!delivered) {
                tempFile?.delete()
                write.tempFile = null
            }
        }
    }

    private fun launchDocumentPicker(
        requestCode: Int,
        intent: Intent,
        result: MethodChannel.Result,
        errorMessage: String,
        payloadBytes: ByteArray? = null,
    ) {
        pending = result
        pendingRequest = requestCode
        bytes = payloadBytes
        try {
            activity.startActivityForResult(intent, requestCode)
        } catch (_: Exception) {
            finishError(errorMessage)
        }
    }

    private fun completeActiveWrite(
        write: ActiveWrite,
        onAlreadyCompleted: (() -> Unit)? = null,
        onComplete: () -> Unit,
    ) {
        if (activeWrite === write) activeWrite = null
        if (write.completed.compareAndSet(false, true)) {
            onComplete()
        } else {
            onAlreadyCompleted?.invoke()
        }
    }

    private fun postWatchAppError(
        write: ActiveWrite,
        tempFile: File?,
        code: String,
        message: String,
    ) {
        tempFile?.delete()
        write.tempFile = null
        main.post {
            completeActiveWrite(write) {
                write.result.error(code, message, null)
            }
        }
    }

    private fun sweepExpiredPickerFiles(pickerDir: File, suffix: String = ".ipa.tmp") {
        val cutoff = System.currentTimeMillis() - WATCH_APP_PICKER_TTL_MS
        val children = pickerDir.listFiles() ?: return
        for (child in children) {
            if (child.isFile && child.name.endsWith(suffix) && child.lastModified() < cutoff) {
                child.delete()
            }
        }
    }

    private fun queryDocumentDisplayName(uri: Uri): String? {
        return try {
            activity.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst() && !cursor.isNull(idx)) {
                    cursor.getString(idx)
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun sanitizeDisplayName(raw: String?, fallback: String = "watch-app.ipa"): String {
        if (raw.isNullOrBlank()) return fallback
        val cleaned = raw.trim()
            .replace('/', '_')
            .replace('\\', '_')
            .filter { it >= ' ' && it != '\u007F' }
        return if (cleaned.isEmpty()) fallback else cleaned.take(200)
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
        if (write != null) {
            val completedNow = write.completed.compareAndSet(false, true)
            write.tempFile?.delete()
            write.tempFile = null
            if (completedNow) {
                write.result.error("UNAVAILABLE", message, null)
            }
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
        private const val REQUEST_PICK_WATCH_APP = 4819
        private const val REQUEST_PICK_WALLET_PASS = 4820
        private const val MAX_VIDEO_INPUT_BYTES = 80L * 1024L * 1024L
        private const val MAX_WATCH_APP_INPUT_BYTES = 128L * 1024L * 1024L
        private const val MAX_WALLET_PASS_INPUT_BYTES = 8L * 1024L * 1024L
        private const val STREAM_COPY_CHUNK_BYTES = 64 * 1024
        private const val WATCH_APP_PICKER_DIR = "watch-app-picker"
        private const val WALLET_PASS_PICKER_DIR = "wallet-pass-picks"
        private const val WATCH_APP_PICKER_TTL_MS = 30L * 60L * 1000L
        private val ALLOWED_MIME_TYPES = setOf(
            "application/octet-stream",
            "application/json",
            "text/csv",
            "application/gpx+xml",
        )
    }
}
