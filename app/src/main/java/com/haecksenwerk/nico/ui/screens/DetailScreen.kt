package com.haecksenwerk.nico.ui.screens

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.haecksenwerk.nico.browser.BrowserUiState
import com.haecksenwerk.nico.browser.BrowserViewModel
import com.haecksenwerk.nico.browser.ExifData
import com.haecksenwerk.nico.browser.PreviewResult
import com.haecksenwerk.nico.browser.isVideo
import com.haecksenwerk.nico.ptp.PtpObjectInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Full-screen preview of one picture; swiping moves through all pictures on the card in grid
 * order (videos have no preview and are skipped).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    handle: Long,
    viewModel: BrowserViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiState by viewModel.uiState.collectAsState()
    val downloadedFilenames by viewModel.downloadedFilenames.collectAsState()
    val downloadProgress by viewModel.downloadProgress.collectAsState()
    val message by viewModel.message.collectAsState()

    val pictures = (uiState as? BrowserUiState.Ready)?.items?.filterNot { it.isVideo } ?: emptyList()
    val pagerState = rememberPagerState(
        initialPage = pictures.indexOfFirst { it.handle == handle }.coerceAtLeast(0),
        pageCount = { pictures.size },
    )
    val current: PtpObjectInfo? = pictures.getOrNull(pagerState.currentPage)

    // Loaded previews by handle, shared by the pages and the Share action.
    val previews = remember { mutableStateMapOf<Long, PreviewResult>() }
    val snackbarHostState = remember { SnackbarHostState() }

    // Each preview is up to a 4 MB partial read: keep only the visible page and its neighbours.
    LaunchedEffect(pagerState.currentPage, pictures) {
        val keep = (pagerState.currentPage - 1..pagerState.currentPage + 1)
            .mapNotNull { pictures.getOrNull(it)?.handle }
            .toSet()
        previews.keys.retainAll(keep)
    }

    LaunchedEffect(message) {
        message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.messageShown()
        }
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = current?.filename ?: "",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                windowInsets = WindowInsets(0),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (current != null) {
                        val saved = current.filename in downloadedFilenames
                        IconButton(
                            onClick = { viewModel.downloadOne(current) },
                            enabled = !saved && downloadProgress == null,
                        ) {
                            if (downloadProgress != null) {
                                CircularProgressIndicator(
                                    color = Color.White,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.padding(12.dp),
                                )
                            } else {
                                Icon(
                                    imageVector = if (saved) Icons.Default.DownloadDone else Icons.Default.Download,
                                    contentDescription = if (saved) "Saved to phone" else "Save to phone",
                                    tint = Color.White.copy(alpha = if (saved) 0.5f else 1f),
                                )
                            }
                        }
                    }
                    val shareBytes = current?.let { previews[it.handle]?.imageBytes }
                    IconButton(
                        onClick = {
                            val bytes = shareBytes ?: return@IconButton
                            scope.launch {
                                val file = withContext(Dispatchers.IO) {
                                    File(context.cacheDir, "nico_preview.jpg")
                                        .also { it.writeBytes(bytes) }
                                }
                                val uri = FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    file,
                                )
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "image/jpeg"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(intent, null))
                            }
                        },
                        enabled = shareBytes != null,
                    ) {
                        Icon(Icons.Default.Share, contentDescription = "Share", tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Black.copy(alpha = 0.7f),
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White,
                ),
            )
        },
    ) { innerPadding ->
        HorizontalPager(
            state = pagerState,
            key = { pictures[it].handle },
            beyondViewportPageCount = 1,   // preload the neighbours for a smooth swipe
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(Color.Black),
        ) { page ->
            val info = pictures[page]
            PreviewPage(
                info = info,
                result = previews[info.handle],
                onLoad = { previews[info.handle] = viewModel.getPreview(info.handle, info.filename) },
            )
        }
    }
}

@Composable
private fun PreviewPage(
    info: PtpObjectInfo,
    result: PreviewResult?,
    onLoad: suspend () -> Unit,
) {
    LaunchedEffect(info.handle) {
        if (result == null) onLoad()
    }

    // Zoom is per page and resets when the page is recomposed fresh after a swipe.
    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        scale = (scale * zoomChange).coerceIn(1f, 8f)
        offset = if (scale > 1f) offset + panChange else Offset.Zero
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            val bitmap = result?.bitmap
            when {
                result == null -> CircularProgressIndicator(color = Color.White)
                bitmap != null -> {
                    Image(
                        bitmap = bitmap,
                        contentDescription = info.filename,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y,
                            )
                            // One-finger drags go to the pager unless the picture is zoomed in.
                            .transformable(transformState, canPan = { scale > 1f }),
                    )
                }
                else -> Text("Preview not available", color = Color.White)
            }
        }

        // EXIF info overlaid at the top so the image can be centered on the full area
        ExifHeader(
            captureDate = info.captureDate,
            exifData = result?.exifData,
            modifier = Modifier.align(Alignment.TopStart),
        )
    }
}

@Composable
private fun ExifHeader(
    captureDate: String,
    exifData: ExifData?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color.Black)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(
            text = formatCaptureDate(captureDate),
            color = Color.White.copy(alpha = 0.55f),
            fontSize = 14.sp,
            fontWeight = FontWeight.Light,
            modifier = Modifier.padding(top = 2.dp),
        )
        if (exifData != null) {
            val parts = listOfNotNull(
                exifData.shutterDisplay,
                exifData.apertureDisplay,
                exifData.focalLengthDisplay,
                exifData.isoDisplay,
            )
            if (parts.isNotEmpty()) {
                Text(
                    text = parts.joinToString(" | "),
                    color = Color.White.copy(alpha = 0.75f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Light,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
    }
}

private fun formatCaptureDate(raw: String): String {
    if (raw.length < 15) return raw
    return try {
        // Input: "YYYYMMDDTHHmmss"
        "${raw.substring(6, 8)}/${raw.substring(4, 6)}/${raw.substring(0, 4)}" +
            "  ${raw.substring(9, 11)}:${raw.substring(11, 13)}:${raw.substring(13, 15)}"
    } catch (_: Exception) {
        raw
    }
}
