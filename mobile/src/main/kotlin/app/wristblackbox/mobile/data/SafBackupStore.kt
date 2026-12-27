package app.wristblackbox.mobile.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Zero-dependency Storage Access Framework (ACTION_OPEN_DOCUMENT_TREE) backup store.
 * Uses pure Android DocumentsContract APIs to persist a user-selected folder URI
 * (such as a Google Drive or local synced folder) and copy exported .m4a clips there.
 */
class SafBackupStore(private val context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _folderUri = MutableStateFlow(prefs.getString(KEY_TREE_URI, null)?.let { Uri.parse(it) })
    val folderUri: StateFlow<Uri?> = _folderUri.asStateFlow()

    private val _folderDisplayName = MutableStateFlow(prefs.getString(KEY_FOLDER_NAME, null))
    val folderDisplayName: StateFlow<String?> = _folderDisplayName.asStateFlow()

    private val _autoSaveEnabled = MutableStateFlow(prefs.getBoolean(KEY_AUTO_SAVE, false))
    val autoSaveEnabled: StateFlow<Boolean> = _autoSaveEnabled.asStateFlow()

    fun saveFolderUri(uri: Uri): Result<String> {
        return runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
            val displayName = resolveFolderDisplayName(uri)
            prefs.edit()
                .putString(KEY_TREE_URI, uri.toString())
                .putString(KEY_FOLDER_NAME, displayName)
                .apply()
            _folderUri.value = uri
            _folderDisplayName.value = displayName
            displayName
        }.onFailure {
            Log.e(TAG, "Failed to persist SAF folder URI", it)
        }
    }

    fun clearFolder() {
        val oldUri = _folderUri.value
        if (oldUri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching {
                context.contentResolver.releasePersistableUriPermission(oldUri, flags)
            }
        }
        prefs.edit()
            .remove(KEY_TREE_URI)
            .remove(KEY_FOLDER_NAME)
            .putBoolean(KEY_AUTO_SAVE, false)
            .apply()
        _folderUri.value = null
        _folderDisplayName.value = null
        _autoSaveEnabled.value = false
    }

    fun getFolderDisplayName(): String? = _folderDisplayName.value

    fun setAutoSaveEnabled(enabled: Boolean) {
        val actual = if (_folderUri.value == null) false else enabled
        prefs.edit().putBoolean(KEY_AUTO_SAVE, actual).apply()
        _autoSaveEnabled.value = actual
    }

    fun buildClipDisplayName(startEpochMs: Long, eventLabel: String? = null): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(startEpochMs))
        val cleanLabel = eventLabel
            ?.trim()
            ?.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
            ?.trim('_')
            ?.takeIf { it.isNotBlank() }
        return if (cleanLabel != null) {
            "WBB_${stamp}_${cleanLabel}.m4a"
        } else {
            "WBB_${stamp}.m4a"
        }
    }

    fun copyClipToFolder(clipFile: File, displayName: String): Result<Uri> {
        val treeUri = _folderUri.value
            ?: return Result.failure(IllegalStateException("먼저 설정에서 저장 폴더를 선택해 주세요."))
        if (!clipFile.exists() || clipFile.length() <= 0L) {
            return Result.failure(IllegalArgumentException("저장할 오디오 파일을 찾을 수 없습니다."))
        }

        val safeName = sanitizeDisplayName(displayName)
        return try {
            val resolver = context.contentResolver
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
            val targetDocUri = DocumentsContract.createDocument(
                resolver,
                parentDocUri,
                "audio/mp4",
                safeName
            ) ?: return Result.failure(IllegalStateException("선택한 폴더에 파일을 만들 수 없습니다."))

            try {
                val outStream = resolver.openOutputStream(targetDocUri)
                    ?: throw IllegalStateException("폴더 출력 스트림을 열 수 없습니다.")
                clipFile.inputStream().buffered().use { input ->
                    outStream.use { output -> input.copyTo(output) }
                }
                Result.success(targetDocUri)
            } catch (copyErr: Exception) {
                runCatching { DocumentsContract.deleteDocument(resolver, targetDocUri) }
                throw copyErr
            }
        } catch (se: SecurityException) {
            Log.e(TAG, "SAF permission revoked for $treeUri", se)
            Result.failure(SecurityException("폴더 접근 권한이 만료되었습니다. 설정에서 폴더를 다시 선택해 주세요."))
        } catch (e: Exception) {
            Log.e(TAG, "SAF copy failed for $safeName", e)
            Result.failure(IllegalStateException("폴더로 저장하지 못했습니다. 폴더 권한과 저장 공간을 확인해 주세요."))
        }
    }

    private fun resolveFolderDisplayName(treeUri: Uri): String {
        val queried = runCatching {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            context.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        if (!queried.isNullOrBlank()) return queried
        val rawId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull().orEmpty()
        return rawId.substringAfterLast(':').substringAfterLast('/').ifBlank { "선택된 폴더" }
    }

    private fun sanitizeDisplayName(raw: String): String {
        val base = raw.trim().replace(Regex("[\\\\/:*?\"<>|]+"), "_").ifBlank { "wrist_clip.m4a" }
        return if (base.endsWith(".m4a", ignoreCase = true)) base else "$base.m4a"
    }

    companion object {
        private const val TAG = "WBB_SAF"
        private const val PREFS_NAME = "wbb_saf"
        private const val KEY_TREE_URI = "tree_uri"
        private const val KEY_FOLDER_NAME = "folder_name"
        private const val KEY_AUTO_SAVE = "auto_save_enabled"
    }
}
