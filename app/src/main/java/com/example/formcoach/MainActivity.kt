package com.example.formcoach

import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.StrictMode
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.formcoach.audio.AndroidCueAudioEngine
import com.example.formcoach.audio.AndroidSummarySpeaker
import com.example.formcoach.data.db.FormCoachDatabase
import com.example.formcoach.data.settings.SettingsRepository
import com.example.formcoach.gemini.AndroidNetworkStatusProvider
import com.example.formcoach.gemini.DebriefRequest
import com.example.formcoach.gemini.FakeGeminiClient
import com.example.formcoach.gemini.GeminiClient
import com.example.formcoach.gemini.GeminiDebriefResponse
import com.example.formcoach.gemini.RealGeminiClient
import com.example.formcoach.pipeline.AndroidThermalMonitor
import com.example.formcoach.ui.FormCoachApp
import com.example.formcoach.ui.FormCoachController

class MainActivity : ComponentActivity() {

    lateinit var controller: FormCoachController
        private set

    private var summarySpeaker: AndroidSummarySpeaker? = null
    private var cueAudioEngine: AndroidCueAudioEngine? = null
    private var thermalMonitor: AndroidThermalMonitor? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (isDebuggable) {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build()
            )
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    .detectLeakedClosableObjects()
                    .detectLeakedSqlLiteObjects()
                    .penaltyLog()
                    .build()
            )
        }

        super.onCreate(savedInstanceState)
        if (isDebuggable) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        enableEdgeToEdge()

        val db = FormCoachDatabase.getInstance(applicationContext)
        val settingsRepo = SettingsRepository(applicationContext)
        val speaker = AndroidSummarySpeaker(applicationContext)
        summarySpeaker = speaker
        val cueEngine = AndroidCueAudioEngine(applicationContext)
        cueAudioEngine = cueEngine
        val thermal = AndroidThermalMonitor(applicationContext).also { it.start() }
        thermalMonitor = thermal
        val networkProvider = AndroidNetworkStatusProvider(applicationContext)

        val realClient = RealGeminiClient(apiKeyProvider = { settingsRepo.apiKeyStore.getApiKey() })
        val fakeClient = FakeGeminiClient()
        val routingClient = object : GeminiClient {
            override suspend fun generateDebrief(
                request: DebriefRequest,
                onSummaryReady: (String) -> Unit
            ): GeminiDebriefResponse {
                return if (settingsRepo.apiKeyStore.getApiKey().isNotBlank()) {
                    realClient.generateDebrief(request, onSummaryReady)
                } else {
                    fakeClient.generateDebrief(request, onSummaryReady)
                }
            }

            override suspend fun checkApiKeyValidity(apiKey: String, modelId: String): Boolean {
                return realClient.checkApiKeyValidity(apiKey, modelId)
            }
        }

        controller = FormCoachController(
            context = applicationContext,
            database = db,
            settingsRepository = settingsRepo,
            geminiClient = routingClient,
            networkStatusProvider = networkProvider,
            summarySpeaker = speaker,
            cueAudioPlayer = cueEngine,
            thermalMonitor = thermal,
            preferLiveCameraByDefault = true
        )

        setContent {
            FormCoachApp(controller = controller)
        }
    }

    override fun onDestroy() {
        summarySpeaker?.shutdown()
        summarySpeaker = null
        cueAudioEngine?.shutdown()
        cueAudioEngine = null
        thermalMonitor?.stop()
        thermalMonitor = null
        super.onDestroy()
    }
}
