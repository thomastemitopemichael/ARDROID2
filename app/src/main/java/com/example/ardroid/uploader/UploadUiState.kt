package com.example.ardroid.uploader

/** What the upload dialog shows while (and after) a firmware upload runs. */
data class UploadUiState(
    val boardName: String,
    val progress: Float = 0f,
    val stage: String = "Preparing...",
    val log: List<String> = emptyList(),
    val finished: Boolean = false,
    val success: Boolean = false,
    val message: String = "",
)
