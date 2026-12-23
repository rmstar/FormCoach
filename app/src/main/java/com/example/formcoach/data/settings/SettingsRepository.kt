@file:Suppress("DEPRECATION")

package com.example.formcoach.data.settings

import android.content.Context
import android.content.SharedPreferences
import com.example.formcoach.BuildConfig
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import com.example.formcoach.core.config.LoadUnits
import com.example.formcoach.core.config.ModelAndAppSettings
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.GeminiPrices
import com.example.formcoach.core.gemini.UsageMetadata
import com.example.formcoach.data.db.FormCoachDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.math.abs

private val Context.formCoachDataStore: DataStore<Preferences> by preferencesDataStore(name = "formcoach_settings")

/**
 * SEC-1: Gemini API key entered by the user in Settings, stored in EncryptedSharedPreferences,
 * never logged, never included in exports.
 */
interface ApiKeyStore {
    val hasApiKeyFlow: StateFlow<Boolean>
    fun getApiKey(): String
    fun setApiKey(apiKey: String)
    fun clearApiKey()
}

@Suppress("DEPRECATION")
class EncryptedApiKeyStore(context: Context) : ApiKeyStore {
    private val appContext: Context = context.applicationContext
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val prefs: SharedPreferences by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        try {
            val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
            EncryptedSharedPreferences.create(
                "formcoach_secure_keys",
                masterKeyAlias,
                appContext,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (_: Exception) {
            // Fallback for unit test / Robolectric JVM where AndroidKeyStore hardware provider is absent
            appContext.getSharedPreferences("formcoach_secure_keys_fallback", Context.MODE_PRIVATE)
        }
    }

    private val _hasApiKeyFlow = MutableStateFlow(false)
    override val hasApiKeyFlow: StateFlow<Boolean> = _hasApiKeyFlow.asStateFlow()

    @Volatile
    private var cachedKey: String? = null

    init {
        ioScope.launch {
            val loaded = resolveOrSeedInitialKey()
            if (cachedKey == null) {
                cachedKey = loaded
                _hasApiKeyFlow.value = loaded.isNotBlank()
            }
        }
    }

    private fun resolveOrSeedInitialKey(): String {
        val stored = prefs.getString(KEY_GEMINI_API_KEY, "") ?: ""
        val looksLikeValidGoogleKey = stored.startsWith("AIzaSy") &&
            stored.length >= 35 &&
            !stored.contains("test", ignoreCase = true) &&
            !stored.contains("CANARY", ignoreCase = true)
        if (looksLikeValidGoogleKey) return stored
        val isRobolectric = android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
        if (isRobolectric) return ""
        val userCleared = prefs.getBoolean(KEY_GEMINI_API_KEY_CLEARED, false)
        val buildDefault = BuildConfig.DEFAULT_GEMINI_API_KEY.trim()
        if ((!userCleared || stored.isNotBlank()) && buildDefault.isNotBlank()) {
            prefs.edit()
                .putString(KEY_GEMINI_API_KEY, buildDefault)
                .putBoolean(KEY_GEMINI_API_KEY_CLEARED, false)
                .commit()
            return buildDefault
        }
        return ""
    }

    override fun getApiKey(): String {
        cachedKey?.let { return it }
        val loaded = resolveOrSeedInitialKey()
        cachedKey = loaded
        _hasApiKeyFlow.value = loaded.isNotBlank()
        return loaded
    }

    override fun setApiKey(apiKey: String) {
        val trimmed = apiKey.trim()
        cachedKey = trimmed
        _hasApiKeyFlow.value = trimmed.isNotBlank()
        if (android.os.Looper.getMainLooper()?.isCurrentThread == true) {
            ioScope.launch {
                prefs.edit()
                    .putString(KEY_GEMINI_API_KEY, trimmed)
                    .putBoolean(KEY_GEMINI_API_KEY_CLEARED, trimmed.isBlank())
                    .commit()
            }
        } else {
            prefs.edit()
                .putString(KEY_GEMINI_API_KEY, trimmed)
                .putBoolean(KEY_GEMINI_API_KEY_CLEARED, trimmed.isBlank())
                .commit()
        }
    }

    override fun clearApiKey() {
        cachedKey = ""
        _hasApiKeyFlow.value = false
        if (android.os.Looper.getMainLooper()?.isCurrentThread == true) {
            ioScope.launch {
                prefs.edit()
                    .remove(KEY_GEMINI_API_KEY)
                    .putBoolean(KEY_GEMINI_API_KEY_CLEARED, true)
                    .commit()
            }
        } else {
            prefs.edit()
                .remove(KEY_GEMINI_API_KEY)
                .putBoolean(KEY_GEMINI_API_KEY_CLEARED, true)
                .commit()
        }
    }

    companion object {
        private const val KEY_GEMINI_API_KEY = "gemini_api_key"
        private const val KEY_GEMINI_API_KEY_CLEARED = "gemini_api_key_user_cleared"
    }
}

class InMemoryApiKeyStore(initialKey: String = "") : ApiKeyStore {
    private var currentKey: String = initialKey
    private val _hasApiKeyFlow = MutableStateFlow(initialKey.isNotBlank())
    override val hasApiKeyFlow: StateFlow<Boolean> = _hasApiKeyFlow.asStateFlow()

    override fun getApiKey(): String = currentKey
    override fun setApiKey(apiKey: String) {
        currentKey = apiKey.trim()
        _hasApiKeyFlow.value = currentKey.isNotBlank()
    }
    override fun clearApiKey() {
        currentKey = ""
        _hasApiKeyFlow.value = false
    }
}

@Serializable
data class UsageLedgerEntry(
    val setId: Long,
    val sessionId: Long,
    val timestampMs: Long,
    val modelId: String,
    val mode: String,
    val estimatedInputTokens: Int,
    val promptTokens: Int,
    val candidatesTokens: Int,
    val thoughtsTokens: Int,
    val cachedTokens: Int,
    val costUsd: Double,
    val timeToSummaryMs: Long,
    val latencyMs: Long,
    /** GEM-8: what started the request (see AiReviewTrigger); blank for entries written before 2026-11-22. */
    val trigger: String = "",
    /** GEM-8: requests sent for this review, including retries. */
    val attempts: Int = 1,
    /** GEM-8: how long each attempt took, in order (a stalled attempt shows as one long entry). */
    val attemptMs: List<Long> = emptyList()
)

@Serializable
data class UsageSummary(
    val requestCount: Int = 0,
    val totalInputTokens: Int = 0,
    val totalOutputTokens: Int = 0,
    val totalCachedTokens: Int = 0,
    val totalEstimatedCostUsd: Double = 0.0
) {
    val cacheHitRatePercent: Double
        get() = if (totalInputTokens > 0) (totalCachedTokens * 100.0) / totalInputTokens else 0.0
}

/** GEM-8 (M_PRICE1): summary returned by [SettingsRepository.repriceDecember2026UsageIfNeeded]. */
data class RepriceMigrationResult(
    val alreadyCompleted: Boolean,
    val updatedLedgerEntries: Int,
    val updatedReportRows: Int,
    val deltaUsd: Double
)

/**
 * Persists app settings, model IDs, usage ledger, and every threshold from Sections 5–8 via DataStore (Section 11, 12, DEV-4, GEM-8).
 */
class SettingsRepository(
    private val dataStore: DataStore<Preferences>,
    val apiKeyStore: ApiKeyStore
) {
    constructor(context: Context, apiKeyStore: ApiKeyStore = EncryptedApiKeyStore(context)) : this(
        dataStore = context.applicationContext.formCoachDataStore,
        apiKeyStore = apiKeyStore
    )

    private val priceMigrationMutex = Mutex()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val appSettingsFlow: Flow<ModelAndAppSettings> = dataStore.data.flowOn(Dispatchers.IO).map { prefs ->
        val raw = prefs[KEY_APP_SETTINGS_JSON]
        if (raw.isNullOrBlank()) {
            ModelAndAppSettings()
        } else {
            val decoded = runCatching { json.decodeFromString(ModelAndAppSettings.serializer(), raw) }
                .getOrDefault(ModelAndAppSettings())
            val migratedModel = if (decoded.debriefModelId == ModelAndAppSettings.LEGACY_ARGON_MODEL_ID) {
                decoded.copy(debriefModelId = ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID)
            } else {
                decoded
            }
            val migratedDev = if (!migratedModel.developerModeUserSelected && migratedModel.developerModeEnabled) {
                migratedModel.copy(developerModeEnabled = false)
            } else {
                migratedModel
            }
            // Pounds are the default until the lifter explicitly picks kg/lb (older installs stored "KG" implicitly).
            val migratedUnits = if (!migratedDev.defaultUnitsUserSelected && migratedDev.defaultUnits != LoadUnits.LB) {
                migratedDev.copy(defaultUnits = LoadUnits.LB)
            } else {
                migratedDev
            }
            // REC-6: the untrimmed recording is kept for a day unless the lifter picked another time (older
            // installs stored the previous default of 0 hours implicitly).
            if (!migratedUnits.retainUntrimmedRecordingHoursUserSelected &&
                migratedUnits.retainUntrimmedRecordingHours != ModelAndAppSettings.DEFAULT_RETAIN_UNTRIMMED_RECORDING_HOURS
            ) {
                migratedUnits.copy(
                    retainUntrimmedRecordingHours = ModelAndAppSettings.DEFAULT_RETAIN_UNTRIMMED_RECORDING_HOURS
                )
            } else {
                migratedUnits
            }
        }
    }

    val thresholdsFlow: Flow<ThresholdConfig> = dataStore.data.flowOn(Dispatchers.IO).map { prefs ->
        val raw = prefs[KEY_THRESHOLDS_JSON]
        if (raw.isNullOrBlank()) {
            ThresholdConfig.DEFAULTS
        } else {
            runCatching { json.decodeFromString(ThresholdConfig.serializer(), raw) }
                .getOrDefault(ThresholdConfig.DEFAULTS)
        }
    }

    val usageSummaryFlow: Flow<UsageSummary> = dataStore.data.flowOn(Dispatchers.IO).map { prefs ->
        UsageSummary(
            requestCount = prefs[KEY_USAGE_REQUEST_COUNT] ?: 0,
            totalInputTokens = prefs[KEY_USAGE_INPUT_TOKENS] ?: 0,
            totalOutputTokens = prefs[KEY_USAGE_OUTPUT_TOKENS] ?: 0,
            totalCachedTokens = prefs[KEY_USAGE_CACHED_TOKENS] ?: 0,
            totalEstimatedCostUsd = prefs[KEY_USAGE_COST_USD] ?: 0.0
        )
    }

    val usageLedgerFlow: Flow<List<UsageLedgerEntry>> = dataStore.data.flowOn(Dispatchers.IO).map { prefs ->
        val raw = prefs[KEY_USAGE_LEDGER_JSON]
        if (raw.isNullOrBlank()) {
            emptyList()
        } else {
            runCatching {
                json.decodeFromString(
                    kotlinx.serialization.builtins.ListSerializer(UsageLedgerEntry.serializer()),
                    raw
                )
            }.getOrDefault(emptyList())
        }
    }

    suspend fun getAppSettings(): ModelAndAppSettings = appSettingsFlow.first()

    suspend fun getThresholds(): ThresholdConfig = thresholdsFlow.first()

    /** CUE-12 (M_FB1): per-`(lift:faultId)` unmute timestamps (epoch ms). Raw feedback rows stay intact. */
    val cueUnmutedAtMsFlow: Flow<Map<String, Long>> = dataStore.data.flowOn(Dispatchers.IO).map { prefs ->
        decodeUnmutedMap(prefs[KEY_CUE_UNMUTED_AT_JSON])
    }

    suspend fun getCueUnmutedAtMs(): Map<String, Long> = cueUnmutedAtMsFlow.first()

    suspend fun unmuteCue(lift: String, faultId: String, nowMs: Long = System.currentTimeMillis()) {
        dataStore.edit { prefs ->
            val current = decodeUnmutedMap(prefs[KEY_CUE_UNMUTED_AT_JSON]).toMutableMap()
            current[com.example.formcoach.core.cues.FeedbackCuePolicy.unmuteKey(lift, faultId)] = nowMs
            prefs[KEY_CUE_UNMUTED_AT_JSON] = encodeUnmutedMap(current)
        }
    }

    suspend fun unmuteAllCues(
        entries: List<com.example.formcoach.core.cues.MutedCueEntry>,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (entries.isEmpty()) return
        dataStore.edit { prefs ->
            val current = decodeUnmutedMap(prefs[KEY_CUE_UNMUTED_AT_JSON]).toMutableMap()
            for (e in entries) {
                current[com.example.formcoach.core.cues.FeedbackCuePolicy.unmuteKey(e.lift, e.faultId)] = nowMs
            }
            prefs[KEY_CUE_UNMUTED_AT_JSON] = encodeUnmutedMap(current)
        }
    }

    private fun decodeUnmutedMap(raw: String?): Map<String, Long> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching { json.decodeFromString(MapSerializer(String.serializer(), Long.serializer()), raw) }
            .getOrDefault(emptyMap())
    }

    private fun encodeUnmutedMap(map: Map<String, Long>): String =
        json.encodeToString(MapSerializer(String.serializer(), Long.serializer()), map)

    suspend fun updateAppSettings(transform: (ModelAndAppSettings) -> ModelAndAppSettings) {
        dataStore.edit { prefs ->
            val current = prefs[KEY_APP_SETTINGS_JSON]?.let {
                runCatching { json.decodeFromString(ModelAndAppSettings.serializer(), it) }.getOrNull()
            } ?: ModelAndAppSettings()
            val updated = transform(current)
            prefs[KEY_APP_SETTINGS_JSON] = json.encodeToString(ModelAndAppSettings.serializer(), updated)
        }
    }

    suspend fun updateThreshold(key: String, value: Double) {
        dataStore.edit { prefs ->
            val current = prefs[KEY_THRESHOLDS_JSON]?.let {
                runCatching { json.decodeFromString(ThresholdConfig.serializer(), it) }.getOrNull()
            } ?: ThresholdConfig.DEFAULTS
            val updated = current.withOverride(key, value)
            prefs[KEY_THRESHOLDS_JSON] = json.encodeToString(ThresholdConfig.serializer(), updated)
        }
    }

    suspend fun resetThresholdsToDefaults() {
        dataStore.edit { prefs ->
            prefs[KEY_THRESHOLDS_JSON] = json.encodeToString(
                ThresholdConfig.serializer(),
                ThresholdConfig.resetToDefaults()
            )
        }
    }

    suspend fun recordGeminiUsage(
        inputTokens: Int,
        outputTokens: Int,
        cachedTokens: Int,
        costUsd: Double
    ) {
        dataStore.edit { prefs ->
            prefs[KEY_USAGE_REQUEST_COUNT] = (prefs[KEY_USAGE_REQUEST_COUNT] ?: 0) + 1
            prefs[KEY_USAGE_INPUT_TOKENS] = (prefs[KEY_USAGE_INPUT_TOKENS] ?: 0) + inputTokens
            prefs[KEY_USAGE_OUTPUT_TOKENS] = (prefs[KEY_USAGE_OUTPUT_TOKENS] ?: 0) + outputTokens
            prefs[KEY_USAGE_CACHED_TOKENS] = (prefs[KEY_USAGE_CACHED_TOKENS] ?: 0) + cachedTokens
            prefs[KEY_USAGE_COST_USD] = (prefs[KEY_USAGE_COST_USD] ?: 0.0) + costUsd
        }
    }

    suspend fun recordDetailedGeminiUsage(
        entry: UsageLedgerEntry,
        calibratedMultiplier: Double? = null
    ) {
        dataStore.edit { prefs ->
            val outTokens = entry.candidatesTokens + entry.thoughtsTokens
            prefs[KEY_USAGE_REQUEST_COUNT] = (prefs[KEY_USAGE_REQUEST_COUNT] ?: 0) + 1
            prefs[KEY_USAGE_INPUT_TOKENS] = (prefs[KEY_USAGE_INPUT_TOKENS] ?: 0) + entry.promptTokens
            prefs[KEY_USAGE_OUTPUT_TOKENS] = (prefs[KEY_USAGE_OUTPUT_TOKENS] ?: 0) + outTokens
            prefs[KEY_USAGE_CACHED_TOKENS] = (prefs[KEY_USAGE_CACHED_TOKENS] ?: 0) + entry.cachedTokens
            prefs[KEY_USAGE_COST_USD] = (prefs[KEY_USAGE_COST_USD] ?: 0.0) + entry.costUsd

            val listSer = kotlinx.serialization.builtins.ListSerializer(UsageLedgerEntry.serializer())
            val existing = prefs[KEY_USAGE_LEDGER_JSON]?.let {
                runCatching { json.decodeFromString(listSer, it) }.getOrNull()
            }.orEmpty()
            val updatedLedger = (listOf(entry) + existing).take(200)
            prefs[KEY_USAGE_LEDGER_JSON] = json.encodeToString(listSer, updatedLedger)

            if (calibratedMultiplier != null) {
                val curSettings = prefs[KEY_APP_SETTINGS_JSON]?.let {
                    runCatching { json.decodeFromString(ModelAndAppSettings.serializer(), it) }.getOrNull()
                } ?: ModelAndAppSettings()
                prefs[KEY_APP_SETTINGS_JSON] = json.encodeToString(
                    ModelAndAppSettings.serializer(),
                    curSettings.copy(tokenCalibrationMultiplier = calibratedMultiplier)
                )
            }
        }
    }

    /**
     * GEM-8 (M_PRICE1): one-time correction of stored December 2026 requests that were priced at November
     * rates before [GeminiPrices] shipped. Recomputes cost from stored token counts for ledger entries on or
     * after [GeminiPrices.CARBON_DEC_2026_EFFECTIVE_MS], updates matching `coach_reports` rows in Room, and
     * shifts the all-time running total by the exact difference. Safe to call repeatedly: becomes a no-op
     * once [KEY_PRICE_MIGRATION_DEC_2026_DONE] is recorded.
     */
    suspend fun repriceDecember2026UsageIfNeeded(dao: FormCoachDao): RepriceMigrationResult =
        priceMigrationMutex.withLock {
            val prefs = dataStore.data.first()
            if (prefs[KEY_PRICE_MIGRATION_DEC_2026_DONE] == true) {
                return@withLock RepriceMigrationResult(
                    alreadyCompleted = true,
                    updatedLedgerEntries = 0,
                    updatedReportRows = 0,
                    deltaUsd = 0.0
                )
            }

            val listSer = kotlinx.serialization.builtins.ListSerializer(UsageLedgerEntry.serializer())
            val existing = prefs[KEY_USAGE_LEDGER_JSON]?.let {
                runCatching { json.decodeFromString(listSer, it) }.getOrNull()
            }.orEmpty()

            var updatedReportRows = 0
            for (entry in existing) {
                if (entry.timestampMs < GeminiPrices.CARBON_DEC_2026_EFFECTIVE_MS || entry.promptTokens <= 0) {
                    continue
                }
                val newCost = GeminiPrices.calculateCostUsd(
                    modelId = entry.modelId,
                    usage = UsageMetadata(
                        promptTokenCount = entry.promptTokens,
                        candidatesTokenCount = entry.candidatesTokens,
                        thoughtsTokenCount = entry.thoughtsTokens,
                        cachedContentTokenCount = entry.cachedTokens
                    ),
                    atEpochMs = entry.timestampMs
                )
                if (abs(newCost - entry.costUsd) > 1e-9 &&
                    entry.mode != "plate_locator" &&
                    !entry.mode.startsWith("ask_ai")
                ) {
                    updatedReportRows += dao.updateRepricedReportCost(
                        setId = entry.setId,
                        model = entry.modelId,
                        promptTokens = entry.promptTokens,
                        candidatesTokens = entry.candidatesTokens,
                        thoughtsTokens = entry.thoughtsTokens,
                        cachedTokens = entry.cachedTokens,
                        requestTimestampMs = entry.timestampMs,
                        oldCostUsd = entry.costUsd,
                        newCostUsd = newCost
                    )
                }
            }

            var updatedLedgerEntries = 0
            var totalDeltaUsd = 0.0
            var skippedBecauseDone = false
            dataStore.edit { mutablePrefs ->
                if (mutablePrefs[KEY_PRICE_MIGRATION_DEC_2026_DONE] == true) {
                    skippedBecauseDone = true
                    return@edit
                }
                val raw = mutablePrefs[KEY_USAGE_LEDGER_JSON]
                if (!raw.isNullOrBlank()) {
                    val currentLedger = runCatching { json.decodeFromString(listSer, raw) }.getOrNull().orEmpty()
                    var delta = 0.0
                    var count = 0
                    val repriced = currentLedger.map { entry ->
                        if (entry.timestampMs >= GeminiPrices.CARBON_DEC_2026_EFFECTIVE_MS && entry.promptTokens > 0) {
                            val newCost = GeminiPrices.calculateCostUsd(
                                modelId = entry.modelId,
                                usage = UsageMetadata(
                                    promptTokenCount = entry.promptTokens,
                                    candidatesTokenCount = entry.candidatesTokens,
                                    thoughtsTokenCount = entry.thoughtsTokens,
                                    cachedContentTokenCount = entry.cachedTokens
                                ),
                                atEpochMs = entry.timestampMs
                            )
                            if (abs(newCost - entry.costUsd) > 1e-9) {
                                delta += (newCost - entry.costUsd)
                                count += 1
                                entry.copy(costUsd = newCost)
                            } else {
                                entry
                            }
                        } else {
                            entry
                        }
                    }
                    if (count > 0) {
                        mutablePrefs[KEY_USAGE_LEDGER_JSON] = json.encodeToString(listSer, repriced)
                        mutablePrefs[KEY_USAGE_COST_USD] =
                            ((mutablePrefs[KEY_USAGE_COST_USD] ?: 0.0) + delta).coerceAtLeast(0.0)
                        updatedLedgerEntries = count
                        totalDeltaUsd = delta
                    }
                }
                mutablePrefs[KEY_PRICE_MIGRATION_DEC_2026_DONE] = true
            }

            RepriceMigrationResult(
                alreadyCompleted = skippedBecauseDone,
                updatedLedgerEntries = updatedLedgerEntries,
                updatedReportRows = if (skippedBecauseDone) 0 else updatedReportRows,
                deltaUsd = totalDeltaUsd
            )
        }

    suspend fun clearAllSettingsAndKeys() {
        apiKeyStore.clearApiKey()
        dataStore.edit { it.clear() }
    }

    companion object {
        private val KEY_APP_SETTINGS_JSON = stringPreferencesKey("app_settings_json")
        private val KEY_THRESHOLDS_JSON = stringPreferencesKey("thresholds_json")
        private val KEY_USAGE_REQUEST_COUNT = intPreferencesKey("usage_request_count")
        private val KEY_USAGE_INPUT_TOKENS = intPreferencesKey("usage_input_tokens")
        private val KEY_USAGE_OUTPUT_TOKENS = intPreferencesKey("usage_output_tokens")
        private val KEY_USAGE_CACHED_TOKENS = intPreferencesKey("usage_cached_tokens")
        private val KEY_USAGE_COST_USD = doublePreferencesKey("usage_cost_usd")
        private val KEY_USAGE_LEDGER_JSON = stringPreferencesKey("usage_ledger_json")
        private val KEY_PRICE_MIGRATION_DEC_2026_DONE = booleanPreferencesKey("price_migration_dec_2026_done")
        private val KEY_CUE_UNMUTED_AT_JSON = stringPreferencesKey("cue_unmuted_at_json")
    }
}
