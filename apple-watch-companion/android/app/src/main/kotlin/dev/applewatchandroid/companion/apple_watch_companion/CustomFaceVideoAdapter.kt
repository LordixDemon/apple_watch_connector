package dev.applewatchandroid.companion.apple_watch_companion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Encodes watchOS 26.2 `NTKParmesanAssetVideoInfo` H.264 `.mov` Live Motion clips
 * using Android's built-in hardware/software `MediaCodec` + `MediaMuxer` (0 KB APK overhead).
 *
 * Verified on watchOS 26.2 Simulator (`23S303`): ISO BMFF H.264 written by `MUXER_OUTPUT_MPEG_4`
 * and stored as `<id>.mov` passes `NTKParmesanResourcesManifest`, `isValidConfigurationToAddToLibrary`,
 * and mounts `ParmesanGalleryLivePhotoContentView -> CLKMediaAssetView -> CLKVideoPlayerView`.
 */
internal class CustomFaceVideoAdapter(private val context: Context, engine: FlutterEngine) {
    private val channel = MethodChannel(
        engine.dartExecutor.binaryMessenger,
        "dev.applewatchandroid.companion/studio_video",
    )
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile
    private var closed = false

    init {
        channel.setMethodCallHandler { call, result ->
            when (call.method) {
                "encodeRgbaFramesToMov" -> handleEncodeFrames(call.arguments, result)
                "transcodeVideoToWatchMov" -> handleTranscodeVideo(call.arguments, result)
                else -> result.notImplemented()
            }
        }
    }

    private fun handleEncodeFrames(rawArgs: Any?, result: MethodChannel.Result) {
        val args = rawArgs as? Map<*, *>
        val frames = (args?.get("frames") as? List<*>)?.mapNotNull { it as? ByteArray }
        val width = ((args?.get("width") as? Number)?.toInt() ?: DEFAULT_WIDTH).coerceIn(128, 640) and 0xFFFE
        val height = ((args?.get("height") as? Number)?.toInt() ?: DEFAULT_HEIGHT).coerceIn(128, 768) and 0xFFFE
        val fps = ((args?.get("fps") as? Number)?.toInt() ?: DEFAULT_FPS).coerceIn(8, 30)
        val outputPath = args?.get("outputPath") as? String
        if (frames.isNullOrEmpty() || frames.size > MAX_FRAMES || outputPath.isNullOrBlank()) {
            result.error("INVALID", "Invalid motion frame input", null)
            return
        }
        val outFile = resolveAllowedOutputFile(outputPath)
        if (outFile == null) {
            result.error("INVALID", "Output path must stay inside app storage", null)
            return
        }
        val expectedFrameBytes = width * height * 4
        if (frames.any { it.size != expectedFrameBytes }) {
            result.error("INVALID", "RGBA frame byte size mismatch", null)
            return
        }

        executeOnWorker(result) {
            try {
                outFile.parentFile?.mkdirs()
                encodeRgbaFrames(frames, width, height, fps, outFile)
                val durationSec = frames.size.toDouble() / fps.toDouble()
                val response = mapOf(
                    "videoPath" to outFile.absolutePath,
                    "durationSec" to durationSec,
                    "stillDisplayTimeSec" to (durationSec * 0.5),
                    "width" to width,
                    "height" to height,
                    "byteCount" to outFile.length().toInt(),
                )
                postSuccess(result, response)
            } catch (e: Exception) {
                outFile.delete()
                postError(result, "ENCODE_FAILED", e.message ?: "Could not encode motion video")
            }
        }
    }

    private fun handleTranscodeVideo(rawArgs: Any?, result: MethodChannel.Result) {
        val args = rawArgs as? Map<*, *>
        val inputPath = args?.get("inputPath") as? String
        val outputPath = args?.get("outputPath") as? String
        val width = ((args?.get("width") as? Number)?.toInt() ?: DEFAULT_WIDTH).coerceIn(128, 640) and 0xFFFE
        val height = ((args?.get("height") as? Number)?.toInt() ?: DEFAULT_HEIGHT).coerceIn(128, 768) and 0xFFFE
        val fps = ((args?.get("fps") as? Number)?.toInt() ?: DEFAULT_FPS).coerceIn(8, 24)
        val maxDurationMs = ((args?.get("maxDurationMs") as? Number)?.toInt() ?: 1800).coerceIn(600, 2500)
        if (inputPath.isNullOrBlank() || outputPath.isNullOrBlank()) {
            result.error("INVALID", "Missing video input or output path", null)
            return
        }
        val outFile = resolveAllowedOutputFile(outputPath)
        if (outFile == null) {
            result.error("INVALID", "Output path must stay inside app storage", null)
            return
        }

        executeOnWorker(result) {
            val retriever = MediaMetadataRetriever()
            try {
                if (inputPath.startsWith("content://")) {
                    retriever.setDataSource(context, Uri.parse(inputPath))
                } else {
                    retriever.setDataSource(inputPath)
                }
                val sourceDurMs = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.coerceAtLeast(300L)
                    ?: maxDurationMs.toLong()
                val clipDurMs = min(sourceDurMs, maxDurationMs.toLong()).coerceAtLeast(500L)
                val frameCount = ((clipDurMs * fps) / 1000L).toInt().coerceIn(10, 36)
                val stepUs = (clipDurMs * 1000L) / max(1, frameCount - 1)

                val rgbaFrames = ArrayList<ByteArray>(frameCount)
                var posterJpeg: ByteArray? = null
                val midIndex = frameCount / 2
                val maxDecodeW = width * 2
                val maxDecodeH = height * 2

                for (i in 0 until frameCount) {
                    if (closed || Thread.currentThread().isInterrupted) {
                        error("Video transcode cancelled")
                    }
                    val timeUs = (i * stepUs).coerceAtMost((sourceDurMs - 10L).coerceAtLeast(0L) * 1000L)
                    val rawBmp = extractScaledFrame(retriever, timeUs, maxDecodeW, maxDecodeH)
                        ?: continue
                    var cropped: Bitmap? = null
                    try {
                        cropped = centerCropBitmap(rawBmp, width, height)
                        val rgba = ByteArray(width * height * 4)
                        cropped.copyPixelsToBuffer(ByteBuffer.wrap(rgba))
                        rgbaFrames.add(rgba)

                        if (i == midIndex || posterJpeg == null) {
                            val bos = ByteArrayOutputStream()
                            cropped.compress(Bitmap.CompressFormat.JPEG, 90, bos)
                            posterJpeg = bos.toByteArray()
                        }
                    } finally {
                        if (cropped != null && cropped !== rawBmp) {
                            cropped.recycle()
                        }
                        rawBmp.recycle()
                    }
                }
                if (rgbaFrames.size < 4) {
                    error("Could not decode enough video frames")
                }

                outFile.parentFile?.mkdirs()
                encodeRgbaFrames(rgbaFrames, width, height, fps, outFile)
                val actualDurSec = rgbaFrames.size.toDouble() / fps.toDouble()
                val response = mutableMapOf<String, Any>(
                    "videoPath" to outFile.absolutePath,
                    "durationSec" to actualDurSec,
                    "stillDisplayTimeSec" to (actualDurSec * 0.5),
                    "width" to width,
                    "height" to height,
                    "byteCount" to outFile.length().toInt(),
                )
                if (posterJpeg != null) {
                    response["posterJpeg"] = posterJpeg
                }
                postSuccess(result, response)
            } catch (e: Exception) {
                outFile.delete()
                postError(result, "TRANSCODE_FAILED", e.message ?: "Could not convert video clip")
            } finally {
                try {
                    retriever.release()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun executeOnWorker(result: MethodChannel.Result, task: () -> Unit) {
        if (closed) {
            result.error("CLOSED", "Video encoder is closed", null)
            return
        }
        try {
            worker.execute(task)
        } catch (_: RejectedExecutionException) {
            result.error("CLOSED", "Video encoder is closed", null)
        }
    }

    private fun extractScaledFrame(
        retriever: MediaMetadataRetriever,
        timeUs: Long,
        maxW: Int,
        maxH: Int,
    ): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            val scaled = try {
                retriever.getScaledFrameAtTime(
                    timeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    maxW,
                    maxH,
                ) ?: retriever.getScaledFrameAtTime(
                    timeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    maxW,
                    maxH,
                )
            } catch (_: Exception) {
                null
            }
            if (scaled != null) return scaled
        }
        return retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
            ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
    }

    private fun resolveAllowedOutputFile(path: String): File? {
        return try {
            val target = File(path).canonicalFile
            val flutterRoot = context.getDir("flutter", Context.MODE_PRIVATE).canonicalPath
            val filesRoot = context.filesDir.canonicalPath
            val cacheRoot = context.cacheDir.canonicalPath
            val p = target.path
            val allowedRoots = listOf(flutterRoot, filesRoot, cacheRoot)
            if (allowedRoots.any { root -> p.startsWith("$root/") }) target else null
        } catch (_: Exception) {
            null
        }
    }

    private fun centerCropBitmap(source: Bitmap, targetW: Int, targetH: Int): Bitmap {
        if (source.width <= 0 || source.height <= 0) {
            error("Decoded video frame is empty")
        }
        val out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val scale = max(targetW.toFloat() / source.width.toFloat(), targetH.toFloat() / source.height.toFloat())
        val dx = (targetW - source.width * scale) * 0.5f
        val dy = (targetH - source.height * scale) * 0.5f
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(dx, dy)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(source, matrix, paint)
        return out
    }

    private fun encodeRgbaFrames(
        frames: List<ByteArray>,
        width: Int,
        height: Int,
        fps: Int,
        outFile: File,
    ) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
            )
            setInteger(MediaFormat.KEY_BIT_RATE, TARGET_BITRATE_BPS)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var codecStarted = false
        var muxerStarted = false
        var trackIndex = -1

        try {
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec = encoder
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            codecStarted = true

            val mp4Muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mp4Muxer

            val bufferInfo = MediaCodec.BufferInfo()
            val frameDurationUs = (1_000_000.0 / fps.toDouble()).roundToInt().toLong()
            var inputIndex = 0
            var inputDone = false
            var outputDone = false
            val yuvSize = width * height * 3 / 2
            val deadlineMs = SystemClock.elapsedRealtime() + ENCODE_TIMEOUT_MS
            var idleLoops = 0

            while (!outputDone) {
                if (closed || Thread.currentThread().isInterrupted) {
                    error("Motion video encoding cancelled")
                }
                if (SystemClock.elapsedRealtime() > deadlineMs) {
                    error("Motion video encoding timed out")
                }
                var progressed = false

                if (!inputDone) {
                    val inBufIdx = encoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inBufIdx >= 0) {
                        progressed = true
                        if (inputIndex >= frames.size) {
                            encoder.queueInputBuffer(
                                inBufIdx,
                                0,
                                0,
                                inputIndex * frameDurationUs,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            val rawBuf = encoder.getInputBuffer(inBufIdx)
                            val image = encoder.getInputImage(inBufIdx)
                            val queuedSize: Int
                            if (image != null) {
                                try {
                                    fillYuvImageFromRgba(image, frames[inputIndex], width, height)
                                } finally {
                                    image.close()
                                }
                                queuedSize = rawBuf?.capacity()?.coerceAtLeast(yuvSize) ?: yuvSize
                            } else {
                                val buf = rawBuf ?: error("Encoder input buffer unavailable")
                                if (buf.capacity() < yuvSize) {
                                    error("Encoder input buffer too small (${buf.capacity()} < $yuvSize)")
                                }
                                buf.clear()
                                fillNv12BufferFromRgba(buf, frames[inputIndex], width, height)
                                queuedSize = yuvSize
                            }
                            encoder.queueInputBuffer(
                                inBufIdx,
                                0,
                                queuedSize,
                                inputIndex * frameDurationUs,
                                0,
                            )
                            inputIndex++
                        }
                    }
                }

                val outBufIdx = encoder.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                when {
                    outBufIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    outBufIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        progressed = true
                        if (muxerStarted) error("Encoder output format changed twice")
                        trackIndex = mp4Muxer.addTrack(encoder.outputFormat)
                        mp4Muxer.start()
                        muxerStarted = true
                    }
                    outBufIdx >= 0 -> {
                        progressed = true
                        val encoded = encoder.getOutputBuffer(outBufIdx)
                        if (encoded != null) {
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                bufferInfo.size = 0
                            }
                            if (bufferInfo.size > 0 && muxerStarted) {
                                encoded.position(bufferInfo.offset)
                                encoded.limit(bufferInfo.offset + bufferInfo.size)
                                mp4Muxer.writeSampleData(trackIndex, encoded, bufferInfo)
                            }
                        }
                        encoder.releaseOutputBuffer(outBufIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }

                if (progressed) {
                    idleLoops = 0
                } else if (++idleLoops > MAX_IDLE_LOOPS) {
                    error("MediaCodec encoder stalled waiting for end-of-stream")
                }
            }

            if (!muxerStarted) {
                error("Encoder completed without emitting a video track")
            }
        } finally {
            try {
                if (codecStarted) codec?.stop()
            } catch (_: Exception) {
            }
            try {
                codec?.release()
            } catch (_: Exception) {
            }
            try {
                if (muxerStarted) muxer?.stop()
            } catch (_: Exception) {
            }
            try {
                muxer?.release()
            } catch (_: Exception) {
            }
        }

        val length = outFile.length()
        if (length < MIN_VIDEO_BYTES || length > MAX_VIDEO_BYTES) {
            error("Encoded motion clip size ($length bytes) out of watchOS bounds")
        }
    }

    private fun fillYuvImageFromRgba(
        image: android.media.Image,
        rgba: ByteArray,
        width: Int,
        height: Int,
    ) {
        if (image.planes.size < 3) {
            error("Unexpected YUV plane count (${image.planes.size})")
        }
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer

        val yLimit = yBuf.capacity()
        val uLimit = uBuf.capacity()
        val vLimit = vBuf.capacity()

        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixelStride = vPlane.pixelStride

        val maxW = min(width, image.width)
        val maxH = min(height, image.height)

        for (y in 0 until maxH) {
            val yRowOffset = y * yRowStride
            val srcRow = y * width * 4
            val evenRow = (y and 1) == 0
            val uvRow = y shr 1
            val uRowOffset = uvRow * uRowStride
            val vRowOffset = uvRow * vRowStride

            for (x in 0 until maxW) {
                val p = srcRow + (x shl 2)
                val r = rgba[p].toInt() and 0xFF
                val g = rgba[p + 1].toInt() and 0xFF
                val b = rgba[p + 2].toInt() and 0xFF

                val yVal = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255)
                val yIdx = yRowOffset + x * yPixelStride
                if (yIdx < yLimit) {
                    yBuf.put(yIdx, yVal.toByte())
                }

                if (evenRow && (x and 1) == 0) {
                    val uvCol = x shr 1
                    val uVal = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    val vVal = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    val uIdx = uRowOffset + uvCol * uPixelStride
                    val vIdx = vRowOffset + uvCol * vPixelStride
                    if (uIdx < uLimit) uBuf.put(uIdx, uVal.toByte())
                    if (vIdx < vLimit) vBuf.put(vIdx, vVal.toByte())
                }
            }
        }
    }

    private fun fillNv12BufferFromRgba(
        buf: ByteBuffer,
        rgba: ByteArray,
        width: Int,
        height: Int,
    ) {
        val frameSize = width * height
        var yIndex = 0
        var uvIndex = frameSize
        for (y in 0 until height) {
            val srcRow = y * width * 4
            val evenRow = (y and 1) == 0
            for (x in 0 until width) {
                val p = srcRow + (x shl 2)
                val r = rgba[p].toInt() and 0xFF
                val g = rgba[p + 1].toInt() and 0xFF
                val b = rgba[p + 2].toInt() and 0xFF
                val yVal = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255)
                buf.put(yIndex++, yVal.toByte())
                if (evenRow && (x and 1) == 0) {
                    val uVal = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    val vVal = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    buf.put(uvIndex++, uVal.toByte())
                    buf.put(uvIndex++, vVal.toByte())
                }
            }
        }
    }

    private fun postSuccess(result: MethodChannel.Result, payload: Any) {
        main.post {
            if (!closed) result.success(payload)
        }
    }

    private fun postError(result: MethodChannel.Result, code: String, message: String) {
        main.post {
            if (!closed) result.error(code, message, null)
        }
    }

    fun close() {
        if (closed) return
        closed = true
        channel.setMethodCallHandler(null)
        main.removeCallbacksAndMessages(null)
        worker.shutdownNow()
    }

    companion object {
        private const val DEFAULT_WIDTH = 416
        private const val DEFAULT_HEIGHT = 512
        private const val DEFAULT_FPS = 16
        private const val MAX_FRAMES = 60
        private const val TARGET_BITRATE_BPS = 1_400_000
        private const val TIMEOUT_US = 10_000L
        private const val ENCODE_TIMEOUT_MS = 20_000L
        private const val MAX_IDLE_LOOPS = 400
        private const val MIN_VIDEO_BYTES = 1_000L
        private const val MAX_VIDEO_BYTES = 3_900_000L
    }
}
