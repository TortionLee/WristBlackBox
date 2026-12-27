package app.wristblackbox.wear.recording

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Lightweight streaming PCM16 -> AAC-LC (.m4a) encoder built on Android MediaCodec + MediaMuxer.
 * Writes into a .tmp file and atomically renames only when finalized cleanly.
 */
class AacPcmEncoder(
    private val outputFile: File,
    private val sampleRateHz: Int = 16_000,
    private val bitrateBps: Int = 64_000
) {
    private val tempFile = File(outputFile.parentFile, "${outputFile.name}.tmp")
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var trackIndex = -1
    private var muxerStarted = false
    private var totalSamplesWritten = 0L
    private var lastPtsUs = -1L
    private val bufferInfo = MediaCodec.BufferInfo()

    fun start(): Boolean {
        outputFile.parentFile?.mkdirs()
        if (tempFile.exists()) tempFile.delete()
        if (outputFile.exists()) outputFile.delete()

        return try {
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                sampleRateHz,
                1
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32 * 1024)
            }
            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start()
            codec = enc
            muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            true
        } catch (e: Exception) {
            Log.e(TAG, "AacPcmEncoder.start failed", e)
            releaseSilently()
            runCatching { tempFile.delete() }
            false
        }
    }

    fun writePcm(samples: ShortArray, count: Int = samples.size) {
        val enc = codec ?: return
        val n = count.coerceIn(0, samples.size)
        if (n == 0) return

        val byteBuf = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) {
            byteBuf.putShort(samples[i])
        }
        val bytes = byteBuf.array()
        var offset = 0
        var emptyRetries = 0

        while (offset < bytes.size) {
            val inputIndex = enc.dequeueInputBuffer(TIMEOUT_US)
            if (inputIndex >= 0) {
                emptyRetries = 0
                val inputBuffer = enc.getInputBuffer(inputIndex) ?: break
                inputBuffer.clear()
                val chunk = minOf(inputBuffer.remaining(), bytes.size - offset)
                inputBuffer.put(bytes, offset, chunk)
                val samplesInChunk = chunk / 2
                val ptsUs = (totalSamplesWritten * 1_000_000L) / sampleRateHz
                enc.queueInputBuffer(inputIndex, 0, chunk, ptsUs, 0)
                totalSamplesWritten += samplesInChunk
                offset += chunk
            } else {
                emptyRetries += 1
                if (emptyRetries >= MAX_INPUT_RETRIES) {
                    Log.w(TAG, "writePcm hit max dequeueInputBuffer retries; dropping remaining ${bytes.size - offset} bytes")
                    break
                }
            }
            drainOutput(enc, endOfStream = false)
        }
    }

    fun stopAndFinalize(): Boolean {
        val enc = codec ?: return false
        return try {
            var eosQueued = false
            for (attempt in 0 until MAX_INPUT_RETRIES) {
                val inputIndex = enc.dequeueInputBuffer(TIMEOUT_US)
                if (inputIndex >= 0) {
                    val ptsUs = (totalSamplesWritten * 1_000_000L) / sampleRateHz
                    enc.queueInputBuffer(inputIndex, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    eosQueued = true
                    break
                }
                drainOutput(enc, endOfStream = false)
            }
            if (!eosQueued) {
                Log.w(TAG, "stopAndFinalize could not queue EOS after $MAX_INPUT_RETRIES attempts")
            }
            drainOutput(enc, endOfStream = true)
            val valid = muxerStarted && totalSamplesWritten > 0L
            releaseSilently()
            if (valid && tempFile.exists() && tempFile.length() >= SegmentRepository.MIN_VALID_SEGMENT_BYTES) {
                if (tempFile.renameTo(outputFile)) {
                    true
                } else {
                    tempFile.copyTo(outputFile, overwrite = true)
                    tempFile.delete()
                    outputFile.exists() && outputFile.length() >= SegmentRepository.MIN_VALID_SEGMENT_BYTES
                }
            } else {
                runCatching { tempFile.delete() }
                runCatching { outputFile.delete() }
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "AacPcmEncoder.stopAndFinalize failed", e)
            releaseSilently()
            runCatching { tempFile.delete() }
            runCatching { outputFile.delete() }
            false
        }
    }

    private fun drainOutput(enc: MediaCodec, endOfStream: Boolean) {
        val mx = muxer ?: return
        var tries = 0
        while (true) {
            val outIndex = enc.dequeueOutputBuffer(bufferInfo, if (endOfStream) TIMEOUT_US else 0L)
            when {
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream || ++tries > 20) break
                }
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!muxerStarted) {
                        trackIndex = mx.addTrack(enc.outputFormat)
                        mx.start()
                        muxerStarted = true
                    }
                }
                outIndex >= 0 -> {
                    val encoded = enc.getOutputBuffer(outIndex)
                    val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    if (encoded != null && bufferInfo.size > 0 && !isConfig && muxerStarted) {
                        val safePts = if (bufferInfo.presentationTimeUs <= lastPtsUs) {
                            lastPtsUs + 1L
                        } else {
                            bufferInfo.presentationTimeUs
                        }
                        bufferInfo.presentationTimeUs = safePts
                        lastPtsUs = safePts
                        encoded.position(bufferInfo.offset)
                        encoded.limit(bufferInfo.offset + bufferInfo.size)
                        mx.writeSampleData(trackIndex, encoded, bufferInfo)
                    }
                    val eos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    enc.releaseOutputBuffer(outIndex, false)
                    if (eos) break
                }
            }
        }
    }

    private fun releaseSilently() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { if (muxerStarted) muxer?.stop() }
        runCatching { muxer?.release() }
        muxer = null
        muxerStarted = false
    }

    companion object {
        private const val TAG = "WBB_EVENT"
        private const val TIMEOUT_US = 10_000L
        private const val MAX_INPUT_RETRIES = 12
    }
}
