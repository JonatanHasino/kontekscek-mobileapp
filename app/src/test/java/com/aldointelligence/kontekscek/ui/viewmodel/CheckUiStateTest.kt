package com.aldointelligence.kontekscek.ui.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class CheckUiStateTest {

    @Test
    fun `failAnalysis selalu mematikan loading`() {
        val state =
            CheckUiState(
                loading = true,
                stage = "Menganalisis prompt…",
            )

        val failed = state.failAnalysis("PRO_REQUIRED", "Butuh Mode Pro.")

        assertFalse(failed.loading)
        assertEquals("", failed.stage)
        assertEquals("PRO_REQUIRED", failed.errorCode)
        assertEquals("Butuh Mode Pro.", failed.errorMessage)
    }

    @Test
    fun `cancelAnalysis selalu mematikan loading dan memberi pesan batal`() {
        val state = CheckUiState(loading = true, stage = "Menganalisis prompt…")

        val cancelled = state.cancelAnalysis()

        assertFalse(cancelled.loading)
        assertEquals("", cancelled.stage)
        assertEquals("CANCELLED", cancelled.errorCode)
        assertEquals("Analisis dibatalkan. Kamu bisa mencoba lagi.", cancelled.errorMessage)
    }

    @Test
    fun `proActive hanya true jika server mendukung dan mode lokal aktif`() {
        assertFalse(CheckUiState(serverProFeatures = null, proModeEnabled = true).proActive)
        assertFalse(CheckUiState(serverProFeatures = false, proModeEnabled = true).proActive)
        assertFalse(CheckUiState(serverProFeatures = true, proModeEnabled = false).proActive)
        assertEquals(true, CheckUiState(serverProFeatures = true, proModeEnabled = true).proActive)
        assertNull(CheckUiState().result)
    }
}
