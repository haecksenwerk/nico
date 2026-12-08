package com.haecksenwerk.nico.browser

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import coil3.ImageLoader
import coil3.key.Keyer
import coil3.memory.MemoryCache
import com.haecksenwerk.nico.camera.CameraRepository
import com.haecksenwerk.nico.camera.ConnectionState
import com.haecksenwerk.nico.camera.ObjectEvent
import com.haecksenwerk.nico.ptp.PtpConstants
import com.haecksenwerk.nico.ptp.PtpObjectInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

data class ExifData(
    val shutterDisplay: String?,
    val apertureDisplay: String?,
    val focalLengthDisplay: String?,
    val isoDisplay: String?,
)

/**
 * [imageBytes] is the JPEG as read from the camera (used for sharing); [bitmap] is the same
 * picture decoded off the main thread and downsampled for display.
 */
class PreviewResult(
    val imageBytes: ByteArray?,
    val bitmap: ImageBitmap?,
    val exifData: ExifData?,
)

@SuppressLint("StaticFieldLeak")
class BrowserViewModel(
    private val context: Context,
    private val repository: CameraRepository,
) : ViewModel() {

    val imageLoader: ImageLoader = ImageLoader.Builder(context)
        .components {
            add(Keyer<PtpThumbKey> { data, _ -> "ptp_thumb_${data.handle}" })
            add(PtpThumbFetcher.Factory(repository))
        }
        .memoryCache {
            MemoryCache.Builder()
                .maxSizePercent(context, 0.15)
                .build()
        }
        .build()

    private val _uiState = MutableStateFlow<BrowserUiState>(BrowserUiState.NoCamera)
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    private val _selectedHandles = MutableStateFlow<Set<Long>>(emptySet())
    val selectedHandles: StateFlow<Set<Long>> = _selectedHandles.asStateFlow()

    private val _downloadProgress = MutableStateFlow<Float?>(null)
    val downloadProgress: StateFlow<Float?> = _downloadProgress.asStateFlow()

    private val _downloadedFilenames = MutableStateFlow<Set<String>>(emptySet())
    val downloadedFilenames: StateFlow<Set<String>> = _downloadedFilenames.asStateFlow()

    // Pull-to-refresh: the grid stays visible while the list is re-read.
    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    // One-shot result of a save ("Saved 5 · 1 failed"); cleared via [messageShown].
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    init {
        viewModelScope.launch {
            var previous = ConnectionState.IDLE
            repository.state.collect { state ->
                val fromCapture = previous == ConnectionState.CAPTURING
                previous = state
                when (state) {
                    // A shot passes READY → CAPTURING → READY; re-listing the whole card then
                    // would cost one GetObjectInfo per picture while live view runs. New shots
                    // arrive through ObjectAdded events instead (see onObjectEvent).
                    ConnectionState.READY -> if (!fromCapture) loadObjects(initial = true)
                    ConnectionState.IDLE, ConnectionState.USB_CONNECTED, ConnectionState.ERROR -> {
                        _uiState.value = BrowserUiState.NoCamera
                        _selectedHandles.value = emptySet()
                        imageLoader.memoryCache?.clear()
                    }
                    else -> {}
                }
            }
        }
        viewModelScope.launch {
            repository.objectEvents.collect { onObjectEvent(it) }
        }
    }

    fun refresh() {
        if (_refreshing.value || repository.state.value != ConnectionState.READY) return
        viewModelScope.launch { loadObjects(initial = false) }
    }

    /**
     * [initial] shows the full-screen spinner (first load after connecting). A refresh keeps the
     * current grid on screen and only drives the pull-to-refresh indicator.
     */
    private suspend fun loadObjects(initial: Boolean) {
        val keepGrid = !initial && _uiState.value is BrowserUiState.Ready
        if (keepGrid) _refreshing.value = true else _uiState.value = BrowserUiState.Loading
        try {
            val items = withContext(Dispatchers.IO) {
                repository.listImages().sortedByDescending { it.captureDate }
            }
            _downloadedFilenames.value = withContext(Dispatchers.IO) { queryDownloadedFilenames() }
            _uiState.value = if (items.isEmpty()) BrowserUiState.Empty else BrowserUiState.Ready(items)
            val present = items.mapTo(mutableSetOf()) { it.handle }
            _selectedHandles.update { it intersect present }
        } catch (e: Exception) {
            Log.e(TAG, "loadObjects failed", e)
            _uiState.value = BrowserUiState.Error(e.message ?: "Failed to load images")
        } finally {
            _refreshing.value = false
        }
    }

    /** Keeps the grid in step with the card without re-listing it. */
    private suspend fun onObjectEvent(event: ObjectEvent) {
        val current = when (val state = _uiState.value) {
            is BrowserUiState.Ready -> state.items
            BrowserUiState.Empty -> emptyList()
            else -> return   // not loaded yet: the initial listing will include it
        }
        when (event) {
            is ObjectEvent.Added -> {
                if (current.any { it.handle == event.handle }) return
                val info = repository.getObjectInfo(event.handle) ?: return
                if (info.objectFormat == PtpConstants.OBJ_FORMAT_ASSOCIATION) return  // new folder
                _uiState.value = BrowserUiState.Ready(
                    (current + info).sortedByDescending { it.captureDate }
                )
            }
            is ObjectEvent.Removed -> {
                val remaining = current.filterNot { it.handle == event.handle }
                if (remaining.size == current.size) return
                _uiState.value = if (remaining.isEmpty()) BrowserUiState.Empty
                else BrowserUiState.Ready(remaining)
                _selectedHandles.update { it - event.handle }
            }
        }
    }

    fun messageShown() {
        _message.value = null
    }

    /** Only pictures not yet on the phone can be selected (videos are never saved). */
    private fun isSelectable(info: PtpObjectInfo) =
        !info.isVideo && info.filename !in _downloadedFilenames.value

    fun toggleSelection(info: PtpObjectInfo) {
        if (!isSelectable(info)) return
        _selectedHandles.update { current ->
            if (info.handle in current) current - info.handle else current + info.handle
        }
    }

    fun toggleSelectAll(items: List<PtpObjectInfo>) {
        val selectable = items
            .filter(::isSelectable)
            .map { it.handle }
        _selectedHandles.update { current ->
            if (current.size == selectable.size && selectable.isNotEmpty()) emptySet()
            else selectable.toSet()
        }
    }

    /**
     * Loads a preview and EXIF metadata for the detail view.
     * The same 4 MB fetch covers both: EXIF IFDs are always at the start of JPEG/NEF,
     * and for NEF the embedded JPEG preview is within the first few MB.
     */
    suspend fun getPreview(handle: Long, filename: String): PreviewResult = withContext(Dispatchers.IO) {
        val data = repository.getPartialObject(handle, 0L, 4L * 1024 * 1024)
            ?: return@withContext PreviewResult(null, null, null)
        val imageBytes = if (filename.isJpeg()) data else extractLargestJpeg(data)
        val bitmap = imageBytes?.let { decodeForDisplay(it) }
        PreviewResult(imageBytes, bitmap, parseExif(data))
    }

    /**
     * Decodes at a power-of-two subsample so the long side stays ≤ [MAX_PREVIEW_SIDE]. A full
     * 24 MP decode on the main thread during composition was what made swiping stutter.
     */
    private fun decodeForDisplay(jpeg: ByteArray): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        val longSide = maxOf(bounds.outWidth, bounds.outHeight)
        if (longSide <= 0) return null
        var sample = 1
        while (longSide / (sample * 2) >= MAX_PREVIEW_SIDE) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)?.asImageBitmap()
    }

    private fun parseExif(data: ByteArray): ExifData? {
        return try {
            val exif = ExifInterface(data.inputStream())
            val shutterSec = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
            val aperture = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0)
            val focalMm = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0)
            @Suppress("DEPRECATION")
            val iso = exif.getAttributeInt(ExifInterface.TAG_ISO_SPEED_RATINGS, 0)

            val shutterDisplay = if (shutterSec > 0) formatExposureTime(shutterSec) else null
            val apertureDisplay = if (aperture > 0) "f/${formatFNumber(aperture)}" else null
            val focalDisplay = if (focalMm > 0) "${focalMm.roundToInt()}mm" else null
            val isoDisplay = if (iso > 0) "ISO $iso" else null

            if (shutterDisplay == null && apertureDisplay == null && focalDisplay == null && isoDisplay == null)
                null
            else
                ExifData(shutterDisplay, apertureDisplay, focalDisplay, isoDisplay)
        } catch (_: Exception) {
            null
        }
    }

    private fun formatExposureTime(seconds: Double): String {
        return if (seconds >= 1.0) "${seconds.roundToInt()}s" else "1/${(1.0 / seconds).roundToInt()}s"
    }

    private fun formatFNumber(value: Double): String {
        val tenths = (value * 10).roundToInt()
        return if (tenths % 10 == 0) "${tenths / 10}" else "${tenths / 10}.${tenths % 10}"
    }

    /**
     * Scans [data] for embedded JPEG images and returns the largest complete one.
     * Uses the three-byte SOI pattern (0xFF 0xD8 0xFF) to avoid false positives in TIFF
     * binary header data, and firstOrNull for EOI so we stop at the real end-of-image
     * rather than some later 0xFF 0xD9 sequence in adjacent binary data.
     * Falls back to the first (possibly truncated) JPEG when no complete one is found.
     */
    private fun extractLargestJpeg(data: ByteArray): ByteArray? {
        var bestStart = -1
        var bestSize = 0
        var fallbackStart = -1
        var i = 0
        while (i <= data.size - 3) {
            if (data[i] == 0xFF.toByte() && data[i + 1] == 0xD8.toByte() && data[i + 2] == 0xFF.toByte()) {
                val soiAt = i
                var eoiAt = -1
                var j = soiAt + 2
                while (j <= data.size - 2) {
                    if (data[j] == 0xFF.toByte() && data[j + 1] == 0xD9.toByte()) {
                        eoiAt = j
                        break
                    }
                    j++
                }
                if (eoiAt >= 0) {
                    val size = eoiAt + 2 - soiAt
                    if (size > bestSize) { bestStart = soiAt; bestSize = size }
                    i = eoiAt + 2
                } else {
                    fallbackStart = soiAt
                    break
                }
            } else {
                i++
            }
        }
        return when {
            bestSize > 0 -> data.copyOfRange(bestStart, bestStart + bestSize)
            fallbackStart >= 0 -> data.copyOfRange(fallbackStart, data.size)
            else -> null
        }
    }

    fun downloadSelected(items: List<PtpObjectInfo>) {
        save(items.filter { it.handle in _selectedHandles.value }, clearSelection = true)
    }

    /** Save button in the detail view. */
    fun downloadOne(info: PtpObjectInfo) {
        if (isSelectable(info)) save(listOf(info), clearSelection = false)
    }

    private fun save(toDownload: List<PtpObjectInfo>, clearSelection: Boolean) {
        if (toDownload.isEmpty() || _downloadProgress.value != null) return
        viewModelScope.launch(Dispatchers.IO) {
            _downloadProgress.value = 0f
            var failed = 0
            toDownload.forEachIndexed { index, info ->
                runCatching { downloadSingle(info) }.onFailure {
                    Log.e(TAG, "save ${info.filename} failed", it)
                    failed++
                }
                _downloadProgress.value = (index + 1).toFloat() / toDownload.size
            }
            _downloadedFilenames.value = queryDownloadedFilenames()
            _downloadProgress.value = null
            if (clearSelection) _selectedHandles.value = emptySet()
            val saved = toDownload.size - failed
            _message.value = when {
                failed == 0 -> if (saved == 1) "Saved ${toDownload[0].filename}" else "Saved $saved pictures"
                saved == 0 -> if (failed == 1) "Could not save ${toDownload[0].filename}" else "Could not save $failed pictures"
                else -> "Saved $saved · $failed failed"
            }
        }
    }

    private suspend fun downloadSingle(info: PtpObjectInfo) {
        if (info.filename in _downloadedFilenames.value) return
        val mimeType = if (info.filename.isJpeg()) "image/jpeg" else "image/x-nikon-nef"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, info.filename)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/nico")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore insert failed")
            try {
                resolver.openOutputStream(uri)?.use { out -> repository.downloadObject(info.handle, out) }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                "nico",
            )
            dir.mkdirs()
            val file = File(dir, info.filename)
            file.outputStream().use { out -> repository.downloadObject(info.handle, out) }
            MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(mimeType), null)
        }
    }

    @Suppress("DEPRECATION")
    private fun queryDownloadedFilenames(): Set<String> {
        val result = mutableSetOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val projection = arrayOf(MediaStore.Images.Media.DISPLAY_NAME)
            // LIKE handles both "Pictures/nico" and "Pictures/nico/" (MediaStore normalisation varies)
            val selection = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                arrayOf("Pictures/nico%"),
                null,
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    result.add(cursor.getString(nameCol))
                }
            }
        } else {
            File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                "nico",
            ).listFiles()?.forEach { result.add(it.name) }
        }
        return result
    }

    companion object {
        private const val TAG = "nico:Browser"
        private const val MAX_PREVIEW_SIDE = 3000

        private fun String.isJpeg() =
            lowercase().let { it.endsWith(".jpg") || it.endsWith(".jpeg") }

        fun Factory(context: Context, repository: CameraRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    BrowserViewModel(context.applicationContext, repository) as T
            }
    }
}
