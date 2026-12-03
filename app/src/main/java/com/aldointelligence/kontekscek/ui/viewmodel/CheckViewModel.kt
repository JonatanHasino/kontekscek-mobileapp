package com.aldointelligence.kontekscek.ui.viewmodel

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.aldointelligence.kontekscek.BuildConfig
import com.aldointelligence.kontekscek.data.AiPreferences
import com.aldointelligence.kontekscek.data.LastAnalysis
import com.aldointelligence.kontekscek.data.remote.AnalyzeClient
import com.aldointelligence.kontekscek.data.remote.dto.AnalyzeRequest
import com.aldointelligence.kontekscek.data.remote.dto.ContextPresetDto
import com.aldointelligence.kontekscek.data.remote.mapper.toDomain
import com.aldointelligence.kontekscek.domain.guard.PrivacyGuard
import com.aldointelligence.kontekscek.domain.input.ChatExportParser
import com.aldointelligence.kontekscek.domain.lint.LocalPromptLinter
import com.aldointelligence.kontekscek.domain.model.AnalysisResult
import com.aldointelligence.kontekscek.domain.model.AnalysisSource
import com.aldointelligence.kontekscek.domain.model.SUPPORTED_SCHEMA_VERSION
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class CheckDepth(val label: String) {
    FAST("Cepat"),
    DEEP("Mendalam"),
}

enum class AnalysisMode(val label: String) {
    AI("AI Online"),
    LOCAL("Lint Lokal"),
}

enum class CheckContext(
    val label: String,
    val description: String,
    val objective: String,
    val audience: String,
) {
    KULIAH(
        "Kuliah",
        "Tugas akademik, makalah, riset, dan sitasi.",
        "Tugas akademik; utamakan argumen, struktur, dan sumber yang bisa diverifikasi.",
        "Dosen atau pembaca akademik.",
    ),
    KERJA(
        "Kerja",
        "Laporan kantor, SOP, kode, dan komunikasi profesional.",
        "Pekerjaan profesional; utamakan akurasi, kejelasan, dan kepatuhan SOP.",
        "Atasan, tim, atau pemangku kepentingan internal.",
    ),
    KLIEN(
        "Klien",
        "Brief proyek, desain, konten, dan kerahasiaan klien.",
        "Proyek klien; utamakan kesesuaian brief, kualitas deliverable, dan kerahasiaan.",
        "Klien atau pengguna akhir.",
    ),
}

data class CheckPrivacyPreview(
    val sanitizedPrompt: String,
    val sanitizedOutput: String,
    val sanitizedBrief: String,
    val findings: List<PrivacyGuard.Finding>,
)

data class SharedInput(
    val rawText: String,
    val detectedPrompt: String? = null,
    val detectedOutput: String? = null,
) {
    val hasAutoSplit: Boolean get() = !detectedPrompt.isNullOrBlank() || !detectedOutput.isNullOrBlank()
}

data class CheckUiState(
    val prompt: String = "",
    val output: String = "",
    val brief: String = "",
    val depth: CheckDepth = CheckDepth.FAST,
    val context: CheckContext = CheckContext.KULIAH,
    val analysisMode: AnalysisMode = AnalysisMode.AI,
    val loading: Boolean = false,
    val stage: String = "",
    val result: AnalysisResult? = null,
    val errorMessage: String? = null,
    val errorCode: String? = null,
    val privacyPreview: CheckPrivacyPreview? = null,
    val showConsent: Boolean = false,
    val pendingShared: SharedInput? = null,
    val serverUrl: String = "",
    val serverConfigured: Boolean = false,
    /** null = belum dicek; false = health check gagal. */
    val serverReachable: Boolean? = null,
    val saveTextHistory: Boolean = true,
    val consentGiven: Boolean = false,
    val lastAnalysis: LastAnalysis? = null,
    val previousScore: Int? = null,
    val showBrief: Boolean = false,
    /** null = status server belum diketahui. */
    val serverProFeatures: Boolean? = null,
    val proModeEnabled: Boolean = true,
) {
    val proActive: Boolean get() = serverProFeatures == true && proModeEnabled
}

class CheckViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = AiPreferences(application)
    private val _state = MutableStateFlow(CheckUiState())
    val state: StateFlow<CheckUiState> = _state.asStateFlow()

    private var draftJob: Job? = null
    private var analyzeJob: Job? = null
    private var healthJob: Job? = null
    private var lastSanitized: SanitizedInput? = null

    private data class SanitizedInput(
        val prompt: String,
        val output: String,
        val brief: String,
    )

    init {
        val draft = prefs.loadDraft()
        _state.value =
            _state.value.copy(
                prompt = draft.prompt,
                output = draft.output,
                brief = draft.brief,
                serverUrl = effectiveServerUrl(),
                serverConfigured = effectiveServerUrl().isNotBlank(),
                saveTextHistory = prefs.saveTextHistory(),
                consentGiven = prefs.consentGiven(),
                lastAnalysis = prefs.loadLastAnalysis(),
                proModeEnabled = prefs.proModeEnabled(),
                context =
                    runCatching { CheckContext.valueOf(prefs.contextMode()) }
                        .getOrDefault(CheckContext.KULIAH),
                analysisMode =
                    runCatching { AnalysisMode.valueOf(prefs.analysisMode()) }
                        .getOrDefault(AnalysisMode.AI),
            )
        refreshServerCapabilities()
    }

    // ===== Input =====

    fun updatePrompt(value: String) {
        _state.value = _state.value.copy(prompt = value, errorMessage = null)
        persistDraft()
    }

    fun updateOutput(value: String) {
        _state.value = _state.value.copy(output = value, errorMessage = null)
        persistDraft()
    }

    fun updateBrief(value: String) {
        _state.value = _state.value.copy(brief = value)
        persistDraft()
    }

    fun toggleBrief() {
        _state.value = _state.value.copy(showBrief = !_state.value.showBrief)
    }

    fun pastePrompt(value: String) {
        updatePrompt(value)
    }

    fun pasteOutput(value: String) {
        updateOutput(value)
    }

    fun clearPrompt() = updatePrompt("")

    fun clearOutput() = updateOutput("")

    fun setContext(context: CheckContext) {
        prefs.setContextMode(context.name)
        _state.value = _state.value.copy(context = context)
    }

    fun setAnalysisMode(mode: AnalysisMode) {
        prefs.setAnalysisMode(mode.name)
        _state.value = _state.value.copy(analysisMode = mode, errorMessage = null, errorCode = null)
    }

    fun setDepth(depth: CheckDepth) {
        if (depth == CheckDepth.DEEP && !_state.value.proActive) {
            _state.value =
                _state.value.failAnalysis(
                    "PRO_REQUIRED",
                    "Cek Mendalam butuh Mode Pro. Aktifkan Pro lewat status di layar Cek.",
                )
            return
        }
        _state.value = _state.value.copy(depth = depth, errorMessage = null, errorCode = null)
    }

    fun setProModeEnabled(enabled: Boolean) {
        if (enabled && _state.value.serverProFeatures != true) {
            _state.value =
                _state.value.failAnalysis(
                    "PRO_REQUIRED",
                    "Server belum mengaktifkan fitur Pro. Cek status server lalu coba lagi.",
                )
            return
        }
        prefs.setProModeEnabled(enabled)
        _state.value =
            _state.value.copy(
                proModeEnabled = enabled,
                depth = if (!enabled && _state.value.depth == CheckDepth.DEEP) CheckDepth.FAST else _state.value.depth,
                showBrief = if (enabled) _state.value.showBrief else false,
                errorCode = null,
                errorMessage = null,
            )
    }

    fun setSaveTextHistory(enabled: Boolean) {
        prefs.setSaveTextHistory(enabled)
        _state.value = _state.value.copy(saveTextHistory = enabled)
        if (!enabled) {
            prefs.clearAnalysisData()
            _state.value = _state.value.copy(lastAnalysis = null)
        } else {
            persistDraft()
        }
    }

    fun setServerUrl(url: String) {
        prefs.setServerUrl(url)
        val effective = effectiveServerUrl()
        _state.value =
            _state.value.copy(
                serverUrl = effective,
                serverConfigured = effective.isNotBlank(),
                serverReachable = null,
                serverProFeatures = null,
                errorMessage = null,
                errorCode = null,
            )
        healthJob?.cancel()
        if (effective.isNotBlank()) {
            refreshServerCapabilities()
        }
    }

    // ===== Consent =====

    fun requestConsentIfNeeded(): Boolean {
        if (prefs.consentGiven()) return false
        _state.value = _state.value.copy(showConsent = true)
        return true
    }

    fun giveConsent() {
        prefs.setConsentGiven(true)
        _state.value = _state.value.copy(showConsent = false, consentGiven = true)
        startAnalyzeFlow(_state.value.prompt, _state.value.output, _state.value.brief)
    }

    fun declineConsent() {
        _state.value =
            _state.value.copy(
                showConsent = false,
                errorMessage = "Persetujuan diperlukan untuk memakai analisis AI. Kamu tetap bisa memakai lint lokal.",
            )
    }

    fun withdrawConsent() {
        prefs.setConsentGiven(false)
        _state.value = _state.value.copy(consentGiven = false)
    }

    // ===== Analisis =====

    fun requestAnalyze() {
        val state = _state.value
        if (state.prompt.trim().length < 10) {
            _state.value = state.copy(errorMessage = "Prompt minimal 10 karakter agar bisa dianalisis.")
            return
        }
        if (state.analysisMode == AnalysisMode.LOCAL) {
            runLocalLintNow()
            return
        }
        if (!state.proActive && (state.depth == CheckDepth.DEEP || state.brief.isNotBlank())) {
            _state.value =
                state.failAnalysis(
                    "PRO_REQUIRED",
                    proRequiredMessage(state.depth, state.brief),
                )
            return
        }
        val baseUrl = effectiveServerUrl()
        if (baseUrl.isBlank() || !isOnline()) {
            val reason = if (baseUrl.isBlank()) {
                "Server AI belum diatur. Ini hasil lint lokal."
            } else {
                "Kamu sedang offline. Ini hasil lint lokal."
            }
            _state.value =
                state.copy(
                    loading = true,
                    stage = "Memeriksa secara lokal…",
                    result = null,
                    errorMessage = null,
                    previousScore = state.result?.score?.overall ?: state.lastAnalysis?.result?.score?.overall,
                )
            runLocalFallback(SanitizedInput(state.prompt, state.output, state.brief), reason)
            return
        }
        if (requestConsentIfNeeded()) return
        startAnalyzeFlow(state.prompt, state.output, state.brief)
    }

    private fun startAnalyzeFlow(prompt: String, output: String, brief: String) {
        if (_state.value.analysisMode == AnalysisMode.LOCAL) {
            runLocalLintNow()
            return
        }
        val state = _state.value
        if (!state.proActive && (state.depth == CheckDepth.DEEP || brief.isNotBlank())) {
            _state.value =
                state.failAnalysis(
                    "PRO_REQUIRED",
                    proRequiredMessage(state.depth, brief),
                )
            return
        }
        val previous = state.result?.score?.overall ?: state.lastAnalysis?.result?.score?.overall
        _state.value =
            _state.value.copy(
                loading = true,
                stage = "Menyensor data sensitif…",
                result = null,
                errorMessage = null,
                previousScore = previous,
            )
        val promptGuard = PrivacyGuard.sanitize(prompt)
        val outputGuard = PrivacyGuard.sanitize(output)
        val briefGuard = PrivacyGuard.sanitize(brief)

        val findings =
            (promptGuard.findings + outputGuard.findings + briefGuard.findings)
                .groupBy { it.type }
                .map { (type, list) -> PrivacyGuard.Finding(type, list.sumOf { it.count }) }

        if (findings.isNotEmpty()) {
            _state.value =
                _state.value.copy(
                    loading = false,
                    stage = "",
                    privacyPreview =
                        CheckPrivacyPreview(
                            sanitizedPrompt = promptGuard.sanitized,
                            sanitizedOutput = outputGuard.sanitized,
                            sanitizedBrief = briefGuard.sanitized,
                            findings = findings,
                        ),
                )
            return
        }

        performAnalyze(
            SanitizedInput(
                prompt = promptGuard.sanitized,
                output = outputGuard.sanitized,
                brief = briefGuard.sanitized,
            ),
        )
    }

    fun confirmPrivacyPreviewAndAnalyze() {
        val preview = _state.value.privacyPreview ?: return
        _state.value = _state.value.copy(privacyPreview = null, loading = true, stage = "Mengirim versi tersensor…")
        performAnalyze(
            SanitizedInput(
                prompt = preview.sanitizedPrompt,
                output = preview.sanitizedOutput,
                brief = preview.sanitizedBrief,
            ),
        )
    }

    fun cancelPrivacyPreview() {
        _state.value =
            _state.value.copy(
                privacyPreview = null,
                loading = false,
                stage = "",
                errorMessage = "Dibatalkan. Tidak ada teks yang dikirim.",
            )
    }

    private fun performAnalyze(input: SanitizedInput) {
        lastSanitized = input
        val baseUrl = effectiveServerUrl()
        if (baseUrl.isBlank()) {
            runLocalFallback(input, "Server AI belum diatur. Ini hasil lint lokal.")
            return
        }
        if (!isOnline()) {
            runLocalFallback(input, "Kamu sedang offline. Ini hasil lint lokal.")
            return
        }

        _state.value = _state.value.copy(loading = true, stage = "Menganalisis prompt…", errorMessage = null)
        analyzeJob?.cancel()
        analyzeJob = viewModelScope.launch {
            try {
                val client = AnalyzeClient(baseUrl)
            val request =
                AnalyzeRequest(
                    requestId = UUID.randomUUID().toString(),
                    depth = _state.value.depth.name,
                    prompt = input.prompt,
                    output = input.output.ifBlank { null },
                    brief = input.brief.ifBlank { null },
                    contextPreset =
                        ContextPresetDto(
                            objective = _state.value.context.objective,
                            audience = _state.value.context.audience,
                        ),
                    clientVersion = BuildConfig.VERSION_NAME,
                )
            when (val outcome = client.analyze(request)) {
                is AnalyzeClient.Outcome.Ok -> {
                    val response = outcome.body
                    if (response.schemaVersion > SUPPORTED_SCHEMA_VERSION) {
                        _state.value =
                            _state.value.copy(
                                loading = false,
                                stage = "",
                                serverReachable = true,
                                errorCode = "SCHEMA_TOO_NEW",
                                errorMessage = "Server memakai format lebih baru. Perbarui aplikasi KonteksCek.",
                            )
                        return@launch
                    }
                    _state.value = _state.value.copy(serverReachable = true)
                    val domain = response.toDomain()
                    finishWithResult(input, domain)
                }

                is AnalyzeClient.Outcome.Err -> {
                    when (outcome.code) {
                        "QUOTA_EXCEEDED" -> {
                            val reset =
                                outcome.retryAfterSec?.let { detik ->
                                    " Coba lagi dalam ±${(detik / 60).coerceAtLeast(1)} menit."
                                } ?: ""
                            _state.value =
                                _state.value.copy(
                                    serverReachable = true,
                                    errorCode = outcome.code,
                                    errorMessage = "Kuota Cek Cepat hari ini habis.$reset",
                                )
                            runLocalFallback(input, "Kuota server habis. Ini hasil lint lokal.")
                        }

                        "RATE_LIMITED" -> {
                            _state.value =
                                _state.value
                                    .failAnalysis(
                                        code = outcome.code,
                                        message = "Terlalu banyak permintaan. Tunggu sebentar lalu coba lagi.",
                                    )
                                    .copy(serverReachable = true)
                        }

                        "PRO_REQUIRED" -> {
                            _state.value =
                                _state.value
                                    .failAnalysis(
                                        code = outcome.code,
                                        message =
                                            outcome.message.ifBlank {
                                                proRequiredMessage(_state.value.depth, _state.value.brief)
                                            },
                                    )
                                    .copy(serverReachable = true, serverProFeatures = false, depth = CheckDepth.FAST)
                        }

                        "INPUT_TOO_LARGE" -> {
                            _state.value =
                                _state.value
                                    .failAnalysis(
                                        code = outcome.code,
                                        message = outcome.message.ifBlank { "Teks terlalu panjang. Potong dulu ya." },
                                    )
                                    .copy(serverReachable = true)
                        }

                        "NETWORK" -> {
                            _state.value =
                                _state.value.copy(
                                    serverReachable = false,
                                    errorCode = outcome.code,
                                    errorMessage = outcome.message,
                                )
                            runLocalFallback(input, "Server belum bisa dihubungi. Ini hasil lint lokal.")
                        }

                        "PROVIDER_UNAVAILABLE", "ANALYSIS_FAILED", "BAD_RESPONSE" -> {
                            _state.value =
                                _state.value.copy(
                                    serverReachable = true,
                                    errorCode = outcome.code,
                                    errorMessage = outcome.message,
                                )
                            runLocalFallback(input, "Analisis AI gagal. Ini hasil lint lokal.")
                        }

                        else -> {
                            _state.value =
                                _state.value.copy(
                                    serverReachable = true,
                                    errorCode = outcome.code,
                                    errorMessage = outcome.message.ifBlank { "Terjadi kesalahan." },
                                )
                            runLocalFallback(input, "Analisis AI gagal. Ini hasil lint lokal.")
                        }
                    }
                }
            }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.failAnalysis("UNKNOWN", "Analisis gagal. Coba lagi.")
            }
        }
    }

    fun runLocalLintNow() {
        val state = _state.value
        if (state.prompt.trim().length < 10) {
            _state.value = state.copy(errorMessage = "Prompt minimal 10 karakter.")
            return
        }
        analyzeJob?.cancel()
        analyzeJob = null
        prefs.setAnalysisMode(AnalysisMode.LOCAL.name)
        _state.value = _state.value.copy(analysisMode = AnalysisMode.LOCAL)
        runLocalFallback(
            SanitizedInput(state.prompt, state.output, state.brief),
            "Hasil lint lokal di perangkat.",
        )
    }

    private fun runLocalFallback(input: SanitizedInput, reason: String) {
        val local = LocalPromptLinter.analyze(input.prompt, input.output, input.brief)
        val result = local.copy(sourceNote = reason)
        finishWithResult(input, result, keepError = true)
    }

    private fun finishWithResult(input: SanitizedInput, result: AnalysisResult, keepError: Boolean = false) {
        val state = _state.value
        val safeError = if (keepError) state.errorMessage else null
        _state.value =
            state.copy(
                loading = false,
                stage = "",
                result = result,
                errorMessage = safeError,
                errorCode = if (keepError) state.errorCode else null,
                lastAnalysis = LastAnalysis(result, input.prompt, input.output),
            )
        val saved = _state.value.lastAnalysis ?: LastAnalysis(result, input.prompt, input.output)
        prefs.saveLastAnalysis(saved)
        if (result.source == AnalysisSource.LOCAL) {
            prefs.saveDraft(AiPreferences.Draft(input.prompt, input.output, input.brief))
        }
    }

    fun retry() {
        prefs.setAnalysisMode(AnalysisMode.AI.name)
        _state.value = _state.value.copy(analysisMode = AnalysisMode.AI)
        val input = lastSanitized
        if (input != null) {
            performAnalyze(input)
        } else {
            requestAnalyze()
        }
    }

    fun cancelAnalyze() {
        if (!_state.value.loading) return
        analyzeJob?.cancel()
        analyzeJob = null
        _state.value = _state.value.cancelAnalysis()
    }

    fun refreshServerCapabilities() {
        val baseUrl = effectiveServerUrl()
        if (baseUrl.isBlank()) {
            _state.value = _state.value.copy(serverReachable = null, serverProFeatures = null)
            return
        }
        healthJob?.cancel()
        healthJob =
            viewModelScope.launch {
                when (val outcome = AnalyzeClient(baseUrl).health()) {
                    is AnalyzeClient.HealthOutcome.Ok -> {
                        if (effectiveServerUrl() != baseUrl) return@launch
                        val pro = outcome.proFeatures
                        val active = pro && _state.value.proModeEnabled
                        _state.value =
                            _state.value.copy(
                                serverReachable = true,
                                serverProFeatures = pro,
                                depth = if (!active && _state.value.depth == CheckDepth.DEEP) CheckDepth.FAST else _state.value.depth,
                                showBrief = if (active) _state.value.showBrief else false,
                            )
                    }

                    AnalyzeClient.HealthOutcome.Err -> {
                        if (effectiveServerUrl() != baseUrl) return@launch
                        _state.value = _state.value.copy(serverReachable = false, serverProFeatures = null)
                    }
                }
            }
    }

    private fun proRequiredMessage(depth: CheckDepth, brief: String): String =
        when {
            depth == CheckDepth.DEEP -> "Cek Mendalam butuh Mode Pro. Aktifkan Pro lewat status di layar Cek."
            brief.isNotBlank() -> "Brief/persyaratan tugas butuh Mode Pro. Aktifkan Pro lewat status di layar Cek."
            else -> "Fitur ini butuh Mode Pro. Aktifkan Pro lewat status di layar Cek."
        }

    fun reanalyzeWithAnswers(answers: Map<String, String>) {
        if (answers.isEmpty()) return
        val addition =
            answers.entries.joinToString("\n") { (question, answer) ->
                "- $question → $answer"
            }
        val augmented = "${_state.value.prompt}\n\nKlarifikasi tambahan:\n$addition"
        startAnalyzeFlow(augmented, _state.value.output, _state.value.brief)
    }

    fun useRewrittenPrompt() {
        val rewritten = _state.value.result?.rewrittenPrompt.orEmpty()
        if (rewritten.isBlank()) return
        _state.value =
            _state.value.copy(
                prompt = rewritten,
                result = null,
                errorMessage = null,
                errorCode = null,
            )
        persistDraft()
    }

    fun clearResult() {
        _state.value = _state.value.copy(result = null, errorMessage = null, errorCode = null)
    }

    fun dismissError() {
        _state.value = _state.value.copy(errorMessage = null, errorCode = null)
    }

    fun openLastAnalysis() {
        val last = _state.value.lastAnalysis ?: return
        _state.value = _state.value.copy(result = last.result, errorMessage = null, errorCode = null)
    }

    // ===== Share / Process Text =====

    fun onSharedText(text: String) {
        if (text.isBlank()) return
        val parsed = ChatExportParser.parse(text)
        _state.value =
            _state.value.copy(
                pendingShared =
                    SharedInput(
                        rawText = text,
                        detectedPrompt = parsed?.prompt,
                        detectedOutput = parsed?.output,
                    ),
            )
    }

    fun applySharedAsPrompt() {
        val pending = _state.value.pendingShared ?: return
        _state.value = _state.value.copy(prompt = pending.rawText, pendingShared = null)
        persistDraft()
    }

    fun applySharedAsOutput() {
        val pending = _state.value.pendingShared ?: return
        _state.value = _state.value.copy(output = pending.rawText, pendingShared = null)
        persistDraft()
    }

    fun applySharedAutoSplit() {
        val pending = _state.value.pendingShared ?: return
        _state.value =
            _state.value.copy(
                prompt = pending.detectedPrompt.orEmpty(),
                output = pending.detectedOutput.orEmpty(),
                pendingShared = null,
            )
        persistDraft()
    }

    fun dismissShared() {
        _state.value = _state.value.copy(pendingShared = null)
    }

    // ===== Data =====

    fun clearAnalysisData() {
        draftJob?.cancel()
        analyzeJob?.cancel()
        analyzeJob = null
        prefs.clearAnalysisData()
        _state.value =
            _state.value.copy(
                lastAnalysis = null,
                result = null,
                prompt = "",
                output = "",
                brief = "",
                errorMessage = null,
                errorCode = null,
            )
    }

    private fun persistDraft() {
        draftJob?.cancel()
        val snapshot = AiPreferences.Draft(_state.value.prompt, _state.value.output, _state.value.brief)
        draftJob =
            viewModelScope.launch {
                delay(350)
                prefs.saveDraft(snapshot)
            }
    }

    private fun effectiveServerUrl(): String =
        prefs.serverUrl().ifBlank { BuildConfig.API_BASE_URL }.trim()

    private fun isOnline(): Boolean {
        val manager = getApplication<Application>().getSystemService(ConnectivityManager::class.java)
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
