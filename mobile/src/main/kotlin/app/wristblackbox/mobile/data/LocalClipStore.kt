package app.wristblackbox.mobile.data

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import app.wristblackbox.core.protocol.DataLayerProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
data class ImportedClip(
    val requestId: String,
    val fileName: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val sizeBytes: Long,
    val sha256Hex: String,
    val importedAtEpochMs: Long,
    val eventId: String? = null,
    val eventLabel: String? = null,
    val sourceDevice: String = "WATCH"
)

/**
 * Thread-safe local store for imported audio clips and their SHA-256 verified manifest.
 * All manifest updates use atomic temp+rename writes.
 */
class LocalClipStore(private val context: Context) {
    private val lock = Any()
    private val clipsDir = File(context.filesDir, "clips").apply { mkdirs() }
    private val manifestFile = File(context.filesDir, "imported_clips.json")

    private val _clips = MutableStateFlow(load())
    val clips: StateFlow<List<ImportedClip>> = _clips.asStateFlow()

    fun targetFileFor(requestId: String): File = File(clipsDir, "clip_$requestId.m4a")

    fun tempFileFor(requestId: String): File = File(clipsDir, "clip_$requestId.m4a.tmp")

    fun resolveFile(clip: ImportedClip): File = File(clipsDir, clip.fileName)

    fun commitTempFile(tempFile: File, targetFile: File): Boolean {
        if (!tempFile.exists() || tempFile.length() <= 0L) {
            runCatching { tempFile.delete() }
            return false
        }
        if (targetFile.exists()) targetFile.delete()
        if (tempFile.renameTo(targetFile)) {
            return true
        }
        return runCatching {
            tempFile.copyTo(targetFile, overwrite = true)
            tempFile.delete()
            targetFile.exists() && targetFile.length() > 0L
        }.getOrElse {
            runCatching { tempFile.delete() }
            runCatching { targetFile.delete() }
            false
        }
    }

    fun saveImportedClip(clip: ImportedClip) = synchronized(lock) {
        val updated = (_clips.value.filterNot { it.requestId == clip.requestId } + clip)
            .sortedByDescending { it.startEpochMs }
        persistManifestLocked(updated)
        _clips.value = updated
    }

    fun deleteClip(clip: ImportedClip) = synchronized(lock) {
        runCatching { resolveFile(clip).delete() }
        val updated = _clips.value.filterNot { it.requestId == clip.requestId }
        persistManifestLocked(updated)
        _clips.value = updated
    }

    fun buildShareIntent(clip: ImportedClip): Intent {
        val file = resolveFile(clip)
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        return Intent(Intent.ACTION_SEND).apply {
            type = "audio/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun buildIntegrityShareIntent(clip: ImportedClip): Intent {
        val fullFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA)
        val deviceKo = if (clip.sourceDevice == "PHONE") "폰" else "워치"
        val durationSec = ((clip.endEpochMs - clip.startEpochMs) / 1000L).coerceAtLeast(1L)
        val durationText = if (durationSec >= 60L) {
            "${durationSec / 60L}분 ${durationSec % 60L}초"
        } else {
            "${durationSec}초"
        }
        val sizeMb = String.format(Locale.KOREA, "%.2f MB", clip.sizeBytes / (1024.0 * 1024.0))
        val body = buildString {
            appendLine("[리스트 블랙박스 원본 무결성 정보]")
            appendLine("파일명: ${clip.fileName}")
            appendLine("녹음 기기: $deviceKo")
            appendLine("녹음 구간: ${fullFmt.format(Date(clip.startEpochMs))} ~ ${fullFmt.format(Date(clip.endEpochMs))}")
            appendLine("녹음 길이: $durationText")
            appendLine("파일 크기: $sizeMb")
            append("SHA-256: ${clip.sha256Hex}")
        }
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "리스트 블랙박스 무결성 정보 (${clip.fileName})")
            putExtra(Intent.EXTRA_TEXT, body)
        }
    }

    private fun persistManifestLocked(clips: List<ImportedClip>) {
        val tmp = File(context.filesDir, "imported_clips.json.tmp")
        runCatching {
            tmp.writeText(DataLayerProtocol.json.encodeToString(clips))
            if (!tmp.renameTo(manifestFile)) {
                manifestFile.writeText(DataLayerProtocol.json.encodeToString(clips))
                tmp.delete()
            }
        }.onFailure {
            runCatching { tmp.delete() }
        }
    }

    private fun load(): List<ImportedClip> = runCatching {
        if (manifestFile.exists()) {
            DataLayerProtocol.json.decodeFromString<List<ImportedClip>>(manifestFile.readText())
                .filter { resolveFile(it).exists() && resolveFile(it).length() > 0L }
        } else {
            emptyList()
        }
    }.getOrElse { emptyList() }
}
