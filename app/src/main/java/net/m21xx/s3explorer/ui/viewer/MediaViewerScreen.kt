package net.m21xx.s3explorer.ui.viewer

import android.os.Environment
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.CacheDataSource
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.launch
import net.m21xx.s3explorer.data.local.cache.VideoThumbnailRequest
import net.m21xx.s3explorer.data.local.entity.S3ObjectEntity
import net.m21xx.s3explorer.domain.StorageStatsSummary
import net.m21xx.s3explorer.ui.explorer.components.DeleteConfirmationDialog
import net.m21xx.s3explorer.ui.explorer.components.ObjectActionBottomSheet
import net.m21xx.s3explorer.ui.explorer.components.PropertiesDialog
import net.m21xx.s3explorer.ui.explorer.components.RenameDialog
import net.m21xx.s3explorer.ui.explorer.components.ShareObjectDialog
import net.m21xx.s3explorer.ui.explorer.components.TransfersBottomSheet

@OptIn(UnstableApi::class)
@kotlin.OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MediaViewerScreen(
    onNavigateBack: () -> Unit,
    viewModel: MediaViewerViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    val transfers by viewModel.transfers.collectAsState()
    val coroutineScope = rememberCoroutineScope()

    var contextObject by remember { mutableStateOf<S3ObjectEntity?>(null) }
    var itemsToDelete by remember { mutableStateOf<List<String>?>(null) }
    var itemToRename by remember { mutableStateOf<S3ObjectEntity?>(null) }
    var itemToShowProperties by remember { mutableStateOf<S3ObjectEntity?>(null) }
    var itemToShare by remember { mutableStateOf<S3ObjectEntity?>(null) }
    var folderStats by remember { mutableStateOf<StorageStatsSummary?>(null) }
    var isLoadingStats by remember { mutableStateOf(false) }
    var showTransfersSheet by remember { mutableStateOf(false) }

    val view = LocalView.current
    val window = (view.context as? android.app.Activity)?.window

    // Parametrize full screen hiding system UI to be activated later
    val isImmersiveModeEnabled = false // TODO: Wire up to SettingsDataStore later

    DisposableEffect(isImmersiveModeEnabled) {
        val insetsController = window?.let { WindowCompat.getInsetsController(it, view) }
        if (isImmersiveModeEnabled) {
            insetsController?.hide(WindowInsetsCompat.Type.systemBars())
            insetsController?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        onDispose {
            insetsController?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        if (uiState.isLoading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color.White)
            }
        } else if (uiState.mediaItems.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No media found", color = Color.White)
            }
        } else {
            val pagerState = rememberPagerState(
                initialPage = uiState.initialPage,
                pageCount = { uiState.mediaItems.size }
            )

            HorizontalPager(
                state = pagerState,
                beyondBoundsPageCount = 1,
                modifier = Modifier.fillMaxSize(),
                key = { page -> uiState.mediaItems[page].entity.objectKey }
            ) { page ->
                val item = uiState.mediaItems[page]
                MediaPage(
                    item = item,
                    isSelectedPage = (pagerState.currentPage == page),
                    cacheDataSourceFactory = viewModel.mediaCacheManager.cacheDataSourceFactory,
                    getPresignedUrlSync = { viewModel.getPresignedUrlSync(it) },
                    getPresignedUrl = { viewModel.getPresignedUrl(it) },
                    onLeftBorderTap = {
                        if (pagerState.currentPage > 0) {
                            coroutineScope.launch {
                                pagerState.scrollToPage(pagerState.currentPage - 1)
                            }
                        }
                    },
                    onRightBorderTap = {
                        if (pagerState.currentPage < pagerState.pageCount - 1) {
                            coroutineScope.launch {
                                pagerState.scrollToPage(pagerState.currentPage + 1)
                            }
                        }
                    },
                    onSwipeDown = onNavigateBack
                )
            }

            IconButton(
                onClick = onNavigateBack,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = 32.dp, start = 8.dp)
            ) {
                Icon(Icons.Default.ArrowBack, contentDescription = "Back", tint = Color.White)
            }

            val currentItem = uiState.mediaItems.getOrNull(pagerState.currentPage)
            if (currentItem != null) {
                IconButton(
                    onClick = { contextObject = currentItem.entity },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 32.dp, end = 8.dp)
                ) {
                    Icon(Icons.Default.MoreVert, contentDescription = "Options", tint = Color.White)
                }
            }
        }
    }

    contextObject?.let { obj ->
        ObjectActionBottomSheet(
            s3Object = obj,
            onDismissRequest = { contextObject = null },
            onOpenWithClick = { /* TODO */ contextObject = null },
            onShareClick = {
                itemToShare = obj
                contextObject = null
            },
            onRenameClick = {
                itemToRename = obj
                contextObject = null
            },
            onDownloadClick = {
                val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                viewModel.downloadObject(obj.objectKey, downloadsDir)
                contextObject = null
                showTransfersSheet = true
            },
            onDeleteClick = {
                itemsToDelete = listOf(obj.objectKey)
                contextObject = null
            },
            onPropertiesClick = {
                itemToShowProperties = obj
                if (obj.isDirectory || obj.objectKey.endsWith("/")) {
                    isLoadingStats = true
                    coroutineScope.launch {
                        folderStats = viewModel.getFolderStats(obj.objectKey)
                        isLoadingStats = false
                    }
                }
                contextObject = null
            },
            onFolderStatsClick = {
                itemToShowProperties = obj
                if (obj.isDirectory || obj.objectKey.endsWith("/")) {
                    isLoadingStats = true
                    coroutineScope.launch {
                        folderStats = viewModel.getFolderStats(obj.objectKey)
                        isLoadingStats = false
                    }
                }
                contextObject = null
            }
        )
    }

    itemsToDelete?.let { keys ->
        DeleteConfirmationDialog(
            objectsToDelete = keys,
            onConfirm = {
                viewModel.deleteObjects(keys, onEmptyResult = onNavigateBack)
                itemsToDelete = null
            },
            onDismiss = { itemsToDelete = null }
        )
    }

    itemToRename?.let { obj ->
        RenameDialog(
            s3Object = obj,
            onConfirm = { newName ->
                val newKey = if (uiState.parentPrefix.isEmpty()) newName else "${uiState.parentPrefix}$newName"
                viewModel.renameObject(obj.objectKey, newKey)
                itemToRename = null
            },
            onDismiss = { itemToRename = null }
        )
    }

    itemToShowProperties?.let { obj ->
        PropertiesDialog(
            s3Object = obj,
            stats = folderStats,
            isLoadingStats = isLoadingStats,
            onDismiss = {
                itemToShowProperties = null
                folderStats = null
                isLoadingStats = false
            }
        )
    }

    itemToShare?.let { obj ->
        ShareObjectDialog(
            s3Object = obj,
            onGenerateLink = { expiration -> viewModel.generateShareLink(obj.objectKey, expiration) },
            onPrepareShareFile = { viewModel.prepareShareFile(obj) },
            onDismiss = { itemToShare = null }
        )
    }

    if (showTransfersSheet) {
        TransfersBottomSheet(
            transfers = transfers,
            onDismissRequest = { showTransfersSheet = false },
            onCancelTransfer = { id -> viewModel.cancelTransfer(id) },
            onClearCompleted = {
                viewModel.clearCompletedTransfers()
                showTransfersSheet = false
            }
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
fun MediaPage(
    item: MediaItem,
    isSelectedPage: Boolean,
    cacheDataSourceFactory: CacheDataSource.Factory,
    getPresignedUrlSync: (String) -> String?,
    getPresignedUrl: suspend (String) -> String?,
    onLeftBorderTap: () -> Unit,
    onRightBorderTap: () -> Unit,
    onSwipeDown: () -> Unit
) {
    var url by remember(item.entity.objectKey) {
        mutableStateOf(getPresignedUrlSync(item.entity.objectKey))
    }
    var isPlayingVideo by remember { mutableStateOf(false) }

    LaunchedEffect(item.entity.objectKey) {
        if (url == null) {
            url = getPresignedUrl(item.entity.objectKey)
        }
    }

    // Reset video playing state if page is no longer active
    LaunchedEffect(isSelectedPage) {
        if (!isSelectedPage) {
            isPlayingVideo = false
        }
    }

    val context = LocalContext.current
    val thumbKey = item.entity.thumbnailCacheKey()
    val stableKey = item.entity.stableCacheKey()

    val posterModel = remember(url, thumbKey, stableKey, item.isVideo) {
        val dataModel: Any? = when {
            url == null -> null
            item.isVideo -> VideoThumbnailRequest(
                url = url!!,
                thumbnailCacheKey = thumbKey,
                streamCacheKey = stableKey,
                contentSize = item.entity.size
            )
            else -> url
        }
        ImageRequest.Builder(context)
            .data(dataModel)
            .memoryCacheKey(if (item.isVideo) thumbKey else stableKey)
            .diskCacheKey(if (item.isVideo) thumbKey else stableKey)
            .placeholderMemoryCacheKey(thumbKey)
            .crossfade(false)
            .build()
    }

    if (item.isVideo && isPlayingVideo && url != null) {
        InlineVideoPlayer(
            url = url!!,
            streamCacheKey = stableKey,
            posterModel = posterModel,
            cacheDataSourceFactory = cacheDataSourceFactory,
            isSelectedPage = isSelectedPage,
            onSwipeDown = onSwipeDown,
            modifier = Modifier.fillMaxSize()
        )
    } else {
        ZoomableMediaBox(
            modifier = Modifier.fillMaxSize(),
            isZoomable = !item.isVideo,
            onLeftBorderTap = onLeftBorderTap,
            onRightBorderTap = onRightBorderTap,
            onSwipeDown = onSwipeDown
        ) {
            if (url != null) {
                AsyncImage(
                    model = posterModel,
                    contentDescription = item.entity.objectKey,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )

                if (item.isVideo) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Play Video",
                        tint = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier
                            .size(64.dp)
                            .align(Alignment.Center)
                            .clickable {
                                isPlayingVideo = true
                            }
                    )
                }
            } else {
                CircularProgressIndicator(color = Color.White)
            }
        }
    }
}
