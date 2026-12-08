package com.haecksenwerk.nico.browser

import com.haecksenwerk.nico.ptp.PtpObjectInfo

sealed class BrowserUiState {
    data object NoCamera : BrowserUiState()
    data object Loading : BrowserUiState()
    data object Empty : BrowserUiState()
    data class Ready(val items: List<PtpObjectInfo>) : BrowserUiState()
    data class Error(val message: String) : BrowserUiState()
}

// Nikon Z bodies record MOV/MP4. Their object formats vary by body (0x300D QuickTime,
// 0xB982 MP4, or 0x3000 Undefined on the Z fc), so the extension is the reliable signal.
private val VIDEO_EXTENSIONS = setOf("mov", "mp4", "avi", "nev")

/** Videos get a thumbnail with a video badge only: no preview, not selectable for saving. */
val PtpObjectInfo.isVideo: Boolean
    get() = filename.substringAfterLast('.', "").lowercase() in VIDEO_EXTENSIONS
