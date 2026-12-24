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
 */
class AudioClipExtractor(private val repository: SegmentRepository) {

    fun extractClip(plan: SlicePlan, outputFile: File): Boolean {
        if (plan.slices.isEmpty()) return false
        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()

        var muxer: MediaMuxer? = null
        var muxerTrackIndex = -1
        var muxerStarted = false
        var timelineOffsetUs = 0L

        return try {
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val buffer = ByteBuffer.allocate(256 * 1024)
            val bufferInfo = MediaCodec.BufferInfo()

            for (slice in plan.slices) {
                val srcFile = repository.resolveSegmentFile(slice.segment)
                if (!srcFile.exists()) continue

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

                    val startUs = slice.offsetStartMs * 1000L
                    val endUs = slice.offsetEndMs * 1000L
                    extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

                    var firstSampleUs = -1L
                    var lastSampleUs = startUs
                    while (true) {
                        val sampleSize = extractor.readSampleData(buffer, 0)
                        if (sampleSize < 0) break

                        val sampleTimeUs = extractor.sampleTime
                        if (sampleTimeUs > endUs) break
                        if (sampleTimeUs >= startUs) {
                            if (firstSampleUs < 0L) firstSampleUs = sampleTimeUs
                            bufferInfo.offset = 0
                            bufferInfo.size = sampleSize
                            bufferInfo.presentationTimeUs = timelineOffsetUs + (sampleTimeUs - firstSampleUs)
                            bufferInfo.flags = extractor.sampleFlags
                            muxer.writeSampleData(muxerTrackIndex, buffer, bufferInfo)
                            lastSampleUs = sampleTimeUs
                        }
                        extractor.advance()
                    }
                    if (firstSampleUs >= 0L) {
                        timelineOffsetUs += (lastSampleUs - firstSampleUs) + 23_220L // ~1 AAC frame padding
                    }
                } finally {
                    extractor.release()
                }
            }
            muxerStarted && outputFile.exists() && outputFile.length() > 0L
        } catch (_: Exception) {
            outputFile.delete()
            false
        } finally {
            runCatching {
                if (muxerStarted) muxer?.stop()
                muxer?.release()
            }
        }
    }

    private fun findAudioTrackIndex(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
            if (mime != null && mime.startsWith("audio/")) return i
        }
        return -1
    }
}
