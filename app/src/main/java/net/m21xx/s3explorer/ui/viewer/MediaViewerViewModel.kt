package net.m21xx.s3explorer.ui.viewer

import android.webkit.MimeTypeMap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.m21xx.s3explorer.data.local.cache.MediaCacheManager
import net.m21xx.s3explorer.data.local.dao.S3ObjectDao
import net.m21xx.s3explorer.data.local.entity.S3ObjectEntity
import net.m21xx.s3explorer.domain.DeleteObjectUseCase
import net.m21xx.s3explorer.domain.DownloadObjectUseCase
import net.m21xx.s3explorer.domain.GetFolderStatsUseCase
import net.m21xx.s3explorer.domain.GetPresignedUrlUseCase
import net.m21xx.s3explorer.domain.PrepareShareFileUseCase
import net.m21xx.s3explorer.domain.RenameObjectUseCase
import net.m21xx.s3explorer.domain.StorageStatsSummary
import net.m21xx.s3explorer.domain.SyncDirectoryUseCase
import net.m21xx.s3explorer.domain.transfer.TransferManager
import net.m21xx.s3explorer.domain.transfer.TransferState
import net.m21xx.s3explorer.domain.transfer.TransferStatus
import java.io.File
import javax.inject.Inject
import kotlin.time.Duration

data class MediaItem(
    val entity: S3ObjectEntity,
    val mimeType: String,
    val isVideo: Boolean
)

data class MediaViewerState(
    val profileId: String = "",
    val bucketName: String = "",
    val parentPrefix: String = "",
    val mediaItems: List<MediaItem> = emptyList(),
    val initialPage: Int = 0,
    val isLoading: Boolean = true,
    val errorMessage: String? = null
)

@HiltViewModel
class MediaViewerViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val s3ObjectDao: S3ObjectDao,
    private val getPresignedUrlUseCase: GetPresignedUrlUseCase,
    private val syncDirectoryUseCase: SyncDirectoryUseCase,
    private val deleteObjectUseCase: DeleteObjectUseCase,
    private val renameObjectUseCase: RenameObjectUseCase,
    private val downloadObjectUseCase: DownloadObjectUseCase,
    private val getFolderStatsUseCase: GetFolderStatsUseCase,
    private val prepareShareFileUseCase: PrepareShareFileUseCase,
    private val transferManager: TransferManager,
    val mediaCacheManager: MediaCacheManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(MediaViewerState())
    val uiState: StateFlow<MediaViewerState> = _uiState.asStateFlow()

    val transfers: StateFlow<List<TransferState>> = transferManager.transfers

    init {
        val profileId = savedStateHandle.get<String>("profileId") ?: ""
        val bucketName = savedStateHandle.get<String>("bucketName") ?: "unknown"
        val parentPrefix = savedStateHandle.get<String>("parentPrefix") ?: ""
        val initialObjectKey = savedStateHandle.get<String>("initialObjectKey") ?: ""

        _uiState.update { it.copy(
            profileId = profileId,
            bucketName = bucketName,
            parentPrefix = parentPrefix,
            isLoading = true
        ) }

        viewModelScope.launch {
            loadLocalMediaItems(initialObjectKey = initialObjectKey)
        }
    }

    private suspend fun loadLocalMediaItems(initialObjectKey: String? = null) {
        val state = _uiState.value
        try {
            val allFiles = s3ObjectDao.getAllFilesByPrefix(state.profileId, state.bucketName, state.parentPrefix)

            val mediaItems = withContext(Dispatchers.Default) {
                allFiles.mapNotNull { entity ->
                    val filename = entity.objectKey.substringAfterLast('/')
                    val extension = if (filename.contains('.')) filename.substringAfterLast('.').lowercase() else ""
                    val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)

                    if (mimeType != null && (mimeType.startsWith("image/") || mimeType.startsWith("video/"))) {
                        MediaItem(
                            entity = entity,
                            mimeType = mimeType,
                            isVideo = mimeType.startsWith("video/")
                        )
                    } else {
                        null
                    }
                }
            }

            val initialPage = if (initialObjectKey != null) {
                mediaItems.indexOfFirst { it.entity.objectKey == initialObjectKey }.coerceAtLeast(0)
            } else {
                state.initialPage.coerceIn(0, (mediaItems.size - 1).coerceAtLeast(0))
            }

            _uiState.update { it.copy(
                mediaItems = mediaItems,
                initialPage = initialPage,
                isLoading = false
            ) }
        } catch (e: Exception) {
            _uiState.update { it.copy(
                isLoading = false,
                errorMessage = e.message ?: "Failed to load media items"
            ) }
        }
    }

    fun getPresignedUrlSync(objectKey: String): String? {
        val state = _uiState.value
        return getPresignedUrlUseCase.getCached(state.profileId, state.bucketName, objectKey)
    }

    suspend fun getPresignedUrl(objectKey: String): String? {
        val state = _uiState.value
        return getPresignedUrlUseCase.execute(state.profileId, state.bucketName, objectKey)
    }

    fun deleteObjects(objectKeys: List<String>, onEmptyResult: () -> Unit = {}) {
        val state = _uiState.value
        if (state.profileId.isEmpty() || objectKeys.isEmpty()) return

        viewModelScope.launch {
            try {
                deleteObjectUseCase.execute(state.profileId, state.bucketName, objectKeys)
                syncDirectoryUseCase.execute(state.profileId, state.bucketName, state.parentPrefix)
                loadLocalMediaItems()
                if (_uiState.value.mediaItems.isEmpty()) {
                    onEmptyResult()
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Failed to delete objects") }
            }
        }
    }

    fun renameObject(oldKey: String, newKey: String) {
        val state = _uiState.value
        if (state.profileId.isEmpty()) return

        viewModelScope.launch {
            try {
                renameObjectUseCase.execute(state.profileId, state.bucketName, oldKey, newKey)
                syncDirectoryUseCase.execute(state.profileId, state.bucketName, state.parentPrefix)
                loadLocalMediaItems(initialObjectKey = newKey)
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Failed to rename object") }
            }
        }
    }

    fun downloadObject(objectKey: String, downloadDir: File) {
        val state = _uiState.value
        if (state.profileId.isEmpty()) return

        viewModelScope.launch {
            try {
                downloadObjectUseCase.execute(state.profileId, state.bucketName, objectKey, downloadDir)
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Failed to start download") }
            }
        }
    }

    suspend fun getFolderStats(prefix: String): StorageStatsSummary? {
        val state = _uiState.value
        if (state.profileId.isEmpty()) return null

        return try {
            getFolderStatsUseCase.execute(state.profileId, state.bucketName, prefix)
        } catch (e: Exception) {
            null
        }
    }

    fun cancelTransfer(id: String) {
        transferManager.updateTransferStatus(id, TransferStatus.CANCELED)
    }

    fun clearCompletedTransfers() {
        transferManager.clearCompletedTransfers()
    }

    suspend fun generateShareLink(objectKey: String, expiration: Duration): String? {
        val state = _uiState.value
        if (state.profileId.isEmpty()) return null
        return getPresignedUrlUseCase.execute(state.profileId, state.bucketName, objectKey, expiration)
    }

    suspend fun prepareShareFile(item: S3ObjectEntity): File {
        return prepareShareFileUseCase.execute(item)
    }
}
