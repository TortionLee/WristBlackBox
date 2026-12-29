package app.wristblackbox.mobile.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max

/**
 * Streaming audio peak extractor that downsamples .m4a files directly into
 * 96 normalized amplitude buckets (0f..1f) without buffering full PCM in RAM.
 */
object WaveformExtractor {
    const val BUCKET_COUNT = 96
    const val DEFAULT_SILENCE_THRESHOLD = 0.08f
    const val DEFAULT_MIN_SILENCE_MS = 1_500L

    data class SilenceRange(val startMs: Long, val endMs: Long)

    fun findSilenceRanges(
        peaks: FloatArray,
        durationMs: Long,
        threshold: Float = DEFAULT_SILENCE_THRESHOLD,
        minSilenceMs: Long = DEFAULT_MIN_SILENCE_MS
    ): List<SilenceRange> {
        if (peaks.isEmpty() || durationMs <= 0L) return emptyList()
        val binMs = durationMs / peaks.size.toFloat()
        val ranges = mutableListOf<SilenceRange>()
        var runStart = -1
        for (i in peaks.indices) {
            if (peaks[i] < threshold) {
                if (runStart < 0) runStart = i
            } else if (runStart >= 0) {
                val startMs = (runStart * binMs).toLong()
                val endMs = (i * binMs).toLong()
                if (endMs - startMs >= minSilenceMs) {
                    ranges.add(SilenceRange(startMs, endMs))
                }
                runStart = -1
            }
        }
        if (runStart >= 0) {
            val startMs = (runStart * binMs).toLong()
            if (durationMs - startMs >= minSilenceMs) {
                ranges.add(SilenceRange(startMs, durationMs))
            }
        }
        return ranges
    }

    suspend fun extractOrLoad(context: Context, audioFile: File): FloatArray = withContext(Dispatchers.IO) {
        if (!audioFile.exists() || audioFile.length() <= 0L) return@withContext FloatArray(BUCKET_COUNT)

        val cacheDir = File(context.cacheDir, "waveforms").apply { mkdirs() }
        val cacheKey = "${audioFile.name}_${audioFile.length()}_${audioFile.lastModified()}.peaks"
        val cacheFile = File(cacheDir, cacheKey)

        readCache(cacheFile)?.let { return@withContext it }

        val peaks = extractStreaming(audioFile)
        writeCache(cacheFile, peaks)
        peaks
    }

    private suspend fun extractStreaming(audioFile: File): FloatArray {
        val buckets = FloatArray(BUCKET_COUNT)
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(audioFile.absolutePath)
            var audioTrackIndex = -1
            var selectedFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    selectedFormat = format
                    break
                }
            }
            if (audioTrackIndex < 0 || selectedFormat == null) return buckets

            extractor.selectTrack(audioTrackIndex)
            val mime = selectedFormat.getString(MediaFormat.KEY_MIME) ?: return buckets
            val durationUs = if (selectedFormat.containsKey(MediaFormat.KEY_DURATION)) {
                selectedFormat.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L)
            } else {
                1L
            }

            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(selectedFormat, null, null, 0)
                start()
            }

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var maxSeen = 0.001f

            while (!outputDone) {
                coroutineContext.ensureActive()

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        val sampleSize = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                if (outIdx >= 0) {
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && bufferInfo.size > 0) {
                        val bucketIdx = ((bufferInfo.presentationTimeUs.toDouble() / durationUs.toDouble()) * BUCKET_COUNT)
                            .toInt()
                            .coerceIn(0, BUCKET_COUNT - 1)
                        outBuf.order(ByteOrder.LITTLE_ENDIAN)
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        val shortCount = bufferInfo.size / 2
                        // Step by 4 samples on long clips for crisp speed & low CPU
                        val step = if (shortCount > 1024) 4 else 1
                        var localMax = 0f
                        var s = 0
                        while (s < shortCount) {
                            val sample = abs(outBuf.getShort(bufferInfo.offset + s * 2).toInt()) / 32768f
                            if (sample > localMax) localMax = sample
                            s += step
                        }
                        if (localMax > buckets[bucketIdx]) {
                            buckets[bucketIdx] = localMax
                            if (localMax > maxSeen) maxSeen = localMax
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                }
            }

            if (maxSeen > 0f) {
                for (i in buckets.indices) {
                    buckets[i] = (buckets[i] / maxSeen).coerceIn(0f, 1f)
                }
            }
            return buckets
        } catch (_: Throwable) {
            return buckets
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun readCache(file: File): FloatArray? = runCatching {
        if (!file.exists()) return@runCatching null
        val parts = file.readText().split(',')
        if (parts.size != BUCKET_COUNT) return@runCatching null
        FloatArray(BUCKET_COUNT) { idx -> parts[idx].toFloat().coerceIn(0f, 1f) }
    }.getOrNull()

    private fun writeCache(file: File, peaks: FloatArray) {
        runCatching {
            file.writeText(peaks.joinToString(",") { "%.3f".format(it) })
        }
    }
}
