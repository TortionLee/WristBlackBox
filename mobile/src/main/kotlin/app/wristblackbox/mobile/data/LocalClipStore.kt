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

@Serializable
data class ImportedClip(
    val requestId: String,
    val fileName: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val sizeBytes: Long,
    val sha256Hex: String,
    val importedAtEpochMs: Long
)

class LocalClipStore(private val context: Context) {
    private val clipsDir = File(context.filesDir, "clips").apply { mkdirs() }
    private val manifestFile = File(context.filesDir, "imported_clips.json")

    private val _clips = MutableStateFlow(load())
    val clips: StateFlow<List<ImportedClip>> = _clips.asStateFlow()

    fun targetFileFor(requestId: String): File = File(clipsDir, "clip_$requestId.m4a")

    fun saveImportedClip(clip: ImportedClip) {
        val updated = (_clips.value.filterNot { it.requestId == clip.requestId } + clip)
            .sortedByDescending { it.startEpochMs }
        manifestFile.writeText(DataLayerProtocol.json.encodeToString(updated))
        _clips.value = updated
    }

    fun deleteClip(clip: ImportedClip) {
        File(clipsDir, clip.fileName).delete()
        val updated = _clips.value.filterNot { it.requestId == clip.requestId }
        manifestFile.writeText(DataLayerProtocol.json.encodeToString(updated))
        _clips.value = updated
    }

    fun buildShareIntent(clip: ImportedClip): Intent {
        val file = File(clipsDir, clip.fileName)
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

    private fun load(): List<ImportedClip> = runCatching {
        if (manifestFile.exists()) {
            DataLayerProtocol.json.decodeFromString<List<ImportedClip>>(manifestFile.readText())
        } else {
            emptyList()
        }
    }.getOrElse { emptyList() }
}
