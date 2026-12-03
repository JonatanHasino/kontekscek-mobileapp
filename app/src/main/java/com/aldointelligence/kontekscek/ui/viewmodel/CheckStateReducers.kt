package com.aldointelligence.kontekscek.ui.viewmodel

/**
 * Transisi state yang wajib selalu mematikan indikator loading.
 * Dipisah agar bisa diuji tanpa Android runtime.
 */
internal fun CheckUiState.failAnalysis(code: String, message: String): CheckUiState =
    copy(
        loading = false,
        stage = "",
        errorCode = code,
        errorMessage = message,
    )

internal fun CheckUiState.cancelAnalysis(): CheckUiState =
    copy(
        loading = false,
        stage = "",
        errorCode = "CANCELLED",
        errorMessage = "Analisis dibatalkan. Kamu bisa mencoba lagi.",
    )
