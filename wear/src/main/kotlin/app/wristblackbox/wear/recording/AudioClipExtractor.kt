package app.wristblackbox.wear.recording

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import app.wristblackbox.core.slicing.SlicePlan
import java.io.File
import java.nio.ByteBuffer

/**
 * Losslessly extracts and concatenates a requested time range across one or more
 * AAC-LC .m4a segments without re-encoding, preserving original audio quality.
 * - Enforces strictly monotonic presentationTimeUs to prevent MediaMuxer crashes.
 * - Dynamically grows read buffer if a sample exceeds initial capacity.
 * - Writes to a temporary file and atomically renames only on valid output.
 */
class AudioClipExtractor(private val repository: SegmentRepository) {

    fun extractClip(plan: SlicePlan, outputFile: File): Boolean {
        if (plan.slices.isEmpty()) return false
        outputFile.parentFile?.mkdirs()
        val tempFile = File(outputFile.parentFile, "${outputFile.name}.tmp")
        if (tempFile.exists()) tempFile.delete()
        if (outputFile.exists()) outputFile.delete()

        var muxer: MediaMuxer? = null
        var muxerTrackIndex = -1
        var muxerStarted = false
        var timelineOffsetUs = 0L
        var lastWrittenPtsUs = -1L
        var wroteAnySample = false

        val ok = try {
            muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var buffer = ByteBuffer.allocate(INITIAL_BUFFER_BYTES)
            val bufferInfo = MediaCodec.BufferInfo()

            for (slice in plan.slices) {
                val srcFile = repository.resolveSegmentFile(slice.segment)
                if (!srcFile.exists() || srcFile.length() < SegmentRepository.MIN_VALID_SEGMENT_BYTES) {
                    continue
                }

                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(srcFile.absolutePath)
                    val audioTrack = findAudioTrackIndex(extractor)
                    if (audioTrack < 0) continue

                    extractor.selectTrack(audioTrack)
                    val format = extractor.getTrackFormat(audioTrack)
                    if (!muxerStarted) {
                        muxerTrackIndex = muxer.addTrack(format)
                        muxer.start()
                        muxerStarted = true
                    }

                    val maxInputSize = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                    } else {
                        INITIAL_BUFFER_BYTES
                    }
                    if (maxInputSize > buffer.capacity()) {
                        buffer = ByteBuffer.allocate(maxInputSize)
                    }

                    val startUs = slice.offsetStartMs.coerceAtLeast(0L) * 1000L
                    val endUs = slice.offsetEndMs.coerceAtLeast(slice.offsetStartMs) * 1000L
                    extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

                    var firstSampleUs = -1L
                    var lastSampleUs = startUs
                    while (true) {
                        val needed = runCatching { extractor.sampleSize }.getOrDefault(-1L)
                        if (needed > buffer.capacity()) {
                            buffer = ByteBuffer.allocate(needed.toInt().coerceAtMost(MAX_BUFFER_BYTES))
                        }
                        buffer.clear()
                        val sampleSize = extractor.readSampleData(buffer, 0)
                        if (sampleSize < 0) break

                        val sampleTimeUs = extractor.sampleTime
                        if (sampleTimeUs < 0L) {
                            extractor.advance()
                            continue
                        }
                        if (sampleTimeUs > endUs) break
                        if (sampleTimeUs >= startUs) {
                            if (firstSampleUs < 0L) firstSampleUs = sampleTimeUs
                            val candidatePtsUs = timelineOffsetUs + (sampleTimeUs - firstSampleUs)
                            val safePtsUs = if (candidatePtsUs <= lastWrittenPtsUs) {
                                lastWrittenPtsUs + 1L
                            } else {
                                candidatePtsUs
                            }

                            bufferInfo.offset = 0
                            bufferInfo.size = sampleSize
                            bufferInfo.presentationTimeUs = safePtsUs
                            bufferInfo.flags = extractor.sampleFlags
                            muxer.writeSampleData(muxerTrackIndex, buffer, bufferInfo)
                            lastWrittenPtsUs = safePtsUs
                            lastSampleUs = sampleTimeUs
                            wroteAnySample = true
                        }
                        extractor.advance()
                    }
                    if (firstSampleUs >= 0L) {
                        val sliceSpanUs = (lastSampleUs - firstSampleUs).coerceAtLeast(0L)
                        timelineOffsetUs = maxOf(
                            timelineOffsetUs + sliceSpanUs + AAC_FRAME_PADDING_US,
                            lastWrittenPtsUs + AAC_FRAME_PADDING_US
                        )
                    }
                } catch (_: Exception) {
                    // Skip unreadable/corrupt segment while preserving other valid slices
                } finally {
                    runCatching { extractor.release() }
                }
            }
            muxerStarted && wroteAnySample
        } catch (_: Exception) {
            false
        } finally {
            runCatching {
                if (muxerStarted) muxer?.stop()
            }
            runCatching {
                muxer?.release()
            }
        }

        if (ok && tempFile.exists() && tempFile.length() > 0L) {
            if (tempFile.renameTo(outputFile)) {
                return true
            }
            return runCatching {
                tempFile.copyTo(outputFile, overwrite = true)
                tempFile.delete()
                outputFile.exists() && outputFile.length() > 0L
            }.getOrElse {
                tempFile.delete()
                outputFile.delete()
                false
            }
        } else {
            tempFile.delete()
            outputFile.delete()
            return false
        }
    }

    private fun findAudioTrackIndex(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
            if (mime != null && mime.startsWith("audio/")) return i
        }
        return -1
    }

    companion object {
        private const val INITIAL_BUFFER_BYTES = 256 * 1024
        private const val MAX_BUFFER_BYTES = 2 * 1024 * 1024
        private const val AAC_FRAME_PADDING_US = 23_220L // ~1 AAC frame at 44.1 kHz
    }
}
