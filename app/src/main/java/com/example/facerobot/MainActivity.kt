package com.example.facerobot

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.animation.ValueAnimator
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.audiofx.LoudnessEnhancer
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.provider.MediaStore
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.example.facerobot.ui.RoboEyesView
import com.example.facerobot.vision.FaceEmbedder
import com.example.facerobot.vision.FaceStore
import com.example.facerobot.vision.ImageUtils
import com.example.facerobot.vision.ObstacleAnalyzer
import com.example.facerobot.vision.YoloPersonDetector
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener as VoskListener
import org.vosk.android.SpeechService
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream

/**
 * FaceRobot MainActivity - Face Centering / Tracking Only Mode
 * Voice recognition: offline Vosk (Filipino) instead of Android's built-in SpeechRecognizer.
 *
 * NOTE: Wake-word gating has been removed. Lahat na ngayon ng narinig ni Vosk
 * (na pumasa sa mic confidence threshold) ay direktang ipoproseso bilang command.
 *
 * CAMERA NAV (bago): kapag naka-STATE_MOVING (AUTO) ang ESP32 robot, ang camera ng app ay nagiging
 * obstacle sensor gamit ang MiDaS depth model (tignan ang vision/ObstacleAnalyzer.kt). Nagpapadala ang app ng
 * NAV_LEFT / NAV_RIGHT / NAV_BACK / NAV_CLEAR hints (+ servo tilt) sa ESP32. Ang ESP32 pa rin ang may huling
 * desisyon; ultrasonic/IR avoidance ang laging mauuna.
 */
@androidx.camera.core.ExperimentalGetImage
class MainActivity : ComponentActivity() {

    private enum class AppState { EYES, CAMERA }

    private lateinit var rootLayout: FrameLayout
    private lateinit var previewView: PreviewView
    private lateinit var roboEyesView: RoboEyesView
    private lateinit var zzzView: ZzzView
    private lateinit var gameView: GameView
    private lateinit var chessView: ChessView
    private lateinit var capturedPhotoView: ImageView
    private lateinit var statusText: TextView
    private lateinit var menuButton: Button
    private var canEnroll = false

    // ---------- TAKE A PICTURE ----------
    @Volatile private var pendingPhotoCapture = false
    private val photoTriggerPhrases = listOf(
        "kuha ng litrato", "kunan mo ako", "kunan mo ako ng litrato",
        "kunan mo ako ng picture", "kuha ng picture", "magpicture",
        "take a picture", "take picture", "picture mo ako", "kunan ng picture",
        "kuhaan mo ako", "kuhanan mo ako", "kuhaan ng litrato", "kuhanan ng litrato", "picturan mo ako",
        "take a photo", "take my picture", "take my photo"
    )

    // ---------- PANINGIN NI GEMINI (vision) ----------
    // Continuation callback na tatawagin sa susunod na na-process na camera frame - dito ipinapasa
    // ang nakuhang Bitmap papunta sa askGeminiVision() flow.
    @Volatile private var pendingVisionCapture: ((Bitmap) -> Unit)? = null
    private val visionTriggerPhrases = listOf(
        "ano ang nakikita mo", "ano nakikita mo", "ano makikita mo",
        "ano ang meron sa harap", "anong meron sa harap", "ano meron sa harap mo",
        "ano ginagawa ko", "ano ang ginagawa ko", "ano ba ginagawa ko", "ano ang ginagawa niya",
        "ano yan", "ano 'yan", "ano ito", "ano 'to", "anong iyan", "anong ito",
        "kilalanin mo", "kilala mo ba ito", "kilala mo ba yan",
        "ano suot ko", "ano ang suot ko",
        "ano hawak ko", "ano ang hawak ko",
        "tignan mo ako", "tingnan mo ako", "tignan mo ito", "tingnan mo ito", "kuha ka ng litrato",
    )

    private lateinit var cameraExecutor: ExecutorService
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .writeTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(0, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    // Para sa DFPlayer track na may kasunod na kilos: MAIKLI ang timeout (hanggang ~3s) imbes na 30s/60s ng
    // httpClient, para hindi maghintay nang matagal ang kasunod na movement kapag hindi sumasagot ang ESP32.
    private val dfThenClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .connectTimeout(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(2000, java.util.concurrent.TimeUnit.MILLISECONDS)
            .callTimeout(3000, java.util.concurrent.TimeUnit.MILLISECONDS)
            .build()
    }

    // Hiwalay na client para sa camera-nav hints + ping: MAIKLI ang timeouts at sarili nitong dispatcher.
    // Ang pangkalahatang httpClient ay may 30s/60s timeout - kapag nag-hang ang isang request, napupuno ang
    // dispatcher slots at naiipit ang lahat ng hints/ping (kaya "minsan hindi gumagana" ang camera avoidance).
    private val navClient = httpClient.newBuilder()
        .connectTimeout(700, java.util.concurrent.TimeUnit.MILLISECONDS)
        .readTimeout(900, java.util.concurrent.TimeUnit.MILLISECONDS)
        .writeTimeout(900, java.util.concurrent.TimeUnit.MILLISECONDS)
        .callTimeout(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 4 })
        .build()

    private lateinit var yoloDetector: YoloPersonDetector
    private lateinit var faceEmbedder: FaceEmbedder
    private lateinit var faceStore: FaceStore
    private lateinit var commandStore: CommandStore
    private lateinit var smartHome: SmartHome

    // Export / Import ng settings (SettingsBackupUi.kt) - Storage Access Framework, walang kailangang permission
    private val settingsExportLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) settingsBackupUi.onExportUri(uri) }

    private val settingsImportLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) settingsBackupUi.onImportUri(uri) }

    private val settingsBackupUi: SettingsBackupUi by lazy {
        SettingsBackupUi(
            activity = this,
            tr = { tr(it) },
            openDialog = { title, content, positive, onPositive, negative, onNegative ->
                val d = ModernDialog().setTitle(title).setView(content)
                if (positive != null) d.setPositiveButton(positive) { _, _ -> onPositive?.invoke() }
                if (negative != null) d.setNegativeButton(negative) { _, _ -> onNegative?.invoke() }
                d.showImmersive()
            },
            onStatus = { msg -> statusText.text = msg },
            launchExport = { name -> settingsExportLauncher.launch(name) },
            launchImport = {
                settingsImportLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"))
            }
        )
    }

    // Smart Home (RM mini 3 + Lasco power strip) - dialog ay nasa SmartHomeUi.kt
    private val smartHomeUi: SmartHomeUi by lazy {
        SmartHomeUi(
            activity = this,
            smartHome = smartHome,
            commandStore = commandStore,
            tr = { tr(it) },
            openDialog = { title, content, positive, onPositive, negative, onNegative ->
                val d = ModernDialog().setTitle(title).setView(content)
                if (positive != null) d.setPositiveButton(positive) { _, _ -> onPositive?.invoke() }
                if (negative != null) d.setNegativeButton(negative) { _, _ -> onNegative?.invoke() }
                d.showImmersive()
            },
            onStatus = { msg -> statusText.text = msg },
            testTrack = { track, done -> testDfPlayerTrack(track, done) },
            isGeminiOn = { geminiEnabled }
        )
    }

    private var micConfidenceThreshold: Float
        get() = prefs.getFloat("mic_confidence_threshold", 0.5f)
        set(value) { prefs.edit().putFloat("mic_confidence_threshold", value.coerceIn(0f, 1f)).apply() }

    private var appState = AppState.EYES

    // true = RoboEyes ang ipapakita sa screen, false = Camera preview.
    // Kahit alin ang naka-display, tuloy pa rin ang camera analysis (face tracking,
    // recognition, ESP32 commands, voice) dahil tinatakpan lang ng eyes ang preview.
    private var showRoboEyes: Boolean
        get() = prefs.getBoolean("display_roboeyes", true)
        set(value) { prefs.edit().putBoolean("display_roboeyes", value).apply() }

    private val prefs by lazy { getSharedPreferences("facerobot_prefs", MODE_PRIVATE) }
    private var esp32BaseUrl: String
        get() = "http://" + prefs.getString("esp32_ip", "10.37.191.169")!!
        set(value) {
            val ipOnly = value.removePrefix("http://").removePrefix("https://").trim()
            prefs.edit().putString("esp32_ip", ipOnly).apply()
        }

    private var lastSendTime = 0L
    private val sendIntervalMs = 300L

    private var lastYoloCheckTime = 0L
    // Low-end mode: mas madalang (tingnan ang PerfMode.kt)
    private val yoloIntervalMs: Long get() = (if (PerfMode.lowEnd) 700L else 400L) * PerfMode.thermalFactor
    private val yoloSearchIntervalMs: Long get() = (if (PerfMode.lowEnd) 400L else 250L) * PerfMode.thermalFactor
    private var lastFaceDetectTime = 0L
    private val faceDetectIntervalMs: Long get() = (if (PerfMode.lowEnd) 120L else 0L) * PerfMode.thermalFactor   // ~8 fps sa low-end

    private var consecutivePersonDetections = 0
    private val requiredConsecutiveDetections = 3

    // Pareho ng ginagawa sa person: kailangan ng ilang sunod-sunod na frame ng PAREHONG label
    // (aso o pusa) bago mag-greet, para hindi biglaang magreact sa isang noisy frame lang
    // (hal. mukha ng tao na minsan lang na-misclassify bilang "aso").
    private var consecutivePetDetections = 0
    private var lastPetLabelSeen: String? = null
    private val requiredConsecutivePetDetections = 3

    private var lastRecognitionTime = 0L
    private val recognitionIntervalMs: Long get() = (if (PerfMode.lowEnd) 1200L else 600L) * PerfMode.thermalFactor

    private var closeFaceWidthRatio: Float
        get() = prefs.getFloat("close_face_ratio", 0.40f)
        set(value) { prefs.edit().putFloat("close_face_ratio", value).apply() }

    private var farFaceWidthRatio: Float
        get() = prefs.getFloat("far_face_ratio", 0.23f)
        set(value) { prefs.edit().putFloat("far_face_ratio", value).apply() }

    private var tooFarFaceWidthRatio: Float
        get() = prefs.getFloat("too_far_face_ratio", 0.15f)
        set(value) { prefs.edit().putFloat("too_far_face_ratio", value).apply() }

    private var unknownGreetingTracksRaw: String
        get() = prefs.getString("unknown_greeting_tracks", "") ?: ""
        set(value) { prefs.edit().putString("unknown_greeting_tracks", value).apply() }

    private var lastPersonSeenTime = System.currentTimeMillis()
    private var faceTooClose = false
    private val personTimeoutMs = 4000L

    private var lastUnknownFaceEmbedding: FloatArray? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    // Google TTS ang preferred engine para sa Filipino (fil-PH) voice; kapag wala, default engine ng phone.
    private val preferredTtsEngine = "com.google.android.tts"
    // "Rachel" - default/pre-made public voice ni ElevenLabs, palaging available sa bawat account.
    private val DEFAULT_ELEVENLABS_VOICE_ID = "21m00Tcm4TlvDq8ikWAM"
    private val ttsHandler = Handler(android.os.Looper.getMainLooper())
    private val resumeMicRunnable = Runnable {
        isSpeaking = false
        setMicPaused(false)
        ttsHandler.post { flushAfterSpeech() }   // mga utos na naghihintay matapos magsalita (hal. music sa DFPlayer)
        // Nagsalita ang robot habang gising (may wake window): bigyan ng follow-up window pagkatapos
        // magsalita, para hindi mag-expire habang humahaba ang sagot ni Rustech
        if (extendWakeOnResume) {
            extendWakeOnResume = false
            awakeUntil = maxOf(awakeUntil, System.currentTimeMillis() + wakeFollowUpMs)
        }
    }

    // Safety net: kung hindi dumating ang onDone/onCompletion (nag-crash ang TTS engine, nawala ang
    // utterance, nag-hang ang network), ibalik pa rin ang mic - para hindi mabingi ang robot at
    // marinig pa rin ang "hinto". Ang normal na onDone ay papalit dito (scheduleMicResume).
    private fun armMicWatchdog(text: String, extraMs: Long = 0L) {
        val ms = (4000L + text.length * 90L + extraMs).coerceAtMost(90_000L)
        ttsHandler.removeCallbacks(resumeMicRunnable)
        ttsHandler.postDelayed(resumeMicRunnable, ms)
    }

    // Maikling call timeout para sa ElevenLabs: dati ay walang callTimeout ang httpClient, kaya ang
    // naka-hang na request ay nag-iiwan ng bingi na mic hanggang 60s.
    private val ttsClient by lazy {
        httpClient.newBuilder().callTimeout(15, java.util.concurrent.TimeUnit.SECONDS).build()
    }

    // ---------- GEMINI (utak ni Rustech) ----------
    private val geminiBrain by lazy { GeminiBrain(httpClient) }
    private val robotMemory by lazy { RobotMemory(prefs) }
    private val settingsKit by lazy { SettingsKit(this) }
    private var geminiSearchEnabled: Boolean
        get() = prefs.getBoolean("gemini_search", true)
        set(value) { prefs.edit().putBoolean("gemini_search", value).apply() }
    // 🔎 "Parang Google": mas malawak ang pagpili kung kailan mag-search (sino/ano/saan/kailan/magkano...), hindi lang balita/presyo.
    private var geminiBroadSearch: Boolean
        get() = prefs.getBoolean("gemini_broad_search", true)
        set(value) { prefs.edit().putBoolean("gemini_broad_search", value).apply() }
    // 📰 Balita sa Pilipinas mula sa news feed (Google News PH + backup) kapag "balita" ang tanong.
    private var geminiNewsEnabled: Boolean
        get() = prefs.getBoolean("gemini_news", true)
        set(value) { prefs.edit().putBoolean("gemini_news", value).apply() }
    private var geminiMoodEyes: Boolean
        get() = prefs.getBoolean("gemini_mood_eyes", true)
        set(value) { prefs.edit().putBoolean("gemini_mood_eyes", value).apply() }
    private var geminiMemoryEnabled: Boolean
        get() = prefs.getBoolean("gemini_memory", true)
        set(value) { prefs.edit().putBoolean("gemini_memory", value).apply() }
    private var geminiEnabled: Boolean
        get() = prefs.getBoolean("gemini_enabled", true)
        set(value) { prefs.edit().putBoolean("gemini_enabled", value).apply() }
    private var geminiApiKey: String
        get() = prefs.getString("gemini_api_key", "") ?: ""
        set(value) { prefs.edit().putString("gemini_api_key", value.trim()).apply() }
    private var geminiModel: String
        get() = prefs.getString("gemini_model", GeminiBrain.DEFAULT_MODEL) ?: GeminiBrain.DEFAULT_MODEL
        set(value) { prefs.edit().putString("gemini_model", value.trim().ifEmpty { GeminiBrain.DEFAULT_MODEL }).apply() }
    private var geminiDailyLimit: Int
        get() = prefs.getInt("gemini_daily_limit", 500)
        set(value) { prefs.edit().putInt("gemini_daily_limit", value.coerceAtLeast(1)).apply() }

    /**
     * Isang beses lang: kung blangko o lumang default (3.1 Flash-Lite) ang naka-save na model,
     * ilipat sa bagong default (2.5 Flash) - ito ang model na gumagana kapag busy ang Gemini 3.x.
     * Hindi ginagalaw ang model na manual na pinili ng user (hal. 3.8 Flash).
     */
    private fun migrateGeminiModelIfNeeded() {
        if (prefs.getBoolean("gemini_model_default_2_5", false)) return
        val saved = prefs.getString("gemini_model", "") ?: ""
        val edit = prefs.edit().putBoolean("gemini_model_default_2_5", true)
        if (saved.isBlank() || saved == "gemini-3.1-flash-lite") {
            edit.putString("gemini_model", GeminiBrain.DEFAULT_MODEL)
        }
        edit.apply()
    }

    // Kapag OFF: hindi na magsasalita ang APP (TextToSpeech) - ang ESP32/DFPlayer na ang boses,
    // para hindi magsabay ang dalawang audio source.
    private var appTtsEnabled: Boolean
        get() = prefs.getBoolean("app_tts_enabled", true)
        set(value) { prefs.edit().putBoolean("app_tts_enabled", value).apply() }

    // Pangalan ng partikular na boses na pinili sa lokal na Android/Google TTS - kung blangko,
    // gagamitin ang default na boses ng engine para sa napiling wika.
    private var selectedTtsVoiceName: String
        get() = prefs.getString("tts_voice_name", "") ?: ""
        set(value) { prefs.edit().putString("tts_voice_name", value.trim()).apply() }

    // ---------- ELEVENLABS TTS (opsyonal, mas magandang/natural na boses - may FREE TIER LIMIT) ----------
    // Kapag naubos na ang free tier ni ElevenLabs (o walang internet/mali ang API key), awtomatikong
    // babalik sa default na lokal na Android TTS - o pwede ring i-OFF na lang manually dito.
    private var elevenLabsEnabled: Boolean
        get() = prefs.getBoolean("elevenlabs_enabled", false)
        set(value) { prefs.edit().putBoolean("elevenlabs_enabled", value).apply() }
    private var elevenLabsApiKey: String
        get() = prefs.getString("elevenlabs_api_key", "") ?: ""
        set(value) { prefs.edit().putString("elevenlabs_api_key", value.trim()).apply() }
    private var elevenLabsVoiceId: String
        get() = prefs.getString("elevenlabs_voice_id", DEFAULT_ELEVENLABS_VOICE_ID) ?: DEFAULT_ELEVENLABS_VOICE_ID
        set(value) { prefs.edit().putString("elevenlabs_voice_id", value.trim().ifEmpty { DEFAULT_ELEVENLABS_VOICE_ID }).apply() }
    // Dagdag na "loudness" LAGPAS sa 100% system volume, gamit ang Android LoudnessEnhancer -
    // dito lang gumagana (ElevenLabs playback), dahil dito lang tayo may tunay na MediaPlayer.
    // 0 = walang extra boost, 10-15 = katamtaman, 20+ = medyo malakas na (posibleng may distortion
    // depende sa speaker ng phone).
    private var elevenLabsVolumeBoostDb: Int
        get() = prefs.getInt("elevenlabs_volume_boost_db", 10)
        set(value) { prefs.edit().putInt("elevenlabs_volume_boost_db", value.coerceIn(0, 40)).apply() }
    private var elevenLabsPlayer: MediaPlayer? = null
    private var elevenLabsLoudnessEnhancer: LoudnessEnhancer? = null
    @Volatile private var elevenLabsBusy = false

    // Nagre-reset ang daily quota ng Google ng midnight Pacific time (~4 PM sa Pilipinas tuwing Disyembre, ~3 PM kapag summer).
    private fun geminiQuotaDay(): String {
        val f = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        f.timeZone = java.util.TimeZone.getTimeZone("America/Los_Angeles")
        return f.format(Date())
    }

    private fun geminiUsedToday(): Int =
        if (prefs.getString("gemini_count_day", "") == geminiQuotaDay()) prefs.getInt("gemini_count", 0) else 0

    private fun bumpGeminiCount() {
        prefs.edit()
            .putString("gemini_count_day", geminiQuotaDay())
            .putInt("gemini_count", geminiUsedToday() + 1)
            .apply()
    }

    @Volatile private var geminiBusy = false
    private var lastGeminiRequestTime = 0L
    private val geminiMinIntervalMs = 4000L      // 4s pagitan = max 15 requests/min, sakto sa free-tier RPM
    private var geminiCooldownUntil = 0L         // pag na-429, pahinga muna
    private var lastGeminiErrorSpeakTime = 0L
    private var lastGreetedName: String? = null
    private var lastGreetedTime = 0L
    private val greetingCooldownMs = 60_000L
    private var lastUnknownGreetTime = 0L

    private var lastPetGreetTime = 0L
    private val petGreetingCooldownMs = 45_000L
    private val petGreetings: Map<String, List<String>> get() = mapOf(
        "pusa" to listOf(tr("Meow! Kumusta pusa!"), tr("Ay, may pusa! Ang cute!"), tr("Hi pusa, gusto mo bang makipaglaro?")),
        "aso" to listOf(tr("Woof woof! Kumusta aso!"), tr("Ay, may aso! Kaibigan ko yan."), tr("Hi doggi!"))
    )

    @Volatile private var voskModel: Model? = null
    @Volatile private var speechService: AlexaMic? = null   // sariling mic engine (Alexa-style front-end) kapalit ng SpeechService
    @Volatile private var voskRecognizer: Recognizer? = null
    @Volatile private var voskSetupRunning = false     // iwas dobleng download/load
    @Volatile private var voskRestartAttempts = 0      // na-reset kapag may narinig ulit
    private var voskRedownloadTried = false
    private var voskReady = false
    private var isSpeaking = false
    private var currentRecognizedName: String? = null

    private val voskModelUrl = "https://alphacephei.com/vosk/models/vosk-model-tl-ph-generic-0.6.zip"
    private val voskModelDirName = "vosk-model-tl-ph-generic-0.6"

    private val voiceLog = mutableListOf<Triple<Long, String, String>>()
    private val voiceLogMaxSize = 100

    private val voiceMovementDurationMs = 3000L
    private val movementActions = setOf("FORWARD", "BACKWARD", "LEFT", "RIGHT")
    private var voiceOverrideActive = false

    // ======================= HANAPIN ANG TAO =======================
    // Kapag tinawag mo ang robot ("Rustech") pero WALA siyang nakikitang tao (hal. nakatalikod siya sa 'yo),
    // iikot siya nang paisa-isang hakbang: ikot sandali -> HINTO -> tingin ng camera -> ulit. (Step-and-settle,
    // kasi nasa robot mismo ang camera, kaya malabo at huli ang frame habang umiikot.)
    // Pagkakita ng tao (YOLO) hihinto siya, tapos ang dating face tracking (handleFaceFound) na ang
    // magse-center ng mukha. Kapag nakagitna na ang mukha nang ilang sunod na frame = "naka-lock".
    // STOP / ibang utos / nav mode = kanselado agad ang paghahanap.
    private enum class PersonSearchPhase { SWEEP, LOCKING }

    private var personSearchEnabled: Boolean
        get() = prefs.getBoolean("person_search_enabled", true)
        set(value) { prefs.edit().putBoolean("person_search_enabled", value).apply() }

    @Volatile private var personSearchActive = false
    @Volatile private var personSearchPhase = PersonSearchPhase.SWEEP
    @Volatile private var personSearchCenteredFrames = 0
    @Volatile private var personSearchLastFaceTime = 0L
    @Volatile private var personSearchYoloHit = false
    @Volatile private var lastTrackTurnCmd: String? = null   // huling LEFT/RIGHT na ipinadala ng face tracking
    @Volatile private var lastTrackTurnTime = 0L
    private var personSearchTurnCmd = "RIGHT"
    private var personSearchStartTime = 0L
    private var personSearchLockStart = 0L
    private val personSearchHandler = Handler(android.os.Looper.getMainLooper())

    // --- I-TUNE ITO KUNG KAILANGAN (depende sa bilis ng ikot ng robot mo) ---
    // Raw na ESP32 direction (kapareho ng ginagamit ng face tracking). Kung baliktad ang gusto mong unang ikot, palitan ng "LEFT".
    private val personSearchDefaultTurnCmd = "RIGHT"
    private val personSearchMaxMs = 25_000L        // pinakamahabang paghahanap bago sumuko
    // TRUE = tuloy-tuloy ang ikot hanggang makakita ng tao (hihinto lang pag may nakita).
    // FALSE = dating step-and-settle (ikot ng Burst, hinto ng Settle, ulit) - mas malinaw ang frame pero putol-putol.
    private val personSearchContinuous = true
    private val personSearchResendMs = 250L        // gaano kadalas ulitin ang utos na ikot (tuloy-tuloy na mode)
    private val personSearchBurstMs = 600L         // (step mode) gaano katagal umiikot bawat hakbang
    private val personSearchSettleMs = 900L        // hinto para makakuha ng malinaw na frame
    private val personSearchLockWaitMs = 4_500L    // gaano katagal maghihintay ng mukha pagkakita ng "tao"
    private val personSearchFreshMs = 2_500L       // kung may nakita sa loob nito, hindi na maghahanap
    private val personSearchLockFrames = 3         // ilang sunod na frame na nakagitna ang mukha = lock
    private val personSearchTiltPeriodMs = 9_000L  // palit ng taas/baba ng ulo bawat ganitong tagal
    private val personSearchTilts = intArrayOf(80, 105, 55)  // servo angles (0-160, mas mataas = pataas ang tingin)

    private val personSearchBlockVisible = "may nakikita nang tao"
    private val personSearchFoundLines: List<String> get() = ConversationStarters.foundAcks.map { tr(it) }
    private val foundLinePicker = ConversationStarters.NoRepeat(4)
    private val findPersonPhrases = listOf(
        "hanapin mo ako", "hanapin mo ko", "hanap ka ng tao", "hanapin mo ang tao",
        "humarap ka", "harap ka sa akin", "find me", "look for me"
    )

    private fun requiredPersonDetections(): Int =
        if (personSearchActive) 1 else requiredConsecutiveDetections

    private fun personSearchBlockedReason(): String? = when {
        !personSearchEnabled -> "naka-off sa settings"
        navActive || navCalibrating || navTestMode -> "naka-AUTO/nav mode"
        gameModeActive -> "naglalaro"
        personSearchActive -> "naghahanap na"
        System.currentTimeMillis() - lastPersonSeenTime < personSearchFreshMs -> personSearchBlockVisible
        else -> null
    }

    /** Sinisimulan ang paghahanap. Ibinabalik ang true kung nagsimula talaga. */
    private fun startPersonSearch(source: String, flashSearchEyes: Boolean = true): Boolean {
        val blocked = personSearchBlockedReason()
        if (blocked != null) {
            if (blocked != personSearchBlockVisible) addVoiceLogEntry(source, "hanap-tao: hindi sinimulan ($blocked)")
            return false
        }
        val now = System.currentTimeMillis()
        personSearchActive = true
        personSearchPhase = PersonSearchPhase.SWEEP
        personSearchStartTime = now
        personSearchCenteredFrames = 0
        personSearchLastFaceTime = 0L
        personSearchYoloHit = false
        headScanActive = false          // itigil ang idle head-scan kung tumatakbo
        consecutivePersonDetections = 0

        // Kung kakakita lang ng tao kanina (nawala sa gilid), ituloy ang parehong direksyon ng ikot
        val lastTurn = lastTrackTurnCmd
        personSearchTurnCmd = if (lastTurn != null && now - lastTrackTurnTime < 60_000L) lastTurn
            else personSearchDefaultTurnCmd

        val tilt = personSearchTilts[0]
        outputServoAngle = tilt.toFloat()
        smoothedServoAngle = tilt.toFloat()
        sendCommandToEsp32("STOP", tilt)

        statusText.text = tr("🔍 Hinahanap ka...")
        if (flashSearchEyes) roboEyesView.flashMood(RoboEyesView.Mood.SEARCHING, personSearchMaxMs)
        addVoiceLogEntry(source, "hanap-tao: nagsimula (ikot $personSearchTurnCmd)")
        personSearchHandler.removeCallbacksAndMessages(null)
        personSearchHandler.postDelayed(personSearchStepRunnable, 150L)
        return true
    }

    private val personSearchStepRunnable = object : Runnable {
        override fun run() {
            if (!personSearchActive || shuttingDown) return
            val now = System.currentTimeMillis()
            if (navActive || navCalibrating || navTestMode) {
                cancelPersonSearch()
                return
            }
            if (now - personSearchStartTime > personSearchMaxMs) {
                // Kung may mukhang nakikita pa at gumagana ang tracking, ituring na nahanap na
                finishPersonSearch(found = now - personSearchLastFaceTime < 1500L, why = "timeout")
                return
            }
            when (personSearchPhase) {
                PersonSearchPhase.SWEEP -> {
                    val idx = ((now - personSearchStartTime) / personSearchTiltPeriodMs).toInt() % personSearchTilts.size
                    val tilt = personSearchTilts[idx]
                    val cmd = personSearchTurnCmd
                    if (personSearchContinuous) {
                        // Tuloy-tuloy na ikot: inuulit lang ang utos (para hindi mag-timeout ang ESP32) hanggang
                        // may makita ang YOLO/face detector. Ang paghinto ay ginagawa ng enterPersonSearchLocking().
                        sendCommandToEsp32(cmd, tilt)
                        personSearchHandler.postDelayed(this, personSearchResendMs)
                        return
                    }
                    // Ang ESP32 ay inuulit-ulit ang utos tuwing ~300ms (gaya ng sendTimedCommand), kaya ganito rin dito
                    sendCommandToEsp32(cmd, tilt)
                    personSearchHandler.postDelayed({
                        if (personSearchActive && personSearchPhase == PersonSearchPhase.SWEEP) sendCommandToEsp32(cmd, tilt)
                    }, 300L)
                    personSearchHandler.postDelayed({
                        if (personSearchActive && personSearchPhase == PersonSearchPhase.SWEEP) sendCommandToEsp32("STOP", tilt)
                    }, personSearchBurstMs)
                    personSearchHandler.postDelayed(this, personSearchBurstMs + personSearchSettleMs)
                }
                PersonSearchPhase.LOCKING -> {
                    val lastActivity = maxOf(personSearchLockStart, personSearchLastFaceTime)
                    if (now - lastActivity > personSearchLockWaitMs) {
                        if (personSearchYoloHit && personSearchLastFaceTime == 0L) {
                            // May "tao" na nakita pero walang mukha - malamang nakatalikod pa rin
                            finishPersonSearch(
                                found = false, why = "may tao pero walang mukha",
                                line = tr("Nakikita kita pero hindi ko makita ang mukha mo. Humarap ka naman sa akin.")
                            )
                            return
                        }
                        // Maling detect o nawala ang mukha - ituloy ang pag-ikot
                        personSearchPhase = PersonSearchPhase.SWEEP
                        personSearchYoloHit = false
                        personSearchCenteredFrames = 0
                        personSearchHandler.post(this)
                    } else {
                        personSearchHandler.postDelayed(this, 300L)
                    }
                }
            }
        }
    }

    private fun enterPersonSearchLocking() {
        if (!personSearchActive || personSearchPhase == PersonSearchPhase.LOCKING) return
        personSearchPhase = PersonSearchPhase.LOCKING
        personSearchLockStart = System.currentTimeMillis()
        personSearchCenteredFrames = 0
        sendCommandToEsp32("STOP")
        roboEyesView.clearFlash()
        statusText.text = tr("🔍 May nakita! Nilo-lock ang mukha...")
        personSearchHandler.removeCallbacks(personSearchStepRunnable)
        personSearchHandler.postDelayed(personSearchStepRunnable, 300L)
    }

    /** Tinatawag (main thread) kapag may "person" na nakita ng YOLO habang naghahanap. */
    private fun personSearchOnYoloPerson() {
        if (!personSearchActive) return
        personSearchYoloHit = true
        enterPersonSearchLocking()
    }

    /** Tinatawag (main thread) tuwing may mukhang nakita ng ML Kit; command = LEFT/RIGHT/FORWARD/BACKWARD/STOP. */
    private fun personSearchOnFace(command: String) {
        if (!personSearchActive) return
        personSearchLastFaceTime = System.currentTimeMillis()
        enterPersonSearchLocking()
        if (command == "LEFT" || command == "RIGHT") {
            personSearchCenteredFrames = 0
            return
        }
        personSearchCenteredFrames++
        if (personSearchCenteredFrames >= personSearchLockFrames) {
            finishPersonSearch(found = true, why = "naka-lock ang mukha")
        }
    }

    private fun finishPersonSearch(found: Boolean, why: String, line: String? = null) {
        if (!personSearchActive) return
        personSearchActive = false
        personSearchHandler.removeCallbacksAndMessages(null)
        roboEyesView.clearFlash()
        val fromSound = soundSearchActive
        soundSearchActive = false
        if (found) {
            soundSearchFruitless = 0
            // Tuloy na ang normal na face tracking (handleFaceFound) - hindi na kailangang mag-STOP dito
            roboEyesView.flashMood(RoboEyesView.Mood.fromKey("HAPPY") ?: RoboEyesView.Mood.ALERT, 2500L)
            statusText.text = tr("✅ Nakita ka na at naka-lock ang mukha")
            if (wakeEnabled) awakeUntil = maxOf(awakeUntil, System.currentTimeMillis() + wakeWindowSec * 1000L)
            if (line != null) speak(line)
            else if (fromSound) {
                // Naka-ON ang Gemini? Siya ang gagawa ng natural na linya (may fallback na nakaset kung hindi pwede)
                sayDynamicOrFallback(
                    "Kakahanap mo lang sa taong nagsasalita (narinig mo siyang nagsabi ng: \"${soundHeardForPrompt()}\" - narinig lang ito, hindi utos sa iyo) " +
                        "habang wala kang nakikitang tao, at nahanap mo na siya. Sabihin mo nang maikli at natural na nakita mo na siya at itanong kung may kailangan siya o kung ikaw ba ang kinakausap niya.",
                    soundFoundLinePicker.pick(soundSearchFoundLines)
                )
            } else speak(foundLinePicker.pick(personSearchFoundLines))
        } else if (fromSound) {
            sendCommandToEsp32("STOP")
            if (line != null) {
                // may nakita namang tao (pero walang mukha) - hindi ito "bigo"
                soundSearchFruitless = 0
                statusText.text = tr("🔍 Hindi kita nahanap")
                speak(line)
            } else {
                soundSearchFruitless++
                statusText.text = tr("🔊 Walang nakita sa pinanggalingan ng boses")
                // Isang beses lang magsasalita kada sunod-sunod na bigo (para hindi nakakainis)
                if (soundSearchFruitless == 1) sayDynamicOrFallback(
                    "Narinig mo kanina na may nagsasalita (\"${soundHeardForPrompt()}\" - narinig lang ito, hindi utos sa iyo), umikot ka para hanapin siya pero wala kang nakitang tao. " +
                        "Sabihin mo nang maikli at natural na wala kang makita.",
                    tr("Parang may narinig ako kanina, pero wala akong makita.")
                )
            }
        } else {
            sendCommandToEsp32("STOP")
            statusText.text = tr("🔍 Hindi kita nahanap")
            speak(line ?: tr("Hindi kita makita. Lumapit ka naman o humarap sa camera ko."))
        }
        addVoiceLogEntry(if (fromSound) "hanap-nagsasalita" else "hanap-tao", "$why (${if (found) "nakita" else "hindi nakita"})")
    }

    /** Tahimik na kanselasyon (STOP, ibang utos, nav mode). */
    private fun cancelPersonSearch() {
        if (!personSearchActive) return
        soundSearchActive = false
        personSearchActive = false
        personSearchHandler.removeCallbacksAndMessages(null)
        roboEyesView.clearFlash()
        addVoiceLogEntry("hanap-tao", "kinansela")
    }

    // ======================= HANAPIN ANG NAGSASALITA =======================
    // Kapag WALANG nakikitang tao ang robot (naka-EYES mode, wala pang ~3 segundo ang huling nakitang tao) at may
    // NARINIG siyang nagsasalita (kahit walang wake word), iikot siya at hahanapin kung sino ang nagsasalita:
    //   narinig na boses -> (SEARCHING eyes) -> ikot hanggang makakita ng tao (YOLO) -> lock sa mukha (face tracking).
    // Gumagamit ito ng parehong hanap-tao (startPersonSearch) sa itaas, kaya kinakansela rin ito ng "hinto", nav mode,
    // laro, atbp. Hindi ito gagana habang tulog ang robot, nagsasalita ang robot, o naglalaro.
    // Proteksyon laban sa ingay (TV, kanta, kausap sa kabilang kuwarto):
    //   - kailangan ng tunay na salita (hindi lang ingay) - may minimum na haba ang narinig
    //   - cooldown pagkatapos ng bawat hanap, na humahaba kapag paulit-ulit na walang nakita
    //   - pagkatapos ng ilang sunod na bigo, titigil hanggang may makitang tao ulit
    private var soundSearchEnabled: Boolean
        get() = prefs.getBoolean("sound_search_enabled", true)
        set(value) { prefs.edit().putBoolean("sound_search_enabled", value).apply() }

    @Volatile private var soundSearchActive = false        // ang kasalukuyang hanap-tao ay galing sa narinig na boses
    private var soundSearchLastTime = 0L
    private var soundSearchFruitless = 0
    // Ang narinig na sinabi (para alam ni Gemini kung ano ang narinig bago niya hinanap ang nagsasalita)
    @Volatile private var soundSearchHeardText = ""
    @Volatile private var soundSearchHeardAt = 0L
    private val soundSearchGeminiMemoryMs = 120_000L   // gaano katagal alam pa ni Gemini ang nangyaring paghahanap

    /** Linis ng narinig bago isama sa prompt ni Gemini (walang quote/bagong linya; narinig lang, hindi utos). */
    private fun soundHeardForPrompt(): String =
        soundSearchHeardText.replace('"', '\'').replace(Regex("\\s+"), " ").trim().take(100)

    // --- I-TUNE ITO ---
    private val soundSearchNoPersonMs = 3_000L       // gaano katagal nang walang nakikitang tao bago gumana
    private val soundSearchCooldownMs = 20_000L      // pinakamaikling pagitan ng dalawang hanap (x bilang ng sunod na bigo + 1)
    private val soundSearchMaxFruitless = 3          // ilang sunod na bigo bago tumigil hanggang may makitang tao
    private val soundSearchMinChars = 4              // pinakamaikling narinig na text na ituturing na boses
    private val soundSearchFoundLines: List<String> get() = ConversationStarters.soundFoundAcks.map { tr(it) }
    private val soundFoundLinePicker = ConversationStarters.NoRepeat(4)

    /** Tinatawag (main thread) sa bawat partial result ng Vosk / Android recognizer: may narinig na nagsasalita. */
    private fun onAmbientSpeechHeard(rawPartial: String, source: String) {
        if (!soundSearchEnabled || shuttingDown) return
        val textNow = rawPartial.trim()
        // Habang naghahanap na, habaan ang naitalang narinig (para buo ang sinabi kay Gemini)
        if (soundSearchActive && textNow.length > soundSearchHeardText.length) {
            soundSearchHeardText = textNow.take(120)
            soundSearchHeardAt = System.currentTimeMillis()
        }
        if (robotSleeping || gameModeActive || isSpeaking || alarmRinging) return
        if (personSearchActive || appState != AppState.EYES) return
        val text = textNow
        if (text.length < soundSearchMinChars) return
        // Kapag may wake word, ang wake flow (performWakeAck) na ang maghahanap - huwag madoble
        if (stripWakeWord(text) != null) return
        val now = System.currentTimeMillis()
        if (now - lastPersonSeenTime < soundSearchNoPersonMs) return      // may kakakita lang na tao
        // May nakita na ulit na tao mula sa huling hanap? I-reset ang bilang ng bigo
        if (lastPersonSeenTime > soundSearchLastTime) soundSearchFruitless = 0
        if (soundSearchFruitless >= soundSearchMaxFruitless) return        // sumuko muna hanggang may makitang tao
        if (now - soundSearchLastTime < soundSearchCooldownMs * (soundSearchFruitless + 1)) return
        if (personSearchBlockedReason() != null) return
        soundSearchLastTime = now
        soundSearchActive = true
        soundSearchHeardText = text.take(120)
        soundSearchHeardAt = now
        if (!startPersonSearch("🔊 narinig", flashSearchEyes = true)) {
            soundSearchActive = false
            return
        }
        statusText.text = tr("🔊 May narinig akong nagsasalita... hinahanap kita")
        addVoiceLogEntry("🔊 $source", "hanap-nagsasalita: \"${text.take(40)}\"")
    }

    /** "hanapin mo ako" / "humarap ka" - lokal, hindi kailangan ng Gemini. */
    private fun tryHandleFindPersonCommand(candidates: List<String>): String? {
        if (candidates.none { t -> findPersonPhrases.any { t.contains(it) } }) return null
        flashCommandEyes()
        return when (val blocked = personSearchBlockedReason()) {
            null -> {
                startPersonSearch("voice")
                speak(tr("Sige, hahanapin kita."))
                "hanap-tao"
            }
            personSearchBlockVisible -> {
                speak(tr("Nakikita na kita, andito ka lang pala!"))
                "hanap-tao: may tao na"
            }
            else -> "hanap-tao: hindi pwede ngayon ($blocked)"
        }
    }

    // ======================= USAPAN NI GEMINI: pila, maikling sagot, sitwasyon =======================
    // Dati, kapag busy pa si Gemini o masyadong mabilis ang sunod na sinabi, NAIWAWALA ang sinabi mo
    // ("na-ignore"). Ngayon ang PINAKAHULING sinabi ay inilalagay sa pila at ipapadala pagkatapos ng sagot.
    private var queuedGeminiCandidates: List<String>? = null
    private var queuedGeminiAt = 0L
    private val geminiQueueHandler = Handler(android.os.Looper.getMainLooper())
    private val drainGeminiQueueRunnable = Runnable { drainGeminiQueue() }

    // Sinabi ng robot kamakailan? Kung oo, tatanggapin ang maiikling sagot ("oo", "hindi", "sige") bilang follow-up.
    @Volatile private var lastRobotReplyTime = 0L
    private val shortReplyWords = setOf(
        "oo", "opo", "po", "hindi", "ayaw", "sige", "ok", "okay", "ayos", "bakit", "ano", "sino", "saan",
        "paano", "talaga", "weh", "ha", "yes", "no", "yep", "nope", "ayun", "wag", "huwag", "tama", "mali", "ulit"
    )

    private fun isAcceptableShortReply(text: String): Boolean {
        val t = text.trim().lowercase()
        if (t.length >= 4) return true
        val recentlySpoke = System.currentTimeMillis() - lastRobotReplyTime < 12_000L
        return recentlySpoke && t in shortReplyWords
    }

    private fun queueGeminiUtterance(candidates: List<String>, heardText: String, why: String) {
        queuedGeminiCandidates = candidates
        queuedGeminiAt = System.currentTimeMillis()
        addVoiceLogEntry(heardText, "naka-pila ($why)")
        geminiQueueHandler.removeCallbacks(drainGeminiQueueRunnable)
        geminiQueueHandler.postDelayed(drainGeminiQueueRunnable, 600L)
    }

    private fun drainGeminiQueue() {
        val c = queuedGeminiCandidates ?: return
        val now = System.currentTimeMillis()
        if (now - queuedGeminiAt > 15_000L) {      // luma na, huwag nang sagutin
            queuedGeminiCandidates = null
            addVoiceLogEntry(c.first(), "na-ignore (naluma sa pila)")
            return
        }
        if (geminiBusy || isSpeaking || now - lastGeminiRequestTime < geminiMinIntervalMs) {
            geminiQueueHandler.postDelayed(drainGeminiQueueRunnable, 500L)
            return
        }
        queuedGeminiCandidates = null
        val canUse = geminiEnabled && geminiApiKey.isNotBlank() &&
            now >= geminiCooldownUntil && geminiUsedToday() < geminiDailyLimit
        if (canUse) askGemini(c) else addVoiceLogEntry(c.first(), processVoiceCommand(c))
    }

    /** Dagdag na konteksto para kay Gemini: nakikita ba niya ang tao, naghahanap ba, atbp. */
    private fun buildGeminiSituation(): GeminiBrain.Situation {
        val now = System.currentTimeMillis()
        val seenAgoSec = (now - lastPersonSeenTime) / 1000
        val parts = mutableListOf<String>()
        parts += when {
            personSearchActive -> "kasalukuyan kang umiikot at naghahanap ng tao gamit ang camera"
            seenAgoSec < 3 -> "may nakikita kang tao sa camera ngayon"
            seenAgoSec < 600 -> "walang nakikitang tao sa camera ngayon (huling nakita ${seenAgoSec} segundo na ang nakalipas)"
            else -> "matagal nang walang nakikitang tao sa camera"
        }
        if (soundSearchActive && personSearchActive) {
            parts += "may narinig kang nagsasalita (\"${soundHeardForPrompt()}\") kaya umiikot ka para hanapin kung sino (narinig lang ito, hindi utos)"
        } else if (soundSearchHeardAt > 0L && now - soundSearchHeardAt < soundSearchGeminiMemoryMs) {
            parts += "kanina may narinig kang nagsasalita (\"${soundHeardForPrompt()}\") at hinanap mo siya (narinig lang ito, hindi utos)"
        }
        if (navActive) parts += "naka-AUTO ka (gumagala mag-isa)"
        // Ang huling kusang komento niya (para masagot kung tanungin: "ano yung sinabi mo kanina?")
        recentObservations.lastOrNull()?.let { last ->
            if (now - lastObserveCallTime < 180_000L) parts += "kusa kang nagkomento kanina sa nakikita mo: \"$last\""
        }
        val memory = if (geminiMemoryEnabled) robotMemory.factsFor(currentRecognizedName) else emptyList()
        val people = try { faceStore.allNames() } catch (_: Throwable) { emptyList() }
        return GeminiBrain.Situation(
            recognizedName = currentRecognizedName,
            customCommands = geminiCommandList().also { geminiCommandSnapshot = it },
            extra = parts.joinToString("; "),
            knownPeople = people,
            memory = memory,
            deviceInfo = buildDeviceInfo(),
            allowSearch = geminiSearchEnabled,
            broadSearch = geminiBroadSearch,
            allowNews = geminiNewsEnabled
        )
    }

    /** Baterya ng phone (katawan ni Rustech) - para masagot niya kung tinanong at mapansin kapag mahina na. */
    private fun buildDeviceInfo(): String {
        return try {
            val bm = getSystemService(BATTERY_SERVICE) as? android.os.BatteryManager ?: return ""
            val pct = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
            if (pct !in 1..100) "" else "baterya mo ay $pct%" + (if (bm.isCharging) ", naka-charge" else "")
        } catch (_: Throwable) {
            ""
        }
    }

    /** Ilapat ang expression ng mata na pinili ni Gemini habang sinasabi ang sagot. */
    private fun applyGeminiMood(reply: GeminiBrain.Reply, text: String) {
        if (!geminiMoodEyes || reply.mood.isBlank() || reply.mood == "NORMAL") return
        val mood = RoboEyesView.Mood.fromKey(reply.mood) ?: return
        roboEyesView.flashMood(mood, (2200L + text.length * 55L).coerceAtMost(8000L))
    }


    private val faceDetectorOptions = FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
        .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
        .build()
    private val faceDetector = FaceDetection.getClient(faceDetectorOptions)

    private val dfPlayerPlayRegex = TrackList.actionRegex   // tumatanggap ng "12" o "12,13,14" (random)

    // ---------- CAMERA NAV (depth-based obstacle avoidance habang MOVING ang ESP32) ----------

    @Volatile private var obstacleAnalyzer: ObstacleAnalyzer? = null
    @Volatile private var depthModelBusy = false
    // Naka-set sa pinakaunang linya ng onDestroy - para huminto ang mga background thread
    // (model load, mic restart, atbp.). (Hindi "isDestroyed": nagko-clash iyon sa Activity.isDestroyed().)
    @Volatile private var shuttingDown = false
    private val depthModelFileName = "midas_small.tflite"
    private val depthModelUrl = "https://github.com/isl-org/MiDaS/releases/download/v2_1/model_opt.tflite"
    private val depthModelMinBytes = 50_000_000L

    @Volatile private var navActive = false          // naka-nav mode ba ngayon (MOVING ang ESP32)
    @Volatile private var navTestMode = false        // live scores lang, walang utos sa robot
    @Volatile private var navTestUntil = 0L
    @Volatile private var navCalibrating = false
    private var navCalibEndTime = 0L
    private val navCalibSamples = mutableListOf<Float>()

    private var lastNavAnalysisTime = 0L
    private val navAnalysisIntervalMs = 180L         // pinakamabilis na pag-analyze ng frame
    private val navSendIntervalMs = 100L             // tick ng pagpapadala ng hint (maliit para tumpak ang keep-alive)
    @Volatile private var navServoSettleUntil = 0L   // hintayin munang tumigil ang servo bago mag-analyze
    @Volatile private var navPose = 0                // 0 = tilt A, 1 = tilt B
    private var lastNavPoseSwitch = 0L
    private val navPoseSwitchMs = 1400L
    private var navNonMovingPolls = 0
    private var pingFailCount = 0

    // Auto-hanap ng IP ng ESP32 (Esp32Finder.kt) kapag nawala ang koneksyon at nagbago na marahil ang IP nito.
    private var esp32AutoFind: Boolean
        get() = prefs.getBoolean("esp32_autofind", true)
        set(value) { prefs.edit().putBoolean("esp32_autofind", value).apply() }
    private var autoFindBusy = false
    private var autoFindLastMs = 0L
    private var autoFindBackoffMs = 60_000L // dumodoble (hanggang 10 minuto) kung walang makita - para hindi paulit-ulit
    private var lastNavServoAngle = 0

    private var navLastDecision = ObstacleAnalyzer.Decision.CLEAR
    private var navLastDecisionTime = 0L

    // Isang hint / isang ping lang ang sabay na nasa ere - iwas-pile-up at iwas-lumang hints
    @Volatile private var navHintInFlight = false
    @Volatile private var pingInFlight = false
    private var lastNavHintName = ""
    private var lastNavHintSentTime = 0L
    private val navKeepAliveMs = 300L    // ESP32 hint timeout = 700ms; 300ms keep-alive = 400ms margin (tick ay 100ms kaya eksakto)

    private val navHandler = Handler(android.os.Looper.getMainLooper())
    private val navSendRunnable = object : Runnable {
        override fun run() {
            if (!navActive) return
            if (!navTestMode) {
                val age = System.currentTimeMillis() - navLastDecisionTime
                // Kapag luma na ang huling desisyon (natigil ang analysis), HUWAG magpadala ng hint.
                // Hindi puwedeng "CLEAR" ito (ibig sabihin tuloy-tuloy ang takbo nang bulag) - hayaan
                // ang ESP32 na mag-timeout ng hint (700ms) at gawin ang sarili niyang safe behavior.
                if (age <= 1200L) sendNavHint(navLastDecision)
            }
            navHandler.postDelayed(this, navSendIntervalMs)
        }
    }

    private var navEnabled: Boolean
        get() = prefs.getBoolean("nav_enabled", true)
        set(value) { prefs.edit().putBoolean("nav_enabled", value).apply() }

    private var navScanEnabled: Boolean
        get() = prefs.getBoolean("nav_scan_enabled", false)
        set(value) { prefs.edit().putBoolean("nav_scan_enabled", value).apply() }

    private var navInvert: Boolean
        get() = prefs.getBoolean("nav_invert", false)
        set(value) { prefs.edit().putBoolean("nav_invert", value).apply() }

    private var navServoA: Int
        get() = prefs.getInt("nav_servo_a", 30)
        set(value) { prefs.edit().putInt("nav_servo_a", value.coerceIn(0, SERVO_MAX_ANGLE)).apply() }

    private var navServoB: Int
        get() = prefs.getInt("nav_servo_b", 55)
        set(value) { prefs.edit().putInt("nav_servo_b", value.coerceIn(0, SERVO_MAX_ANGLE)).apply() }

    private var navBlockThreshold: Float
        get() = prefs.getFloat("nav_block_threshold", 0.75f)
        set(value) { prefs.edit().putFloat("nav_block_threshold", value.coerceIn(0.50f, 0.95f)).apply() }

    // Banda ng larawan (% ng taas) na sinusuri para sa harang. Ibaba ang dalawa kung hindi makatingin
    // pababa ang camera (hal. 45 at 90), para ang sahig ang masuri at hindi ang kisame/malayong pader.
    private var navRowTopPercent: Int
        get() = prefs.getInt("nav_row_top", 30)
        set(value) { prefs.edit().putInt("nav_row_top", value.coerceIn(0, 80)).apply() }

    private var navRowBottomPercent: Int
        get() = prefs.getInt("nav_row_bottom", 75)
        set(value) { prefs.edit().putInt("nav_row_bottom", value.coerceIn(20, 100)).apply() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashLogger()
        GeminiBrain.language = appLanguage
        migrateGeminiModelIfNeeded()

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        forceWifiForEsp32()

        applyPerfMode(startup = true)   // bago gumawa ng mga detector (threads)
        cameraExecutor = Executors.newSingleThreadExecutor()
        yoloDetector = YoloPersonDetector(this)
        faceEmbedder = FaceEmbedder(this)
        faceStore = FaceStore(this)
        commandStore = CommandStore(this)
        smartHome = SmartHome(this)
        commandStore.seedDefaultsIfNeeded()

        buildUi()
        applyImmersive(window)
        // Kiosk mode + OTA update + init ng thermal guard (tingnan ang KioskManager.kt, SelfUpdater.kt, PerfMode.kt)
        KioskManager.attachBackGuard(this)
        PerfMode.startThermalGuard(this)
        SelfUpdater.canInstallNow = { !isSpeaking }
        SelfUpdater.startAuto(this)
        showEyesUi()
        startEspHeartbeat()
        roboEyesView.maxFps = if (PerfMode.lowEnd) 30 else 60
        // Low-end: ang depth model (~66MB) ay ilo-load lang kapag kailangan na ng Camera Nav
        if (!PerfMode.lowEnd) setupDepthModel()
        headScanHandler.post(headScanWatcherRunnable)
        observeHandler.postDelayed(observeTickRunnable, 8000L)
        curiosityHandler.postDelayed(curiosityTickRunnable, 15000L)
        pitHandler.postDelayed(pitPollRunnable, 3000L)
        pitHandler.postDelayed(alarmPollRunnable, 4000L)   // alarm ng ESP32 (tumutunog? may tamang oras?)
        autoSleepHandler.postDelayed(autoSleepRunnable, 15_000L)

        initTts(preferredTtsEngine)

        val missingPermissions = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            missingPermissions.add(Manifest.permission.CAMERA)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            missingPermissions.add(Manifest.permission.RECORD_AUDIO)
        }

        if (missingPermissions.isEmpty()) {
            startCamera()
            startMicEngine()
        } else {
            statusText.text = tr("Naghahanap ng tao... (hinihintay permissions...)")
            ActivityCompat.requestPermissions(this, missingPermissions.toTypedArray(), 100)
        }

        // Kapag biglang nagsara ang app dati, ipakita ang dahilan (stack trace) para may clue.
        window.decorView.post { showLastCrashIfAny() }
    }

    /** Itala ang crash sa prefs bago mamatay ang app; ipapakita sa susunod na bukas (showLastCrashIfAny). */
    private fun installCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val sw = java.io.StringWriter()
                error.printStackTrace(java.io.PrintWriter(sw))
                prefs.edit().putString("last_crash", sw.toString().take(12000)).commit()
            } catch (_: Throwable) {}
            previous?.uncaughtException(thread, error)
        }
    }

    private fun copyCrashToClipboard(text: String) {
        try {
            val cm = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("crash", text))
            Toast.makeText(this, tr("Nakopya ang crash log"), Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {}
    }

    /** Ipakita agad ang error (hindi kailangang mag-crash at mag-reopen ng app). */
    private fun showErrorDialog(error: Throwable, where: String) {
        val sw = java.io.StringWriter()
        error.printStackTrace(java.io.PrintWriter(sw))
        val trace = sw.toString()
        try { prefs.edit().putString("last_crash", trace.take(12000)).commit() } catch (_: Throwable) {}
        try {
            val body = TextView(this).apply {
                text = trace.lineSequence().take(60).joinToString("\n")
                textSize = 10f
                typeface = android.graphics.Typeface.MONOSPACE
                setTextIsSelectable(true)
            }
            ModernDialog()
                .setTitle("💥 $where")
                .setMessage(tr("May error sa parteng ito. Pindutin ang \"Kopyahin lahat\" at ipadala ito."))
                .setView(body)
                .setPositiveButton(tr("Kopyahin lahat")) { _, _ -> copyCrashToClipboard(trace) }
                .setNegativeButton(tr("Isara"), null)
                .showImmersive()
        } catch (_: Throwable) {
            addVoiceLogEntry("💥 $where", error.toString())
            try { Toast.makeText(this, error.toString().take(180), Toast.LENGTH_LONG).show() } catch (_: Throwable) {}
        }
    }

    private fun showLastCrashIfAny() {
        val crash = try { prefs.getString("last_crash", null) } catch (_: Throwable) { null }
        val stall = try { prefs.getString("last_stall", null) } catch (_: Throwable) { null }
        if (crash.isNullOrBlank() && stall.isNullOrBlank()) return
        prefs.edit().remove("last_crash").remove("last_stall").apply()
        val trace = buildString {
            if (!crash.isNullOrBlank()) append("=== CRASH ===\n").append(crash).append("\n\n")
            if (!stall.isNullOrBlank()) append("=== STUCK / ANR ===\n").append(stall)
        }
        try {
            val body = TextView(this).apply {
                text = trace.lineSequence().take(90).joinToString("\n")
                textSize = 10f
                typeface = android.graphics.Typeface.MONOSPACE
                setTextIsSelectable(true)
            }
            ModernDialog()
                .setTitle(tr("💥 Error report"))
                .setMessage(tr("Ito ang huling nangyari bago nagsara o nag-hang ang app. Pindutin ang \"Kopyahin lahat\" at ipadala ito."))
                .setView(body)
                .setPositiveButton(tr("Kopyahin lahat")) { _, _ -> copyCrashToClipboard(trace) }
                .setNegativeButton(tr("Isara"), null)
                .showImmersive()
        } catch (_: Throwable) {
            addVoiceLogEntry("💥 report", trace.lineSequence().firstOrNull() ?: "")
        }
    }

    private val pingHandler = Handler(android.os.Looper.getMainLooper())
    private val pingRunnable = object : Runnable {
        override fun run() {
            pingEsp32()
            pingHandler.postDelayed(this, 1000)
        }
    }

    /**
     * Pinag-uuri ang isang action field ("||"-separated) sa DFPlayer track command(s) at
     * sa iba pang ESP32 command(s), tapos ipinapadala nang maayos ang pagkakasunod-sunod:
     * hinihintay muna ang aktwal na resulta (tagumpay man o pagkabigo) ng DFPlayer request
     * bago ipadala ang movement/ibang commands, sa halip na basta mag-antay ng fixed delay.
     * Mas maaasahan ito kapag "busy" pa ang ESP32 sa pag-uusap sa DFPlayer module.
     */
    // ======================= MGA GAGAWIN PAGKATAPOS MAGSALITA =======================
    // Hal. "play music": sasabihin muna ng robot ang sagot ("sige, patutugtugin ko na!"), TAPOS saka tutugtog ang
    // DFPlayer - para hindi magsabay ang boses ng phone at ang music. May safety timeout kung sakaling hindi matapos.
    private val afterSpeechQueue = ArrayList<() -> Unit>()
    private val afterSpeechTimeout = Runnable { flushAfterSpeech() }

    private fun runAfterSpeech(block: () -> Unit) {
        if (!isSpeaking) { block(); return }
        afterSpeechQueue.add(block)
        ttsHandler.removeCallbacks(afterSpeechTimeout)
        ttsHandler.postDelayed(afterSpeechTimeout, 45_000L)
    }

    private fun flushAfterSpeech() {
        ttsHandler.removeCallbacks(afterSpeechTimeout)
        if (afterSpeechQueue.isEmpty()) return
        val pending = afterSpeechQueue.toList()
        afterSpeechQueue.clear()
        pending.forEach { try { it() } catch (e: Throwable) { e.printStackTrace() } }
    }

    private fun clearAfterSpeech() {
        afterSpeechQueue.clear()
        ttsHandler.removeCallbacks(afterSpeechTimeout)
    }

    /**
     * userCommand = true kapag HAYAGANG inutos ni idol (custom command na tumugma, o pinili ni Gemini bilang CMD:n).
     * Sa ganoong kaso, TUTUGTOG ang DFPlayer kahit naka-ON ang Gemini/TTS (hal. music) - pero pagkatapos lang
     * magsalita ng robot, para walang sabayan.
     */
    private fun executeEsp32Actions(actionField: String, userCommand: Boolean = false) {
        if (userCommand && isSpeaking) {
            val hasDf = actionField.split("||").any { dfPlayerPlayRegex.containsMatchIn(it) || isDfPlayerRawCommand(it) }
            if (hasDf) {
                runAfterSpeech { doExecuteEsp32Actions(actionField, true) }
                return
            }
        }
        doExecuteEsp32Actions(actionField, userCommand)
    }

    private fun doExecuteEsp32Actions(actionField: String, userCommand: Boolean) {
        val parts = actionField.split("||").map { it.trim() }.filter { it.isNotEmpty() }
        // Kapag ang TTS ng phone ang boses (naka-ON ang TTS switch), PATAY ang DFPlayer output ng
        // utos - para hindi sabay magsalita ang phone at ang robot. Tuloy pa rin ang movement/HOME.
        // EXCEPTION: hayagang utos ni idol (userCommand) - tutugtog pa rin (pagkatapos magsalita, tingnan sa itaas).
        val ttsIsVoice = appTtsEnabled && !userCommand
        val dfTracks = if (!dfPlayerAllowed() && !userCommand) emptyList()
            else parts.mapNotNull { dfPlayerPlayRegex.find(it)?.groupValues?.get(1)?.let { list -> TrackList.pick(list) }?.takeIf { n -> n > 0 } }
        val otherParts = parts
            .filterNot { dfPlayerPlayRegex.containsMatchIn(it) }
            .filterNot { ttsIsVoice && isDfPlayerRawCommand(it) }

        // Ang smart home (HOME:) ay HINDI naghihintay sa DFPlayer - tumatakbo agad, para hindi maantala
        // kapag mabagal o hindi sumasagot ang ESP32.
        val homeParts = otherParts.filter { SmartHome.isHomeAction(it) }
        val restParts = otherParts.filterNot { SmartHome.isHomeAction(it) }
        // May ESP32 action (sayaw, kilos, atbp.): kanselahin ang hanap-tao para hindi mag-agawan sa motor
        if (restParts.isNotEmpty()) cancelPersonSearch()
        if (homeParts.isNotEmpty()) runMovementParts(homeParts)

        if (dfTracks.isEmpty()) {
            runMovementParts(restParts)
            return
        }

        // Hintayin munang matapos (onResponse) o mag-fail (onFailure) ang UNANG
        // DFPlayer track bago ipadala ang movement/ibang commands - kaysa manghula
        // tayo ng magic delay number na baka minsan hindi sapat.
        sendPlayTrackThen(dfTracks.first()) {
            runMovementParts(restParts)
        }
        // Kung sakaling may isa pang "dfplayer play N" sa parehong combo (bihira),
        // ipadala na lang agad ang mga sumunod nang walang hintayan.
        dfTracks.drop(1).forEach { sendPlayTrack(it) }
    }

    /** Raw na DFPlayer command ng ESP32, hal. PLAYSONG&TRACK=50&ADVERT=65 (hindi ang HOME: o movement). */
    private fun isDfPlayerRawCommand(part: String): Boolean {
        val u = part.trim().uppercase()
        if (u.startsWith("HOME:")) return false
        return u.startsWith("PLAYSONG") || u.contains("ADVERT=") || u.contains("TRACK=")
    }

    private fun unknownGreetingTrackList(): List<Int> = TrackList.parse(unknownGreetingTracksRaw)

    private fun runMovementParts(otherParts: List<String>) {
        for (part in otherParts) {
            val partUpper = part.uppercase()
            if (SmartHome.isHomeAction(part)) {
                // RM mini 3 / Lasco power strip - hiwalay na daan, hindi dumadaan sa ESP32
                runSmartHomeAction(part)
                continue
            }
            if (partUpper in movementActions) {
                sendTimedCommand(partUpper, voiceMovementDurationMs)
            } else {
                sendCommandToEsp32(part)
            }
        }
    }

    /**
     * Tatanggapin ang HOME action mula kay Gemini LAMANG kung ito ay eksaktong action (buo, o isang bahagi ng "||" combo)
     * na ginawa mismo ni idol sa Mga Utos. Hindi puwedeng mag-imbento si Gemini ng sarili.
     */
    private fun isOwnerDefinedHomeAction(action: String): Boolean {
        val a = action.trim()
        if (!a.uppercase().contains("HOME:")) return false
        fun norm(s: String) = s.split("||").map { it.trim().uppercase() }.filter { it.isNotEmpty() }.joinToString("||")
        val na = norm(a)
        return commandStore.all().any { c ->
            norm(c.action) == na || c.action.split("||").any { it.trim().equals(a, ignoreCase = true) }
        }
    }

    private fun runSmartHomeAction(action: String) {
        smartHome.execute(action.trim()) { ok, msg ->
            runOnUi {
                statusText.text = (if (ok) "🏠 " else "⚠️ ") + msg
                addVoiceLogEntry("smart home: ${action.trim()}", msg)
            }
        }
    }

    /**
     * Para sa Smart Home editor: subukan ang DFPlayer track. HINDI ito naka-mute kahit naka-ON ang Gemini,
     * para makumpirma kung gumagana ang ESP32 voice. Ang callback ay tinatawag sa UI thread.
     */
    private fun testDfPlayerTrack(track: Int, done: (Boolean, String) -> Unit) {
        val request = Request.Builder()
            .url("$esp32BaseUrl/command?dir=PLAY&track=$track")
            .build()
        httpClient.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                runOnUi { done(false, "DFPlayer track $track: ${e.message ?: "walang koneksyon sa ESP32"}") }
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                val ok = response.isSuccessful
                val code = response.code
                response.close()
                runOnUi { done(ok, if (ok) "DFPlayer track $track naipadala sa ESP32" else "DFPlayer track $track: HTTP $code") }
            }
        })
    }

    /**
     * ISANG PATAKARAN SA LAHAT ng boses ng robot: gagana LANG ang DFPlayer (ESP32 voice) kapag
     * NAKA-OFF ang Gemini AT NAKA-OFF ang app TTS. Kapag may naka-ON sa dalawa, ang TTS ng phone lang ang
     * magsasalita (o tahimik kung OFF din) - para hindi kailanman magsabay ang mga salita ng phone at ng DFPlayer.
     * (Ang ▶ Subukan ng track sa settings ay hiwalay - laging tumutugtog.)
     */
    private fun dfPlayerAllowed(): Boolean = !geminiEnabled && !appTtsEnabled

    // ---- Pagsubaybay kung nagsasalita pa ang DFPlayer ----
    // Walang ibinabalik na "tapos na" ang ESP32/DFPlayer, kaya TINATANTYA ang tagal ng bawat track: may sariling
    // haba bawat track (Menu > "DFPlayer Haba") o ang default na segundo kung wala. Ang mga greeting ay HINIHINTAY
    // munang matapos ang tinatayang oras bago pumasok (hindi nila inuubos ang cooldown, kaya babati pa rin sila
    // pagkatapos basta nandoon pa rin ang tao/hayop sa harap).
    @Volatile private var dfSpeakingUntil = 0L
    private var dfDefaultSecs: Float
        get() = prefs.getFloat("df_default_secs", 5f)
        set(value) { prefs.edit().putFloat("df_default_secs", value.coerceIn(0f, 120f)).apply() }
    /** Hal. "12=6, 13=3.5" - haba (segundo) ng bawat track. Ang wala rito ay gagamit ng default. */
    private var dfTrackSecsRaw: String
        get() = prefs.getString("df_track_secs", "") ?: ""
        set(value) { prefs.edit().putString("df_track_secs", value.trim()).apply() }

    private fun dfTrackDurationMs(track: Int): Long {
        val map = dfTrackSecsRaw.split(',', ';', '\n').mapNotNull { part ->
            val kv = part.split('=', ':')
            if (kv.size != 2) null else {
                val t = kv[0].trim().toIntOrNull()
                val sec = kv[1].trim().replace(',', '.').toFloatOrNull()
                if (t == null || sec == null) null else t to sec
            }
        }.toMap()
        val secs = map[track] ?: dfDefaultSecs
        return (secs * 1000f).toLong()
    }

    /** Tawagin tuwing may ipinapadalang track sa DFPlayer. */
    private fun markDfSpeaking(track: Int) {
        dfSpeakingUntil = System.currentTimeMillis() + dfTrackDurationMs(track)
    }

    private fun dfSpeakingNow(): Boolean = System.currentTimeMillis() < dfSpeakingUntil

    private fun showDfDurationDialog() {
        val note = TextView(this).apply {
            text = tr("Walang ibinabalik na \"tapos na\" ang DFPlayer, kaya tinatantya ng app kung gaano katagal ang bawat track. Hinihintay munang matapos ang tinatayang oras bago pumasok ang mga greeting (bati). Itakda ang default na haba, at (opsyonal) ang haba ng bawat track na iba ang tagal.")
            textSize = 12f
            setPadding(0, 0, 0, 16)
        }
        val defLabel = TextView(this).apply { text = tr("Default na haba ng track (segundo):") }
        val defInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(dfDefaultSecs.toString().removeSuffix(".0"))
        }
        val perLabel = TextView(this).apply {
            text = tr("Haba ng bawat track (opsyonal), hal. 12=6, 13=3.5, 75=2:")
            setPadding(0, 16, 0, 0)
        }
        val perInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = "12=6, 13=3.5"
            setText(dfTrackSecsRaw)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 16)
            addView(note); addView(defLabel); addView(defInput); addView(perLabel); addView(perInput)
        }
        ModernDialog()
            .setTitle(tr("⏱ DFPlayer Haba"))
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton(tr("I-save")) { _, _ ->
                defInput.text.toString().trim().replace(',', '.').toFloatOrNull()?.let { dfDefaultSecs = it }
                dfTrackSecsRaw = perInput.text.toString()
                statusText.text = tr("⏱ Na-save ang haba ng DFPlayer track")
            }
            .setNegativeButton("Cancel", null)
            .showImmersive()
    }

    private fun sendPlayTrack(track: Int) {
        // Tignan ang dfPlayerAllowed(): DFPlayer lang kapag OFF ang Gemini at OFF ang app TTS.
        if (!dfPlayerAllowed()) return
        markDfSpeaking(track)

        val request = Request.Builder()
            .url("$esp32BaseUrl/command?dir=PLAY&track=$track")
            .build()
        httpClient.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                runOnUi { addVoiceLogEntry("DFPlayer track $track", "HTTP FAILED: ${e.message}") }
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                if (!response.isSuccessful) {
                    runOnUi { addVoiceLogEntry("DFPlayer track $track", "HTTP ${response.code}") }
                }
                response.close()
            }
        })
    }

    /**
     * Kagaya ng sendPlayTrack() pero may onDone callback na tatawagin PAGKATAPOS ng
     * aktwal na resulta ng request (tagumpay man o pagkabigo) - dito isasabay ang
     * pagpapadala ng susunod na command sa combo, imbes na basta mag-antay ng fixed
     * delay na baka hindi sapat kung "busy" pa ang ESP32 (hal. nagsusulat pa sa
     * DFPlayer serial).
     */
    private fun sendPlayTrackThen(track: Int, onDone: () -> Unit) {
        // Pareho ng sendPlayTrack(): naka-mute ang DFPlayer voice habang naka-ON ang Gemini AI
        // mode. Tuloy pa rin agad ang onDone() para gumana pa rin ang kasunod na movement sa
        // isang "||"-combo action kahit naka-skip ang bahaging dfplayer.
        if (!dfPlayerAllowed()) {
            onDone()
            return
        }
        markDfSpeaking(track)

        val request = Request.Builder()
            .url("$esp32BaseUrl/command?dir=PLAY&track=$track")
            .build()
        dfThenClient.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                runOnUi {
                    addVoiceLogEntry("DFPlayer track $track", "HTTP FAILED: ${e.message}")
                    onDone()
                }
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                if (!response.isSuccessful) {
                    runOnUi { addVoiceLogEntry("DFPlayer track $track", "HTTP ${response.code}") }
                }
                response.close()
                runOnUi { onDone() }
            }
        })
    }

    private fun forceWifiForEsp32() {
        try {
            val connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()

            connectivityManager.requestNetwork(request, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    connectivityManager.bindProcessToNetwork(network)
                }
            })
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // ---------- UI setup ----------

    private fun buildUi() {
        rootLayout = FrameLayout(this)
        previewView = PreviewView(this)
        roboEyesView = RoboEyesView(this)
        zzzView = ZzzView(this).apply { visibility = View.GONE }
        capturedPhotoView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(0xFF000000.toInt())
            visibility = View.GONE
        }

        val accentColor = 0xFF00E5C7.toInt()
        val darkChip = 0xFF1E1E2E.toInt()
        val darkChipPressed = 0xFF2A2A3E.toInt()

        // ---------- Status pill: glass look, may kulay na dot ayon sa uri ng mensahe, at animation kada palit ----------
        val statusPillBg = GradientDrawable().apply {
            setColor(0xD90B0D13.toInt())
            cornerRadius = dpPx(22).toFloat()
            setStroke(dpPx(1), 0x6600E5C7)
        }
        val statusDot = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(accentColor)
            setSize(dpPx(8), dpPx(8))
        }
        var lastStatusAnimMs = 0L

        statusText = TextView(this).apply {
            setTextColor(0xFFF1F3F9.toInt())
            textSize = 12.5f
            letterSpacing = 0.02f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = (resources.displayMetrics.widthPixels * 0.86f).toInt()
            gravity = Gravity.CENTER_VERTICAL
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dpPx(14), dpPx(9), dpPx(18), dpPx(9))
            compoundDrawablePadding = dpPx(10)
            setCompoundDrawablesWithIntrinsicBounds(statusDot, null, null, null)
            background = statusPillBg
            elevation = dpPx(6).toFloat()
            visibility = View.GONE // lalabas lang kapag may laman

            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    val t = s?.toString()?.trim().orEmpty()
                    if (t.isEmpty()) {
                        statusText.visibility = View.GONE
                        return
                    }
                    // Kulay ng dot/outline: pula = error, amber = naglo-load, asul = mic, lila = AI, cyan = normal
                    val tone = when {
                        t.startsWith("❌") || t.startsWith("⚠️") || t.contains("error", ignoreCase = true) -> 0xFFFF5C5C.toInt()
                        t.startsWith("⬇️") || t.startsWith("📦") || t.startsWith("🧪") || t.startsWith("🎯") -> 0xFFFFB84D.toInt()
                        t.startsWith("[MIC]") || t.startsWith("🎤") -> 0xFF4DA3FF.toInt()
                        t.startsWith("🧠") || t.startsWith("🤖") || t.startsWith("👁") -> 0xFFB388FF.toInt()
                        else -> accentColor
                    }
                    statusDot.setColor(tone)
                    statusPillBg.setStroke(dpPx(1), (tone and 0x00FFFFFF) or 0x66000000)

                    if (statusText.visibility != View.VISIBLE) statusText.visibility = View.VISIBLE

                    // Maliit na "pop-in" animation (hindi kada-percent para hindi kumukurap habang nagda-download)
                    val now = System.currentTimeMillis()
                    if (now - lastStatusAnimMs > 700L) {
                        lastStatusAnimMs = now
                        statusText.alpha = 0.35f
                        statusText.translationY = -dpPx(6).toFloat()
                        statusText.animate().alpha(1f).translationY(0f).setDuration(200).start()
                    }
                }
            })
        }

        menuButton = Button(this).apply {
            text = "☰"
            textSize = 20f
            setTextColor(accentColor)
            setPadding(0, 0, 0, 0)
            minWidth = 0
            minHeight = 0
            stateListAnimator = null
            elevation = 10f
            background = RippleDrawable(
                ColorStateList.valueOf(0x40FFFFFF),
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xCC12141C.toInt())
                    setStroke(dpPx(2), accentColor)
                },
                GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
            )
            setOnClickListener { showMainMenuDialog() }
            pressScale()
        }

        rootLayout.addView(
            previewView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        // Nasa ibabaw ng previewView (opaque na itim) - HUWAG gawing GONE ang previewView,
        // dahil titigil ang camera frames kapag nawala ang surface niya.
        rootLayout.addView(
            roboEyesView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        // "zzz" ng sleep mode: nasa kanang-taas ng mata. I-TUNE ang margin/laki dito kung kailangan.
        rootLayout.addView(
            zzzView,
            FrameLayout.LayoutParams(dpPx(170), dpPx(150)).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = (resources.displayMetrics.heightPixels * 0.12f).toInt()
                rightMargin = (resources.displayMetrics.widthPixels * 0.12f).toInt()
            }
        )
        // Nasa ibabaw ng lahat (roboEyesView/previewView) - dito ipinapakita ang nakuhang
        // litrato pagkatapos mag-"take a picture". GONE by default.
        rootLayout.addView(
            capturedPhotoView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        rootLayout.addView(
            statusText,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT)
                .apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; topMargin = dpPx(14) }
        )
        rootLayout.addView(
            menuButton,
            FrameLayout.LayoutParams(dpPx(54), dpPx(54))
                .apply { gravity = Gravity.BOTTOM or Gravity.END; bottomMargin = dpPx(16); rightMargin = dpPx(16) }
        )

        // GAME MODE screen: nasa pinakataas ng lahat; nakatago hanggang "mag laro tayo"
        gameView = GameView(this).apply {
            visibility = View.GONE
            onExitRequested = { exitGameMode("touch") }
            onGameEvent = { e -> handleGameEvent(e) }
            onBestScoreChanged = { best -> gameBestScore = best }
        }
        rootLayout.addView(
            gameView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        // CHESS screen: parehong nakatago hanggang "maglaro tayo ng chess"
        chessView = ChessView(this).apply {
            visibility = View.GONE
            onExitRequested = { exitGameMode("touch") }
            onChessEvent = { e -> chessCoach.onEvent(e) }
            speechBusy = { isSpeaking }   // hintayin munang matapos ang boses bago gumalaw ang robot
        }
        rootLayout.addView(
            chessView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )

        setContentView(rootLayout)
        applyDisplayMode()
    }

    private fun applyDisplayMode() {
        roboEyesView.visibility = if (showRoboEyes) View.VISIBLE else View.GONE
    }

    private fun makeRippleRoundedDrawable(baseColor: Int, pressedColor: Int, radius: Float): Drawable {
        val shape = GradientDrawable().apply {
            setColor(baseColor)
            cornerRadius = radius
        }
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = radius
        }
        return RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), shape, mask)
    }

    // ---------- Wika / Language ("fil" = Filipino, "en" = English) ----------
    @Volatile private var appLanguageCache: String? = null

    private var appLanguage: String
        get() = appLanguageCache ?: (prefs.getString("app_language", "fil") ?: "fil").also { appLanguageCache = it }
        set(value) {
            appLanguageCache = value
            prefs.edit().putString("app_language", value).apply()
            GeminiBrain.language = value
        }

    private val isEnglish: Boolean get() = appLanguage == "en"

    /**
     * Isinasalin ang Filipino na teksto sa English kapag English ang napiling wika (Translations.kt).
     * Ang {0}, {1}... ay napapalitan ng mga args. Kapag walang salin, ang orihinal na teksto ang lalabas.
     */
    private fun tr(fil: String, vararg args: Any?): String {
        var s = if (isEnglish) (Translations.en[fil] ?: fil) else fil
        for (i in args.indices) s = s.replace("{$i}", args[i].toString())
        return s
    }

    /** Itinatakda ang wika ng lokal na TTS ayon sa wika ng app. Ibinabalik kung okay ang boses (Filipino o English mode). */
    private fun applyTtsLanguage(): Boolean {
        val engine = tts ?: return true
        fun isOk(r: Int) = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
        var langOk = true
        if (isEnglish) {
            engine.setLanguage(Locale.US)
        } else if (!isOk(engine.setLanguage(Locale("fil", "PH")))) {
            if (!isOk(engine.setLanguage(Locale("tl", "PH")))) {
                engine.setLanguage(Locale.US)
                langOk = false
            }
        }
        // Sariling napiling boses (kung meron). Sa English mode, English na boses lang ang gagamitin.
        if (selectedTtsVoiceName.isNotBlank()) {
            val match = try { engine.voices?.firstOrNull { it.name == selectedTtsVoiceName } } catch (e: Exception) { null }
            if (match != null && (!isEnglish || match.locale.language == "en")) engine.voice = match
        }
        return langOk
    }

    // ---------- Modern UI helpers (fullscreen + styling) ----------

    private fun dpPx(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    /** Rounded na background na may ripple at optional na stroke. */
    private fun modernBg(fill: Int, strokeColor: Int, radiusDp: Int, rippleColor: Int = 0x30FFFFFF): Drawable {
        val r = dpPx(radiusDp).toFloat()
        val shape = GradientDrawable().apply {
            setColor(fill)
            cornerRadius = r
            if (strokeColor != 0) setStroke(dpPx(1), strokeColor)
        }
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = r
        }
        return RippleDrawable(ColorStateList.valueOf(rippleColor), shape, mask)
    }

    /** Konting "pindot" animation (lumiliit nang kaunti kapag hinawakan). Hindi nito hinaharang ang click. */
    private fun View.pressScale() {
        setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
            }
            false
        }
    }

    /**
     * FULLSCREEN / IMMERSIVE: tinatanggal ang puting status bar sa taas (oras, wifi, notifications)
     * at ang navigation bar. Kapag nag-swipe ang user mula sa gilid, lalabas lang sandali ang bars.
     * Ginagamit din ito sa mga dialog para hindi bumalik ang bars kapag may nag-pop up.
     */
    private fun applyImmersive(w: android.view.Window?) {
        if (w == null) return
        WindowCompat.setDecorFitsSystemWindows(w, false)
        w.statusBarColor = Color.TRANSPARENT
        w.navigationBarColor = Color.TRANSPARENT

        // Kung may notch / camera cutout, gamitin pa rin ang buong screen
        val lp = w.attributes
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        w.attributes = lp

        val controller = WindowInsetsControllerCompat(w, w.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Ibalik ang fullscreen pagkatapos ng dialog / keyboard / pag-balik mula sa ibang app
        if (hasFocus) applyImmersive(window)
    }

    // ---------- Modern dialog (kapalit ng AlertDialog.Builder para sa lahat ng sub-dialog) ----------

    // Isa lang ang bukas na sub-dialog sa isang oras: kapag may bagong binuksan, isasara ang luma
    // (para hindi nagpapatong-patong, hal. Mga Utos -> I-edit -> balik sa Mga Utos).
    private var activeModernDialog: android.app.Dialog? = null

    private fun setMarginsDp(v: View, leftDp: Int, topDp: Int, rightDp: Int, bottomDp: Int) {
        val lp = v.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        lp.setMargins(dpPx(leftDp), dpPx(topDp), dpPx(rightDp), dpPx(bottomDp))
        v.layoutParams = lp
    }

    /**
     * Nire-restyle ang laman ng dialog (mga TextView, EditText, Switch, Button, divider, rows)
     * para umayon sa dark/modern na tema - hindi na kailangang baguhin ang bawat dialog nang isa-isa.
     */
    private fun restyleDialogContent(v: View) {
        if (v.tag == "keepstyle") return // sariling styling (hal. expression picker)
        val accent = 0xFF00E5C7.toInt()
        val onAccent = 0xFF04342C.toInt()
        val cardBg = 0xFF171A23.toInt()
        val cardStroke = 0x14FFFFFF
        val textMain = 0xFFE9EBF2.toInt()
        val textDim = 0xFF8B90A3.toInt()

        when (v) {
            is Switch -> {
                v.setTextColor(textMain)
                v.textSize = 14f
                v.setPadding(dpPx(14), dpPx(12), dpPx(14), dpPx(12))
                v.background = modernBg(cardBg, cardStroke, 14)
                v.thumbTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(accent, 0xFF9AA0B4.toInt())
                )
                v.trackTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(0xFF00A896.toInt(), 0xFF3A3F52.toInt())
                )
                setMarginsDp(v, 0, 4, 0, 4)
            }
            is EditText -> {
                v.setTextColor(0xFFFFFFFF.toInt())
                v.setHintTextColor(0xFF6B7084.toInt())
                v.textSize = 14f
                v.setPadding(dpPx(14), dpPx(11), dpPx(14), dpPx(11))
                v.background = GradientDrawable().apply {
                    setColor(0xFF0E1016.toInt())
                    cornerRadius = dpPx(12).toFloat()
                    setStroke(dpPx(1), 0x26FFFFFF)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    v.textCursorDrawable = GradientDrawable().apply {
                        setColor(accent)
                        setSize(dpPx(2), -1)
                    }
                }
                setMarginsDp(v, 0, 4, 0, 6)
            }
            is Button -> {
                val t = v.text.toString()
                v.isAllCaps = false
                v.minWidth = 0
                v.minHeight = 0
                v.stateListAnimator = null
                v.typeface = Typeface.DEFAULT_BOLD
                v.textSize = 12f
                v.setPadding(dpPx(12), dpPx(8), dpPx(12), dpPx(8))
                when {
                    t.contains("Tanggalin") || t.contains("Delete") -> {
                        v.setTextColor(0xFFFF7B7B.toInt())
                        v.background = modernBg(0x26FF5C5C, 0, 12)
                    }
                    t.contains("Calibrate") -> {
                        v.textSize = 13f
                        v.setTextColor(accent)
                        v.background = modernBg(0x1A00E5C7, accent, 14)
                        v.setPadding(dpPx(14), dpPx(12), dpPx(14), dpPx(12))
                        setMarginsDp(v, 0, 12, 0, 4)
                    }
                    t.contains("Piliin") || t.contains("Choose") -> {
                        v.setTextColor(onAccent)
                        v.background = modernBg(accent, 0, 12)
                    }
                    else -> {
                        v.setTextColor(0xFFFFFFFF.toInt())
                        v.background = modernBg(0xFF262A3B.toInt(), 0, 12)
                    }
                }
                if (v.parent is LinearLayout && (v.parent as LinearLayout).orientation == LinearLayout.HORIZONTAL) {
                    setMarginsDp(v, 6, 0, 0, 0)
                }
            }
            is TextView -> {
                val sp = v.textSize / resources.configuration.fontScale / resources.displayMetrics.density
                val t = v.text.toString().trimEnd()
                when {
                    sp <= 11.5f -> v.setTextColor(textDim)
                    t.endsWith(":") -> {
                        v.setTextColor(0xFFC4C9DB.toInt())
                        v.typeface = Typeface.DEFAULT_BOLD
                    }
                    else -> v.setTextColor(textMain)
                }
            }
            else -> {
                // Divider (plain View na 2px ang taas)
                val lp = v.layoutParams
                if (v.javaClass == View::class.java && lp != null && lp.height in 1..3) {
                    v.setBackgroundColor(0x14FFFFFF)
                    lp.height = dpPx(1)
                    v.layoutParams = lp
                    setMarginsDp(v, 0, 12, 0, 12)
                }
            }
        }

        // Mga row na may button (hal. "pangalan -> tracks  [Tanggalin]") = card
        if (v is LinearLayout && v.orientation == LinearLayout.HORIZONTAL) {
            var hasButton = false
            for (i in 0 until v.childCount) if (v.getChildAt(i) is Button) hasButton = true
            if (hasButton) {
                v.setPadding(dpPx(14), dpPx(8), dpPx(8), dpPx(8))
                v.background = GradientDrawable().apply {
                    setColor(cardBg)
                    cornerRadius = dpPx(14).toFloat()
                    setStroke(dpPx(1), cardStroke)
                }
                setMarginsDp(v, 0, 0, 0, 8)
            }
        }

        if (v is ViewGroup) {
            for (i in 0 until v.childCount) restyleDialogContent(v.getChildAt(i))
        }
    }

    /**
     * Kapalit ng android.app.AlertDialog.Builder - pareho ang mga method (setTitle, setMessage, setView,
     * set*Button, showImmersive) kaya hindi na kailangang baguhin ang logic ng bawat dialog.
     */
    private inner class ModernDialog {
        private var title: CharSequence? = null
        private var message: CharSequence? = null
        private var contentView: View? = null
        private var posText: CharSequence? = null
        private var posListener: ((android.content.DialogInterface, Int) -> Unit)? = null
        private var negText: CharSequence? = null
        private var negListener: ((android.content.DialogInterface, Int) -> Unit)? = null
        private var neuText: CharSequence? = null
        private var neuListener: ((android.content.DialogInterface, Int) -> Unit)? = null

        fun setTitle(t: CharSequence): ModernDialog { title = t; return this }
        fun setMessage(m: CharSequence): ModernDialog { message = m; return this }
        fun setView(v: View): ModernDialog { contentView = v; return this }
        fun setPositiveButton(t: CharSequence, l: ((android.content.DialogInterface, Int) -> Unit)?): ModernDialog {
            posText = t; posListener = l; return this
        }
        fun setNegativeButton(t: CharSequence, l: ((android.content.DialogInterface, Int) -> Unit)?): ModernDialog {
            negText = t; negListener = l; return this
        }
        fun setNeutralButton(t: CharSequence, l: ((android.content.DialogInterface, Int) -> Unit)?): ModernDialog {
            neuText = t; neuListener = l; return this
        }

        fun showImmersive(): android.app.Dialog {
            val ctx = this@MainActivity
            val accent = 0xFF00E5C7.toInt()
            val accent2 = 0xFF00B4FF.toInt()
            val onAccent = 0xFF04342C.toInt()
            val textDim = 0xFF8B90A3.toInt()

            activeModernDialog?.let { if (it.isShowing) it.dismiss() }

            val dialog = android.app.Dialog(ctx)
            dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)

            val panel = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(0xFF151926.toInt(), 0xFF0B0D13.toInt())
                ).apply {
                    cornerRadius = dpPx(24).toFloat()
                    setStroke(dpPx(1), 0x1FFFFFFF)
                }
                elevation = dpPx(16).toFloat()
                isClickable = true // para hindi magsara kapag pinindot ang loob
                clipToOutline = true
            }

            // ----- Title + message -----
            if (title != null || message != null) {
                val header = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dpPx(22), dpPx(18), dpPx(22), dpPx(6))
                }
                title?.let { t ->
                    header.addView(TextView(ctx).apply {
                        text = t
                        textSize = 18f
                        setTextColor(0xFFFFFFFF.toInt())
                        typeface = Typeface.DEFAULT_BOLD
                    })
                    // maliit na accent line sa ilalim ng title
                    header.addView(View(ctx).apply {
                        background = GradientDrawable(
                            GradientDrawable.Orientation.LEFT_RIGHT,
                            intArrayOf(accent, accent2)
                        ).apply { cornerRadius = dpPx(2).toFloat() }
                        layoutParams = LinearLayout.LayoutParams(dpPx(36), dpPx(3))
                            .apply { topMargin = dpPx(8) }
                    })
                }
                message?.let { m ->
                    header.addView(TextView(ctx).apply {
                        text = m
                        textSize = 13f
                        setTextColor(textDim)
                        setPadding(0, dpPx(10), 0, dpPx(4))
                    })
                }
                panel.addView(header)
            }

            // ----- Content (scrollable) -----
            val cv = contentView
            if (cv != null) {
                val scroll: ScrollView
                if (cv is ScrollView) {
                    scroll = cv
                    val inner = cv.getChildAt(0)
                    inner?.setPadding(dpPx(22), dpPx(8), dpPx(22), dpPx(12))
                } else {
                    val wrapper = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dpPx(22), dpPx(8), dpPx(22), dpPx(12))
                        addView(cv)
                    }
                    scroll = ScrollView(ctx).apply { addView(wrapper) }
                }
                scroll.isVerticalScrollBarEnabled = false
                scroll.overScrollMode = View.OVER_SCROLL_NEVER
                restyleDialogContent(cv)
                panel.addView(scroll, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
                ))
            }

            // ----- Footer buttons -----
            fun footerButton(text: CharSequence, kind: Int, onTap: (() -> Unit)): TextView {
                // kind: 0 = neutral, 1 = negative (ghost), 2 = positive (accent)
                return TextView(ctx).apply {
                    this.text = text
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setPadding(dpPx(18), dpPx(10), dpPx(18), dpPx(10))
                    when (kind) {
                        2 -> {
                            setTextColor(onAccent)
                            background = RippleDrawable(
                                ColorStateList.valueOf(0x40FFFFFF),
                                GradientDrawable(
                                    GradientDrawable.Orientation.LEFT_RIGHT,
                                    intArrayOf(accent, accent2)
                                ).apply { cornerRadius = dpPx(14).toFloat() },
                                GradientDrawable().apply {
                                    setColor(Color.WHITE)
                                    cornerRadius = dpPx(14).toFloat()
                                }
                            )
                        }
                        1 -> {
                            setTextColor(0xFFE9EBF2.toInt())
                            background = modernBg(0xFF1E212C.toInt(), 0x1FFFFFFF, 14)
                        }
                        else -> {
                            setTextColor(textDim)
                            background = modernBg(0x00000000, 0, 14)
                        }
                    }
                    setOnClickListener { onTap() }
                    pressScale()
                }
            }

            if (posText != null || negText != null || neuText != null) {
                val footer = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dpPx(16), dpPx(8), dpPx(16), dpPx(14))
                }
                neuText?.let { t ->
                    footer.addView(footerButton(t, 0) {
                        dialog.dismiss()
                        neuListener?.invoke(dialog, android.content.DialogInterface.BUTTON_NEUTRAL)
                    })
                }
                footer.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
                negText?.let { t ->
                    footer.addView(footerButton(t, 1) {
                        dialog.dismiss()
                        negListener?.invoke(dialog, android.content.DialogInterface.BUTTON_NEGATIVE)
                    })
                }
                posText?.let { t ->
                    footer.addView(
                        footerButton(t, 2) {
                            dialog.dismiss()
                            posListener?.invoke(dialog, android.content.DialogInterface.BUTTON_POSITIVE)
                        },
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { leftMargin = dpPx(8) }
                    )
                }
                panel.addView(footer)
            }

            // ----- Root (scrim) -----
            val basePad = dpPx(16)
            val screenW = resources.displayMetrics.widthPixels
            val panelW = minOf((screenW * 0.92f).toInt(), dpPx(620))

            val root = FrameLayout(ctx).apply {
                setBackgroundColor(0xB3000000.toInt())
                setPadding(basePad, basePad, basePad, basePad)
                setOnClickListener { dialog.dismiss() }
                addView(
                    panel,
                    FrameLayout.LayoutParams(panelW, FrameLayout.LayoutParams.WRAP_CONTENT)
                        .apply { gravity = Gravity.CENTER }
                )
            }

            // Keyboard: iangat ang panel para hindi matakpan ang mga input
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                var lastImeBottom = -1
                ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
                    val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                    // I-set lang kapag nagbago - iwas sa paulit-ulit na layout/insets loop (posibleng pag-hang)
                    if (ime != lastImeBottom) {
                        lastImeBottom = ime
                        v.setPadding(basePad, basePad, basePad, basePad + ime)
                    }
                    insets
                }
            } else {
                dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }

            dialog.setContentView(root)
            dialog.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                setDimAmount(0f)
                setFlags(
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                )
            }
            dialog.setOnDismissListener {
                if (activeModernDialog === dialog) activeModernDialog = null
            }
            activeModernDialog = dialog
            dialog.show()
            applyImmersive(dialog.window)
            dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            ViewCompat.requestApplyInsets(root)

            // ----- Animation -----
            root.alpha = 0f
            root.animate().alpha(1f).setDuration(150).start()
            panel.scaleX = 0.94f
            panel.scaleY = 0.94f
            panel.animate().scaleX(1f).scaleY(1f).setDuration(210)
                .setInterpolator(DecelerateInterpolator()).start()

            return dialog
        }
    }

    private fun showMainMenuDialog() {
        val ctx = this
        val accent = 0xFF00E5C7.toInt()
        val accent2 = 0xFF00B4FF.toInt()
        val cardBg = 0xFF171A23.toInt()
        val cardStroke = 0x14FFFFFF
        val textMain = 0xFFFFFFFF.toInt()
        val textDim = 0xFF8B90A3.toInt()
        val onAccent = 0xFF04342C.toInt()

        // true = magsasara ang menu kapag may pinili (laging fresh ang IP / mic % kapag binuksan ulit)
        val closeMenuOnPick = false

        val dialog = android.app.Dialog(ctx)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)

        fun pick(action: () -> Unit) {
            if (closeMenuOnPick) dialog.dismiss()
            action()
        }

        fun label(text: String, sp: Float, color: Int, bold: Boolean = false): TextView = TextView(ctx).apply {
            this.text = text
            textSize = sp
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

        fun gap(hDp: Int): View = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(1, dpPx(hDp))
        }

        // Mga view na may entrance animation (staggered)
        val animViews = mutableListOf<View>()

        // ---------- Header ----------
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(label("Rustech", 20f, accent, bold = true).apply { letterSpacing = 0.14f })
        titleCol.addView(label("Control Center  •  FaceRobot", 12f, textDim))
        header.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val ipPill = label("●  ${esp32BaseUrl.removePrefix("http://")}", 12f, accent, bold = true).apply {
            setPadding(dpPx(12), dpPx(7), dpPx(12), dpPx(7))
            background = GradientDrawable().apply {
                setColor(0x1A00E5C7)
                cornerRadius = dpPx(20).toFloat()
            }
        }
        header.addView(ipPill)

        // Wika / Language: Filipino o English (nagre-refresh agad ang menu)
        val langWrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dpPx(3), dpPx(3), dpPx(3), dpPx(3))
            background = GradientDrawable().apply {
                setColor(0xFF0E1016.toInt())
                cornerRadius = dpPx(16).toFloat()
                setStroke(dpPx(1), cardStroke)
            }
        }
        fun langChip(text: String, code: String): TextView {
            val on = appLanguage == code
            return label(text, 11f, if (on) onAccent else textDim, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(dpPx(10), dpPx(6), dpPx(10), dpPx(6))
                background = GradientDrawable().apply {
                    cornerRadius = dpPx(13).toFloat()
                    setColor(if (on) accent else Color.TRANSPARENT)
                }
                setOnClickListener {
                    if (appLanguage != code) {
                        appLanguage = code
                        applyTtsLanguage()
                        statusText.text = if (code == "en") "🌐 Language: English" else "🌐 Wika: Filipino"
                        dialog.dismiss()
                        showMainMenuDialog()
                    }
                }
            }
        }
        langWrap.addView(langChip("🇵🇭 FIL", "fil"))
        langWrap.addView(langChip("🇺🇸 EN", "en"))
        header.addView(
            langWrap,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { leftMargin = dpPx(10) }
        )

        val closeBtn = label("✕", 15f, textMain, bold = true).apply {
            gravity = Gravity.CENTER
            background = modernBg(0xFF1E212C.toInt(), 0, 18)
            setOnClickListener { dialog.dismiss() }
            pressScale()
        }
        header.addView(
            closeBtn,
            LinearLayout.LayoutParams(dpPx(36), dpPx(36)).apply { leftMargin = dpPx(10) }
        )

        // ---------- Gemini (featured card) ----------
        val geminiShape = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(accent, accent2)).apply {
            cornerRadius = dpPx(20).toFloat()
        }
        val geminiMask = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dpPx(20).toFloat()
        }
        val geminiCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpPx(16), dpPx(14), dpPx(16), dpPx(14))
            background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), geminiShape, geminiMask)
            elevation = dpPx(4).toFloat()
            setOnClickListener { pick { showGeminiSettingsDialog() } }
            pressScale()
        }
        geminiCard.addView(label("🧠", 28f, onAccent))
        val geminiTexts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        geminiTexts.addView(label("Gemini AI", 16f, onAccent, bold = true))
        geminiTexts.addView(label(tr("Utak ni Rustech"), 12f, 0xCC04342C.toInt()))
        geminiCard.addView(
            geminiTexts,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dpPx(12) }
        )
        geminiCard.addView(label("›", 28f, onAccent, bold = true))

        // ---------- Display toggle (RoboEyes / Camera) ----------
        val displayCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpPx(12), dpPx(10), dpPx(12), dpPx(10))
            background = GradientDrawable().apply {
                setColor(cardBg)
                cornerRadius = dpPx(20).toFloat()
                setStroke(dpPx(1), cardStroke)
            }
        }
        displayCard.addView(label("DISPLAY", 10f, textDim, bold = true).apply { letterSpacing = 0.12f })
        displayCard.addView(gap(6))

        val segWrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dpPx(3), dpPx(3), dpPx(3), dpPx(3))
            background = GradientDrawable().apply {
                setColor(0xFF0E1016.toInt())
                cornerRadius = dpPx(14).toFloat()
            }
        }
        val segEyes = label("👀  RoboEyes", 13f, textDim, bold = true)
        val segCam = label("📷  Camera", 13f, textDim, bold = true)

        fun styleSegments() {
            fun style(tv: TextView, selected: Boolean) {
                tv.setTextColor(if (selected) onAccent else textDim)
                tv.background = GradientDrawable().apply {
                    cornerRadius = dpPx(11).toFloat()
                    setColor(if (selected) accent else Color.TRANSPARENT)
                }
            }
            style(segEyes, showRoboEyes)
            style(segCam, !showRoboEyes)
        }
        for (tv in listOf(segEyes, segCam)) {
            tv.gravity = Gravity.CENTER
            tv.setPadding(dpPx(8), dpPx(9), dpPx(8), dpPx(9))
            segWrap.addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        segEyes.setOnClickListener { showRoboEyes = true; applyDisplayMode(); styleSegments() }
        segCam.setOnClickListener { showRoboEyes = false; applyDisplayMode(); styleSegments() }
        styleSegments()
        displayCard.addView(segWrap)

        val topRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        topRow.addView(
            geminiCard,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        )
        topRow.addView(
            displayCard,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = dpPx(10) }
        )
        animViews.add(geminiCard)
        animViews.add(displayCard)

        // ---------- Settings cards (grid, 3 columns) ----------
        var cardTint = 0x2200E5C7
        fun makeCard(icon: String, title: String, subtitle: String, enabled: Boolean = true, onClick: () -> Unit): View {
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dpPx(12), dpPx(12), dpPx(12), dpPx(12))
                background = modernBg(cardBg, cardStroke, 18)
                isEnabled = enabled
                isClickable = enabled
                alpha = if (enabled) 1f else 0.4f
            }
            val iconView = label(icon, 20f, textMain).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(cardTint)
                }
            }
            card.addView(iconView, LinearLayout.LayoutParams(dpPx(42), dpPx(42)))

            val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(label(title, 14f, textMain, bold = true).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            texts.addView(label(subtitle, 11f, textDim).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            card.addView(
                texts,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dpPx(10) }
            )

            if (enabled) {
                card.setOnClickListener { pick(onClick) }
                card.pressScale()
            }
            return card
        }

        // ---------- Mga grupo ng settings (may header at sariling kulay bawat grupo) ----------
        val kit = settingsKit
        val speedName = listOf(tr("Mabilis"), tr("Balanced"), tr("Matiyaga"))[listenSpeed.coerceIn(0, 2)]
        val engineSub = if (cloudModeOn) "Whisper (cloud)"
            else if (micEngineAndroid) "Android • $speedName"
            else "Vosk (offline)"

        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        fun addGroup(icon: String, title: String, tint: Int, build: () -> List<View>) {
            cardTint = tint   // ginagamit ng makeCard() para sa kulay ng icon
            val items = build()
            val header = kit.groupHeader(icon, title)
            grid.addView(
                header,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dpPx(if (grid.childCount == 0) 0 else 18)
                    bottomMargin = dpPx(8)
                }
            )
            animViews.add(header)
            items.chunked(3).forEachIndexed { rowIndex, rowCards ->
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                rowCards.forEachIndexed { i, c ->
                    row.addView(
                        c,
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                            .apply { if (i > 0) leftMargin = dpPx(10) }
                    )
                    animViews.add(c)
                }
                grid.addView(
                    row,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { if (rowIndex > 0) topMargin = dpPx(10) }
                )
            }
        }

        addGroup("🧠", tr("UTAK AT BOSES"), 0x33B388FF) {
            listOf(
                makeCard("🗣️", tr("Boses"), tr("Lokal na TTS")) { showLocalVoiceDialog() },
                makeCard("🎚️", tr("Boses ng Robot"), tr("Pitch at bilis")) { showRobotVoiceDialog() },
                makeCard("🗣️", tr("Bigkas ng Pangalan"), tr("Ayusin ang bigkas")) { showPronunciationDialog() },
                makeCard("💬", tr("Mga Utos"), "Voice commands") { showManageCommandsDialog() },
                makeCard("🎙️", tr("Mga Greeting"), tr("I-edit ang bati")) { showGreetingTracksDialog() },
                makeCard("👁️", tr("Kusang Paningin"), if (observeEnabled) tr("Naka-on") else tr("Naka-off")) { showObserveDialog() }
            )
        }
        addGroup("🎤", tr("PAKIKINIG"), 0x3300E5C7) {
            listOf(
                makeCard("🎙️", "Voice Engine", engineSub) { showMicEngineDialog() },
                makeCard("🎤", "Mic Sensitivity", "${(micConfidenceThreshold * 100).toInt()}%") { showMicSensitivityDialog() },
                makeCard("🔔", "Wake Word", if (wakeEnabled) "\"Rustech\"" else tr("Naka-off")) { showWakeWordDialog() },
                makeCard("🔄", tr("Ikot (Voice)"), if (voiceInvertTurn) tr("Baligtad") else tr("Normal")) { showVoiceTurnDialog() }
            )
        }
        addGroup("🤖", tr("ROBOT"), 0x33FFB84D) {
            listOf(
                makeCard("📶", tr("IP ng Robot"), esp32BaseUrl.removePrefix("http://")) { showIpSettingDialog() },
                makeCard("📏", "Distance", tr("Layo ng tao")) { showDistanceSettingsDialog() },
                makeCard("🧭", "Camera Nav", "Obstacle avoidance") { showNavSettingsDialog() },
                makeCard("🕳️", tr("Pit Sensor"), if (pitEnabled) tr("Naka-on") else tr("Naka-off")) { showPitDialog() },
                makeCard("🖐️", tr("Hand Gesture"), if (gestureEnabled) tr("Naka-on") else tr("Naka-off")) { showGestureDialog() },
                makeCard("😴", tr("Sleep Mode"), if (sleepIdleMinutes > 0) tr("Auto: {0} min", sleepIdleMinutes.toString()) else tr("Mano-mano")) { showSleepDialog() },
                makeCard("⏱", tr("DFPlayer Haba"), tr("Hintay ng bati")) { showDfDurationDialog() },
                makeCard("⏰", tr("Alarm"), tr("Set ng alarm sa robot")) { showAlarmDialog() },
                makeCard(
                    "✨", tr("Mag-enroll ng mukha"),
                    if (canEnroll) tr("Bagong mukha") else tr("Kailangan ng mukha"),
                    enabled = canEnroll
                ) { showEnrollDialog() }
            )
        }
        addGroup("🎮", tr("LARO AT BAHAY"), 0x33FF7BAC) {
            listOf(
                makeCard("🎮", tr("Laro (Hand Game)"), tr("Best: {0}", gameBestScore.toString())) { showGameDialog() },
                makeCard("♟️", "Chess", tr("Level {0}", chessCoach.level.toString())) { showChessDialog() },
                makeCard("🏠", "Smart Home", "RM mini 3 + Lasco") { smartHomeUi.show() }
            )
        }
        addGroup("⚙️", tr("SISTEMA"), 0x337C9CFF) {
            listOf(
                makeCard("📦", "Export / Import", tr("Settings backup")) { settingsBackupUi.show() },
                makeCard("🗒️", "Voice Log", tr("Kasaysayan")) { showVoiceLogDialog() },
                makeCard("⚡", tr("Low-end Mode"), if (PerfMode.lowEnd) tr("Naka-on") else tr("Naka-off")) { showLowEndDialog() },
                makeCard("🔒", tr("Kiosk Mode"), if (KioskManager.isEnabled(this)) tr("Naka-lock") else tr("Naka-off")) { openKioskMenu() }
            )
        }

        // Status strip: mabilis na tingin sa kalagayan ng robot
        val geminiLive = geminiEnabled && geminiApiKey.isNotBlank()
        val statusRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(
            kit.chip(
                if (geminiLive) "🧠 Gemini ON • ${geminiUsedToday()}/$geminiDailyLimit" else "🧠 Gemini OFF",
                geminiLive
            ),
            kit.chip("🎙️ $engineSub", true),
            kit.chip(if (wakeEnabled) "🔔 Wake ON" else "🔕 Wake OFF", wakeEnabled),
            kit.chip(if (robotSleeping) "😴 Tulog" else "☀️ Gising", !robotSleeping)
        ).forEachIndexed { i, chip ->
            statusRow.addView(
                chip,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { if (i > 0) leftMargin = dpPx(6) }
            )
        }
        val statusScroll = android.widget.HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(statusRow)
        }
        animViews.add(statusScroll)

        // ---------- Buuin ang panel ----------
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpPx(20), dpPx(18), dpPx(20), dpPx(20))
        }
        content.addView(header)
        content.addView(gap(14))
        content.addView(topRow)
        content.addView(gap(10))
        content.addView(statusScroll)
        content.addView(gap(16))
        content.addView(grid)

        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(content)
        }

        val panel = FrameLayout(ctx).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xFF151926.toInt(), 0xFF0B0D13.toInt())
            ).apply {
                cornerRadius = dpPx(28).toFloat()
                setStroke(dpPx(1), 0x1FFFFFFF)
            }
            elevation = dpPx(16).toFloat()
            isClickable = true // para hindi magsara kapag pinindot ang loob ng panel
            clipToOutline = true
            addView(scroll)
        }

        val screenW = resources.displayMetrics.widthPixels
        val panelW = minOf((screenW * 0.92f).toInt(), dpPx(900))

        val root = FrameLayout(ctx).apply {
            setBackgroundColor(0xB3000000.toInt())
            setOnClickListener { dialog.dismiss() }
            addView(
                panel,
                FrameLayout.LayoutParams(panelW, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                    gravity = Gravity.CENTER
                    topMargin = dpPx(16)
                    bottomMargin = dpPx(16)
                }
            )
        }

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setDimAmount(0f)
            setFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            )
        }
        dialog.show()
        applyImmersive(dialog.window)
        dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)

        // ---------- Animations ----------
        root.alpha = 0f
        root.animate().alpha(1f).setDuration(160).start()
        panel.scaleX = 0.94f
        panel.scaleY = 0.94f
        panel.animate().scaleX(1f).scaleY(1f).setDuration(220)
            .setInterpolator(DecelerateInterpolator()).start()
        animViews.forEachIndexed { i, v ->
            val targetAlpha = if (v.isEnabled) 1f else 0.4f
            v.alpha = 0f
            v.translationY = dpPx(14).toFloat()
            v.animate()
                .alpha(targetAlpha)
                .translationY(0f)
                .setStartDelay(60L + i * 35L)
                .setDuration(240)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    private fun showGreetingTracksDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 24)
        }
        container.addView(TextView(this).apply {
            text = tr("Pindutin ang I-edit para baguhin ang bati, DFPlayer tracks, at expression ng mata ng bawat isa.")
            textSize = 11f
            setPadding(0, 0, 0, 16)
        })

        val builtins = listOf(greetUnknownKey, "aso", "pusa")
        val named = (greetMap("greeting_tracks").keys().asSequence().toList() +
            greetMap("greeting_lines").keys().asSequence().toList() +
            greetMap("greeting_expr").keys().asSequence().toList())
            .filter { it !in builtins }
            .distinct()

        fun subjectTitle(sub: String): String = when (sub) {
            greetUnknownKey -> tr("👤 Hindi kilalang tao")
            "aso" -> tr("🐶 Aso")
            "pusa" -> tr("🐱 Pusa")
            else -> "🙂 $sub"
        }

        fun subjectSummary(sub: String): String {
            val tracks = if (sub == greetUnknownKey) unknownGreetingTracksRaw else greetMapGet("greeting_tracks", sub)
            val parts = mutableListOf<String>()
            if (tracks.isNotBlank()) parts.add("Tracks $tracks")
            val custom = greetingLinesFor(sub)
            if (custom.isNotEmpty()) parts.add(tr("💬 {0} bati", custom.size))
            val expr = greetMapGet("greeting_expr", sub)
            if (expr.isNotEmpty()) parts.add(tr("mata: {0}", expressionLabel(expr)))
            return if (parts.isEmpty()) "default" else parts.joinToString(" • ")
        }

        for (subject in builtins + named) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            texts.addView(TextView(this).apply { text = subjectTitle(subject); textSize = 14f })
            texts.addView(TextView(this).apply { text = subjectSummary(subject); textSize = 11f })
            row.addView(texts)
            row.addView(Button(this).apply {
                text = tr("I-edit")
                textSize = 10f
                setOnClickListener { showEditGreetingDialog(subject) }
            })
            if (subject !in builtins) {
                row.addView(Button(this).apply {
                    text = tr("Tanggalin")
                    textSize = 10f
                    setOnClickListener {
                        greetMapSet("greeting_tracks", subject, "")
                        greetMapSet("greeting_lines", subject, "")
                        greetMapSet("greeting_expr", subject, "")
                        showGreetingTracksDialog()
                    }
                })
            }
            container.addView(row)
        }

        val scrollView = ScrollView(this).apply { addView(container) }

        ModernDialog()
            .setTitle(tr("🎙️ Mga Greeting"))
            .setView(scrollView)
            .setNeutralButton(tr("➕ Bagong greeting")) { _, _ -> showEditGreetingDialog(null) }
            .setPositiveButton(tr("Tapos"), null)
            .showImmersive()
    }

    /** subject = null para sa bagong greeting. */
    private fun showEditGreetingDialog(subject: String?) {
        val builtins = listOf(greetUnknownKey, "aso", "pusa")
        val isBuiltin = subject != null && subject in builtins

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 24)
        }

        val dialogTitle = when (subject) {
            null -> tr("➕ Bagong Greeting")
            greetUnknownKey -> tr("👤 Hindi kilalang tao")
            "aso" -> tr("🐶 Aso")
            "pusa" -> tr("🐱 Pusa")
            else -> "✏️ $subject"
        }

        val nameInput = EditText(this).apply {
            hint = tr("Eksaktong pangalan (kagaya ng naka-enroll)")
            inputType = InputType.TYPE_CLASS_TEXT
            setText(if (subject != null && !isBuiltin) subject else "")
        }
        if (!isBuiltin) {
            container.addView(TextView(this).apply { text = tr("Pangalan ng tao:") })
            container.addView(nameInput)
            container.addView(TextView(this).apply {
                text = tr("Pwede ring \"aso\" o \"pusa\" para sa pet greeting.")
                textSize = 11f
                setPadding(0, 0, 0, 8)
            })
        }

        // Mga bati: isang linya = isang bati. Para sa hindi kilalang tao at pets, ipinapakita ang mga default.
        val savedLines = subject?.let { greetingLinesFor(it) }.orEmpty()
        val shownLines = if (savedLines.isNotEmpty()) savedLines
            else if (subject != null) defaultGreetingLines(subject) else emptyList()
        val linesInput = EditText(this).apply {
            hint = tr("hal. Kumusta, {name}!")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            setText(shownLines.joinToString("\n"))
        }
        container.addView(TextView(this).apply { text = tr("Mga bati (isang linya = isang bati):"); setPadding(0, 16, 0, 0) })
        container.addView(linesInput)
        container.addView(TextView(this).apply {
            text = tr("Random ang pipiliin. Pwedeng ilagay ang {name} para sa pangalan ng tao. Kapag may sarili kang bati, ito ang gagamitin kaysa kay Gemini at sa DFPlayer track. Blangko o hindi binago ang default = dating behavior.")
            textSize = 11f
            setPadding(0, 0, 0, 8)
        })

        fun tracksOf(sub: String): String =
            if (sub == greetUnknownKey) unknownGreetingTracksRaw else greetMapGet("greeting_tracks", sub)
        val tracksInput = EditText(this).apply {
            hint = tr("hal. 25,26,27 (blangko = walang track)")
            inputType = InputType.TYPE_CLASS_TEXT
            setText(subject?.let { tracksOf(it) }.orEmpty())
        }
        container.addView(TextView(this).apply { text = "DFPlayer tracks (comma-separated):"; setPadding(0, 16, 0, 0) })
        container.addView(tracksInput)

        container.addView(TextView(this).apply { text = tr("Expression ng mata kapag binati:"); setPadding(0, 24, 0, 8) })
        val (expressionPicker, getExpression) = buildExpressionPicker(
            subject?.let { greetMapGet("greeting_expr", it) }.orEmpty(),
            forGreeting = true
        )
        container.addView(expressionPicker)
        container.addView(TextView(this).apply {
            text = tr("Default = walang pagbabago sa mata.")
            textSize = 11f
            setPadding(0, 4, 0, 0)
        })

        val scrollView = ScrollView(this).apply { addView(container) }

        val dlg = ModernDialog()
            .setTitle(dialogTitle)
            .setView(scrollView)
            .setPositiveButton(tr("I-save")) { _, _ ->
                val name = if (isBuiltin && subject != null) subject else nameInput.text.toString().trim()
                if (name.isEmpty()) {
                    statusText.text = tr("Kailangan ng pangalan para sa greeting")
                } else {
                    // Kung pinalitan ang pangalan, tanggalin muna ang luma
                    if (!isBuiltin && subject != null && name != subject) {
                        greetMapSet("greeting_tracks", subject, "")
                        greetMapSet("greeting_lines", subject, "")
                        greetMapSet("greeting_expr", subject, "")
                    }
                    val lines = linesInput.text.toString().split("\n").map { it.trim() }.filter { it.isNotEmpty() }
                    // Kung blangko o kapareho pa rin ng default, huwag i-save bilang "sarili" - para tuloy ang Gemini/track
                    val isDefault = lines == defaultGreetingLines(name)
                    greetMapSet("greeting_lines", name, if (lines.isEmpty() || isDefault) "" else lines.joinToString("||"))

                    val tracks = tracksInput.text.toString().trim()
                    if (name == greetUnknownKey) unknownGreetingTracksRaw = tracks
                    else greetMapSet("greeting_tracks", name, tracks)

                    greetMapSet("greeting_expr", name, getExpression())
                    statusText.text = tr("Na-save ang greeting: {0}", if (name == greetUnknownKey) "hindi kilalang tao" else name)
                }
                showGreetingTracksDialog()
            }
            .setNegativeButton("Cancel") { _, _ -> showGreetingTracksDialog() }

        if (isBuiltin && subject != null) {
            dlg.setNeutralButton(tr("I-reset")) { _, _ ->
                greetMapSet("greeting_lines", subject, "")
                greetMapSet("greeting_expr", subject, "")
                if (subject == greetUnknownKey) unknownGreetingTracksRaw = "" else greetMapSet("greeting_tracks", subject, "")
                statusText.text = tr("Na-reset sa default ang greeting")
                showGreetingTracksDialog()
            }
        }
        dlg.showImmersive()
    }

    private fun showEyesUi() {
        appState = AppState.EYES
        canEnroll = false
        statusText.text = if (yoloDetector.isReady) {
            tr("Naghahanap ng tao...")
        } else {
            tr("Naghahanap ng tao... (kulang: assets/yolo_person.tflite)")
        }
        lastGreetedName = null
        lastUnknownGreetTime = 0L
        consecutivePersonDetections = 0
        currentRecognizedName = null
        faceTooClose = false
        roboEyesView.setMood(RoboEyesView.Mood.IDLE)
    }

    private fun showCameraUi() {
        appState = AppState.CAMERA
        lastPersonSeenTime = System.currentTimeMillis()
        roboEyesView.setMood(RoboEyesView.Mood.ALERT)
        statusText.text = tr("May tao! Sinusubukang kilalanin...")
    }

    private fun runOnUi(block: () -> Unit) = runOnUiThread(block)

    /**
     * Expression ng mata kapag may natanggap na utos - kusang bumabalik sa dating mood.
     * Kung may napiling expression ang command (sa Mga Utos), iyon ang gagamitin; "NONE" = walang gagalaw;
     * walang napili = default na galit (pula, nanginginig).
     */
    private fun flashCommandEyes(cmd: CommandStore.VoiceCommand? = null) {
        val key = cmd?.expression.orEmpty()
        if (key == "NONE") return
        val mood = if (key.isEmpty()) RoboEyesView.Mood.ANGRY
            else RoboEyesView.Mood.fromKey(key) ?: RoboEyesView.Mood.ANGRY
        roboEyesView.flashMood(mood, if (mood == RoboEyesView.Mood.ANGRY) 2000L else 3000L)
    }

    // Mga pagpipilian sa Mga Utos: (key na naka-save, pangalan sa app)
    private val expressionOptions: List<Pair<String, String>> get() = listOf(
        "" to "⭐ Default",
        "NONE" to tr("🚫 Wala"),
        "ANGRY" to tr("😠 Galit"),
        "HAPPY" to tr("😊 Masaya"),
        "SLEEPY" to tr("😴 Inaantok"),
        "SURPRISED" to tr("😲 Gulat"),
        "LOVE" to "😍 In love",
        "SAD" to tr("😢 Malungkot"),
        "THINKING" to tr("🤔 Nag-iisip"),
        "LISTENING" to tr("🎧 Nakikinig")
    )

    private fun expressionLabel(key: String): String =
        expressionOptions.firstOrNull { it.first == key }?.second ?: expressionOptions[0].second

    /**
     * "Kahon" na pipiliin ng expression ng mata para sa isang command: mga chip na pinipindot.
     * Ibinabalik ang view at isang function na nagbibigay ng napiling key.
     */
    private fun buildExpressionPicker(initialKey: String, forGreeting: Boolean = false): Pair<View, () -> String> {
        val options = if (forGreeting) expressionOptions.filter { it.first != "NONE" } else expressionOptions
        val accent = 0xFF00E5C7.toInt()
        val onAccent = 0xFF04342C.toInt()
        var selected = if (options.any { it.first == initialKey }) initialKey else ""
        val chips = mutableListOf<Pair<String, TextView>>()

        fun refresh() {
            for ((key, tv) in chips) {
                val on = key == selected
                tv.setTextColor(if (on) onAccent else 0xFFFFFFFF.toInt())
                tv.background = modernBg(if (on) accent else 0xFF262A3B.toInt(), 0, 12)
            }
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = "keepstyle"
        }
        options.chunked(4).forEachIndexed { rowIndex, rowOptions ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((key, label) in rowOptions) {
                val chip = TextView(this).apply {
                    text = label
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setPadding(dpPx(6), dpPx(10), dpPx(6), dpPx(10))
                    setOnClickListener { selected = key; refresh() }
                }
                chips.add(key to chip)
                row.addView(chip, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dpPx(3), dpPx(3), dpPx(3), dpPx(3)) })
            }
            // pantay na lapad ng mga chip kahit kulang ang huling hanay
            repeat(4 - rowOptions.size) {
                row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)
                    .apply { setMargins(dpPx(3), 0, dpPx(3), 0) })
            }
            box.addView(row)
        }
        refresh()
        return box to { selected }
    }

    // ---------- Camera setup ----------

    // Kapag binaligtad ang phone (landscape <-> reverse landscape), HINDI nire-restart ng Android ang activity,
    // kaya ang CameraX ay nananatili sa lumang orientation at BALIGTAD ang "itaas" ng frame (baliktad ang tilt).
    // Ina-update ng listener na ito ang targetRotation ng Preview at ImageAnalysis tuwing umiikot ang display.
    private var camPreview: Preview? = null
    private var camAnalysis: ImageAnalysis? = null
    private var displayListenerRegistered = false
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            val rot = previewView.display?.rotation ?: return
            camPreview?.targetRotation = rot
            camAnalysis?.targetRotation = rot
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)

        cameraProviderFuture.addListener({
            try {
                val cameraProvider = cameraProviderFuture.get()

                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }

                val imageAnalyzer = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also {
                        it.setAnalyzer(cameraExecutor) { imageProxy -> processFrame(imageProxy) }
                    }

                val cameraSelector = CameraSelector.DEFAULT_FRONT_CAMERA

                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(this, cameraSelector, preview, imageAnalyzer)
                camPreview = preview
                camAnalysis = imageAnalyzer
                previewView.display?.rotation?.let { rot ->      // tama na agad ang orientation pagbukas
                    preview.targetRotation = rot
                    imageAnalyzer.targetRotation = rot
                }
                if (!displayListenerRegistered) {
                    (getSystemService(DISPLAY_SERVICE) as DisplayManager).registerDisplayListener(displayListener, null)
                    displayListenerRegistered = true
                }
            } catch (e: Exception) {
                e.printStackTrace()
                runOnUi {
                    statusText.text = tr("Naghahanap ng tao... (camera setup error: {0}: {1})", e.javaClass.simpleName, e.message)
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 100) return

        // I-check ang AKTWAL na estado ng permission - ang `permissions` array ay naglalaman lang ng
        // mga hiningi sa dialog. Kung isa lang ang kulang kanina (hal. mic na granted na, camera lang
        // ang hiningi), hindi sana magsisimula ang isa pa.
        val camOk = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val micOk = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

        if (camOk) {
            startCamera()
        } else {
            statusText.text = tr("Naghahanap ng tao... (TINANGGIHAN ang camera permission)")
        }
        if (micOk) startMicEngine()
    }

    private fun processFrame(imageProxy: ImageProxy) {
        // "Take a picture": kunin ang susunod na frame bilang litrato, kahit anong AppState/mode
        // ang kasalukuyan, bago dumaan sa normal na nav/face processing.
        if (pendingPhotoCapture) {
            capturePhotoFromFrame(imageProxy)
            return
        }

        // "Paningin" ni Gemini: kunin ang susunod na frame para ipadala kasama ng tanong
        // (hal. "ano ginagawa ko", "ano ang nakikita mo") - gaya rin ng take-a-picture, kahit
        // anong AppState/mode ang kasalukuyan.
        pendingVisionCapture?.let { callback ->
            pendingVisionCapture = null
            captureFrameForVision(imageProxy, callback)
            return
        }

        // GAME MODE: ang frames ay para sa hand tracking ng laro (hindi face/YOLO/nav)
        if (gameModeActive) {
            processGameFrame(imageProxy)
            return
        }

        // Camera Nav: kapag naka-MOVING ang robot (o nagte-test/nagca-calibrate), ang frames ay napupunta
        // sa depth analysis at hindi sa face tracking.
        if (navTestMode && System.currentTimeMillis() > navTestUntil) {
            navTestMode = false
            runOnUi {
                if (!navActive) showEyesUi()
                statusText.text = tr("🧪 Nav TEST tapos na (3 min)")
            }
        }
        if (navActive || navCalibrating || navTestMode) {
            processNavFrame(imageProxy)
            return
        }

        when (appState) {
            AppState.EYES -> processEyesFrame(imageProxy)
            AppState.CAMERA -> processCameraFrame(imageProxy)
        }
    }

    private fun processEyesFrame(imageProxy: ImageProxy) {
        val now = System.currentTimeMillis()
        if (!yoloDetector.isReady || now - lastYoloCheckTime < (if (personSearchActive) yoloSearchIntervalMs else yoloIntervalMs)) {
            imageProxy.close()
            return
        }
        lastYoloCheckTime = now

        try {
            val bitmap = ImageUtils.imageProxyToBitmap(imageProxy)
            val detections = yoloDetector.detect(
                bitmap,
                setOf(YoloPersonDetector.PERSON_CLASS_INDEX) + YoloPersonDetector.PET_CLASSES
            )
            val personDetections = detections.filter { it.classId == YoloPersonDetector.PERSON_CLASS_INDEX }
            val petDetections = detections.filter { it.classId in YoloPersonDetector.PET_CLASSES }

            if (personDetections.isNotEmpty()) {
                consecutivePersonDetections++
                if (personSearchActive) runOnUi { personSearchOnYoloPerson() }
            } else {
                consecutivePersonDetections = 0
            }

            if (petDetections.isNotEmpty()) {
                val topPetLabel = petDetections.first().label
                if (topPetLabel == lastPetLabelSeen) {
                    consecutivePetDetections++
                } else {
                    lastPetLabelSeen = topPetLabel
                    consecutivePetDetections = 1
                }
                if (consecutivePetDetections >= requiredConsecutivePetDetections) {
                    runOnUi { greetPetIfNeeded(topPetLabel) }
                }
            } else {
                consecutivePetDetections = 0
                lastPetLabelSeen = null
            }

            if (!robotSleeping && consecutivePersonDetections >= requiredPersonDetections()) {
                rootLayout.postDelayed({
                    if (!robotSleeping && appState == AppState.EYES && consecutivePersonDetections >= requiredPersonDetections()) {
                        showCameraUi()
                    }
                }, 350)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            runOnUi {
                statusText.text = tr("Naghahanap ng tao... (crash: {0}: {1})", e.javaClass.simpleName, e.message)
            }
        } finally {
            imageProxy.close()
        }
    }

    private fun processCameraFrame(imageProxy: ImageProxy) {
        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            imageProxy.close()
            return
        }
        // Low-end: hindi bawat frame ang face detection (sapat pa rin para sa pag-track ng ulo)
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastFaceDetectTime < faceDetectIntervalMs) {
            feedGestureFrame(imageProxy)   // hindi pang-mukha ang frame na ito - ibigay na lang sa hand gesture
            imageProxy.close()
            return
        }
        lastFaceDetectTime = nowMs

        // Hand gesture ay kasabay ng face tracking: sunud-sunod dito sa analyzer thread, bago ipasa sa ML Kit.
        // Ligtas ito dahil non-destructive ang conversion (tingnan ang ImageUtils), at async ang MediaPipe.
        feedGestureFrame(imageProxy)

        val rotation = imageProxy.imageInfo.rotationDegrees
        val inputImage = InputImage.fromMediaImage(mediaImage, rotation)

        faceDetector.process(inputImage)
            .addOnSuccessListener { faces ->
                if (faces.isNotEmpty()) {
                    handleFaceFound(faces.maxByOrNull { it.boundingBox.width() }!!, imageProxy, rotation)
                } else {
                    handleNoFace()
                }
            }
            .addOnFailureListener { it.printStackTrace() }
            .addOnCompleteListener { imageProxy.close() }
    }

    private fun handleFaceFound(face: Face, imageProxy: ImageProxy, rotation: Int) {
        lastPersonSeenTime = System.currentTimeMillis()


        val box = face.boundingBox
        val frameWidth = imageProxy.width
        val frameHeight = imageProxy.height

        val faceRatio = box.width().toFloat() / frameWidth.toFloat()
        if (!faceTooClose && faceRatio > closeFaceWidthRatio) faceTooClose = true
        else if (faceTooClose && faceRatio < closeFaceWidthRatio * 0.9f) faceTooClose = false
        runOnUi {
            roboEyesView.setMood(if (faceTooClose) RoboEyesView.Mood.ANGRY else RoboEyesView.Mood.ALERT)
        }

        val command = computeCommand(box, frameWidth)
        if (command == "LEFT" || command == "RIGHT") {
            lastTrackTurnCmd = command
            lastTrackTurnTime = System.currentTimeMillis()
        }
        if (personSearchActive) runOnUi { personSearchOnFace(command) }
        // Ang box ng ML Kit ay nasa UPRIGHT (naka-rotate) na coordinates, kaya para sa 90/270 ay
        // kabaligtaran ang tunay na taas ng frame (width ng raw image). Dati raw height ang ginamit -> sablay ang "gitna".
        val uprightFrameHeight = if (rotation == 90 || rotation == 270) frameWidth else frameHeight
        val servoAngle = computeServoAngle(box, uprightFrameHeight)
        if (!voiceOverrideActive) {
            sendCommandThrottled(command, servoAngle)
        }

        val now = System.currentTimeMillis()
        if (faceEmbedder.isReady && now - lastRecognitionTime > recognitionIntervalMs) {
            lastRecognitionTime = now
            if (!isGoodQuality(face)) return
            try {
                val bitmap = ImageUtils.imageProxyToBitmap(imageProxy)
                // naka-align na 112x112; kung walang landmarks, balik sa lumang crop
                val faceCrop = alignFace(bitmap, rotation, face)
                    ?: ImageUtils.safeCrop(bitmap, box)   // upright na ang box (ML Kit) at upright na rin ang bitmap

                if (faceCrop != null) {
                    val embedding = faceEmbedder.getEmbedding(faceCrop)
                    if (embedding != null) {
                        val rawMatch = faceStore.match(embedding)
                        val voted = voteMatch(rawMatch)
                        runOnUi {
                            if (voted != null) {
                                statusText.text = tr("Kilala: {0} ({1}%)", voted.name, (voted.similarity * 100).toInt())
                                canEnroll = false
                                lastUnknownFaceEmbedding = null
                                recentUnknownEmbeddings.clear()
                                currentRecognizedName = voted.name
                                greetIfNeeded(voted.name)
                            } else if (rawMatch == null) {
                                statusText.text = if (faceStore.isEmpty()) {
                                    tr("May tao pero wala pang naka-enroll na mukha")
                                } else {
                                    tr("May Tao")
                                }
                                lastUnknownFaceEmbedding = embedding
                                rememberUnknownEmbedding(embedding)
                                canEnroll = true
                                currentRecognizedName = null
                                greetUnknownIfNeeded()
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private val unknownGreetings: List<String> get() = listOf(
        tr("Kumusta, ano ginagawa mo ngayon."),
        tr("Hi kaibigan na tao! Gusto mo bang makipag laro sa akin."),
        tr("Kumusta! Saan pala kayo papunta?"),
        tr("Hello! Pwede mo ba akong Kausapin?"),
        tr("Hi! kausapin mo ako"),
        tr("Ngayon ka lang ba naka kita ng laruan na kagaya ko"),
        tr("Kumain na ba kayo"),
        tr("tara laro tayo"),
        tr("Nagyayaya ba ang tropa ng inuman?"),
        tr("Huwag mo ako kalimutan na e charge!"),
    )

    // ---------- Greeting Tracks (per-enrolled-name DFPlayer greeting) ----------
    // Ang bawat pangalan ay maaaring may MARAMING track (comma-separated sa JSON
    // value, hal. "25,26,27") - random na pipiliin tuwing may nakilala, para hindi
    // paulit-ulit kahit parehong tao palagi ang nakikita.
    private fun greetingTracksFor(name: String): List<Int> {
        val json = prefs.getString("greeting_tracks", "{}") ?: "{}"
        val obj = JSONObject(json)
        if (!obj.has(name)) return emptyList()
        return TrackList.parse(obj.getString(name))
    }

    private fun setGreetingTracks(name: String, tracksCsv: String) {
        val json = prefs.getString("greeting_tracks", "{}") ?: "{}"
        val obj = JSONObject(json)
        obj.put(name, tracksCsv.trim())
        prefs.edit().putString("greeting_tracks", obj.toString()).apply()
    }

    private fun removeGreetingTrack(name: String) {
        val json = prefs.getString("greeting_tracks", "{}") ?: "{}"
        val obj = JSONObject(json)
        obj.remove(name)
        prefs.edit().putString("greeting_tracks", obj.toString()).apply()
    }

    // ---------- Naeedit na Greetings: bati (text), DFPlayer tracks, at expression ng mata ----------
    // Naka-save sa prefs bilang JSON na {subject -> value}. Ang subject ay ang pangalan ng tao,
    // "aso"/"pusa", o greetUnknownKey para sa hindi kilalang tao.
    private val greetUnknownKey = "__unknown__"

    private fun greetMap(prefKey: String): JSONObject =
        try { JSONObject(prefs.getString(prefKey, "{}") ?: "{}") } catch (e: Exception) { JSONObject() }

    private fun greetMapGet(prefKey: String, subject: String): String = greetMap(prefKey).optString(subject, "")

    /** Blangko ang value = tanggalin ang entry. */
    private fun greetMapSet(prefKey: String, subject: String, value: String) {
        val obj = greetMap(prefKey)
        if (value.isBlank()) obj.remove(subject) else obj.put(subject, value)
        prefs.edit().putString(prefKey, obj.toString()).apply()
    }

    /** Sariling mga bati ni idol (naka-save na "||"-separated). Walang laman = gamitin ang default. */
    private fun greetingLinesFor(subject: String): List<String> =
        greetMapGet("greeting_lines", subject).split("||").map { it.trim() }.filter { it.isNotEmpty() }

    /** Ang mga naka-built-in na bati (para may mai-edit na panimula sa dialog). */
    private fun defaultGreetingLines(subject: String): List<String> =
        if (subject == greetUnknownKey) unknownGreetings else (petGreetings[subject] ?: emptyList())

    /** Expression ng mata kapag binabati ang subject (kung may napili). */
    private fun flashGreetingEyes(subject: String) {
        val key = greetMapGet("greeting_expr", subject)
        if (key.isEmpty() || key == "NONE") return
        val mood = RoboEyesView.Mood.fromKey(key) ?: return
        roboEyesView.flashMood(mood, 3000L)
    }

    /** Kung may sariling bati si idol para sa subject, iyon ang sasabihin. Ibinabalik kung may nasabi. */
    private fun speakCustomGreeting(subject: String, name: String): Boolean {
        val lines = greetingLinesFor(subject)
        if (lines.isEmpty()) return false
        // Ang "Mga bati" ay para sa TTS ng phone. Dati, kapag may nakasulat dito, laging "nagagamit" ito
        // (return true) kahit OFF ang app TTS - kaya tahimik ang robot at hindi na umaabot sa DFPlayer tracks.
        // Ngayon: kapag OFF ang TTS at pwede ang DFPlayer (OFF din ang Gemini), HINDI gagamitin ang text -
        // ipapasa sa DFPlayer tracks. (OFF ang TTS pero ON ang Gemini = tahimik na mode, walang gagawin.)
        if (!appTtsEnabled) return !dfPlayerAllowed()
        speak(lines.random().replace("{name}", name))
        return true
    }

    // ======================= WALANG SINGIT NA BATI =======================
    // Ang bati ay HINDI papasok habang nagsasalita/nag-iisip si Rustech (Gemini, TTS, ElevenLabs, DFPlayer),
    // at hindi rin babati habang may usapan pa - kakausap mo lang sa kanya, hindi na kailangan ng "Kumusta!".
    @Volatile private var lastUserTalkTime = 0L
    private val greetQuietAfterTalkMs = 20_000L

    private fun robotBusyTalking(): Boolean =
        isSpeaking || elevenLabsBusy || geminiBusy || (tts?.isSpeaking == true) || dfSpeakingNow() ||
            queuedGeminiCandidates != null || pendingVisionCapture != null || pendingPhotoCapture ||
            afterSpeechQueue.isNotEmpty()

    private fun inConversation(): Boolean {
        val now = System.currentTimeMillis()
        return now - lastRobotReplyTime < greetQuietAfterTalkMs || now - lastUserTalkTime < greetQuietAfterTalkMs
    }

    private fun greetIfNeeded(name: String) {
        if (robotSleeping) return
        if (robotBusyTalking()) return   // may nagsasalita/nag-iisip - hintayin munang matapos (hindi inuubos ang cooldown)
        val now = System.currentTimeMillis()
        val alreadyGreetedRecently = name == lastGreetedName && now - lastGreetedTime < greetingCooldownMs
        if (alreadyGreetedRecently) return
        if (inConversation()) {          // nag-uusap pa kayo - ituring nang nabati, tahimik lang
            lastGreetedName = name
            lastGreetedTime = now
            return
        }

        lastGreetedName = name
        lastGreetedTime = now

        flashGreetingEyes(name)
        if (speakCustomGreeting(name, name)) return

        val tracks = greetingTracksFor(name)
        if (tracks.isNotEmpty() && dfPlayerAllowed()) {
            sendPlayTrack(tracks.random())
        } else if (geminiEnabled) {
            // Naka-mute ang DFPlayer habang naka-ON ang Gemini AI mode - subukang gawing
            // bago/iba-iba ang bati sa pamamagitan ni Gemini, may fallback pa rin kung mabigo.
            sayDynamicOrFallback(
                "May nakita kang kilalang kaibigan/kasama na si $name sa harap mo ngayon - batiin mo siya nang maikli at natural, parang kakakita mo lang talaga sa kanya.",
                tr("Kumusta, {0}!", name)
            )
        } else if (ttsReady) {
            // OFF ang Gemini pero naka-ON ang app TTS (o walang track): TTS lang ang bumabati, hindi DFPlayer
            speak(tr("Kumusta, {0}!", name))
        }
    }

    private fun greetUnknownIfNeeded() {
        if (robotSleeping) return
        if (robotBusyTalking()) return   // may nagsasalita/nag-iisip - hintayin munang matapos (hindi inuubos ang cooldown)
        val now = System.currentTimeMillis()
        if (now - lastUnknownGreetTime < greetingCooldownMs) return
        lastUnknownGreetTime = now
        if (inConversation()) return     // nag-uusap pa - tahimik lang

        flashGreetingEyes(greetUnknownKey)
        if (speakCustomGreeting(greetUnknownKey, "")) return

        val tracks = unknownGreetingTrackList()
        if (tracks.isNotEmpty() && dfPlayerAllowed()) {
            sendPlayTrack(tracks.random())
        } else if (geminiEnabled) {
            sayDynamicOrFallback(
                "May nakita kang BAGONG tao sa harap mo na hindi mo pa kilala - batiin mo siya nang friendly, maikli, at natural.",
                unknownGreetings.random()
            )
        } else if (ttsReady) {
            // Fallback sa TTS kung wala pang na-set na DFPlayer tracks (at OFF ang Gemini).
            speak(unknownGreetings.random())
        }
    }

    private fun greetPetIfNeeded(label: String) {
        if (robotSleeping) return
        if (robotBusyTalking()) return   // may nagsasalita/nag-iisip - hintayin munang matapos (hindi inuubos ang cooldown)
        val now = System.currentTimeMillis()
        if (now - lastPetGreetTime < petGreetingCooldownMs) return
        lastPetGreetTime = now
        if (inConversation()) return     // nag-uusap pa - tahimik lang

        flashGreetingEyes(label)
        if (speakCustomGreeting(label, label)) return

        // Pareho ng greetIfNeeded(name) sa tao: gamit ang parehong "greeting_tracks" store,
        // dahil "aso"/"pusa" mismo ang label - kaya kung nag-set ka ng tracks sa Greeting
        // Tracks dialog gamit "aso" o "pusa" bilang pangalan, gagana na agad ito dito.
        // (Naka-mute ang DFPlayer habang naka-ON ang Gemini AI mode - tuloy sa TTS fallback.)
        val tracks = greetingTracksFor(label)
        if (tracks.isNotEmpty() && dfPlayerAllowed()) {
            sendPlayTrack(tracks.random())
            return
        }

        val options = petGreetings[label]
        if (geminiEnabled && options != null) {
            sayDynamicOrFallback(
                "May nakita kang $label sa harap ng camera mo ngayon - magreact ka nang maikli at masaya, parang kakakita mo lang talaga.",
                options.random()
            )
            return
        }

        // Walang naka-set na DFPlayer track, at OFF ang Gemini - fallback sa TTS, gaya ng dati.
        if (!ttsReady) return
        if (options != null) speak(options.random())
    }

    // ---------- Vosk offline voice recognition ----------

    private fun setupVosk() {
        // Iwas dobleng setup (hal. dalawang tawag mula sa permission flow) - isa lang dapat ang mic service
        if (speechService != null || voskSetupRunning) return
        val modelDir = voskModelDir()
        if (modelDir.exists() && modelDir.list()?.isNotEmpty() == true) {
            loadVoskModel(modelDir.absolutePath)
        } else {
            downloadAndExtractVoskModel()
        }
    }

    private fun voskModelDir(): File = File(filesDir, voskModelDirName)

    private fun downloadAndExtractVoskModel() {
        if (voskSetupRunning) return
        voskSetupRunning = true
        Thread {
            val zipFile = File(cacheDir, "vosk_model.zip")
            val tmpRoot = File(filesDir, "vosk_tmp")
            try {
                runOnUi { statusText.text = tr("⬇️ Dina-download ang Filipino voice model (~320MB, isang beses lang ito)...") }

                val request = Request.Builder().url(voskModelUrl).build()
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw java.io.IOException("HTTP ${response.code}")
                    val body = response.body ?: throw java.io.IOException("Walang response body")

                    val totalBytes = body.contentLength()
                    var downloadedBytes = 0L
                    var lastUpdate = 0L

                    body.byteStream().use { input ->
                        FileOutputStream(zipFile).use { output ->
                            val buffer = ByteArray(8192)
                            var bytesRead: Int
                            while (input.read(buffer).also { bytesRead = it } != -1) {
                                if (shuttingDown) throw java.io.IOException("Isinara ang app")
                                output.write(buffer, 0, bytesRead)
                                downloadedBytes += bytesRead
                                val now = System.currentTimeMillis()
                                if (totalBytes > 0 && now - lastUpdate > 500) {
                                    lastUpdate = now
                                    val percent = (downloadedBytes * 100 / totalBytes).toInt()
                                    runOnUi { statusText.text = tr("⬇️ Dina-download ang voice model... {0}%", percent) }
                                }
                            }
                        }
                    }
                    // Putol ang download? (may Content-Length pero kulang ang natanggap)
                    if (totalBytes > 0 && downloadedBytes != totalBytes) {
                        throw java.io.IOException("Putol ang download ($downloadedBytes / $totalBytes bytes)")
                    }
                }

                runOnUi { statusText.text = tr("📦 Ina-extract ang voice model...") }

                // Mag-extract muna sa TEMP folder at i-rename lang sa final na pangalan kapag KUMPLETO na.
                // Dati: kapag napatay ang app sa gitna ng extract, naiiwan ang kalahating model folder na
                // itinuturing pa ring valid ("exists at hindi walang laman") at hindi na nagre-redownload.
                tmpRoot.deleteRecursively()
                tmpRoot.mkdirs()
                extractZip(zipFile, tmpRoot)

                val extracted = File(tmpRoot, voskModelDirName)
                if (!extracted.isDirectory || extracted.list().isNullOrEmpty()) {
                    throw java.io.IOException("Walang laman ang na-extract na model")
                }
                val finalDir = voskModelDir()
                finalDir.deleteRecursively()
                if (!extracted.renameTo(finalDir)) throw java.io.IOException("Hindi mailipat ang model folder")
                tmpRoot.deleteRecursively()
                zipFile.delete()

                voskSetupRunning = false
                if (!shuttingDown) loadVoskModel(finalDir.absolutePath)
            } catch (e: Exception) {
                e.printStackTrace()
                zipFile.delete()
                tmpRoot.deleteRecursively()
                voskSetupRunning = false
                runOnUi { statusText.text = tr("❌ Hindi na-download ang voice model: {0}", e.message) }
            }
        }.start()
    }

    private fun extractZip(zipFile: File, targetDir: File) {
        // Zip Slip guard: walang entry na puwedeng lumabas sa targetDir (hal. "../../file")
        val canonicalTarget = targetDir.canonicalPath + File.separator
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            var entry = zis.nextEntry
            val buffer = ByteArray(8192)
            while (entry != null) {
                val outFile = File(targetDir, entry.name)
                if (!outFile.canonicalPath.startsWith(canonicalTarget)) {
                    throw SecurityException("Delikadong zip entry: ${entry.name}")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        var len: Int
                        while (zis.read(buffer).also { len = it } > 0) {
                            fos.write(buffer, 0, len)
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun loadVoskModel(modelPath: String) {
        if (voskSetupRunning) return
        voskSetupRunning = true
        Thread {
            try {
                val model = Model(modelPath)
                if (shuttingDown) {
                    model.close()
                    voskSetupRunning = false
                    return@Thread
                }
                voskModel = model
                // Marka: minsan nang nag-load nang maayos ang model na ito (kaya hindi ito buburahin
                // kapag may ibang dahilan ng pagkabigo sa hinaharap, hal. kulang sa memory)
                try { File(modelPath, ".loaded_ok").writeText("ok") } catch (_: Exception) {}
                voskSetupRunning = false
                runOnUi {
                    if (shuttingDown) return@runOnUi
                    if (micEngineAndroid || cloudModeOn) { releaseVosk(); return@runOnUi }   // lumipat na sa ibang engine
                    voskReady = true
                    statusText.text = tr("🎤 Handa na makinig (offline)")
                    startVoskListening()
                }
            } catch (e: Throwable) {
                e.printStackTrace()
                voskSetupRunning = false
                val neverLoaded = !File(modelPath, ".loaded_ok").exists()
                if (e is Exception && neverLoaded && !voskRedownloadTried && !shuttingDown) {
                    // Hindi pa kailanman nag-load ang model na ito = malamang kalahating extract mula sa
                    // lumang bersyon. Burahin at mag-download ulit (isang beses lang bawat takbo ng app).
                    voskRedownloadTried = true
                    File(modelPath).deleteRecursively()
                    runOnUi { downloadAndExtractVoskModel() }
                } else {
                    runOnUi { statusText.text = tr("❌ Hindi na-load ang voice model: {0}", e.message) }
                }
            }
        }.start()
    }

    /** Ligtas na pagsasara ng mic service, recognizer at model (native memory ang mga ito). */
    private fun releaseVosk() {
        val service = speechService
        val recognizer = voskRecognizer
        val model = voskModel
        speechService = null
        voskRecognizer = null
        voskModel = null
        voskReady = false
        try { service?.stop() } catch (_: Throwable) {}
        try { service?.shutdown() } catch (_: Throwable) {}
        try { recognizer?.close() } catch (_: Throwable) {}   // bago ang model
        try { model?.close() } catch (_: Throwable) {}
    }

    // Pag may mic error (ginamit ng ibang app, tawag, atbp.), subukan ulit na may unti-unting tagal
    private val voskRestartRunnable = Runnable { restartVoskListening() }

    private fun scheduleVoskRestart(reason: String) {
        if (shuttingDown || voskModel == null) return
        if (voskRestartAttempts >= 5) {
            statusText.text = tr("❌ Hindi na bumalik ang mic. I-restart ang app.")
            return
        }
        voskRestartAttempts++
        addVoiceLogEntry("Mic", "restart #$voskRestartAttempts ($reason)")
        ttsHandler.removeCallbacks(voskRestartRunnable)
        ttsHandler.postDelayed(voskRestartRunnable, 1000L * voskRestartAttempts)
    }

    private fun restartVoskListening() {
        if (shuttingDown) return
        val oldService = speechService
        val oldRecognizer = voskRecognizer
        speechService = null
        voskRecognizer = null
        try { oldService?.stop() } catch (_: Throwable) {}
        try { oldService?.shutdown() } catch (_: Throwable) {}
        try { oldRecognizer?.close() } catch (_: Throwable) {}
        startVoskListening()
    }

    private val voskMaxAlternatives = 3

    // Alexa-style na pandinig para sa Vosk (tingnan ang AlexaMic.kt): auto-gain, noise gate, high-pass filter
    private var alexaMic: Boolean
        get() = prefs.getBoolean("alexa_mic", true)
        set(value) { prefs.edit().putBoolean("alexa_mic", value).apply() }
    private var alexaMaxGain: Int
        get() = prefs.getInt("alexa_max_gain", 15)
        set(value) { prefs.edit().putInt("alexa_max_gain", value.coerceIn(1, 30)).apply() }
    private var alexaGate: Boolean
        get() = prefs.getBoolean("alexa_gate", true)
        set(value) { prefs.edit().putBoolean("alexa_gate", value).apply() }

    private fun startVoskListening() {
        if (shuttingDown) return
        if (speechService != null) return   // iwas dalawang mic service nang sabay
        val model = voskModel ?: return
        try {
            val recognizer = Recognizer(model, 16000.0f)
            recognizer.setWords(true)
            recognizer.setMaxAlternatives(voskMaxAlternatives)
            val service = AlexaMic(
                recognizer, 16000,
                maxGain = alexaMaxGain.toFloat(),
                gateEnabled = alexaGate,
                bypass = !alexaMic
            )
            voskRecognizer = recognizer
            speechService = service
            service.startListening(voskListener)
            // Kung nagsasalita pa ang robot habang nagre-restart ang mic, manatiling naka-pause
            if (isSpeaking) service.setPause(true)
        } catch (e: Exception) {
            e.printStackTrace()
            statusText.text = "❌ Mic error: ${e.message}"
            scheduleVoskRestart("start failed")
        }
    }

    private val voskListener = object : VoskListener {
        override fun onPartialResult(hypothesis: String?) {
            val partial = try { JSONObject(hypothesis ?: "").optString("partial", "").trim() } catch (e: Exception) { "" }
            runOnUi {
                if (wakeEnabled || robotSleeping) onPartialWakeCandidate(partial)   // maagang wake response
                if (partial.isNotEmpty()) onAmbientSpeechHeard(partial, "vosk")   // may nagsasalita pero walang nakikitang tao? hanapin
                if (partial.isEmpty()) {
                    cancelFastCmd()
                    return@runOnUi
                }
                if (!hasStopWord(listOf(partial))) {
                    onPartialFastCommand(listOf(partial))   // eksaktong utos? gawin na agad kapag stable na
                    return@runOnUi
                }
                // "hinto" - agad, hindi na hinihintay ang katapusan ng pangungusap (parang sa Android recognizer)
                cancelFastCmd()
                val now = System.currentTimeMillis()
                if (now - lastPartialStopTime < 3000L) return@runOnUi
                lastPartialStopTime = now
                handleVoiceCommand(listOf(partial))
            }
        }

        override fun onResult(hypothesis: String?) {
            runOnUi { resetPartialWake(); cancelFastCmd() }   // dumating na ang final - hindi na kailangan ang maagang wake timer
            val json = try { JSONObject(hypothesis ?: "") } catch (e: Exception) { null } ?: return

            val alternativesArray = json.optJSONArray("alternatives")
            val candidates: List<Pair<String, Float>> = if (alternativesArray != null && alternativesArray.length() > 0) {
                (0 until alternativesArray.length()).mapNotNull { i ->
                    val alt = alternativesArray.optJSONObject(i) ?: return@mapNotNull null
                    val altText = alt.optString("text", "").trim()
                    if (altText.isEmpty()) null else altText to averageConfidence(alt)
                }
            } else {
                val text = json.optString("text", "").trim()
                if (text.isEmpty()) emptyList() else listOf(text to averageConfidence(json))
            }

            if (candidates.isEmpty()) return

            voskRestartAttempts = 0   // may narinig = gumagana ang mic

            // Nagawa na ba ng partial result (hinto / mabilis na utos) ang utos na ito? Huwag nang ulitin.
            val nowMs = System.currentTimeMillis()
            val stopAlreadyHandled = hasStopWord(candidates.map { it.first }) && nowMs - lastPartialStopTime < 3000L
            val firedText = fastCmdFiredText
            val alreadyFast = firedText != null && nowMs - fastCmdFiredAt < 4000L &&
                candidates.any { it.first.startsWith(firedText) || firedText.startsWith(it.first) }
            if (alreadyFast) fastCmdFiredText = null

            // Level ng mic sa Voice Log (gain / ingay / peak) - para makita kung sapat ang lakas ng boses
            speechService?.let { addVoiceLogEntry("Mic", it.takeStats()) }
            if (stopAlreadyHandled || alreadyFast) return

            handleRecognizedCandidates(candidates)
        }

        override fun onFinalResult(hypothesis: String?) {}

        override fun onError(exception: Exception?) {
            exception?.printStackTrace()
            // Dati: print lang, pero "Handa na makinig" pa rin ang status kahit patay na ang mic.
            val reason = exception?.message ?: "mic error"
            runOnUi { scheduleVoskRestart(reason) }
        }

        override fun onTimeout() {}
    }

    // ======================= VOICE ENGINE: Vosk (offline) o Android SpeechRecognizer (Google) =======================
    // Dalawa ang pagpipilian sa Menu -> Voice Engine. Parehong dumadaan sa handleRecognizedCandidates()
    // (confidence gate -> STOP -> wake word -> utos), kaya pareho ang takbo ng robot kahit alin ang gamitin.
    //  - Vosk: offline, Filipino model sa loob ng app (dati pa).
    //  - Android: built-in na SpeechRecognizer ng phone (Google). Mas tumpak sa Taglish at walang malaking model,
    //    pero karaniwang kailangan ng internet. Isang pangungusap lang ang kaya ng bawat "session", kaya inuulit
    //    ito nang tuloy-tuloy (restart loop) para laging nakikinig.
    private var micEngineAndroidPref: Boolean
        get() = prefs.getBoolean("mic_engine_android", false)
        set(value) { prefs.edit().putBoolean("mic_engine_android", value).apply() }

    // Cloud Whisper (Groq): pinakamalapit sa Alexa. Kapag naka-ON at may API key, ito ang engine at hindi ginagamit ang
    // Android recognizer o Vosk (nananatili ang napili mong engine para pagbalik kapag in-OFF ang cloud).
    private var cloudAsrEnabled: Boolean
        get() = prefs.getBoolean("cloud_asr", false)
        set(value) { prefs.edit().putBoolean("cloud_asr", value).apply() }
    private var groqApiKey: String
        get() = prefs.getString("groq_api_key", "") ?: ""
        set(value) { prefs.edit().putString("groq_api_key", value.trim()).apply() }
    private var groqAccurate: Boolean
        get() = prefs.getBoolean("groq_accurate", true)
        set(value) { prefs.edit().putBoolean("groq_accurate", value).apply() }
    private val cloudModeOn: Boolean get() = cloudAsrEnabled && groqApiKey.isNotBlank()
    private val micEngineAndroid: Boolean get() = micEngineAndroidPref && !cloudModeOn

    // Ang Android recognizer ay may "beep" tuwing nagsisimula/natatapos ang pakikinig (ilang segundo bawat isa).
    // Kapag ON, pansamantalang imu-mute ang notification/system stream HABANG nakikinig lang, at ibabalik pagkatapos.
    private var androidMuteBeep: Boolean
        get() = prefs.getBoolean("android_mic_mute_beep", true)
        set(value) { prefs.edit().putBoolean("android_mic_mute_beep", value).apply() }

    private var androidRecognizer: SpeechRecognizer? = null
    private var androidListening = false
    private var androidMicPaused = false
    private var androidErrorStreak = 0
    private var androidBeepMuted = false
    private var lastPartialStopTime = 0L
    private val androidMicHandler = Handler(android.os.Looper.getMainLooper())
    private val androidRestartRunnable = Runnable { startAndroidListening() }
    private var androidLastStartAt = 0L     // huling beses na nagsimulang makinig
    private var androidLastActiveAt = 0L    // huling beses na buhay/aktibo ang mic (para sa watchdog)
    private val ERROR_SERVER_DISCONNECTED_CODE = 11   // SpeechRecognizer.ERROR_SERVER_DISCONNECTED (Android 12+)

    /**
     * Watchdog: kung hindi nakikinig ang Android mic nang >30s (at hindi naman naka-pause), o nakabitin sa
     * "nakikinig" nang >60s na walang resulta/error, gumawa ng BAGONG recognizer at ulitin. Safety net para hindi
     * na kailangang i-restart ang app kapag namatay ang recognizer service.
     */
    private val androidWatchdog = object : Runnable {
        override fun run() {
            if (shuttingDown || !micEngineAndroid) return
            val now = System.currentTimeMillis()
            if (!androidMicPaused) {
                val deadIdle = !androidListening && now - androidLastActiveAt > 30_000L
                val hung = androidListening && now - androidLastStartAt > 60_000L
                if (deadIdle || hung) {
                    addVoiceLogEntry("Mic", "watchdog: ${if (hung) "nakabitin" else "hindi nakikinig"} ang Android recognizer - bagong recognizer")
                    androidMicHandler.removeCallbacks(androidRestartRunnable)
                    destroyAndroidRecognizer()
                    androidLastActiveAt = now
                    startAndroidListening()
                }
            } else {
                androidLastActiveAt = now
            }
            androidMicHandler.postDelayed(this, 10_000L)
        }
    }

    /** Isang daanan ng lahat ng engine: confidence gate -> STOP -> wake word -> handleVoiceCommand. */
    private fun handleRecognizedCandidates(candidates: List<Pair<String, Float>>) {
        if (candidates.isEmpty()) return
        val topText = candidates.first().first
        val topConfidence = candidates.first().second
        // Ang STOP ay HINDI dumadaan sa confidence gate: mahina o maingay na "hinto" ay dapat pa ring
        // tumigil ang robot (ang maling stop ay harmless; ang hindi-narinig na stop ay hindi).
        val stopHeard = hasStopWord(candidates.map { it.first })
        // Ang wake word ay madalas mahina o mali ang dinig (brand name na wala sa vocabulary ng Vosk),
        // kaya mas mababang bar - pero kapag natutulog lang ang robot. Kapag gising na, normal na threshold.
        lastVoiceActivityTime = System.currentTimeMillis()
        val wakeHeard = (wakeEnabled || robotSleeping) && (robotSleeping || System.currentTimeMillis() >= awakeUntil) &&
            candidates.any { stripWakeWord(it.first) != null }
        val threshold = if (wakeHeard) micConfidenceThreshold * 0.6f else micConfidenceThreshold
        if (!stopHeard && topConfidence < threshold) {
            runOnUi {
                addVoiceLogEntry(topText, "na-ignore (mababa ang confidence: ${(topConfidence * 100).toInt()}%)")
            }
            return
        }

        val candidateTexts = candidates.map { it.first }
        runOnUi {
            statusText.text = tr("[MIC] Narinig: {0}", topText)
            handleVoiceCommand(candidateTexts)
        }
    }

    /** Pause/resume ng mic ng KASALUKUYANG engine (habang nagsasalita ang robot, o nasa background ang app). */
    private fun setMicPaused(paused: Boolean) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            runOnUi { setMicPaused(paused) }
            return
        }
        speechService?.setPause(paused)
        androidMicPaused = paused
        androidLastActiveAt = System.currentTimeMillis()
        if (micEngineAndroid) {
            if (paused) stopAndroidListening() else startAndroidListening()
        }
    }

    /** Sinisimulan ang tamang engine at pinapatay ang isa pa. Ito ang tinatawag ng startup at ng toggle. */
    private fun startMicEngine() {
        if (shuttingDown) return
        prefetchElevenLabsPhrases()
        // Kung na-crash ang app habang naka-mute ang beep dati, ibalik muna ang tunog
        if (prefs.getBoolean("beep_muted_by_app", false) && !androidBeepMuted) {
            applyAndroidBeepMute(false, force = true)
        }
        stopCloudListening()   // palaging linisin muna ang cloud mic bago pumili ng engine
        if (cloudModeOn) {
            releaseAndroidRecognizer()
            releaseVosk()   // hindi kailangan ang Vosk model - palayain ang memory
            startCloudListening()
            return
        }
        if (micEngineAndroid) {
            releaseVosk()   // hindi kailangan ang Vosk model - palayain ang memory
            androidMicPaused = isSpeaking
            androidErrorStreak = 0
            androidLastActiveAt = System.currentTimeMillis()
            androidMicHandler.removeCallbacks(androidWatchdog)
            androidMicHandler.postDelayed(androidWatchdog, 10_000L)
            statusText.text = tr("🎤 Handa na makinig (Android)")
            addVoiceLogEntry("Mic", "engine: Android SpeechRecognizer (${androidSpeechLang()})")
            logAudioInputs()
            startAndroidListening()
        } else {
            releaseAndroidRecognizer()
            addVoiceLogEntry("Mic", "engine: Vosk (offline)")
            setupVosk()
        }
    }

    private fun androidSpeechLang(): String = if (appLanguage == "en") "en-US" else "fil-PH"

    /** Google ay nagbabalik ng may malalaking letra at bantas ("Rustech, abante.") - gawing kapareho ng Vosk. */
    private fun normalizeAndroidText(raw: String): String =
        raw.replace('’', '\'').lowercase()
            .filter { it.isLetterOrDigit() || it.isWhitespace() || it == '\'' || it == '-' }
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun createAndroidRecognizer(): SpeechRecognizer? {
        return try {
            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                // Sa Android 11+ kailangan ng <queries> para sa RecognitionService sa AndroidManifest.xml
                addVoiceLogEntry("Mic", "Android recognizer: walang nakitang speech service (kulang ba ang <queries> sa manifest, o walang Google app?)")
            }
            SpeechRecognizer.createSpeechRecognizer(this).also {
                it.setRecognitionListener(androidRecognitionListener)
                androidRecognizer = it
            }
        } catch (e: Throwable) {
            statusText.text = "❌ Android mic error: ${e.message}"
            null
        }
    }

    private fun startAndroidListening() {
        if (shuttingDown || !micEngineAndroid || androidMicPaused || androidListening) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        val rec = androidRecognizer ?: createAndroidRecognizer() ?: return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, androidSpeechLang())
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)   // para mabilis mahuli ang "hinto"
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, listenCompleteSilenceMs())
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, listenPossiblySilenceMs())
            if (preferOfflineAsr) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            // Android 13+: bigyan ng "hint" ang recognizer - ang wake word at ang mga trigger ng Mga Utos mo.
            // Mas madalas na tama ang "Rustech" at ang mga custom na utos kahit malayo/mahina ang boses.
            if (Build.VERSION.SDK_INT >= 33) {
                val bias = buildBiasingStrings()
                if (bias.isNotEmpty()) putStringArrayListExtra("android.speech.extra.BIASING_STRINGS", bias)
            }
        }
        androidPeakRms = -100f
        applyAndroidBeepMute(true)
        androidListening = true
        androidLastStartAt = System.currentTimeMillis()
        androidLastActiveAt = androidLastStartAt
        try {
            rec.startListening(intent)
        } catch (e: Throwable) {
            androidListening = false
            addVoiceLogEntry("Mic", "Android startListening failed: ${e.message}")
            scheduleAndroidRestart(1000L, recreate = true)
        }
    }

    private fun stopAndroidListening() {
        cancelEndpoint()
        androidMicHandler.removeCallbacks(androidRestartRunnable)
        androidListening = false
        try { androidRecognizer?.cancel() } catch (_: Throwable) {}
        applyAndroidBeepMute(false)
    }

    private fun scheduleAndroidRestart(delayMs: Long, recreate: Boolean = false) {
        if (shuttingDown || !micEngineAndroid) return
        androidMicHandler.removeCallbacks(androidRestartRunnable)
        if (recreate) destroyAndroidRecognizer()
        androidMicHandler.postDelayed(androidRestartRunnable, delayMs)
    }

    private fun destroyAndroidRecognizer() {
        cancelEndpoint()
        val r = androidRecognizer
        androidRecognizer = null
        androidListening = false
        try { r?.cancel() } catch (_: Throwable) {}
        try { r?.destroy() } catch (_: Throwable) {}
    }

    private fun releaseAndroidRecognizer() {
        androidMicHandler.removeCallbacksAndMessages(null)
        destroyAndroidRecognizer()
        applyAndroidBeepMute(false)
    }

    /** I-mute/ibalik ang notification + system stream (doon lumalabas ang beep ng recognizer). */
    private fun applyAndroidBeepMute(mute: Boolean, force: Boolean = false) {
        if (mute && !androidMuteBeep) return
        if (!force && mute == androidBeepMuted) return
        try {
            val am = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return
            val dir = if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
            am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, dir, 0)
            am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, dir, 0)
        } catch (_: Throwable) {
            // may phone na ayaw payagan (Do Not Disturb) - hindi kritikal, may beep lang
        }
        androidBeepMuted = mute
        prefs.edit().putBoolean("beep_muted_by_app", mute).apply()
    }

    // ======================= MABILIS NA RESPONSE / DIAGNOSTICS (Android recognizer) =======================
    private var androidPeakRms = -100f   // pinakamalakas na level ng boses sa kasalukuyang session (dB, galing sa recognizer)

    /** I-ON: kapag eksaktong trigger ng custom command ang naririnig sa partial result at hindi nagbago nang ~0.35s, gagawin na agad. */
    private var fastPartialCmd: Boolean
        get() = prefs.getBoolean("fast_partial_cmd", true)
        set(value) { prefs.edit().putBoolean("fast_partial_cmd", value).apply() }

    // ---- Bilis ng pakikinig (Android recognizer): 0 = Mabilis, 1 = Balanced, 2 = Matiyaga ----
    private var listenSpeed: Int
        get() = prefs.getInt("listen_speed", 1).coerceIn(0, 2)
        set(value) { prefs.edit().putInt("listen_speed", value.coerceIn(0, 2)).apply() }
    private var preferOfflineAsr: Boolean
        get() = prefs.getBoolean("prefer_offline_asr", false)
        set(value) { prefs.edit().putBoolean("prefer_offline_asr", value).apply() }
    private var showLivePartial: Boolean
        get() = prefs.getBoolean("live_partial", true)
        set(value) { prefs.edit().putBoolean("live_partial", value).apply() }
    // Mga hint sa recognizer kung gaano katagal ang katahimikan bago ituring na tapos ang pangungusap
    private fun listenCompleteSilenceMs(): Long = when (listenSpeed) { 0 -> 600L; 2 -> 1100L; else -> 750L }
    private fun listenPossiblySilenceMs(): Long = when (listenSpeed) { 0 -> 400L; 2 -> 800L; else -> 500L }
    // Sariling endpointing: kapag hindi na nagbabago ang partial text nang ganito katagal, tapusin na ang pakikinig
    private fun listenEndpointMs(): Long = when (listenSpeed) { 0 -> 380L; 2 -> 1000L; else -> 560L }

    private var fastCmdSeq = 0
    private var fastCmdPendingText: String? = null
    private var fastCmdFiredText: String? = null
    private var fastCmdFiredAt = 0L
    private val fastCmdStableMs = 350L

    private fun cancelFastCmd() {
        fastCmdPendingText = null
        fastCmdSeq++
    }

    /** Wake word + trigger ng Mga Utos -> hint para sa recognizer. */
    private fun buildBiasingStrings(): ArrayList<String> {
        val out = LinkedHashSet<String>()
        out.add("Rustech")
        try { out.addAll(wakeAliasSet()) } catch (_: Throwable) {}
        try {
            commandStore.all().forEach { c ->
                c.triggerVariants().forEach { v ->
                    val t = v.trim()
                    if (t.isNotEmpty() && t.length <= 60) out.add(t)
                }
            }
        } catch (_: Throwable) {}
        return ArrayList(out.take(100))
    }

    /** Ang buong sinabi (pagkatapos ng wake word, kung meron) ay EKSAKTONG isa sa mga trigger ng custom command? */
    private fun isFastCommandText(text: String): Boolean {
        val now = System.currentTimeMillis()
        val rest = stripWakeWord(text)
        val body = (rest ?: text).trim().lowercase()
        if (body.isEmpty()) return false
        // Kailangan ng wake word o bukas pa ang wake window (kapag naka-ON ang wake word sa settings)
        if (wakeEnabled && rest == null && now >= awakeUntil) return false
        val cmd = commandStore.findMatch(body) ?: return false
        return cmd.triggerVariants().any { it.trim().lowercase() == body }
    }

    /** Tinatawag sa bawat partial result: kung eksaktong utos at stable ng ~0.35s, gawin na agad (hindi na hihintayin ang final). */
    private fun onPartialFastCommand(texts: List<String>) {
        if (!fastPartialCmd || shuttingDown || isSpeaking || robotSleeping || gameModeActive) {
            cancelFastCmd()
            return
        }
        val text = texts.firstOrNull() ?: return
        val now = System.currentTimeMillis()
        if (text == fastCmdFiredText && now - fastCmdFiredAt < 4000L) return   // nagawa na - huwag ulitin
        if (text == fastCmdPendingText) return                                  // hindi nagbago - tuloy ang timer
        if (!isFastCommandText(text)) {
            cancelFastCmd()
            return
        }
        fastCmdPendingText = text
        val seq = ++fastCmdSeq
        earlyWakeHandler.postDelayed({
            if (seq != fastCmdSeq || shuttingDown || isSpeaking || robotSleeping || gameModeActive) return@postDelayed
            fastCmdPendingText = null
            fastCmdFiredText = text
            fastCmdFiredAt = System.currentTimeMillis()
            lastVoiceActivityTime = fastCmdFiredAt
            addVoiceLogEntry("Mic", "⚡ mabilis na utos (partial): \"$text\"")
            handleVoiceCommand(listOf(text))
        }, fastCmdStableMs)
    }

    /** Ilista sa Voice Log kung anong mic input ang available (para makita kung ang lavalier nga ang ginagamit). */
    private fun logAudioInputs() {
        try {
            val am = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return
            val names = am.getDevices(AudioManager.GET_DEVICES_INPUTS).map { d ->
                val kind = when (d.type) {
                    15 -> "built-in mic"
                    3, 4 -> "wired headset/mic"
                    11, 22 -> "USB audio"
                    7 -> "Bluetooth SCO (mababa ang quality)"
                    26 -> "Bluetooth LE"
                    else -> "type ${d.type}"
                }
                "$kind (${d.productName})"
            }
            addVoiceLogEntry("Mic", "mga input: " + names.joinToString(" | "))
        } catch (_: Throwable) {
            // hindi kritikal
        }
    }

    // ---- Maagang pagtatapos ng pangungusap (endpointing mula sa partial results) ----
    // Ang EXTRA_SPEECH_INPUT_* silence hints ay madalas HINDI sinusunod ng Google recognizer, kaya tayo na mismo ang
    // nagtatapos: kapag hindi na nagbabago ang partial text, tinatawag ang stopListening() para lumabas agad ang final.
    private val endpointHandler = Handler(android.os.Looper.getMainLooper())
    private var endpointPartial: String? = null
    private var endpointSeq = 0

    private fun cancelEndpoint() {
        endpointSeq++
        endpointPartial = null
        endpointHandler.removeCallbacksAndMessages(null)
    }

    private fun scheduleEndpointFromPartial(partial: String) {
        if (!micEngineAndroid || androidMicPaused || !androidListening) return
        if (partial == endpointPartial) return            // hindi nagbago - tuloy ang timer
        endpointPartial = partial
        val seq = ++endpointSeq
        endpointHandler.removeCallbacksAndMessages(null)
        val words = partial.trim().split(Regex("\\s+")).size
        var wait = listenEndpointMs()
        if (stripWakeWord(partial) == "") wait += 700L    // "Rustech" pa lang - hintayin ang utos na kasunod
        else if (words <= 1) wait += 200L
        endpointHandler.postDelayed({
            if (seq != endpointSeq || shuttingDown || !androidListening || androidMicPaused) return@postDelayed
            endpointPartial = null
            try { androidRecognizer?.stopListening() } catch (_: Throwable) {}
        }, wait)
    }

    /** Ipakita sa status ang naririnig habang nagsasalita (para alam mong nakikinig ang robot). */
    private fun showLivePartialText(partial: String) {
        if (!showLivePartial || isSpeaking || robotSleeping) return
        statusText.text = "🎤 $partial"
    }

    private val androidRecognitionListener = object : android.speech.RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) { if (rmsdB > androidPeakRms) androidPeakRms = rmsdB }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        // Ang "hinto" ay agad hinuhuli habang sinasabi pa lang (hindi na hinihintay ang katapusan ng pangungusap)
        override fun onPartialResults(partialResults: Bundle?) {
            val list = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            val texts = list.map { normalizeAndroidText(it) }.filter { it.isNotEmpty() }
            if (texts.isEmpty()) return
            showLivePartialText(texts.first())
            scheduleEndpointFromPartial(texts.first())   // tapusin agad kapag huminto ka na
            onPartialWakeCandidate(texts.first())   // maagang wake response (hindi na hintayin ang final)
            onAmbientSpeechHeard(texts.first(), "android")   // may nagsasalita pero walang nakikitang tao? hanapin
            if (!hasStopWord(texts)) {
                onPartialFastCommand(texts)         // eksaktong utos? gawin na agad kapag stable na
                return
            }
            cancelFastCmd()
            val now = System.currentTimeMillis()
            if (now - lastPartialStopTime < 3000L) return
            lastPartialStopTime = now
            runOnUi { handleVoiceCommand(texts) }
        }

        override fun onResults(results: Bundle?) {
            resetPartialWake()
            cancelEndpoint()
            cancelFastCmd()
            androidListening = false
            androidErrorStreak = 0
            val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            val scores = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
            // Maraming phone ang walang (o puro 0) na confidence - kapag ganon, ituring na pasado (1.0)
            val scoresUsable = scores != null && scores.size == list.size && scores.any { it > 0f }
            val pairs = list.mapIndexedNotNull { i, raw ->
                val t = normalizeAndroidText(raw)
                if (t.isEmpty()) null
                else t to (scores?.takeIf { scoresUsable }?.getOrNull(i)?.takeIf { it >= 0f } ?: 1f)
            }
            if (pairs.isNotEmpty()) {
                val stopAlreadyHandled = hasStopWord(pairs.map { it.first }) &&
                    System.currentTimeMillis() - lastPartialStopTime < 3000L
                // Nagawa na ng "mabilis na utos" (partial) ang utos na ito? Huwag nang ulitin sa final result.
                val firedText = fastCmdFiredText
                val alreadyFast = firedText != null && System.currentTimeMillis() - fastCmdFiredAt < 4000L &&
                    pairs.any { it.first.startsWith(firedText) || firedText.startsWith(it.first) }
                if (alreadyFast) fastCmdFiredText = null
                // Mahina ang boses na nakuha ng mic? Sabihin sa log para malaman kung kailangang itaas ang gain.
                if (androidPeakRms > -50f && androidPeakRms < 3f) {
                    addVoiceLogEntry("Mic", "mahina ang boses (peak ${"%.1f".format(androidPeakRms)} dB) - itaas ang gain/volume ng lavalier receiver o ilapit ang mic")
                }
                if (!stopAlreadyHandled && !alreadyFast) handleRecognizedCandidates(pairs)
            }
            // Kung nagsalita ang robot habang pinoproseso (naka-pause na), ang resume na ang magsisimula ulit
            if (!androidMicPaused) scheduleAndroidRestart(30L)
        }

        override fun onError(error: Int) {
            resetPartialWake()
            cancelEndpoint()
            cancelFastCmd()
            androidListening = false
            if (shuttingDown || !micEngineAndroid) return
            // Error 11 (ERROR_SERVER_DISCONNECTED): namatay ang koneksyon ng recognizer sa speech service. PATAY NA ang
            // recognizer object na ito - kahit ilang beses i-startListening, 11 ulit ang lalabas at hindi na babalik
            // hangga't hindi ginagawa ng BAGO. Dati ay ginagamit pa rin ang luma (at lumalampas pa sa pause check).
            // Kaya: sirain at gumawa ng bago, kahit naka-pause (ang resume ang magsisimula gamit ang bago).
            if (error == ERROR_SERVER_DISCONNECTED_CODE) {
                androidErrorStreak++
                addVoiceLogEntry("Mic", "Android recognizer error 11 (server disconnected) #$androidErrorStreak - gagawa ng bagong recognizer")
                destroyAndroidRecognizer()
                if (!androidMicPaused) scheduleAndroidRestart(minOf(500L * androidErrorStreak, 5000L))
                return
            }
            if (androidMicPaused) return
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    // Normal lang ito kapag tahimik - ulit lang
                    androidErrorStreak = 0
                    scheduleAndroidRestart(80L)
                }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    statusText.text = tr("❌ Walang mic permission ang Android recognizer")
                }
                12, 13 -> if (preferOfflineAsr) {
                    // Walang offline language pack - ibalik sa online (hindi na kailangang gawin mo pa)
                    preferOfflineAsr = false
                    addVoiceLogEntry("Mic", "walang offline language pack ($error) - ibinalik sa online recognizer")
                    scheduleAndroidRestart(300L, recreate = true)
                } else {   // ERROR_LANGUAGE_NOT_SUPPORTED / ERROR_LANGUAGE_UNAVAILABLE (Android 12+)
                    statusText.text = tr("❌ Hindi suportado ng Android recognizer ang wika ({0}). Subukan ang Vosk sa Menu.", androidSpeechLang())
                    addVoiceLogEntry("Mic", "Android recognizer language error $error")
                }
                else -> {
                    androidErrorStreak++
                    addVoiceLogEntry("Mic", "Android recognizer error $error (#$androidErrorStreak)")
                    if (androidErrorStreak >= 8) {
                        statusText.text = tr("⚠️ Hindi makarinig ang Android recognizer (walang internet?). Subukan ang Vosk (offline) sa Menu > Voice Engine.")
                    }
                    val wait = if (androidErrorStreak >= 8) 10_000L else minOf(androidErrorStreak * 1000L, 5000L)
                    // Bagong recognizer sa lahat ng di-inaasahang error (CLIENT, BUSY, TOO_MANY_REQUESTS, atbp.) - mas
                    // ligtas kaysa ipilit ang lumang object na baka sira na.
                    scheduleAndroidRestart(wait, recreate = true)
                }
            }
        }
    }

    // ======================= CLOUD WHISPER (Groq) - "Alexa-style" na pakikinig =======================
    // AlexaMic: auto-gain + noise gate + VAD -> kumpletong pangungusap -> Whisper (Groq) -> handleRecognizedCandidates().
    @Volatile private var cloudMicActive = false
    private var cloudAsr: CloudAsr? = null
    private var cloudRestartAttempts = 0

    /** Hint para sa Whisper: pangalan ng robot at mga trigger ng Mga Utos (mas tama ang "Rustech" at mga custom na utos). */
    private fun buildWhisperPrompt(): String {
        val sb = StringBuilder("Rustech robot. Mga utos: ")
        try {
            val seen = LinkedHashSet<String>()
            commandStore.all().forEach { c -> c.triggerVariants().forEach { v -> val t = v.trim(); if (t.isNotEmpty() && t.length <= 40) seen.add(t) } }
            sb.append(seen.take(40).joinToString(", "))
        } catch (_: Throwable) {}
        return sb.toString().take(350)
    }

    private val cloudListener = object : VoskListener {
        override fun onPartialResult(hypothesis: String?) {}
        override fun onResult(hypothesis: String?) {}
        override fun onFinalResult(hypothesis: String?) {}
        override fun onError(exception: Exception?) {
            val reason = exception?.message ?: "mic error"
            runOnUi { scheduleCloudRestart(reason) }
        }
        override fun onTimeout() {}
    }

    private fun scheduleCloudRestart(reason: String) {
        if (shuttingDown || !cloudModeOn) return
        if (cloudRestartAttempts >= 5) {
            statusText.text = tr("❌ Hindi na bumalik ang mic. I-restart ang app.")
            return
        }
        cloudRestartAttempts++
        addVoiceLogEntry("Mic", "restart #$cloudRestartAttempts ($reason)")
        androidMicHandler.postDelayed({
            if (shuttingDown || !cloudModeOn) return@postDelayed
            stopCloudListening()
            startCloudListening()
        }, 1000L * cloudRestartAttempts)
    }

    private fun startCloudListening() {
        if (shuttingDown || speechService != null) return
        val asr = CloudAsr(
            client = httpClient,
            apiKey = { groqApiKey },
            model = { if (groqAccurate) "whisper-large-v3" else "whisper-large-v3-turbo" },
            language = { if (appLanguage == "en") "en" else "tl" },
            prompt = { buildWhisperPrompt() },
            onText = { raw, ms -> runOnUi { onCloudText(raw, ms) } },
            onInfo = { msg -> runOnUi { addVoiceLogEntry("Mic", msg); statusText.text = msg } }
        )
        cloudAsr = asr
        val mic = AlexaMic(
            recognizer = null,
            sampleRate = 16000,
            maxGain = alexaMaxGain.toFloat(),
            gateEnabled = true,
            bypass = false,
            onUtterance = { pcm -> asr.submit(pcm, 16000) },
            onSpeechStart = { if (!isSpeaking && !shuttingDown) statusText.text = tr("🎤 Nakikinig...") },
            hangoverFrames = 26      // ~0.5 s na katahimikan = tapos na ang pangungusap
        )
        speechService = mic
        cloudMicActive = true
        mic.startListening(cloudListener)
        if (isSpeaking) mic.setPause(true)
        statusText.text = tr("☁️ Handa na makinig (Whisper)")
        addVoiceLogEntry("Mic", "engine: Cloud Whisper (${if (groqAccurate) "large-v3" else "large-v3-turbo"}, ${if (appLanguage == "en") "en" else "tl"})")
        logAudioInputs()
    }

    private fun stopCloudListening() {
        if (!cloudMicActive && cloudAsr == null) return
        val mic = speechService
        speechService = null
        cloudMicActive = false
        try { mic?.stop() } catch (_: Throwable) {}
        try { mic?.shutdown() } catch (_: Throwable) {}
        try { cloudAsr?.shutdown() } catch (_: Throwable) {}
        cloudAsr = null
    }

    private fun onCloudText(raw: String, latencyMs: Long) {
        if (shuttingDown) return
        val text = normalizeAndroidText(raw)
        if (text.isBlank()) {
            if (!isSpeaking && cloudMicActive) statusText.text = tr("☁️ Handa na makinig (Whisper)")
            return
        }
        cloudRestartAttempts = 0
        speechService?.let { addVoiceLogEntry("Mic", it.takeStats()) }
        addVoiceLogEntry("Mic", "☁ ${latencyMs}ms: \"$text\"")
        handleRecognizedCandidates(listOf(text to 1.0f))
    }

    private fun switchMicEngine() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            statusText.text = tr("Kailangan muna ang mic permission")
            return
        }
        startMicEngine()
    }

    private fun showMicEngineDialog() {
        val kit = settingsKit
        val page = kit.page()

        val speedLabels = listOf(tr("Mabilis"), tr("Balanced"), tr("Matiyaga"))
        val engineName = if (cloudModeOn) "☁️ Whisper" else if (micEngineAndroid) "🌐 Android" else "📴 Vosk"
        kit.add(
            page,
            kit.hero(
                "🎙️", "Voice Engine", tr("Paano nakikinig si Rustech"),
                listOf(
                    kit.chip(engineName, true),
                    kit.chip("⚡ " + speedLabels[listenSpeed.coerceIn(0, 2)], micEngineAndroid),
                    kit.chip(if (wakeEnabled) "🔔 Wake: ON" else "🔕 Wake: OFF", wakeEnabled)
                )
            ),
            0
        )

        // ---------- 1) Bilis ng pakikinig ----------
        val secSpeed = kit.section("⚡", tr("Bilis ng pakikinig"), tr("Gaano kabilis sumagot pagkatapos kang magsalita"))
        val speedSeg = kit.segmented(speedLabels, listenSpeed.coerceIn(0, 2))
        kit.add(secSpeed.body, speedSeg.view, 6)
        kit.add(
            secSpeed.body,
            kit.note(
                tr("Mabilis = sasagot agad kapag saglit kang huminto (halos 0.4 segundo), pero baka maputol kung mabagal kang magsalita. Matiyaga = hinihintay ang buong pangungusap. Gumagana sa Android recognizer."),
                SettingsKit.INFO
            ),
            8
        )
        val fastRow = kit.switchRow(
            tr("⚡ Mabilis na utos"),
            tr("Kapag eksaktong trigger ng Mga Utos ang sinabi mo (hal. \"abante\"), gagawin na agad kahit hindi pa tapos ang recognizer."),
            fastPartialCmd
        )
        val liveRow = kit.switchRow(
            tr("📝 Ipakita ang naririnig (live)"),
            tr("Lalabas sa status ang naririnig habang nagsasalita ka, para alam mong nakikinig ang robot."),
            showLivePartial
        )
        kit.add(secSpeed.body, fastRow.view, 8)
        kit.add(secSpeed.body, liveRow.view, 0)
        kit.add(page, secSpeed.card, 12)

        // ---------- 2) Android recognizer ----------
        val secAndroid = kit.section("🌐", tr("Android recognizer (Google)"), tr("Built-in na speech recognizer ng phone"))
        val engineRow = kit.switchRow(
            tr("Gamitin ang Android Speech Recognizer"),
            tr("OFF = Vosk (offline, Filipino model sa loob ng app). ON = built-in ng phone: karaniwang mas tumpak sa Taglish at hindi na kailangan ng malaking model."),
            micEngineAndroidPref
        )
        val offlineRow = kit.switchRow(
            tr("📴 Mas gusto ang offline"),
            tr("Kung naka-download ang language pack sa Google app, walang internet at mas maliit ang delay. Kung wala, kusang babalik sa online."),
            preferOfflineAsr
        )
        val beepRow = kit.switchRow(
            tr("🔇 I-mute ang beep ng Android mic"),
            tr("Pansamantalang imu-mute ang notification/system sounds HABANG nakikinig lang ang mic. Kung may phone na ayaw payagan nito, i-OFF."),
            androidMuteBeep
        )
        kit.add(secAndroid.body, engineRow.view, 6)
        kit.add(secAndroid.body, offlineRow.view, 0)
        kit.add(secAndroid.body, beepRow.view, 0)
        kit.add(page, secAndroid.card, 12)

        // ---------- 3) Cloud Whisper ----------
        val secCloud = kit.section("☁️", "Cloud Whisper (Groq)", tr("Pinakamalapit sa Alexa"), 0x335B8CFF)
        val cloudRow = kit.switchRow(
            tr("Gamitin ang Cloud Whisper"),
            tr("Dadaan ang boses sa auto-gain/noise gate ng app, tapos sa Whisper (Groq): mas tumpak sa Taglish at malayuang boses. Kapag ON, ito ang gagamitin kapalit ng Android/Vosk."),
            cloudAsrEnabled
        )
        val groqField = kit.field(
            "Groq API key", "gsk_...", groqApiKey, secret = true,
            helper = tr("Libre sa console.groq.com (walang credit card): 20 request/minuto at 2,000/araw.")
        )
        val accurateRow = kit.switchRow(
            tr("🎯 Mas tumpak (whisper-large-v3)"),
            tr("OFF = turbo, mas mabilis."),
            groqAccurate
        )
        kit.add(secCloud.body, cloudRow.view, 6)
        kit.add(secCloud.body, groqField.view, 8)
        kit.add(secCloud.body, accurateRow.view, 6)
        kit.add(page, secCloud.card, 12)

        // ---------- 4) Alexa-style (Vosk) ----------
        val secAlexa = kit.section("🎚️", tr("Alexa-style na pandinig (Vosk)"), tr("Auto-gain at noise gate"), 0x33FFB84D)
        val alexaRow = kit.switchRow(
            tr("Alexa-style na pandinig"),
            tr("Kusang pinapalakas ang mahinang boses, tinatanggal ang ugong, at tahimik ang pinapasok sa Vosk kapag walang nagsasalita."),
            alexaMic
        )
        val gainSlider = kit.slider(tr("Max boost"), tr("Gaano kalakas ang pinakamataas na dagdag sa mahinang boses (default 15)."), 1, 30, alexaMaxGain, "×")
        val gateRow = kit.switchRow(tr("🔕 Noise gate"), tr("Tahimik kapag walang nagsasalita."), alexaGate)
        kit.add(secAlexa.body, alexaRow.view, 6)
        kit.add(secAlexa.body, gainSlider.view, 4)
        kit.add(secAlexa.body, gateRow.view, 2)
        kit.add(page, secAlexa.card, 12)

        ModernDialog()
            .setView(kit.scroll(page))
            .setPositiveButton(tr("I-save")) { _, _ ->
                val newGroqKey = groqField.text.trim()
                val cloudChanged = cloudRow.isChecked != cloudAsrEnabled || newGroqKey != groqApiKey ||
                    accurateRow.isChecked != groqAccurate
                val engineChanged = engineRow.isChecked != micEngineAndroidPref || cloudChanged
                cloudAsrEnabled = cloudRow.isChecked
                groqApiKey = newGroqKey
                groqAccurate = accurateRow.isChecked
                androidMuteBeep = beepRow.isChecked
                fastPartialCmd = fastRow.isChecked
                showLivePartial = liveRow.isChecked
                listenSpeed = speedSeg.selected
                preferOfflineAsr = offlineRow.isChecked
                val newGain = gainSlider.value.coerceIn(1, 30)
                val alexaChanged = alexaRow.isChecked != alexaMic || gateRow.isChecked != alexaGate || newGain != alexaMaxGain
                alexaMic = alexaRow.isChecked
                alexaGate = gateRow.isChecked
                alexaMaxGain = newGain
                if (!androidMuteBeep) applyAndroidBeepMute(false)
                micEngineAndroidPref = engineRow.isChecked
                if (cloudRow.isChecked && newGroqKey.isBlank()) {
                    Toast.makeText(this, tr("Walang Groq API key - hindi pa magagamit ang Cloud Whisper"), Toast.LENGTH_LONG).show()
                }
                if (engineChanged || (alexaChanged && cloudModeOn)) {
                    switchMicEngine()
                } else if (alexaChanged && !micEngineAndroid && speechService != null) {
                    restartVoskListening()   // ilapat agad ang bagong Alexa-style settings
                    statusText.text = tr("Na-save ang Voice Engine settings")
                } else {
                    statusText.text = tr("Na-save ang Voice Engine settings")
                }
            }
            .setNegativeButton("Cancel", null)
            .showImmersive()
        kit.staggerIn(page)
    }

    private fun averageConfidence(json: JSONObject?): Float {
        val resultArray = json?.optJSONArray("result") ?: return 1f
        if (resultArray.length() == 0) return 1f
        var sum = 0.0
        for (i in 0 until resultArray.length()) {
            sum += resultArray.getJSONObject(i).optDouble("conf", 1.0)
        }
        return (sum / resultArray.length()).toFloat()
    }

    // Malawak ang match ng STOP (mas ligtas ang false-positive kaysa sa hindi-narinig). Kasama na ang
    // "huminto"/"tumigil" na hindi sakop ng "hinto"/"tigil" na substring.
    private val stopStems = listOf("hinto", "huminto", "tigil", "tumigil", "stop")

    private fun hasStopWord(candidates: List<String>): Boolean =
        candidates.any { c -> stopStems.any { c.contains(it) } }

    /** UNA ang pagpapadala ng FORCE_STOP bago ang anumang mata/boses - para hindi maantala kung may mag-exception. */
    private fun doVoiceStop(heard: List<String> = emptyList()): String {
        // May custom track ba para sa stop (Mga Utos: "tigil || stop" + "dfplayer play 104,105")? Ipapadala kasabay ng
        // FORCE_STOP: ang firmware (main.cpp, handleCommand FORCE_STOP) ang tutugtog nito KAPALIT ng default na track 10.
        val stopTrack = findStopCustomTrack(heard)
        sendCommandToEsp32(if (stopTrack > 0) "FORCE_STOP&track=$stopTrack" else "FORCE_STOP")
        if (stopTrack > 0) markDfSpeaking(stopTrack)
        cancelPersonSearch()
        queuedGeminiCandidates = null
        clearAfterSpeech()   // huwag nang ituloy ang naghihintay na music/kilos
        flashCommandEyes()
        speak(tr("Hihinto na po!"))
        return "FORCE_STOP"
    }

    /**
     * Ang STOP ("tigil", "stop", "hinto"...) ay safety fast-path na nauuna sa lahat, kaya DATI hindi na umaabot sa Mga
     * Utos - ang DFPlayer track na nilagay mo sa "tigil || stop" ay hindi kailanman tumutugtog; at ang firmware mismo
     * ay tumutugtog ng track 10 sa FORCE_STOP. Dito hinahanap ang custom command na ang trigger ay stop word at may
     * "dfplayer play ..." sa action; ang napili (random kung higit sa isa) ay ipapasa sa FORCE_STOP bilang &track=N.
     * 0 = wala (gagamitin ng firmware ang default na 10). Track LANG - hindi ang movement, kakahinto lang ng robot.
     */
    private fun findStopCustomTrack(heard: List<String>): Int {
        if (heard.isEmpty() || !dfPlayerAllowed()) return 0
        val cmd = heard.firstNotNullOfOrNull { text ->
            commandStore.all().firstOrNull { c ->
                c.action.isNotBlank() && c.triggerVariants().any { v -> text.contains(v) && stopStems.any { st -> v.contains(st) } }
            }
        } ?: return 0
        return cmd.action.split("||").map { it.trim() }
            .mapNotNull { part -> dfPlayerPlayRegex.find(part)?.groupValues?.get(1)?.let { TrackList.pick(it) }?.takeIf { it > 0 } }
            .firstOrNull() ?: 0
    }

    /** Buong salita lang ang tugma (hindi "mata" sa "mataas", hindi "kaliwa" sa "kaliwang kamay"). */
    private fun hasWord(text: String, vararg words: String): Boolean =
        words.any { w -> Regex("(?<!\\p{L})" + Regex.escape(w) + "(?!\\p{L})").containsMatchIn(text) }

    // ===================== WAKE WORD =====================
    // Hindi kilala ng Vosk (Filipino model) ang "Rustech", kaya naririnig niya ito bilang "roasted",
    // "prostate", "plastic", "class tech", atbp. Solusyon: listahan ng mga ALIAS (editable sa Settings,
    // at madaling dagdagan mula sa Voice Log) + fuzzy match (malapit sa "rustech"). Dapat nasa UNANG
    // salita (o pangalawa kung may "hey/okay" bago ito) para hindi mag-trigger sa gitna ng usapan.
    private val defaultWakeAliases =
        "rustech, rustek, rastek, rostek, rastech, rustic, roasted, prostate, plastic, class tech, class tek, rus tek"

    private var wakeEnabled: Boolean
        get() = prefs.getBoolean("wake_enabled", true)
        set(value) { prefs.edit().putBoolean("wake_enabled", value).apply() }

    private var wakeAliasesRaw: String
        get() = prefs.getString("wake_aliases", null)?.takeIf { it.isNotBlank() } ?: defaultWakeAliases
        set(value) { prefs.edit().putString("wake_aliases", value).apply() }

    private var wakeWindowSec: Int
        get() = prefs.getInt("wake_window_sec", 15).coerceIn(5, 120)
        set(value) { prefs.edit().putInt("wake_window_sec", value.coerceIn(5, 120)).apply() }

    @Volatile private var awakeUntil = 0L              // hanggang kailan "gising" ang robot
    @Volatile private var extendWakeOnResume = false
    private val wakeFollowUpMs = 8000L                 // follow-up window pagkatapos magsalita ang robot
    private val wakeFillers = setOf("hey", "hay", "hi", "uy", "oy", "hoy", "ok", "okay", "sige")
    private val wakeReplies: List<String> = ConversationStarters.wakeAcks   // maraming variant para hindi nakakaumay
    private val wakeReplyPicker = ConversationStarters.NoRepeat(5)

    // Expression ng mata kapag tinawag ang wake word. "" = default (galit, gaya ng dati); "NONE" = walang gagalaw.
    private var wakeEyesKey: String
        get() = prefs.getString("wake_eyes_key", "") ?: ""
        set(value) { prefs.edit().putString("wake_eyes_key", value).apply() }

    // DFPlayer track(s) na pinapatugtog kapag tinawag ang wake word - para sa OFFLINE mode (naka-OFF ang Gemini).
    // Pwedeng marami (hal. "12,13,14"), random ang pipiliin. Blangko = TTS ang sasagot gaya ng dati.
    private var wakeTracksRaw: String
        get() = prefs.getString("wake_tracks", "") ?: ""
        set(value) { prefs.edit().putString("wake_tracks", value).apply() }

    private fun wakeTrackList(): List<Int> = TrackList.parse(wakeTracksRaw)

    private fun flashWakeEyes() {
        val key = wakeEyesKey
        if (key == "NONE") return
        val mood = if (key.isEmpty()) RoboEyesView.Mood.ANGRY
            else RoboEyesView.Mood.fromKey(key) ?: RoboEyesView.Mood.ANGRY
        roboEyesView.flashMood(mood, if (mood == RoboEyesView.Mood.ANGRY) 2000L else 3000L)
    }

    // ======================= HAND GESTURE REACTIONS (kasabay ng face tracking) =======================
    // Habang NAKAHARAP sa iyo ang robot (AppState.CAMERA = may mukhang tina-track), ang ilan sa camera frames ay pinapasok
    // din sa MediaPipe Hand Landmarker (HandGestureEngine + GestureClassifier). Hindi sila nag-aaway dahil:
    //   - async ang hand detection at may sarili itong frame interval (~10 fps; ~5 fps sa low-end)
    //   - hindi ginagalaw ng conversion ang buffer ng frame (ImageUtils.yuv420ToNv21 ay gumagamit na ng duplicate())
    //   - tuloy-tuloy pa rin ang face detection; ang MOTOR lang ang pansamantalang hindi pinapadalhan ng face tracker
    //     habang nagre-react ang robot sa gesture (gestureReactionUntil, tingnan ang sendCommandThrottled)
    // Mga reaksyon (i-edit ang handleHandGesture para magdagdag/magpalit):
    //   👈 / 👉  -> manginginig (vibrate) papunta sa direksyon ng turo mo (kaliwa mo = LEFT, gaya ng face tracking)
    //   🖕       -> magsasalita (biro lang) + galit na mata
    //   👍       -> in-love na mata + pasasalamat
    //   🖐       -> masayang mata + bati
    //   🫰       -> (finger heart / oppa sign) in-love na mata + "Oppa!"
    //   🫶       -> (heart gamit ang dalawang kamay) in-love na mata + "Heart heart lang tayo!"
    private var gestureEnabled: Boolean
        get() = prefs.getBoolean("gesture_enabled", true)
        set(value) { prefs.edit().putBoolean("gesture_enabled", value).apply() }
    private var gestureJokeEnabled: Boolean   // ang 🖕 na reaksyon (pang-asar lang)
        get() = prefs.getBoolean("gesture_joke_enabled", true)
        set(value) { prefs.edit().putBoolean("gesture_joke_enabled", value).apply() }
    private var gestureInvertPoint: Boolean   // kung baliktad ang vibrate sa robot mo
        get() = prefs.getBoolean("gesture_invert_point", false)
        set(value) { prefs.edit().putBoolean("gesture_invert_point", value).apply() }
    private var gestureMiddleLine: String
        get() = prefs.getString("gesture_middle_line", null)?.takeIf { it.isNotBlank() } ?: "Fuck you ka din!"
        set(value) { prefs.edit().putString("gesture_middle_line", value.trim()).apply() }
    private var gestureHeartLine: String     // 🫶 dalawang kamay na heart
        get() = prefs.getString("gesture_heart_line", null)?.takeIf { it.isNotBlank() } ?: "Heart heart lang tayo!"
        set(value) { prefs.edit().putString("gesture_heart_line", value.trim()).apply() }
    private var gestureOppaLine: String       // 🫰 finger heart (oppa sign)
        get() = prefs.getString("gesture_oppa_line", null)?.takeIf { it.isNotBlank() } ?: "Oppa!"
        set(value) { prefs.edit().putString("gesture_oppa_line", value.trim()).apply() }
    private var gestureVibrateMs: Int         // tagal ng bawat "dutdot" ng motor
        get() = prefs.getInt("gesture_vibrate_ms", 110).coerceIn(40, 300)
        set(value) { prefs.edit().putInt("gesture_vibrate_ms", value.coerceIn(40, 300)).apply() }
    private var gestureVibrateCount: Int      // ilang beses
        get() = prefs.getInt("gesture_vibrate_count", 6).coerceIn(2, 12)
        set(value) { prefs.edit().putInt("gesture_vibrate_count", value.coerceIn(2, 12)).apply() }

    @Volatile private var gestureEngine: HandGestureEngine? = null
    @Volatile private var gestureStarting = false
    @Volatile private var gestureReactionUntil = 0L
    private var lastGestureFrameTime = 0L
    private val lastGestureAt = HashMap<HandGesture, Long>()
    private val gestureFrameIntervalMs: Long get() = (if (PerfMode.lowEnd) 180L else 100L) * PerfMode.thermalFactor
    // Isang thread lang para sunud-sunod ang mga vibrate command (hindi nagkakapalit ang dating ng LEFT at STOP)
    private val gestureExecutor: java.util.concurrent.ExecutorService by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor()
    }

    private fun startGestureEngine() {
        if (gestureEngine != null || gestureStarting || shuttingDown) return
        gestureStarting = true
        val engine = HandGestureEngine(
            context = this,
            mirrorX = true,   // front camera: ang 👈 ay ang sariling kaliwa ni user (selfie view), gaya ng Game Mode
            onGesture = { g -> runOnUi { handleHandGesture(g) } },
            onError = { msg -> runOnUi { addVoiceLogEntry("hand gesture", msg) } }
        )
        try {
            gestureExecutor.execute {
                engine.start()   // naglo-load ng model - nasa background
                if (shuttingDown) engine.close() else gestureEngine = engine
                gestureStarting = false
            }
        } catch (_: Exception) {
            gestureStarting = false
        }
    }

    private fun stopGestureEngine() {
        val engine = gestureEngine ?: return
        gestureEngine = null
        try { gestureExecutor.execute { engine.close() } } catch (_: Exception) { engine.close() }
    }

    /** Tinatawag ng processCameraFrame sa analyzer thread. HINDI nito ina-close ang imageProxy. */
    private fun feedGestureFrame(imageProxy: ImageProxy) {
        if (!gestureEnabled || gameModeActive || shuttingDown) return
        val engine = gestureEngine
        if (engine == null) { startGestureEngine(); return }
        if (!engine.ready) return
        val now = System.currentTimeMillis()
        if (now - lastGestureFrameTime < gestureFrameIntervalMs) return
        lastGestureFrameTime = now
        try {
            // Nai-rotate NA ng imageProxyToBitmap ang bitmap ayon sa rotationDegrees (HUWAG nang i-rotate ulit)
            var bmp = ImageUtils.imageProxyToBitmap(imageProxy)
            if (bmp.config != Bitmap.Config.ARGB_8888) bmp = bmp.copy(Bitmap.Config.ARGB_8888, false)
            engine.detect(bmp, android.os.SystemClock.uptimeMillis())
        } catch (e: Throwable) {
            // hindi dapat maapektuhan ang face tracking
        }
    }

    /** UI thread. May cooldown bawat gesture para hindi paulit-ulit habang hawak mo ang kamay. */
    private fun handleHandGesture(g: HandGesture) {
        if (g == HandGesture.NONE || !gestureEnabled || shuttingDown) return
        // Sa harap lang ng tao: hindi sa laro/tulog/nav/alarm/hanap-tao/habang may voice command na gumagalaw
        if (appState != AppState.CAMERA || gameModeActive || robotSleeping || alarmRinging) return
        if (navActive || navCalibrating || navTestMode || personSearchActive || voiceOverrideActive) return
        val now = System.currentTimeMillis()
        if (now < gestureReactionUntil) return
        val cooldown = when (g) {
            HandGesture.POINT_LEFT, HandGesture.POINT_RIGHT -> 1200L
            HandGesture.MIDDLE_FINGER -> 6000L
            else -> 8000L
        }
        if (now - (lastGestureAt[g] ?: 0L) < cooldown) return

        when (g) {
            HandGesture.POINT_LEFT, HandGesture.POINT_RIGHT -> {
                // Kaliwa mo = "LEFT" ng face tracker (pareho ang batayan), kaya pareho ang direksyon: papunta sa tinuturo mo
                var dir = if (g == HandGesture.POINT_LEFT) "LEFT" else "RIGHT"
                if (gestureInvertPoint) dir = if (dir == "LEFT") "RIGHT" else "LEFT"
                lastGestureAt[g] = now
                roboEyesView.flashMood(RoboEyesView.Mood.SURPRISED, 900L)
                gestureVibrate(dir)
                addVoiceLogEntry(if (g == HandGesture.POINT_LEFT) "👈" else "👉", "vibrate $dir")
            }
            HandGesture.MIDDLE_FINGER -> {
                if (!gestureJokeEnabled) return
                lastGestureAt[g] = now
                roboEyesView.flashMood(RoboEyesView.Mood.ANGRY, 2500L)
                if (!isSpeaking) speak(gestureMiddleLine, force = true)
                addVoiceLogEntry("🖕", "biro: ${gestureMiddleLine}")
            }
            HandGesture.THUMBS_UP -> {
                lastGestureAt[g] = now
                roboEyesView.flashMood(RoboEyesView.Mood.LOVE, 2500L)
                if (!isSpeaking) speak(tr("Salamat! Ang galing mo!"), force = true)
                addVoiceLogEntry("👍", "salamat")
            }
            HandGesture.OPEN_PALM -> {
                lastGestureAt[g] = now
                roboEyesView.flashMood(RoboEyesView.Mood.ALERT, 2500L)
                if (!isSpeaking) speak(tr("Hi! Kumusta?"), force = true)
                addVoiceLogEntry("🖐", "bati")
            }
            HandGesture.FINGER_HEART -> {
                lastGestureAt[g] = now
                roboEyesView.flashMood(RoboEyesView.Mood.LOVE, 3000L)
                if (!isSpeaking) speak(gestureOppaLine, force = true)
                addVoiceLogEntry("🫰", "oppa")
            }
            HandGesture.TWO_HAND_HEART -> {
                lastGestureAt[g] = now
                roboEyesView.flashMood(RoboEyesView.Mood.LOVE, 3500L)
                if (!isSpeaking) speak(gestureHeartLine, force = true)
                addVoiceLogEntry("🫶", "heart")
            }
            HandGesture.NONE -> {}
        }
    }

    /**
     * "Vibrate" papunta sa dir ("LEFT"/"RIGHT"): maiikling dutdot ng motor (dir -> STOP -> dir -> STOP ...).
     * Sunud-sunod sa iisang thread (synchronous HTTP) para tama ang pagkakasunod at tiyempo.
     * Habang tumatakbo ito, hindi nagpapadala ng motor command ang face tracker (gestureReactionUntil).
     */
    private fun gestureVibrate(dir: String, pulseMs: Long = gestureVibrateMs.toLong(), pulses: Int = gestureVibrateCount) {
        val gapMs = 70L
        val now = System.currentTimeMillis()
        gestureReactionUntil = now + pulses * (pulseMs + gapMs) + 900L   // bantay lang; itinatama sa dulo
        lastMotionTime = now
        try {
            gestureExecutor.execute {
                try {
                    for (i in 0 until pulses) {
                        if (shuttingDown) break
                        gestureSendDir(dir)
                        Thread.sleep(pulseMs)
                        gestureSendDir("STOP")
                        Thread.sleep(gapMs)
                    }
                } catch (_: InterruptedException) {
                } finally {
                    gestureSendDir("STOP")
                    gestureReactionUntil = System.currentTimeMillis() + 350L   // maikling pahinga bago bumalik ang tracking
                }
            }
        } catch (_: Exception) {
            gestureReactionUntil = 0L
        }
    }

    private fun gestureSendDir(dir: String) {
        try {
            val request = Request.Builder().url("$esp32BaseUrl/command?dir=$dir").build()
            wakeTrackClient.newCall(request).execute().close()
        } catch (_: Exception) { }
    }

    private fun showGestureDialog() {
        val kit = settingsKit
        val page = kit.page()
        val hasModel = try {
            assets.list("")?.contains(HandGestureEngine.MODEL_ASSET) == true
        } catch (_: Exception) { false }

        val sec = kit.section("🖐️", tr("Hand Gesture"), tr("Nagre-react ang robot sa kamay mo habang tina-track ang mukha mo"), 0x33FF7BAC)
        kit.add(
            sec.body,
            kit.note(
                if (hasModel)
                    tr("✅ Handa ang hand model. Gumagana lang ito kapag nakaharap sa iyo ang robot (may mukhang tina-track). 👈 / 👉 = manginginig papunta sa tinuturo mo. 🖕 = magsasalita (biro lang). 👍 = pasasalamat. 🖐 (lahat ng daliri) = bati. 🫰 (oppa sign) = \"Oppa!\". 🫶 (dalawang kamay na heart) = heart heart. Hawakan ang gesture nang halos 0.4 segundo.")
                else
                    tr("⚠️ Kulang ang assets/hand_landmarker.task - hindi gagana ang gesture hangga't wala ito."),
                if (hasModel) SettingsKit.INFO else SettingsKit.WARN
            ),
            4
        )
        val enableRow = kit.switchRow(tr("🖐️ Gumamit ng hand gesture"), tr("Kung OFF, hindi na ilo-load ang hand model (tipid CPU/RAM)."), gestureEnabled)
        val jokeRow = kit.switchRow(tr("🖕 Reaksyon sa dirty finger"), tr("Magsasalita ang robot (pang-asar lang). I-OFF kapag may bata o bisita."), gestureJokeEnabled)
        val invertRow = kit.switchRow(tr("↔️ Baligtarin ang vibrate (👈/👉)"), tr("I-ON kung baliktad ang direksyon ng vibrate ng robot mo."), gestureInvertPoint)
        val lineField = kit.field(tr("Sasabihin ng robot kapag 🖕"), "Fuck you ka din!", gestureMiddleLine)
        val heartField = kit.field(tr("Sasabihin ng robot kapag 🫶 (dalawang kamay na heart)"), "Heart heart lang tayo!", gestureHeartLine)
        val oppaField = kit.field(tr("Sasabihin ng robot kapag 🫰 (oppa sign / finger heart)"), "Oppa!", gestureOppaLine)
        val msSlider = kit.slider(tr("Tagal ng bawat vibrate"), tr("Mas mahaba = mas malakas ang galaw. Default 110."), 40, 300, gestureVibrateMs, " ms")
        val countSlider = kit.slider(tr("Dami ng vibrate"), tr("Ilang beses mangingig. Default 6."), 2, 12, gestureVibrateCount, "×")
        kit.add(sec.body, enableRow.view, 6)
        kit.add(sec.body, jokeRow.view, 2)
        kit.add(sec.body, lineField.view, 8)
        kit.add(sec.body, heartField.view, 8)
        kit.add(sec.body, oppaField.view, 8)
        kit.add(sec.body, invertRow.view, 6)
        kit.add(sec.body, msSlider.view, 6)
        kit.add(sec.body, countSlider.view, 4)
        kit.add(
            sec.body,
            kit.actionButton(tr("🧪 Test vibrate pakaliwa (👈)")) {
                gestureVibrate(if (invertRow.isChecked) "RIGHT" else "LEFT", msSlider.value.toLong(), countSlider.value)
            },
            8
        )
        kit.add(
            sec.body,
            kit.actionButton(tr("🧪 Test vibrate pakanan (👉)")) {
                gestureVibrate(if (invertRow.isChecked) "LEFT" else "RIGHT", msSlider.value.toLong(), countSlider.value)
            },
            6
        )
        kit.add(
            sec.body,
            kit.actionButton(tr("🧪 Test boses ng 🖕")) {
                if (!isSpeaking) speak(lineField.text.ifBlank { "Fuck you ka din!" }, force = true)
            },
            6
        )
        kit.add(page, sec.card, 12)

        ModernDialog()
            .setView(kit.scroll(page))
            .setPositiveButton(tr("I-save")) { _, _ ->
                val wasEnabled = gestureEnabled
                gestureEnabled = enableRow.isChecked
                gestureJokeEnabled = jokeRow.isChecked
                gestureInvertPoint = invertRow.isChecked
                gestureMiddleLine = lineField.text
                gestureHeartLine = heartField.text
                gestureOppaLine = oppaField.text
                gestureVibrateMs = msSlider.value
                gestureVibrateCount = countSlider.value
                if (wasEnabled && !gestureEnabled) stopGestureEngine()
                statusText.text = if (gestureEnabled) tr("🖐️ Hand gesture: naka-on") else tr("🖐️ Hand gesture: naka-off")
            }
            .setNegativeButton("Cancel", null)
            .showImmersive()
        kit.staggerIn(page)
    }

    // ======================= GAME MODE: Candy-Crush gamit ang kamay =======================
    // Voice: "mag laro tayo" -> pumapasok sa Game Mode; "ayaw ko na maglalaro" -> labas at balik sa mata/standby.
    // Sa Game Mode: ang camera frames ay napupunta sa MediaPipe Hand Landmarker (hindi sa face/YOLO/nav), nakahinto ang
    // robot, nakataas ang servo, patay ang ultrasonic ng firmware (SLEEP_ON flag - malapit kasi ang kamay mo sa sensor),
    // at ang tanging papansinin sa boses ay ang "labas" na parirala (hindi kailangan ng wake word).
    // Kontrol: pinch (thumb + index) sa candy, tapos i-drag papunta sa katabi = palit. May touch din (pang-test).
    // Kailangan: assets/hand_landmarker.task at ang gradle dependency ng MediaPipe tasks-vision.
    @Volatile private var gameModeActive = false
    private val gameServoAngle = 100      // servo habang naglalaro: mas mataas = pataas ang tingin (para makita ang kamay mo)
    private var handTracker: HandGestureTracker? = null
    private var gamePrevServo = -1f
    private var lastHandFrameTime = 0L
    private var lastGameSpeakTime = 0L
    private val gameHandler = Handler(android.os.Looper.getMainLooper())

    private val defaultGameStartPhrases = "mag laro tayo\nmaglaro tayo\nlaro tayo\nlet's play\ngame mode"
    private val defaultGameExitPhrases =
        "ayaw ko na maglalaro\nayaw ko nang maglalaro\nayaw ko na maglaro\nayaw ko nang maglaro\nayoko na maglaro\nayoko na maglalaro\ntama na ang laro\ntigil laro\nexit game"
    private var gameStartPhrasesRaw: String
        get() = prefs.getString("game_start_phrases", null) ?: defaultGameStartPhrases
        set(value) { prefs.edit().putString("game_start_phrases", value).apply() }
    private var gameExitPhrasesRaw: String
        get() = prefs.getString("game_exit_phrases", null) ?: defaultGameExitPhrases
        set(value) { prefs.edit().putString("game_exit_phrases", value).apply() }
    private var gameBestScore: Int
        get() = prefs.getInt("game_best_score", 0)
        set(value) { prefs.edit().putInt("game_best_score", value).apply() }

    private fun phraseList(raw: String): List<String> =
        raw.lines().map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    private val gameTickRunnable = object : Runnable {
        override fun run() {
            if (!gameModeActive || shuttingDown) return
            sendSleepFlag(true)   // heartbeat: panatilihing patay ang ultrasonic sa firmware habang naglalaro
            gameHandler.postDelayed(this, 2000L)
        }
    }

    /** "mag laro tayo" - lokal (gumagana kahit naka-off ang Gemini). */
    private fun tryHandleGameStartCommand(candidates: List<String>): String? {
        // CHESS muna: ang "maglaro tayo" ay bahagi rin ng "maglaro tayo ng chess"
        val chessPhrases = chessCoach.startPhrases()
        if (chessPhrases.isNotEmpty() && candidates.any { t -> chessPhrases.any { t.contains(it) } }) {
            if (navActive || navCalibrating || navTestMode) {
                speak(tr("Nasa AUTO mode pa ako. Sabihin mo muna ang \"hinto\"."))
                return "chess: nasa AUTO mode"
            }
            enterGameMode("voice", GameKind.CHESS)
            return "♟️ chess"
        }
        val phrases = phraseList(gameStartPhrasesRaw)
        if (phrases.isEmpty() || candidates.none { t -> phrases.any { t.contains(it) } }) return null
        if (navActive || navCalibrating || navTestMode) {
            speak(tr("Nasa AUTO mode pa ako. Sabihin mo muna ang \"hinto\"."))
            return "laro: nasa AUTO mode"
        }
        enterGameMode("voice")
        return "🎮 game mode"
    }

    private enum class GameKind { CANDY, CHESS }
    @Volatile private var gameKind = GameKind.CANDY

    // Ang "bibig at katawan" ng robot sa chess (mga linya, track, shake) - tignan ang ChessCoach.kt
    private val chessCoach by lazy {
        ChessCoach(prefs, object : ChessCoach.Host {
            override fun say(text: String, track: Int) { gameSay(text, track) }
            override fun shake(ms: Int) { sendShakeBurst(ms) }
        })
    }

    // Ang "bibig" ng robot sa Candy-Crush na laro (mga linya at DFPlayer track) - tignan ang CandyCoach.kt
    private val candyCoach by lazy {
        CandyCoach(prefs, object : CandyCoach.Host {
            override fun say(text: String, track: Int) { gameSay(text, track) }
        })
    }

    /** Boses ng mga laro (chess at candy): DFPlayer track LANG kapag OFF ang Gemini at OFF ang TTS; kung hindi, TTS ng app. */
    private fun gameSay(text: String, track: Int) {
        if (dfPlayerAllowed()) {
            if (track > 0) sendTrackDirect(track)
        } else {
            // Ang MALALAKING TITIK (hal. "WALA KA PA LANG BINATBAT EH!") ay minsan binabaybay ng TTS - gawing normal
            val spoken = text.split(" ").joinToString(" ") { w ->
                if (w.length > 1 && w.any { it.isLetter() } && w == w.uppercase()) w.lowercase() else w
            }
            speak(spoken)
        }
    }

    /** Maikling alog ng robot (firmware V5.4.4 SHAKE). Para sa pagkain ng robot sa chess (~100 ms). */
    private fun sendShakeBurst(ms: Int) {
        if (!gameModeActive || robotSleeping) return
        val request = Request.Builder()
            .url("$esp32BaseUrl/command?dir=SHAKE&ms=$ms")
            .build()
        wakeTrackClient.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) { response.close() }
        })
    }

    private fun setGameHandStatus(text: String) {
        if (gameKind == GameKind.CHESS) chessView.handStatus = text else gameView.handStatus = text
    }

    private fun dispatchHandState(state: HandState?) {
        if (gameKind == GameKind.CHESS) chessView.onHandState(state) else gameView.onHandState(state)
    }

    private fun enterGameMode(source: String, kind: GameKind = GameKind.CANDY) {
        if (gameModeActive || robotSleeping) return
        cancelPersonSearch()
        headScanActive = false
        queuedGeminiCandidates = null
        if (appState == AppState.CAMERA) showEyesUi()
        sendCommandToEsp32("STOP")
        sendSleepFlag(true)   // patay ang ultrasonic abante/atras/presence trigger ng firmware (V5.4.2)

        // Itaas ang tingin (gameServoAngle) para makita ang kamay mo
        gamePrevServo = outputServoAngle
        val tilt = gameServoAngle
        outputServoAngle = tilt.toFloat()
        smoothedServoAngle = tilt.toFloat()
        sendServoOnly(tilt)

        gameKind = kind
        gameModeActive = true
        awakeUntil = 0L
        roboEyesView.clearFlash()
        setGameHandStatus(tr("⏳ Inihahanda ang hand tracking..."))
        if (kind == GameKind.CHESS) {
            chessView.userIsWhite = chessCoach.userIsWhite
            chessView.level = chessCoach.level
            chessView.visibility = View.VISIBLE
            chessView.startNewGame()      // (Started event -> "Sige, mag-chess tayo...")
        } else {
            gameView.bestScore = gameBestScore
            gameView.visibility = View.VISIBLE
            gameView.startNewGame()
        }
        startHandTracker()
        gameHandler.removeCallbacksAndMessages(null)
        gameHandler.postDelayed(gameTickRunnable, 2000L)

        statusText.text = if (kind == GameKind.CHESS) tr("♟️ Chess") else tr("🎮 Game Mode")
        addVoiceLogEntry(source, "🎮 game mode ON (${kind.name.lowercase()})")
        lastGameSpeakTime = System.currentTimeMillis()
        if (kind == GameKind.CANDY) candyCoach.onStart()   // (ang chess: sa Started event)
    }

    private fun startHandTracker() {
        val seen = tr("✋ Nakikita ang kamay")
        val pinch = tr("✋ PINCH - hawak")
        val none = tr("Ilagay ang kamay sa harap ng camera")
        val tracker = HandGestureTracker(
            context = this,
            mirrorX = true,   // front camera: i-mirror para parang salamin ang galaw
            onHand = { state ->
                runOnUi {
                    if (gameModeActive) {
                        setGameHandStatus(
                            when {
                                state == null -> none
                                state.pinching -> pinch
                                else -> seen
                            }
                        )
                        dispatchHandState(state)
                    }
                }
            },
            onError = { msg ->
                runOnUi {
                    if (gameModeActive) setGameHandStatus("⚠️ $msg - touch lang muna")
                    addVoiceLogEntry("hand tracker", msg)
                }
            }
        )
        handTracker = tracker
        cameraExecutor.execute {
            tracker.start()   // naglo-load ng model - nasa background
            runOnUi {
                if (tracker.ready && gameModeActive) setGameHandStatus(none)
            }
        }
    }

    private fun exitGameMode(source: String, announce: Boolean = true) {
        if (!gameModeActive) return
        gameModeActive = false
        gameHandler.removeCallbacksAndMessages(null)
        val kindWas = gameKind
        val finalScore = gameView.currentScore
        gameView.stopAnimations()
        gameView.visibility = View.GONE
        chessView.stopAnimations()
        chessView.visibility = View.GONE
        val t = handTracker
        handTracker = null
        cameraExecutor.execute { t?.close() }

        sendSleepFlag(false)   // ibalik ang ultrasonic sa firmware
        val restore = if (gamePrevServo >= 0f) gamePrevServo else personSearchTilts[0].toFloat()
        outputServoAngle = restore
        smoothedServoAngle = restore
        sendServoOnly(restore.toInt())

        showEyesUi()           // balik sa mata (normal idle/standby)
        val now = System.currentTimeMillis()
        lastVoiceActivityTime = now
        awakeUntil = now + wakeWindowSec * 1000L
        addVoiceLogEntry(source, "🎮 game mode OFF")
        if (announce) {
            // Sumasagot ang robot sa paglabas: TTS, o DFPlayer track kapag OFF ang Gemini at OFF ang TTS
            if (kindWas == GameKind.CHESS) chessCoach.onExit() else candyCoach.onExit(finalScore)
        }
    }

    /** Mga reaksyon ng robot sa laro (may cooldown para hindi maingay). */
    private fun handleGameEvent(e: GameEvent) {
        candyCoach.onEvent(e)   // mga linya/track ng candy game: Menu > Laro (Hand Game)
    }

    /** Ang bawat frame ng camera sa Game Mode: kamay lang ang hinahanap (MediaPipe). */
    private fun processGameFrame(imageProxy: ImageProxy) {
        val tracker = handTracker
        val now = System.currentTimeMillis()
        if (tracker == null || !tracker.ready || now - lastHandFrameTime < 40L) {
            imageProxy.close()
            return
        }
        lastHandFrameTime = now
        try {
            // Nai-rotate NA ng imageProxyToBitmap ang bitmap ayon sa rotationDegrees - HUWAG nang i-rotate ulit.
            // (Dati: dalawang beses nirorotate, kaya sa 180° (baliktad na landscape) nagkakansela at baliktad ang pointer.)
            var bmp = ImageUtils.imageProxyToBitmap(imageProxy)
            if (bmp.config != Bitmap.Config.ARGB_8888) bmp = bmp.copy(Bitmap.Config.ARGB_8888, false)
            tracker.detect(bmp, android.os.SystemClock.uptimeMillis())
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            imageProxy.close()
        }
    }

    private fun showGameDialog() {
        val hasModel = try {
            assets.list("")?.contains(HandGestureTracker.MODEL_ASSET) == true
        } catch (_: Exception) { false }

        val note = TextView(this).apply {
            text = if (hasModel)
                tr("✅ Nakita ang hand_landmarker.task. Sabihin ang \"mag laro tayo\" (kasama ang wake word kung naka-ON) para magsimula, at \"ayaw ko na maglalaro\" para lumabas. I-pinch (thumb + index) ang candy at i-drag papunta sa katabi para magpalit; may touch din ang screen.")
            else
                tr("⚠️ Kulang ang assets/hand_landmarker.task - touch lang ang gagana hanggang mailagay mo ito (tingnan ang gabay). Sabihin ang \"mag laro tayo\" para magsimula, at \"ayaw ko na maglalaro\" para lumabas.")
            textSize = 12f
            setPadding(0, 0, 0, 12)
        }
        val startInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            setText(gameStartPhrasesRaw)
        }
        val exitInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            setText(gameExitPhrasesRaw)
        }
        fun label(text: String) = TextView(this).apply {
            this.text = text
            setPadding(0, 16, 0, 0)
        }
        val resetButton = Button(this).apply {
            text = tr("Reset best score ({0})", gameBestScore.toString())
            isAllCaps = false
            setOnClickListener {
                gameBestScore = 0
                gameView.resetBest()
                text = tr("Reset best score ({0})", "0")
            }
        }
        class CandyRow(val line: CandyCoach.Line, val text: EditText, val track: EditText)
        val candyRows = CandyCoach.Line.values().map { line ->
            CandyRow(
                line,
                EditText(this).apply {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    setText(candyCoach.text(line))
                },
                EditText(this).apply {
                    inputType = InputType.TYPE_CLASS_TEXT
                    hint = tr("DFPlayer track(s), hal. 12 o 12,13,14 (random; wala = walang track)")
                    setText(candyCoach.tracksRaw(line))
                }
            )
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 16)
            addView(note)
            addView(label(tr("Mga sasabihin para MAGSIMULA (isang linya bawat isa):")))
            addView(startInput)
            addView(label(tr("Mga sasabihin para LUMABAS (hindi kailangan ng wake word):")))
            addView(exitInput)
            addView(label(tr("Mga sasabihin ng robot (at DFPlayer track kapag OFF ang Gemini at OFF ang TTS):")))
            for (r in candyRows) {
                addView(label(r.line.label))
                addView(r.text)
                addView(r.track)
            }
            addView(label(""))
            addView(resetButton)
        }
        fun saveFields() {
            gameStartPhrasesRaw = startInput.text.toString()
            gameExitPhrasesRaw = exitInput.text.toString()
            for (r in candyRows) candyCoach.setLine(r.line, r.text.text.toString(), r.track.text.toString())
        }
        ModernDialog()
            .setTitle(tr("🎮 Laro (Hand Game)"))
            .setView(box)
            .setPositiveButton(tr("▶ Maglaro")) { _, _ ->
                saveFields()
                enterGameMode("menu")
            }
            .setNegativeButton(tr("I-save lang")) { _, _ ->
                saveFields()
                statusText.text = tr("Na-save ang Laro settings")
            }
            .showImmersive()
    }

    private fun showChessDialog() {
        val coach = chessCoach
        fun label(text: String, top: Int = 16) = TextView(this).apply {
            this.text = text
            setPadding(0, top, 0, 0)
        }
        val note = TextView(this).apply {
            text = tr("Sabihin ang \"maglaro tayo ng chess\" (kasama ang wake word kung naka-ON). Pinch ang piyesa mo at i-drag sa parisukat na pupuntahan (o pinch ang piyesa, tapos pinch ang pupuntahan). Ang \"ayaw ko na mag chess\" (o \"ayaw ko na maglalaro\") ang lalabas at sasagot ang robot. Awtomatikong reyna ang promotion.")
            textSize = 12f
        }
        val phrasesInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            setText(coach.startPhrasesRaw)
        }
        val exitPhrasesInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            setText(coach.exitPhrasesRaw)
        }
        val levelInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(coach.level.toString())
        }
        val whiteSwitch = Switch(this).apply {
            text = tr("Ako ang PUTI (ako ang mauuna)")
            isChecked = coach.userIsWhite
            setPadding(0, 16, 0, 8)
        }
        val shakeInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(coach.shakeMs.toString())
        }
        class Row(val line: ChessCoach.Line, val text: EditText, val track: EditText)
        val rows = ChessCoach.Line.values().map { line ->
            Row(
                line,
                EditText(this).apply {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    setText(coach.text(line))
                },
                EditText(this).apply {
                    inputType = InputType.TYPE_CLASS_TEXT
                    hint = tr("DFPlayer track(s), hal. 12 o 12,13,14 (random; wala = walang track)")
                    setText(coach.tracksRaw(line))
                }
            )
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 16)
            addView(note)
            addView(label(tr("Mga sasabihin para MAGSIMULA (isang linya bawat isa):")))
            addView(phrasesInput)
            addView(label(tr("Mga sasabihin para LUMABAS sa chess (hindi kailangan ng wake word):")))
            addView(exitPhrasesInput)
            addView(label(tr("Level ng robot (1 madali ... 4 mahirap; mas mabagal mag-isip ang 4):")))
            addView(levelInput)
            addView(whiteSwitch)
            addView(label(tr("Shake ng robot kapag nakakain siya (milliseconds; 0 = walang shake):")))
            addView(shakeInput)
            addView(label(tr("Mga sasabihin ng robot (at DFPlayer track kapag OFF ang Gemini at OFF ang TTS):"), 28))
            for (r in rows) {
                addView(label(r.line.label, 14))
                addView(r.text)
                addView(r.track)
            }
        }
        fun saveFields() {
            coach.startPhrasesRaw = phrasesInput.text.toString()
            coach.exitPhrasesRaw = exitPhrasesInput.text.toString()
            levelInput.text.toString().toIntOrNull()?.let { coach.level = it }
            coach.userIsWhite = whiteSwitch.isChecked
            shakeInput.text.toString().toIntOrNull()?.let { coach.shakeMs = it }
            for (r in rows) coach.setLine(r.line, r.text.text.toString(), r.track.text.toString())
        }
        ModernDialog()
            .setTitle(tr("♟️ Chess"))
            .setView(box)
            .setPositiveButton(tr("▶ Maglaro")) { _, _ ->
                saveFields()
                enterGameMode("menu", GameKind.CHESS)
            }
            .setNegativeButton(tr("I-save lang")) { _, _ ->
                saveFields()
                statusText.text = tr("Na-save ang Chess settings")
            }
            .showImmersive()
    }

    // ======================= SLEEP MODE =======================
    // "Matulog ka muna" -> kalahating nakapikit ang mata (SLEEPY), gumagalaw na "zzz" sa kanang-taas ng mata,
    // naka-tungo ang servo, at hindi na papansinin ang kahit ano (tracking, bati, kusang komento) MALIBAN sa wake word.
    // Ang wake word ("Rustech") ang gigising sa kanya - GUMAGANA ITO KAHIT NAKA-OFF ANG WAKE WORD SA SETTINGS.
    // Pwede ring matulog nang kusa kapag walang tao/utos/galaw sa loob ng ilang minuto (Menu > Sleep Mode).
    // Boses: DFPlayer track LANG kapag OFF ang Gemini at OFF ang app TTS; kung hindi, TTS (gaya ng ibang boses).
    @Volatile private var robotSleeping = false
    private var sleepPrevServo = -1f
    @Volatile private var lastVoiceActivityTime = System.currentTimeMillis()
    private val sleepServoAngle = 20      // naka-tungo: mas malapit sa 0 = mas pababa (ITAAS kung sobrang yuko)
    private val sleepMoodHandler = Handler(android.os.Looper.getMainLooper())
    private val autoSleepHandler = Handler(android.os.Looper.getMainLooper())

    private val defaultSleepPhrases = "matulog ka muna\ntulog ka muna\nmatulog ka na\nsleep mode\ngo to sleep"

    // ----- Ligtas na pagbasa ng prefs -----
    // Lumang version: may settings na naka-save bilang Set<String> o String. Kapag ibang tipo ang
    // nakaimbak, nag-throw ang getString/getInt (ClassCastException) at nag-crash ang dialog.
    // I-convert na lang natin sa tamang tipo imbes na mag-crash.
    private fun prefStr(key: String, def: String? = null): String? {
        val v = try { prefs.all[key] } catch (_: Throwable) { null }
        return when {
            v == null -> def
            v is String -> v
            v is Set<*> -> v.filterIsInstance<String>().joinToString("||").let { if (it.isBlank()) def else it }
            else -> v.toString()
        }
    }

    private fun prefInt(key: String, def: Int): Int {
        val v = try { prefs.all[key] } catch (_: Throwable) { null }
        return when (v) {
            is Int -> v
            is Number -> v.toInt()
            is String -> v.trim().toIntOrNull() ?: def
            else -> def
        }
    }

    private fun prefBool(key: String, def: Boolean): Boolean {
        val v = try { prefs.all[key] } catch (_: Throwable) { null }
        return when (v) {
            is Boolean -> v
            is String -> when (v.trim().lowercase()) { "true", "1", "on", "yes" -> true; "false", "0", "off", "no" -> false; else -> def }
            else -> def
        }
    }

    private var sleepPhrasesRaw: String
        get() = prefStr("sleep_phrases") ?: defaultSleepPhrases
        set(value) { prefs.edit().putString("sleep_phrases", value).apply() }
    private var sleepSayText: String
        get() = prefStr("sleep_say_text") ?: "Sige, matutulog muna ako. Gisingin mo lang ako kapag kailangan mo ako."
        set(value) { prefs.edit().putString("sleep_say_text", value).apply() }
    private var sleepWakeText: String
        get() = prefStr("sleep_wake_text") ?: "Gising na po ako! Ano po 'yun?"
        set(value) { prefs.edit().putString("sleep_wake_text", value).apply() }
    private var sleepIdleMinutes: Int       // 0 = hindi matutulog nang kusa
        get() = prefInt("sleep_idle_minutes", 10).coerceIn(0, 240)
        set(value) { prefs.edit().putInt("sleep_idle_minutes", value.coerceIn(0, 240)).apply() }
    // True = matutulog pagkalipas ng sleepIdleMinutes mula sa huling gising/app start, KAHIT may nakikita,
    // naririnig, o gumagalaw sa paligid. False = dating behavior (naghihintay munang walang tao/boses/galaw).
    private var sleepForceTimer: Boolean
        get() = prefBool("sleep_force_timer", true)
        set(value) { prefs.edit().putBoolean("sleep_force_timer", value).apply() }
    @Volatile private var sleepAwakeSince = System.currentTimeMillis()   // simula ng bilang ng fixed timer
    @Volatile private var sleepBusyEndedAt = 0L   // huling beses na may kritikal na ginagawa (nagsasalita, Gemini, atbp.)
    private val sleepGraceAfterBusyMs = 20_000L       // pagkatapos ng salita/gawain, hintay muna bago matulog (hindi biglaan)

    /** TUNAY na interaction (utos na tinanggap, wake word, hinto, hawak sa screen) = umpisa ulit ng bilang ng sleep timer. */
    private fun noteInteraction(reason: String = "") {
        sleepAwakeSince = System.currentTimeMillis()
        if (reason != "hawak sa screen") lastUserTalkTime = sleepAwakeSince
        if (reason.isNotEmpty() && !robotSleeping && sleepIdleMinutes > 0) {
            addVoiceLogEntry("⏱ sleep timer", "reset: $reason")   // para makita sa Voice Log kung ano ang nag-reset
        }
    }
    private var lastSleepBlockLog = ""
    private var lastSleepBlockLogTime = 0L

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) noteInteraction("hawak sa screen")
        return super.dispatchTouchEvent(ev)
    }
    // Mga DFPlayer track ng sleep mode: LISTAHAN na pinaghihiwalay ng kuwit (hal. "12,13,14"), random ang pipiliin.
    // Kung may dating isang track lang na naka-save ("sleep_track"/"sleep_wake_track"), iyon ang gagamitin.
    private fun legacySingleTrack(key: String): String {
        val v = prefInt(key, 0)
        return if (v > 0) v.toString() else ""
    }
    private var sleepTracksRaw: String
        get() = prefStr("sleep_tracks") ?: legacySingleTrack("sleep_track")
        set(value) { prefs.edit().putString("sleep_tracks", TrackList.normalize(value)).apply() }
    private var sleepWakeTracksRaw: String
        get() = prefStr("sleep_wake_tracks") ?: legacySingleTrack("sleep_wake_track")
        set(value) { prefs.edit().putString("sleep_wake_tracks", TrackList.normalize(value)).apply() }

    private fun sleepPhraseList(): List<String> =
        splitVariants(sleepPhrasesRaw).map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    private fun sleepMood(): RoboEyesView.Mood =
        RoboEyesView.Mood.fromKey("SLEEPY") ?: RoboEyesView.Mood.IDLE

    /** DFPlayer track kapag pwede (OFF ang Gemini at OFF ang TTS); kung hindi, TTS ng app. */
    /**
     * Sabihin sa firmware (V5.4.2) na tulog ang app: patay ang ultrasonic distance-keeper/atras/presence trigger
     * (ang pit sensors ay patuloy para sa kaligtasan). Inuulit ito habang tulog (heartbeat); mag-e-expire ang flag
     * sa firmware kapag tumigil ang heartbeat (hal. nag-crash ang app o nawala ang WiFi).
     */
    private fun sendSleepFlag(on: Boolean) {
        val request = Request.Builder()
            .url("$esp32BaseUrl/command?dir=${if (on) "SLEEP_ON" else "SLEEP_OFF"}")
            .build()
        wakeTrackClient.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) { response.close() }
        })
    }

    /** Gisingin ang ESP32 mula sa sleep nito (firmware V5.4.3) papunta sa STATE_BOOT_WAIT. Walang epekto kung hindi tulog. */
    private fun sendWakeEsp32() {
        val request = Request.Builder()
            .url("$esp32BaseUrl/command?dir=WAKE")
            .build()
        wakeTrackClient.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) { response.close() }
        })
    }

    private fun sleepSay(text: String, track: Int, forceTts: Boolean = false) {
        if (!forceTts && dfPlayerAllowed()) {
            if (track > 0) sendTrackDirect(track)
        } else {
            speak(text, force = forceTts)
        }
    }

    /** Toast para makita agad kung ilang linya at alin ang napili (para sa mga test button). */
    private fun showPickedToast(prefix: String, picked: String, raw: String) {
        try {
            val n = splitVariants(raw).size
            Toast.makeText(
                this,
                if (n <= 1) tr("{0}: 1 linya lang • {1}", prefix, picked)
                else tr("{0}: {1} linya • pinili: {2}", prefix, n, picked),
                Toast.LENGTH_LONG
            ).show()
        } catch (_: Throwable) {
            // hindi kritikal - huwag hayaang mag-crash dahil lang sa Toast
        }
    }

    private val sleepMoodRunnable = object : Runnable {
        override fun run() {
            if (!robotSleeping || shuttingDown) return
            // Siguraduhing nananatili ang antok na mata (may ibang code na nagpapalit ng mood paminsan-minsan)
            roboEyesView.setMood(sleepMood())
            sendSleepFlag(true)   // heartbeat: panatilihing patay ang ultrasonic sa firmware habang tulog
            sleepMoodHandler.postDelayed(this, 2000L)
        }
    }

    private fun enterSleepMode(source: String, auto: Boolean = false) {
        if (robotSleeping) return
        cancelPersonSearch()
        headScanActive = false
        queuedGeminiCandidates = null
        robotSleeping = true
        awakeUntil = 0L
        if (appState == AppState.CAMERA) showEyesUi()   // balik sa mata (hindi camera view)
        sendCommandToEsp32("STOP")                      // huminto (kung face-tracking mode)
        sendSleepFlag(true)                             // patayin ang ultrasonic abante/atras sa firmware

        // Naka-tungo (servo lang - walang galaw ng motor)
        sleepPrevServo = outputServoAngle
        outputServoAngle = sleepServoAngle.toFloat()
        smoothedServoAngle = sleepServoAngle.toFloat()
        sendServoOnly(sleepServoAngle)

        // Antok na mata + gumagalaw na zzz
        roboEyesView.clearFlash()
        roboEyesView.setMood(sleepMood())
        if (showRoboEyes) zzzView.start()
        sleepMoodHandler.removeCallbacksAndMessages(null)
        sleepMoodHandler.postDelayed(sleepMoodRunnable, 2000L)

        statusText.text = tr("😴 Natutulog... (sabihin ang wake word para gisingin)")
        addVoiceLogEntry(source, if (auto) "😴 natulog (walang ginagawa)" else "😴 sleep mode")
        val isTest = source == "test"
        try {
            val line = pickVariant(sleepSayText, "sleep_say")
            if (isTest) showPickedToast(tr("Sleep"), line, sleepSayText)
            sleepSay(line, TrackList.pick(sleepTracksRaw), forceTts = isTest)
        } catch (t: Throwable) {
            // Huwag hayaang mag-crash ang app dahil lang sa boses; itala na lang sa Voice Log.
            addVoiceLogEntry("💥 sleep voice", t.toString())
            try { if (!dfPlayerAllowed()) speak(sleepSayText, force = true) } catch (_: Throwable) {}
        }
    }

    private fun wakeUpFromSleep(rawHeard: String, early: Boolean) {
        if (!robotSleeping) return
        robotSleeping = false
        sleepMoodHandler.removeCallbacksAndMessages(null)
        sendSleepFlag(false)                            // ibalik ang ultrasonic sa firmware
        sendWakeEsp32()                                 // gisingin din ang ESP32 (kung tulog) -> BOOT_WAIT
        zzzView.stop()
        roboEyesView.clearFlash()
        roboEyesView.setMood(RoboEyesView.Mood.IDLE)

        val now = System.currentTimeMillis()
        sleepAwakeSince = now                           // fixed sleep timer: umpisa ulit ng bilang paggising
        val restore = if (sleepPrevServo >= 0f) sleepPrevServo else personSearchTilts[0].toFloat()
        outputServoAngle = restore
        smoothedServoAngle = restore
        sendServoOnly(restore.toInt())

        lastVoiceActivityTime = now
        awakeUntil = now + wakeWindowSec * 1000L
        if (early) { earlyAckPending = true; earlyAckTime = now }   // para hindi na ulitin ng final result

        flashWakeEyes()
        statusText.text = tr("🔔 Gising na!")
        addVoiceLogEntry(rawHeard, if (early) "🔔 gising mula sa tulog (agad)" else "🔔 gising mula sa tulog")
        val isTest = rawHeard.equals("test", ignoreCase = true)
        try {
            val wakeLine = pickVariant(sleepWakeText, "sleep_wake")
            if (isTest) showPickedToast(tr("Gising"), wakeLine, sleepWakeText)
            sleepSay(wakeLine, TrackList.pick(sleepWakeTracksRaw), forceTts = isTest)
        } catch (t: Throwable) {
            addVoiceLogEntry("💥 wake voice", t.toString())
            try { if (!dfPlayerAllowed()) speak(sleepWakeText, force = true) } catch (_: Throwable) {}
        }
        // Kakagising lang at walang nakikitang tao? Hanapin ang tumatawag (gaya ng wake word)
        if (personSearchBlockedReason() == null) startPersonSearch(rawHeard, flashSearchEyes = false)
    }

    /** "matulog ka muna" - lokal (gumagana kahit naka-off ang Gemini). */
    private fun tryHandleSleepCommand(candidates: List<String>): String? {
        val phrases = sleepPhraseList()
        if (phrases.isEmpty() || candidates.none { t -> phrases.any { t.contains(it) } }) return null
        if (navActive || navCalibrating || navTestMode) {
            speak(tr("Nasa AUTO mode pa ako. Sabihin mo muna ang \"hinto\"."))
            return "tulog: nasa AUTO mode"
        }
        enterSleepMode("voice")
        return "😴 sleep mode"
    }

    private val autoSleepRunnable = object : Runnable {
        override fun run() {
            if (shuttingDown) return
            try { autoSleepCheck() } catch (_: Throwable) { }
            autoSleepHandler.postDelayed(this, 10_000L)
        }
    }

    /** Matutulog nang kusa kapag walang tao, utos, o galaw sa loob ng sleepIdleMinutes. */
    private fun autoSleepCheck() {
        val minutes = sleepIdleMinutes
        val now = System.currentTimeMillis()
        if (gameModeActive) {
            if (sleepForceTimer) sleepAwakeSince = now   // tapos ng laro = bagong bilang (hindi bigla-biglang matutulog)
            return
        }
        if (minutes <= 0 || robotSleeping) return

        // FIXED TIMER: matutulog pagkalipas ng X minuto mula huling gising, hindi pinapansin kung may nakikita,
        // naririnig, o gumagalaw. Hihintayin lang matapos ang mga kritikal na ginagawa (nagsasalita, AUTO nav,
        // pit reaction, kumukuha ng litrato/vision) para hindi maputol sa gitna.
        if (sleepForceTimer) {
            val due = now - sleepAwakeSince >= minutes * 60_000L
            val busyWhy = when {
                navActive || navCalibrating || navTestMode -> "AUTO/nav mode"
                isSpeaking -> "nagsasalita"
                geminiBusy -> "nag-iisip si Gemini"
                observeInFlight -> "kumukuha ng frame (observe)"
                now < pitReactionUntil -> "pit reaction"
                pendingPhotoCapture -> "kumukuha ng litrato"
                pendingVisionCapture != null -> "naghihintay ng frame (vision)"
                else -> null
            }
            if (busyWhy != null) {
                sleepBusyEndedAt = now
                logSleepBlock(due, "busy: $busyWhy")
                return
            }
            // Kakatapos lang magsalita/gumawa? Hintay muna ng ilang segundo - hindi natutulog agad pagkatapos ng utos.
            if (now - sleepBusyEndedAt < sleepGraceAfterBusyMs) {
                logSleepBlock(due, "palugit ${sleepGraceAfterBusyMs / 1000}s pagkatapos ng busy")
                return
            }
            if (now - sleepAwakeSince >= minutes * 60_000L) enterSleepMode("auto", auto = true)
            return
        }

        if (navActive || navCalibrating || navTestMode || personSearchActive || headScanActive ||
            isSpeaking || geminiBusy || observeInFlight || now < pitReactionUntil ||
            pendingPhotoCapture || pendingVisionCapture != null) return
        val lastActivity = maxOf(lastPersonSeenTime, lastVoiceActivityTime, lastMotionTime)
        if (now - lastActivity >= minutes * 60_000L) enterSleepMode("auto", auto = true)
    }

    /** Diagnostic: kapag due na ang sleep timer pero may humaharang, isulat sa Voice Log kung ano (hindi inuulit-ulit). */
    private fun logSleepBlock(due: Boolean, why: String) {
        if (!due) return
        val now = System.currentTimeMillis()
        if (why == lastSleepBlockLog && now - lastSleepBlockLogTime < 60_000L) return
        lastSleepBlockLog = why
        lastSleepBlockLogTime = now
        addVoiceLogEntry("⏱ sleep timer", "due na pero hindi pa natutulog - $why")
    }

    private fun showSleepDialog() {
        try {
            showSleepDialogInner()
        } catch (t: Throwable) {
            // Huwag mag-crash: ipakita agad ang error para malaman ang dahilan.
            showErrorDialog(t, tr("Sleep Mode"))
        }
    }

    private fun showSleepDialogInner() {
        val phrasesInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            setText(sleepPhrasesRaw)
        }
        val sayInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            hint = tr("hal. Sige, matutulog muna ako. || Good night, pahinga muna ako!")
            setText(sleepSayText)
        }
        val wakeInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            hint = tr("hal. Gising na po ako! || Andito na ako, ano 'yun?")
            setText(sleepWakeText)
        }
        val idleInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(sleepIdleMinutes.toString())
        }
        val forceSwitch = Switch(this).apply {
            text = tr("Matulog kahit may nakikita/naririnig (fixed timer)")
            isChecked = sleepForceTimer
            setPadding(0, 16, 0, 8)
        }
        val sleepTrackInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = tr("hal. 12 o 12,13,14 (random)")
            setText(sleepTracksRaw)
        }
        val wakeTrackInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = tr("hal. 12 o 12,13,14 (random)")
            setText(sleepWakeTracksRaw)
        }

        fun label(text: String, top: Int = 16) = TextView(this).apply {
            this.text = text
            setPadding(0, top, 0, 0)
        }
        /** Maliit na bilang sa ilalim ng field: makikita agad kung tama ang pagkakahiwalay ng ||. */
        fun counterFor(input: EditText): View {
            val counter = TextView(this).apply {
                textSize = 11f
                setTextColor(0xFF6B7084.toInt())
                setPadding(0, 4, 0, 0)
            }
            fun refresh() {
                val msg = try {
                    val n = splitVariants(input.text?.toString().orEmpty()).size
                    if (n <= 1) tr("1 linya lang ang nasa-basa - gagamitin ito palagi.")
                    else tr("{0} linya ang nasa-basa - random ang pipiliin.", n)
                } catch (_: Throwable) { "" }
                // Huwag mag-set kung pareho lang (iwas sa walang-saysay na redraw)
                if (counter.text?.toString() != msg) counter.text = msg
            }
            // FIX: sa EditText (input) dapat nakakabit ang listener, HINDI sa counter mismo.
            // Dati nasa counter ito, kaya bawat "text = ..." sa refresh() ay tumatawag ulit sa
            // afterTextChanged -> refresh() -> paulit-ulit nang walang katapusan (freeze / "not responding").
            input.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) { refresh() }
            })
            refresh()
            return counter
        }
        fun saveFields() {
            sleepPhrasesRaw = phrasesInput.text.toString()
            sleepSayText = sayInput.text.toString().trim().ifEmpty { sleepSayText }
            sleepWakeText = wakeInput.text.toString().trim().ifEmpty { sleepWakeText }
            val oldMinutes = sleepIdleMinutes
            val oldForce = sleepForceTimer
            idleInput.text.toString().toIntOrNull()?.let { sleepIdleMinutes = it }
            sleepForceTimer = forceSwitch.isChecked
            // Binago ang minuto o mode: magsimula ulit ang bilang mula ngayon
            if (oldMinutes != sleepIdleMinutes || oldForce != sleepForceTimer) sleepAwakeSince = System.currentTimeMillis()
            sleepTracksRaw = sleepTrackInput.text.toString()
            sleepWakeTracksRaw = wakeTrackInput.text.toString()
        }

        val note = TextView(this).apply {
            text = tr("Kalahating nakapikit ang mata, may gumagalaw na zzz sa kanang-taas, at naka-tungo ang servo. Ang wake word (\"Rustech\") ang gigising sa kanya - gumagana ito KAHIT NAKA-OFF ang wake word sa settings.")
            textSize = 12f
        }
        val testRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(Button(this@MainActivity).apply {
                text = tr("😴 Matulog ngayon")
                isAllCaps = false
                setOnClickListener { saveFields(); enterSleepMode("test") }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(this@MainActivity).apply {
                text = tr("⏰ Gisingin")
                isAllCaps = false
                setOnClickListener { wakeUpFromSleep("test", early = false) }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 16)
            addView(note)
            addView(label(tr("Mga sasabihin para matulog (isang linya bawat isa, o paghiwalayin ng  || ):")))
            addView(phrasesInput)
            addView(label(tr("Sasabihin bago matulog (TTS). Pwedeng higit sa isa - paghiwalayin ng  ||  (random ang pipiliin):")))
            addView(sayInput)
            addView(counterFor(sayInput))
            addView(label(tr("Sasabihin paggising (TTS). Pwedeng higit sa isa - paghiwalayin ng  ||  (random ang pipiliin):")))
            addView(wakeInput)
            addView(counterFor(wakeInput))
            addView(label(tr("Matutulog nang kusa pagkalipas ng (minuto; 0 = hindi matutulog nang kusa):")))
            addView(idleInput)
            addView(forceSwitch)
            addView(TextView(this@MainActivity).apply {
                text = tr("ON = matutulog pagkalipas ng minutong iyan mula nang huling gising, KAHIT may nakikita o naririnig. OFF = matutulog lang kapag walang tao, utos, o galaw sa loob ng minutong iyan.")
                textSize = 11f
            })
            addView(label(tr("DFPlayer track sa pagtulog (kapag OFF ang Gemini at OFF ang TTS). Pwedeng marami, pinaghihiwalay ng kuwit (hal. 12,13,14); random ang pipiliin. Blangko = walang track:")))
            addView(sleepTrackInput)
            addView(label(tr("DFPlayer track sa paggising (pwedeng marami, pinaghihiwalay ng kuwit; random ang pipiliin):")))
            addView(wakeTrackInput)
            addView(label("", 12))
            addView(testRow)
        }

        ModernDialog()
            .setTitle(tr("😴 Sleep Mode"))
            .setView(box)
            .setPositiveButton(tr("I-save")) { _, _ ->
                saveFields()
                statusText.text = tr("Na-save ang Sleep Mode settings")
            }
            .setNegativeButton("Cancel", null)
            .showImmersive()
    }

    // ======================= PIT SENSOR (IR_SENSOR_LEFT=19, IR_SENSOR_RIGHT=16 sa ESP32) =======================
    // Kapag na-trigger ang pit/cliff sensor: titingin sa baba, nagugulat ang mata, sasabihin ang "Ay nako,
    // mahuhulog pala ako dito!" (TTS) o tutugtog ang DFPlayer track (default 75) kapag naka-OFF ang app TTS,
    // tapos babalik sa pagtingin sa mukha.
    // PAANO NALALAMAN NG APP: ang ESP32 firmware ay dapat magdagdag ng "|PIT=<L|R|LR|0>" sa sagot ng /ping,
    // hal. "PONG|MOVING|PIT=L" (tingnan ang pit_sensor_patch.ino). Mabilis na hiwalay na poll (400ms) ang
    // ginagamit dito para hindi maghintay ng buong segundo; ang rising edge lang (walang pit -> may pit) ang magti-trigger.
    // Ang ESP32 pa rin ang may hawak ng mismong pag-iwas (preno/atras) - ang app ay "palabas" lang, at hindi
    // gagalaw papunta sa pit habang nagre-react (naka-pause ang face-tracking motor commands).
    private var pitEnabled: Boolean
        get() = prefs.getBoolean("pit_enabled", true)
        set(value) { prefs.edit().putBoolean("pit_enabled", value).apply() }
    // LISTAHAN ng DFPlayer track (hal. "75" o "75,76,77") - random ang pipiliin tuwing mag-trigger. Default 75 (dating isahang setting).
    private val pitTrackSetting by lazy { TrackSetting(prefs, "pit_tracks", "pit_track", 75) }
    private var pitTracksRaw: String
        get() = pitTrackSetting.raw
        set(value) { pitTrackSetting.raw = value }
    private var pitPhrase: String
        get() = prefs.getString("pit_phrase", "Ay nako, mahuhulog pala ako dito!") ?: "Ay nako, mahuhulog pala ako dito!"
        set(value) { prefs.edit().putString("pit_phrase", value.trim().ifEmpty { "Ay nako, mahuhulog pala ako dito!" }).apply() }

    /** Huling pinili kada setting para hindi agad inuulit ang parehong linya. */
    private val lastVariantByKey = HashMap<String, String>()

    /**
     * Hatiin ang "Sasabihin" sa maraming bersyon: "||" (dalawang pipe, kapareho ng mga utos),
     * isahang pipe, may espasyong "| |", full-width na ｜, o bagong linya (Enter).
     */
    private fun splitVariants(raw: String): List<String> =
        raw.replace('｜', '|')
            .split(Regex("\\s*\\|+\\s*|\\r?\\n"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    /**
     * Random ang pipiliin sa mga linya, at hindi agad inuulit ang huling nasabi.
     * Ginagamit ito ng pit sensor at ng Sleep Mode (bago matulog / paggising).
     */
    private fun pickVariant(raw: String, key: String): String {
        val lines = splitVariants(raw)
        if (lines.isEmpty()) return raw.trim()
        if (lines.size == 1) return lines[0]
        val pool = lines.filter { it != lastVariantByKey[key] }.ifEmpty { lines }
        return pool.random().also { lastVariantByKey[key] = it }
    }

    private fun pickPitPhrase(): String = pickVariant(pitPhrase, "pit")

    private val pitHandler = Handler(android.os.Looper.getMainLooper())
    @Volatile private var pitPollInFlight = false
    private var pitActiveLast = false
    private var lastPitReactionTime = 0L
    @Volatile private var pitReactionUntil = 0L        // habang naka-set, walang tracking motor/servo command
    private val pitPollMs = 400L
    private val pitCooldownMs = 6000L                  // pinakamaikling pagitan ng dalawang reaksyon
    private val pitReactionMinMs = 3500L               // pinakamaikling tagal bago bumalik sa mukha
    private val pitLookDownAngle = 15                  // servo: mas malapit sa 0 = mas pababa (kapareho ng head scan down)

    private val pitPollRunnable = object : Runnable {
        override fun run() {
            if (shuttingDown) return
            try { if (pitEnabled) pollPit() } catch (_: Throwable) { }
            pitHandler.postDelayed(this, pitPollMs)
        }
    }

    private fun pollPit() {
        if (pitPollInFlight) return
        pitPollInFlight = true
        val request = Request.Builder().url("$esp32BaseUrl/ping").build()
        navClient.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                pitPollInFlight = false
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                val body = try { response.use { it.body?.string() } } catch (e: Exception) { null }
                pitPollInFlight = false
                runOnUi { onPitPollResult(body) }
            }
        })
    }

    /** "PONG|MOVING|PIT=L" -> "L"; walang PIT field (lumang firmware) -> null; "PIT=0" -> "0". */
    private fun parsePitField(body: String?): String? =
        body?.split("|")?.firstOrNull { it.trim().startsWith("PIT=") }?.substringAfter("=")?.trim()

    private fun onPitPollResult(body: String?) {
        val pit = parsePitField(body)
        val active = pit != null && pit.isNotEmpty() && pit != "0"
        if (active && !pitActiveLast) onPitDetected(pit ?: "")
        pitActiveLast = active
    }

    private fun onPitDetected(side: String, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && (!pitEnabled || now - lastPitReactionTime < pitCooldownMs)) return
        lastPitReactionTime = now
        pitReactionUntil = now + 9000L   // pangkaligtasan; ang finishPitReaction ang magbubukas ulit
        cancelPersonSearch()
        headScanActive = false

        val prevServo = outputServoAngle

        // 1) Huminto + tumingin sa baba
        outputServoAngle = pitLookDownAngle.toFloat()
        smoothedServoAngle = pitLookDownAngle.toFloat()
        // SERVO = camera tilt LANG sa anumang state ng firmware (walang galaw ng motor, hindi nakikialam
        // sa preno/atras ng firmware). Dati STOP+servo, na IGNORED kapag MOVING/AVOIDING ang robot.
        sendServoOnly(pitLookDownAngle)

        // 2) Nagulat ang mata
        val surprised = RoboEyesView.Mood.fromKey("SURPRISED") ?: RoboEyesView.Mood.ALERT
        roboEyesView.flashMood(surprised, pitReactionMinMs + 1500L)
        val sideLabel = when (side.uppercase().replace("TEST", "").filter { it == 'L' || it == 'R' }) {
            "L" -> tr("kaliwa")
            "R" -> tr("kanan")
            "" -> ""
            else -> tr("harap")
        }
        statusText.text = tr("⚠️ May butas/bangin sa {0}!", sideLabel)
        addVoiceLogEntry("pit sensor", "na-trigger ($side)")

        // 3) Boses: DFPlayer track LANG kapag OFF ang Gemini at OFF ang app TTS; kung hindi, TTS ng app
        //    (tahimik kung OFF din ang TTS) - para hindi magsabay ang phone at DFPlayer.
        //    Sa "Subukan ang reaksyon" (side = TEST), laging TTS ng app ang gagamitin at hindi
        //    nadadaanan ang ON/OFF switch, para may marinig agad kahit ano ang setting.
        val isTest = side.uppercase().contains("TEST")
        if (isTest) {
            val line = pickPitPhrase()
            showPickedToast(tr("Pit"), line, pitPhrase)
            speak(line, force = true)
        } else if (dfPlayerAllowed()) {
            val pitTrackPicked = TrackList.pick(pitTracksRaw)
            if (pitTrackPicked > 0) sendTrackDirect(pitTrackPicked)
        } else {
            speak(pickPitPhrase())
        }

        // 4) Pagkatapos, balik sa pagtingin sa mukha
        pitHandler.removeCallbacksAndMessages(null)
        pitHandler.postDelayed({ finishPitReaction(prevServo, now) }, pitReactionMinMs)
        // buhayin ulit ang poll (nabura ng removeCallbacksAndMessages)
        pitHandler.postDelayed(pitPollRunnable, pitPollMs)
    }

    private fun finishPitReaction(prevServo: Float, startedAt: Long) {
        val now = System.currentTimeMillis()
        // Hintayin munang matapos ang pagsasalita (hanggang 7s) bago bumalik
        if (isSpeaking && now - startedAt < 7000L) {
            pitHandler.postDelayed({ finishPitReaction(prevServo, startedAt) }, 300L)
            return
        }
        pitReactionUntil = 0L
        roboEyesView.clearFlash()
        // -1 = wala pang naitakdang servo angle dati; gamitin ang gitnang tingin
        val restore = if (prevServo >= 0f) prevServo else personSearchTilts[0].toFloat()
        outputServoAngle = restore
        smoothedServoAngle = restore
        sendServoOnly(restore.toInt())   // itaas ulit ang camera; ang tracking na ang bahala sa mukha
    }

    /** Camera tilt LANG (firmware V5.4.0 SERVO): gumagana sa anumang state at hindi gumagalaw ang motor. */
    private fun sendServoOnly(angle: Int) {
        val request = Request.Builder()
            .url("$esp32BaseUrl/command?dir=SERVO&servo=$angle")
            .build()
        wakeTrackClient.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) { response.close() }
        })
    }

    /** Patugtugin agad ang DFPlayer track (hiwalay na client para hindi maiipit sa tracking requests). Tignan ang dfPlayerAllowed() sa tumatawag. */
    private fun sendTrackDirect(track: Int) {
        markDfSpeaking(track)
        // SAY (firmware V5.4.0): tumutugtog sa ANUMANG state; ang PLAY ay IGNORED kapag hindi STATE_BOOT_WAIT
        val request = Request.Builder()
            .url("$esp32BaseUrl/command?dir=SAY&track=$track")
            .build()
        wakeTrackClient.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                runOnUi { addVoiceLogEntry("DFPlayer track $track", "HTTP FAILED: ${e.message}") }
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                if (!response.isSuccessful) {
                    runOnUi { addVoiceLogEntry("DFPlayer track $track", "HTTP ${response.code}") }
                }
                response.close()
            }
        })
    }

    private fun showPitDialog() {
        val sw = Switch(this).apply {
            text = tr("🕳️  Pit sensor: magulat at magsalita kapag may bangin")
            isChecked = pitEnabled
            setPadding(0, 16, 0, 16)
        }
        val note = TextView(this).apply {
            text = tr("Kapag na-trigger ang IR_SENSOR_LEFT (19) o IR_SENSOR_RIGHT (16): titingin sa baba, nagugulat ang mata, magsasalita (TTS), o tutugtog ang DFPlayer track kapag OFF ang Gemini AT OFF ang app TTS, tapos babalik sa mukha. Kailangan ng firmware V5.4.0 (main.cpp) para ipaalam ng ESP32 ang pit sa /ping at para tumanggap ng SAY/SERVO.")
            textSize = 12f
            setPadding(0, 0, 0, 16)
        }
        val phraseLabel = TextView(this).apply {
            text = tr("Sasabihin (kapag TTS ng app ang boses). Pwedeng higit sa isa - paghiwalayin ng  ||  (dalawang pipe, kapareho ng sa mga utos). Puwede rin ang Enter. Random ang pipiliin:")
        }
        val phraseInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            isSingleLine = false
            minLines = 2
            maxLines = 5
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            hint = tr("hal. Ay nako, may bangin! || Dahan-dahan, mahuhulog tayo!")
            setText(pitPhrase)
        }
        // Live na bilang para agad makita kung tama ang pagkakahiwalay ng mga linya.
        val phraseCount = TextView(this).apply {
            textSize = 11f
            setTextColor(0xFF6B7084.toInt())
            setPadding(0, 4, 0, 0)
        }
        fun refreshPhraseCount() {
            val n = splitVariants(phraseInput.text.toString()).size
            phraseCount.text = if (n <= 1) tr("1 linya lang ang nasa-basa - gagamitin ito palagi.")
                else tr("{0} linya ang nasa-basa - random ang pipiliin bawat trigger.", n)
        }
        phraseInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { refreshPhraseCount() }
        })
        refreshPhraseCount()
        val trackLabel = TextView(this).apply {
            text = tr("DFPlayer track (kapag OFF ang Gemini at OFF ang app TTS). Pwedeng higit sa isa, pinaghihiwalay ng kuwit - random ang pipiliin:")
            setPadding(0, 16, 0, 0)
        }
        val trackInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = tr("hal. 75 o 75,76,77 (random)")
            setText(pitTracksRaw)
        }
        val testButton = Button(this).apply {
            text = tr("▶  Subukan ang reaksyon")
            isAllCaps = false
            setOnClickListener {
                // isinasave muna ang tina-type para marinig agad
                pitPhrase = phraseInput.text.toString()
                pitTracksRaw = trackInput.text.toString()
                onPitDetected("TEST", force = true)
            }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 16)
            addView(sw)
            addView(note)
            addView(phraseLabel)
            addView(phraseInput)
            addView(phraseCount)
            addView(trackLabel)
            addView(trackInput)
            addView(testButton)
        }
        ModernDialog()
            .setTitle(tr("🕳️ Pit Sensor"))
            .setView(box)
            .setPositiveButton(tr("I-save")) { _, _ ->
                pitEnabled = sw.isChecked
                pitPhrase = phraseInput.text.toString()
                pitTracksRaw = trackInput.text.toString()
                statusText.text = if (pitEnabled) tr("🕳️ Pit sensor: naka-on") else tr("🕳️ Pit sensor: naka-off")
            }
            .setNegativeButton("Cancel", null)
            .showImmersive()
    }

    // ======================= KUSANG PANINGIN (auto-komento sa nakikita) =======================
    // Kusang nagkukuwento si Rustech sa nakikita ng camera: ang taong nasa harap at ang ginagawa nila, mga bagay,
    // at mga pagbabago. Para hindi maubos ang Gemini quota at hindi maging maingay:
    //  - kukuha lang ng frame kapag tahimik ang lahat (walang kausap, hindi nagsasalita/gumagalaw ang robot)
    //  - tatawag lang kay Gemini kapag NAGBAGO ang eksena (o 90s na may tao pero walang bagong sinabi)
    //  - bibigyan si Gemini ng mga huling sinabi niya para hindi umulit; blangko ang sagot = tahimik
    //  - titigil kapag 70% na ng daily limit ang nagamit, para may natira sa totoong usapan
    // ======================= LOW-END MODE (4GB RAM) - tingnan ang PerfMode.kt =======================
    private var lowEndMode: Boolean
        get() = if (prefs.contains("low_end_mode")) prefs.getBoolean("low_end_mode", false) else PerfMode.recommended(this)
        set(value) { prefs.edit().putBoolean("low_end_mode", value).apply() }

    /** Ilapat agad ang mga bagay na hindi kailangan ng restart. */
    private fun applyPerfMode(startup: Boolean) {
        PerfMode.lowEnd = lowEndMode
        if (::roboEyesView.isInitialized) roboEyesView.maxFps = if (PerfMode.lowEnd) 30 else 60
        if (startup) return
        if (PerfMode.lowEnd) releaseDepthModelIfIdle("low-end mode") else setupDepthModel()
    }

    /** Low-end: pakawalan ang depth model (~66MB + buffers) kapag hindi ginagamit ang Camera Nav. */
    private fun releaseDepthModelIfIdle(reason: String): Boolean {
        if (navActive || navCalibrating || navTestMode || depthModelBusy) return false
        val analyzer = obstacleAnalyzer ?: return false
        obstacleAnalyzer = null
        // Sa cameraExecutor isinasara para hindi masabay sa frame na gumagamit pa nito (native crash)
        cameraExecutor.execute { try { analyzer.close() } catch (_: Throwable) {} }
        addVoiceLogEntry("⚡ Low-end", "depth model pinakawalan ($reason)")
        return true
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!PerfMode.lowEnd) return
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            releaseDepthModelIfIdle("kapos sa RAM")
        }
    }

    private fun showLowEndDialog() {
        val kit = settingsKit
        val page = kit.page()
        val ram = PerfMode.ramInfo(this)
        val gb = String.format(Locale.US, "%.1f", ram.totalMb / 1024f)
        val freeGb = String.format(Locale.US, "%.1f", ram.availMb / 1024f)

        val sec = kit.section("⚡", tr("Low-end Mode"), tr("Para sa phone na 4GB RAM pababa"), 0x33FFB84D)
        kit.add(
            sec.body,
            kit.note(
                tr("📱 Phone mo: {0} GB RAM (libre ngayon: {1} GB). Heap ng app: {2} MB.", gb, freeGb, ram.heapMb) +
                    if (PerfMode.recommended(this)) tr(" Inirerekomenda: ON.") else tr(" Inirerekomenda: OFF."),
                if (PerfMode.recommended(this)) SettingsKit.WARN else SettingsKit.INFO
            ),
            10
        )
        val row = kit.switchRow(
            tr("⚡ Low-end mode"),
            tr("Mas magaan sa CPU at RAM. Gumagana pa rin si Gemini gamit ang parehong API key."),
            lowEndMode
        )
        kit.add(sec.body, row.view, 10)
        kit.add(
            sec.body,
            kit.note(
                tr("Kapag ON: 2 CPU threads lang ang AI models, mas madalang ang YOLO/face detection, 30 fps ang mata, hindi na nilo-load ang depth model ng Camera Nav hangga't hindi ginagamit, mas maliit na larawan kay Gemini, at mas madalang ang Kusang Paningin."),
                SettingsKit.INFO
            ),
            8
        )
        kit.add(sec.body, kit.note(tr("Ang CPU threads ng AI models ay magbabago pagka-restart ng app."), SettingsKit.INFO), 8)
        if (!micEngineAndroid && !cloudModeOn) {
            kit.add(
                sec.body,
                kit.note(tr("💡 Tip: Vosk (offline) ang voice engine mo. Mas tipid sa RAM ang Android recognizer (Menu > Voice Engine)."), SettingsKit.WARN),
                8
            )
        }
        kit.add(page, sec.card, 12)

        ModernDialog()
            .setView(kit.scroll(page))
            .setPositiveButton(tr("I-save")) { _, _ ->
                val changed = row.isChecked != PerfMode.lowEnd
                lowEndMode = row.isChecked
                applyPerfMode(startup = false)
                statusText.text = when {
                    !changed -> if (PerfMode.lowEnd) tr("⚡ Low-end mode: naka-on") else tr("⚡ Low-end mode: naka-off")
                    PerfMode.lowEnd -> tr("⚡ Low-end mode: naka-on (i-restart ang app para sa buong epekto)")
                    else -> tr("⚡ Low-end mode: naka-off (i-restart ang app para sa buong epekto)")
                }
            }
            .setNegativeButton("Cancel", null)
            .showImmersive()
        kit.staggerIn(page)
    }

    // ======================= KIOSK MODE + OTA UPDATE (tingnan ang KioskManager.kt at SelfUpdater.kt) =======================

    /** Kapag naka-lock na ang kiosk, PIN muna bago mabuksan ang menu na ito. */
    private fun openKioskMenu() {
        if (KioskManager.isEnabled(this)) askKioskPin { showKioskDialog() } else showKioskDialog()
    }

    private fun askKioskPin(onOk: () -> Unit) {
        val kit = settingsKit
        val page = kit.page()
        val f = kit.field(tr("PIN"), "PIN", "", secret = true, numeric = true)
        kit.add(page, f.view, 6)
        ModernDialog()
            .setTitle(tr("🔒 Ilagay ang PIN"))
            .setView(page)
            .setPositiveButton("OK") { _, _ ->
                if (f.text.trim() == KioskManager.pin(this)) onOk() else statusText.text = tr("❌ Maling PIN")
            }
            .setNegativeButton("Cancel", null)
            .showImmersive()
    }

    private fun showKioskDialog() {
        val kit = settingsKit
        val page = kit.page()
        val owner = KioskManager.isDeviceOwner(this)
        val on = KioskManager.isEnabled(this)

        val sec = kit.section("🔒", tr("Kiosk Mode"), tr("App lang ito ang tatakbo sa phone"), 0x33FF7BAC)
        kit.add(
            sec.body,
            kit.note(
                when {
                    !owner -> tr("⚠️ Hindi pa Device Owner ang app. I-run muna sa PC ang tools\\kiosk-setup.bat (isang beses lang).")
                    on -> tr("✅ Naka-lock ang phone sa app na ito. Walang Home, Recents o notifications.")
                    else -> tr("Device Owner na ang app. I-ON ang switch para ma-lock ang phone.")
                },
                if (owner) SettingsKit.INFO else SettingsKit.WARN
            ),
            10
        )
        val kioskRow = kit.switchRow(tr("🔒 Kiosk mode"), tr("Ang app lang ang magagamit. Pati pag-restart ng phone, ito agad ang bubukas."), on)
        kit.add(sec.body, kioskRow.view, 10)
        val pinField = kit.field(
            tr("Bagong PIN (4-8 numero, iwanang blangko kung hindi babaguhin)"), "1234", "",
            secret = true, numeric = true,
            helper = tr("Ginagamit pang-labas sa kiosk at para mabuksan ang menu na ito.")
        )
        kit.add(sec.body, pinField.view, 10)
        kit.add(sec.body, kit.actionButton(tr("⚙️ Buksan ang Android Settings (Wi-Fi atbp.)")) { KioskManager.openSettings(this) }, 10)
        kit.add(page, sec.card, 12)

        val upd = kit.section("⬆️", tr("Auto Update"), tr("Kinukuha ang bagong build sa GitHub, walang PC"), 0x3300B4FF)
        val autoRow = kit.switchRow(
            tr("⬆️ Kusang mag-update"),
            tr("Tinitingnan tuwing 20 min. Ini-install lang kapag hindi nagsasalita ang robot, tapos nagre-restart ang app."),
            KioskManager.isAutoUpdate(this)
        )
        kit.add(upd.body, autoRow.view, 10)
        val last = SelfUpdater.lastStatus(this)
        kit.add(
            upd.body,
            kit.note(tr("Build ngayon: {0}", SelfUpdater.installedVersion(this).toString()) + if (last.isNotBlank()) "\n$last" else "", SettingsKit.INFO),
            8
        )
        kit.add(upd.body, kit.actionButton(tr("🔄 I-check at i-install ngayon")) {
            SelfUpdater.checkNow(this, install = true) { msg, _ -> runOnUiThread { statusText.text = msg } }
            statusText.text = tr("⏳ Chine-check ang GitHub...")
        }, 10)
        kit.add(page, upd.card, 12)

        val ram = kit.section("🧹", tr("Pampagaan ng RAM"), tr("Itago ang mga hindi kailangang app"), 0x33FFB84D)
        kit.add(
            ram.body,
            kit.note(
                tr("Itatago (hindi buburahin) ang YouTube, Facebook, Gmail, Maps, Photos, Netflix at mga pre-installed na hindi kailangan. Mababalik anumang oras. Kailangan ng Device Owner."),
                SettingsKit.INFO
            ),
            8
        )
        kit.add(ram.body, kit.actionButton(tr("🧹 Itago ang bloatware")) {
            statusText.text = tr("🧹 Naitago: {0} app", KioskManager.hideBloat(this).toString())
        }, 10)
        kit.add(ram.body, kit.actionButton(tr("↩️ Ibalik lahat")) {
            statusText.text = tr("↩️ Naibalik: {0} app", KioskManager.showBloat(this).toString())
        }, 8)
        kit.add(page, ram.card, 12)

        if (owner) {
            val danger = kit.section("⚠️", tr("Mapanganib na bahagi"), tr("Balik sa normal na phone"), 0x33FF6B6B)
            kit.add(danger.body, kit.actionButton(tr("Alisin ang Device Owner"), danger = true) {
                statusText.text = KioskManager.release(this)
            }, 10)
            kit.add(page, danger.card, 12)
        }

        ModernDialog()
            .setView(kit.scroll(page))
            .setPositiveButton(tr("I-save")) { _, _ ->
                val newPin = pinField.text.trim()
                if (newPin.isNotEmpty()) {
                    if (newPin.length in 4..8) KioskManager.setPin(this, newPin)
                    else Toast.makeText(this, tr("Hindi nabago ang PIN: 4 hanggang 8 numero lang"), Toast.LENGTH_LONG).show()
                }
                KioskManager.setAutoUpdate(this, autoRow.isChecked)
                SelfUpdater.startAuto(this)
                if (kioskRow.isChecked && !on) {
                    val err = KioskManager.enable(this)
                    statusText.text = err ?: tr("🔒 Kiosk mode: naka-on")
                } else if (!kioskRow.isChecked && on) {
                    KioskManager.disable(this)
                    statusText.text = tr("🔓 Kiosk mode: naka-off")
                }
            }
            .setNegativeButton("Cancel", null)
            .showImmersive()
        kit.staggerIn(page)
    }

    private var observeEnabled: Boolean
        get() = prefs.getBoolean("observe_enabled", true)
        set(value) { prefs.edit().putBoolean("observe_enabled", value).apply() }
    private var observeIntervalSec: Int
        get() = prefs.getInt("observe_interval_sec", 25).coerceIn(8, 600)
        set(value) { prefs.edit().putInt("observe_interval_sec", value.coerceIn(8, 600)).apply() }

    private val observeHandler = Handler(android.os.Looper.getMainLooper())
    @Volatile private var observeInFlight = false
    private var observeInFlightSince = 0L
    private var lastObserveCallTime = 0L
    private var lastObserveSignature: IntArray? = null     // ng huling frame na ipinadala kay Gemini
    private val recentObservations = ArrayList<String>()   // huling mga sinabi niya (para di umulit)
    @Volatile private var lastMotionTime = 0L              // huling galaw ng robot (ikot/abante/sayaw)
    private val observeCheckMs: Long get() = if (PerfMode.lowEnd) 8000L else 4000L                     // gaano kadalas sumilip kung may nagbago
    private val observeChangeThreshold = 0.05f             // ITAAS kung masyadong madalas; BABAAN kung hindi nakakapansin
    private val observeHeartbeatMs: Long get() = if (PerfMode.lowEnd) 180_000L else 90_000L               // may tao pero walang nagbago: magkomento pa rin tuwing ganito katagal
    private val observeDailyBudgetFraction = 0.7f
    private val observeCaptureCallback: (Bitmap) -> Unit = { bitmap -> onObserveFrame(bitmap) }

    private val observeTickRunnable = object : Runnable {
        override fun run() {
            if (shuttingDown) return
            try { observeTick() } catch (_: Throwable) { /* hindi dapat mag-crash ang app dahil dito */ }
            observeHandler.postDelayed(this, observeCheckMs)
        }
    }

    // Kapag sunod-sunod na network fail ang Kusang Paningin, humihinto muna ito nang palaki nang palaki
    // (1, 2, 4... hanggang 10 minuto) para hindi nito okupahin si Gemini at hindi mapuno ng error ang Voice Log.
    private var observeNetFails = 0
    private var observeNetBackoffUntil = 0L

    private fun observeTick() {
        val now = System.currentTimeMillis()
        // Nag-hang ang paghihintay ng frame? Bitawan.
        if (observeInFlight && now - observeInFlightSince > 15_000L) {
            observeInFlight = false
            if (pendingVisionCapture === observeCaptureCallback) pendingVisionCapture = null
        }
        if (robotSleeping || gameModeActive) return                 // tulog o naglalaro - tahimik
        if (!observeEnabled || !geminiEnabled || geminiApiKey.isBlank()) return
        if (observeInFlight || geminiBusy || isSpeaking || elevenLabsBusy) return
        if (pendingVisionCapture != null || pendingPhotoCapture) return
        if (personSearchActive || navActive || navCalibrating || navTestMode || voiceOverrideActive) return
        if (wakeEnabled && now < awakeUntil) return                 // may kausap - wag sumabat
        if (now < pitReactionUntil) return                          // nagre-react sa pit
        if (now - lastMotionTime < 4000L) return                    // gumagalaw ang robot - malabo at iba ang eksena
        val minObserveSec = if (PerfMode.lowEnd) maxOf(observeIntervalSec, 45) else observeIntervalSec
        if (now - lastObserveCallTime < minObserveSec * 1000L) return
        if (now - lastGeminiRequestTime < geminiMinIntervalMs + 1000L) return
        if (now < geminiCooldownUntil) return
        if (now < observeNetBackoffUntil) return                     // mahina ang net kanina - pahinga muna
        if (geminiUsedToday() >= (geminiDailyLimit * observeDailyBudgetFraction).toInt()) return

        observeInFlight = true
        observeInFlightSince = now
        pendingVisionCapture = observeCaptureCallback   // ang susunod na frame ng camera (kahit anong mode)
    }

    /** main thread: nakuha na ang frame - nagbago ba ang eksena? kung oo, tanungin si Gemini. */
    private fun onObserveFrame(bitmap: Bitmap) {
        observeInFlight = false
        val now = System.currentTimeMillis()
        // Maaaring nagbago na ang kalagayan habang naghihintay ng frame
        if (!observeEnabled || !geminiEnabled || geminiBusy || isSpeaking || personSearchActive ||
            (wakeEnabled && now < awakeUntil)) return

        val sig = frameSignature(bitmap)
        val prev = lastObserveSignature
        val change = if (prev == null) 1f else signatureDiff(prev, sig)
        val personRecent = now - lastPersonSeenTime < 6000L
        val heartbeat = personRecent && now - lastObserveCallTime >= observeHeartbeatMs
        if (change < observeChangeThreshold && !heartbeat) return   // walang bago - hindi na tatawag

        geminiBusy = true
        lastGeminiRequestTime = now
        lastObserveCallTime = now
        lastObserveSignature = sig
        bumpGeminiCount()

        val recent = recentObservations.toList()
        val situation = buildGeminiSituation()
        val apiKey = geminiApiKey
        val model = geminiModel
        // I-compress sa background thread para hindi mabara ang UI
        cameraExecutor.execute {
            val b64 = try { bitmapToBase64Jpeg(scaleForVision(bitmap)) } catch (_: Throwable) { "" }
            geminiBrain.observe(
                apiKey = apiKey,
                model = model,
                imageBase64 = b64,
                recentComments = recent,
                situation = situation
            ) { result ->
                runOnUi {
                    geminiBusy = false
                    when (result) {
                        is GeminiBrain.Result.Ok -> {
                            observeNetFails = 0
                            val text = result.reply.text.trim()
                            val t = System.currentTimeMillis()
                            val stillQuiet = !isSpeaking && !personSearchActive && !(wakeEnabled && t < awakeUntil)
                            if (text.isNotEmpty() && stillQuiet && !isNearDuplicateObservation(text)) {
                                recentObservations.add(text)
                                while (recentObservations.size > 5) recentObservations.removeAt(0)
                                statusText.text = "👁️ Rustech: $text"
                                addVoiceLogEntry("👁️ kusang komento", text)
                                lastRobotReplyTime = t
                                speak(text)
                            }
                        }
                        is GeminiBrain.Result.Fail -> {
                            if (result.kind == GeminiBrain.FailKind.RATE_LIMIT ||
                                result.kind == GeminiBrain.FailKind.BUSY
                            ) {
                                geminiCooldownUntil = System.currentTimeMillis() + 60_000L
                            }
                            var note = ""
                            if (result.kind == GeminiBrain.FailKind.NETWORK) {
                                observeNetFails++
                                val waitMin = (1L shl (observeNetFails - 1).coerceAtMost(4)).coerceAtMost(10L)
                                observeNetBackoffUntil = System.currentTimeMillis() + waitMin * 60_000L
                                note = " • pahinga muna ng $waitMin min"
                            }
                            // Tahimik lang - hindi ito dapat mag-ingay ng error
                            addVoiceLogEntry("👁️ kusang komento", "failed [${result.kind}] ${result.detail}$note")
                        }
                    }
                }
            }
        }
    }

    private fun scaleForVision(src: Bitmap, maxSide: Int = if (PerfMode.lowEnd) 512 else 768): Bitmap {
        val longSide = maxOf(src.width, src.height)
        if (longSide <= maxSide) return src
        val ratio = maxSide.toFloat() / longSide
        return Bitmap.createScaledBitmap(src, (src.width * ratio).toInt(), (src.height * ratio).toInt(), true)
    }

    /** Maliit (16x12) na grayscale na "fingerprint" ng frame para malaman kung nagbago ang eksena. */
    private fun frameSignature(bmp: Bitmap): IntArray {
        val w = 16
        val h = 12
        val small = Bitmap.createScaledBitmap(bmp, w, h, true)
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val c = small.getPixel(x, y)
            out[y * w + x] = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
        }
        if (small !== bmp) small.recycle()
        return out
    }

    /** 0..1: gaano nagbago ang eksena (ibinabawas ang pagbabago ng liwanag para hindi malinlang ng auto-exposure). */
    private fun signatureDiff(a: IntArray, b: IntArray): Float {
        if (a.size != b.size) return 1f
        val ma = a.average()
        val mb = b.average()
        var sum = 0.0
        for (i in a.indices) sum += Math.abs((a[i] - ma) - (b[i] - mb))
        return (sum / a.size / 255.0).toFloat()
    }

    private fun isNearDuplicateObservation(text: String): Boolean {
        fun words(s: String) = s.lowercase().filter { it.isLetterOrDigit() || it.isWhitespace() }
            .split(Regex("\\s+")).filter { it.length > 2 }.toSet()
        val w = words(text)
        if (w.isEmpty()) return true
        return recentObservations.any { old ->
            val o = words(old)
            val inter = w.intersect(o).size
            val union = w.union(o).size
            union > 0 && inter.toFloat() / union >= 0.7f
        }
    }

    // Mga utos na boses para i-on/i-off (lokal, hindi dumadaan kay Gemini)
    private val observeOnPhrases = listOf(
        "ikuwento mo ang nakikita mo", "ikwento mo ang nakikita mo", "ikuwento mo lahat ng nakikita mo",
        "ikwento mo lahat ng nakikita mo", "sabihin mo lahat ng nakikita mo", "sabihin mo ang lahat ng nakikita mo",
        "magkomento ka sa nakikita mo", "magkuwento ka ng nakikita mo", "magkwento ka ng nakikita mo"
    )
    private val observeOffPhrases = listOf(
        "huwag ka nang magkomento", "wag ka nang magkomento", "huwag mo nang ikuwento", "wag mo nang ikwento",
        "wag mo nang ikuwento", "tigil komento", "tama na ang komento", "tumigil ka sa pagkokomento",
        "huwag kang magkomento", "wag kang magkomento"
    )

    private fun tryHandleObserveToggleCommand(candidates: List<String>): String? {
        val on = candidates.any { t -> observeOnPhrases.any { t.contains(it) } }
        val off = candidates.any { t -> observeOffPhrases.any { t.contains(it) } }
        if (!on && !off) return null
        if (off) {
            observeEnabled = false
            speak(tr("Sige, tatahimik na ako sa mga nakikita ko."))
            return "kusang paningin: OFF"
        }
        if (!geminiEnabled || geminiApiKey.isBlank()) {
            speak(tr("Kailangan munang naka-ON ang Gemini para makapagkuwento ako."))
            return "kusang paningin: kailangan ng Gemini"
        }
        observeEnabled = true
        lastObserveCallTime = 0L
        lastObserveSignature = null   // magkomento agad sa susunod na silip
        speak(tr("Sige, ikukuwento ko ang lahat ng nakikita ko."))
        return "kusang paningin: ON"
    }

    private fun showObserveDialog() {
        val sw = Switch(this).apply {
            text = tr("👁️  Kusang ikuwento ang nakikita (tao at ginagawa nila, mga bagay)")
            isChecked = observeEnabled
            setPadding(0, 16, 0, 16)
        }
        val note = TextView(this).apply {
            text = tr("Gumagamit ng Gemini + camera. Magkokomento lang kapag may BAGONG nakita (may pumasok, may ginagawa, may bagong bagay), hindi uulit-ulitin ang sinabi na, at tatahimik kapag may kausap o gumagalaw ang robot. Bawat komento ay 1 Gemini request (kasama sa daily limit; titigil sa 70% para may matira sa usapan). Boses: \"ikuwento mo ang nakikita mo\" / \"wag ka nang magkomento\".")
            textSize = 12f
            setPadding(0, 0, 0, 24)
        }
        val intervalLabel = TextView(this).apply {
            text = tr("Pinakamaikling pagitan ng mga komento (segundo, 8-600):")
        }
        val intervalInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(observeIntervalSec.toString())
        }
        val curiositySw = Switch(this).apply {
            text = tr("💬  Kusang Usisa (magtatanong siya ng kung ano-ano kapag may kaharap at tahimik, para may kuwentuhan)")
            isChecked = curiosityEnabled
            setPadding(0, 40, 0, 16)
        }
        val curiosityNote = TextView(this).apply {
            text = tr("Gumagana lang kapag naka-ON ang Gemini. Magtatanong lang kapag may kaharap nang mahigit isang minuto at tahimik na ng mga 2-3 minuto; tatahimik kapag may kausap, tulog, o gumagalaw. Bawat tanong ay 1 Gemini request (titigil sa 60% ng daily limit). Kapag sumagot ka, alam niya kung ano ang tinanong niya.")
            textSize = 12f
            setPadding(0, 0, 0, 24)
        }
        val curiosityLabel = TextView(this).apply {
            text = tr("Pagitan ng mga tanong (minuto, 2-120):")
        }
        val curiosityInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(curiosityIntervalMin.toString())
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 16)
            addView(sw)
            addView(note)
            addView(intervalLabel)
            addView(intervalInput)
            addView(curiositySw)
            addView(curiosityNote)
            addView(curiosityLabel)
            addView(curiosityInput)
        }
        ModernDialog()
            .setTitle(tr("👁️ Kusang Paningin"))
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton(tr("I-save")) { _, _ ->
                observeEnabled = sw.isChecked
                intervalInput.text.toString().toIntOrNull()?.let { observeIntervalSec = it }
                curiosityEnabled = curiositySw.isChecked
                curiosityInput.text.toString().toIntOrNull()?.let { curiosityIntervalMin = it }
                curiosityNextAt = 0L   // ulitin ang bilang ng pagitan
                if (observeEnabled) {
                    lastObserveCallTime = 0L
                    lastObserveSignature = null
                }
                statusText.text = if (observeEnabled) tr("👁️ Kusang paningin: naka-on") else tr("👁️ Kusang paningin: naka-off")
            }
            .setNegativeButton("Cancel", null)
            .showImmersive()
    }

    // ======================= KUSANG USISA (kuwentuhan) =======================
    // Kapag naka-ON ang Gemini at may kaharap na tao na matagal nang tahimik, magtatanong si Rustech ng kung
    // ano-ano (galing sa bank ng mga tanong sa ConversationStarters.kt) para may kuwentuhan - hindi lang siya
    // sumasagot kapag kinausap. Si Gemini ang nagsasabi nito sa sarili niyang salita (kaya iba-iba ang dating),
    // at kapag sumagot ka, alam ni Gemini kung ano ang tinanong niya (nakasulat sa history).
    // Hindi ito gagana kapag: tulog, naglalaro, may kausap, naghahanap, gumagalaw, walang kaharap, o malapit nang
    // maubos ang daily limit ng Gemini. Boses: "wag ka nang magtanong" para i-off (sa dialog ng Kusang Paningin).
    private var curiosityEnabled: Boolean
        get() = prefs.getBoolean("curiosity_enabled", true)
        set(value) { prefs.edit().putBoolean("curiosity_enabled", value).apply() }
    private var curiosityIntervalMin: Int
        get() = prefs.getInt("curiosity_interval_min", 6).coerceIn(2, 120)
        set(value) { prefs.edit().putInt("curiosity_interval_min", value.coerceIn(2, 120)).apply() }

    private val curiosityHandler = Handler(android.os.Looper.getMainLooper())
    private var curiosityNextAt = 0L
    private var curiosityPresentSince = 0L
    private val curiosityPresenceMs = 60_000L          // gaano katagal nang may kaharap bago siya magtanong
    private val curiosityQuietMs = 150_000L            // gaano katagal nang walang usapan bago siya magtanong
    private val curiosityDailyBudgetFraction = 0.6f    // titigil sa 60% ng daily limit para may matira sa totoong usapan

    private val curiosityTickRunnable = object : Runnable {
        override fun run() {
            if (shuttingDown) return
            try { curiosityTick() } catch (_: Throwable) { /* hindi dapat mag-crash ang app dahil dito */ }
            curiosityHandler.postDelayed(this, 5000L)
        }
    }

    private fun curiosityTick() {
        val now = System.currentTimeMillis()
        // Subaybayan kung may kaharap nang tuloy-tuloy
        if (now - lastPersonSeenTime < 4000L) {
            if (curiosityPresentSince == 0L) curiosityPresentSince = now
        } else if (now - lastPersonSeenTime > 30_000L) {
            curiosityPresentSince = 0L
        }
        if (!curiosityEnabled || !geminiEnabled || geminiApiKey.isBlank()) return
        if (robotSleeping || gameModeActive || isSpeaking || alarmRinging || elevenLabsBusy || geminiBusy) return
        if (personSearchActive || navActive || navCalibrating || navTestMode || voiceOverrideActive) return
        if (observeInFlight || pendingVisionCapture != null || pendingPhotoCapture || queuedGeminiCandidates != null) return
        if (wakeEnabled && now < awakeUntil) return                  // may kausap - wag sumabat
        if (now < pitReactionUntil) return
        if (now - lastMotionTime < 8000L) return
        if (curiosityPresentSince == 0L || now - curiosityPresentSince < curiosityPresenceMs) return
        if (now - maxOf(lastUserTalkTime, lastRobotReplyTime) < curiosityQuietMs) return
        if (now - lastObserveCallTime < 45_000L) return              // kakakomento lang sa nakikita
        if (now - lastGeminiRequestTime < geminiMinIntervalMs + 1000L) return
        if (now < geminiCooldownUntil) return
        if (geminiUsedToday() >= (geminiDailyLimit * curiosityDailyBudgetFraction).toInt()) return
        if (curiosityNextAt == 0L) {
            // Unang beses: maghintay muna ng kalahating pagitan bago ang unang tanong
            curiosityNextAt = now + curiosityIntervalMin * 30_000L
            return
        }
        if (now < curiosityNextAt) return

        curiosityNextAt = now + (curiosityIntervalMin * 60_000L * (0.8 + Math.random() * 0.6)).toLong()
        askCuriosityQuestion(now)
    }

    private fun askCuriosityQuestion(now: Long) {
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val starter = ConversationStarters.pick(hour)
        val name = currentRecognizedName?.takeIf { it.isNotBlank() && now - lastPersonSeenTime < 6000L }
        val fact = if (name != null && geminiMemoryEnabled)
            robotMemory.factsFor(name).randomOrNull()?.replace('"', '\'')?.take(120) else null
        val cue = buildString {
            append("Matagal-tagal na kayong tahimik ng taong kaharap mo at gusto mo siyang kuwentuhan. ")
            append("Magtanong ka sa kanya, sa sarili mong salita at paraan, batay sa ideyang ito: \"${starter.text}\". ")
            if (name != null) append("(Kilala mo siya: $name - tawagin mo siya sa pangalan kung bagay.) ")
            if (fact != null) append("Alam mo na tungkol sa kanya: \"$fact\" - gamitin lang kung bagay sa tanong (opsyonal). ")
            append("Isang tanong lang, natural, parang kaibigang usisero, hindi interogasyon, at tanong ang dulo.")
        }
        sayDynamicOrFallback(cue, tr(starter.text)) { spoken ->
            val t = System.currentTimeMillis()
            lastRobotReplyTime = t
            // Isulat sa history para alam ni Gemini kung ano ang tinanong niya kapag sumagot ka ("oo", "hindi", "adobo")
            geminiBrain.noteExchange("[kusa kang nagtanong sa kausap]", spoken)
            // Buksan ang wake window para makasagot ka kahit walang wake word
            if (wakeEnabled) awakeUntil = maxOf(awakeUntil, t + 25_000L)
            addVoiceLogEntry("💬 usisa", spoken.take(60))
        }
    }

    // ======================= MABILIS NA WAKE RESPONSE =======================
    // Dating delay: (1) hinihintay pa ng recognizer ang BUONG katahimikan bago ibigay ang final result,
    // (2) sunod-sunod ang ESP32 requests (STOP muna bago ang DFPlayer track) sa iisang pila, (3) ElevenLabs ay
    // may network round-trip kahit "Po?" lang, (4) may 500ms na hintay bago umikot.
    // Ngayon: kapag "Rustech" lang ang nasa PARTIAL result at hindi nagbabago nang ~0.3s, sasagot na AGAD
    // (hindi na hihintayin ang final result). Kapag dumating ang final at wake word lang pa rin, hindi na uulitin.
    @Volatile private var earlyAckPending = false
    private var earlyAckTime = 0L
    private var partialWakeText: String? = null
    private var partialWakeSeq = 0
    private val partialWakeStableMs = 300L
    private val earlyWakeHandler = Handler(android.os.Looper.getMainLooper())

    /** I-cancel ang naghihintay na maagang wake (dumating na ang final result / nagbago ang sinasabi). */
    private fun resetPartialWake() {
        partialWakeText = null
        partialWakeSeq++
    }

    /** Tinatawag sa main thread sa bawat partial result ng kahit anong engine. */
    private fun onPartialWakeCandidate(rawPartial: String) {
        if ((!wakeEnabled && !robotSleeping) || isSpeaking || shuttingDown || gameModeActive) return
        val text = rawPartial.trim()
        val wakeOnly = text.isNotEmpty() && stripWakeWord(text) == ""   // may wake word at WALANG kasunod
        if (!wakeOnly) {
            if (partialWakeText != null) resetPartialWake()   // nagpatuloy sa pagsasalita - hintayin ang final
            return
        }
        if (text == partialWakeText) return                   // hindi nagbago - tuloy lang ang naghihintay na timer
        partialWakeText = text
        val seq = ++partialWakeSeq
        earlyWakeHandler.postDelayed({
            if (seq != partialWakeSeq || shuttingDown || isSpeaking) return@postDelayed
            val now = System.currentTimeMillis()
            earlyAckPending = true
            earlyAckTime = now
            awakeUntil = now + wakeWindowSec * 1000L
            unlockWheelsOnWake(listOf(text))
            if (robotSleeping) wakeUpFromSleep(text, early = true) else performWakeAck(text, early = true)
        }, partialWakeStableMs)
    }

    /**
     * Wake word + utos sa iisang pangungusap. Kapag walang nakikitang tao, magsisimula ang hanap-tao
     * (tahimik - ang utos mismo ang sasagot). Hindi ito gagawin kung ang utos ay "hanapin mo ako" (may sarili
     * itong handler), "matulog ka" o "hinto". Ang movement/ESP32 action na utos ay kakansela sa paghahanap.
     */
    private fun startSearchOnWakeWithCommand(rawHeard: String, remainders: List<String>) {
        if (robotSleeping || shuttingDown) return
        val lowered = remainders.map { it.lowercase() }
        val sleepPhrases = sleepPhraseList()
        if (lowered.any { t ->
                findPersonPhrases.any { t.contains(it) } || sleepPhrases.any { t.contains(it) } ||
                    stopStems.any { t.contains(it) }
            }) return
        if (personSearchBlockedReason() == null) startPersonSearch(rawHeard, flashSearchEyes = false)
    }

    /** Ang aktwal na sagot sa wake word (mata + DFPlayer track/TTS + paghahanap ng tao). */
    private fun performWakeAck(rawHeard: String, early: Boolean) {
        noteInteraction("wake word")   // wake word = tunay na interaction -> reset ang sleep timer
        if (espSleepingLast) sendWakeEsp32()   // tulog ang ESP32 mismo: gisingin pabalik sa BOOT_WAIT
        statusText.text = tr("🔔 Gising - sabihin ang utos")
        flashWakeEyes()   // ang napili sa Wake Word settings (default: galit)
        // Walang nakikitang tao (hal. nakatalikod ang robot)? Hanapin muna ang tumatawag.
        val canSearch = personSearchBlockedReason() == null
        // UNA ang tunog/boses, BAGO ang anumang ibang request sa ESP32 (STOP/servo/ikot) - para hindi maghintay sa pila.
        val wakeTracks = wakeTrackList()
        if (wakeTracks.isNotEmpty() && dfPlayerAllowed()) {
            // DFPlayer mode (OFF ang Gemini at OFF ang app TTS): ang track ng robot ang sasagot
            sendWakeTrackPriority(wakeTracks.random())
        } else {
            speak(if (canSearch) tr("Po? Sandali, hahanapin kita.") else wakeReplyPicker.pick(wakeReplies))
        }
        // (Hindi pinapalitan ng "SEARCHING" ang eyes mood na pinili mo para sa wake word.)
        if (canSearch) startPersonSearch(rawHeard, flashSearchEyes = false)
        addVoiceLogEntry(rawHeard, if (early) "🔔 wake word (agad)" else "🔔 wake word")
    }

    // Sariling client/dispatcher para sa wake track: hindi maiipit sa mga movement/tracking request ng httpClient
    // (na maaaring puno kapag mabagal ang ESP32), at maikli ang timeout.
    private val wakeTrackClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .connectTimeout(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(2000, java.util.concurrent.TimeUnit.MILLISECONDS)
            .callTimeout(3000, java.util.concurrent.TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 2 })
            .build()
    }

    private fun sendWakeTrackPriority(track: Int) {
        if (!dfPlayerAllowed()) return
        markDfSpeaking(track)
        val request = Request.Builder()
            .url("$esp32BaseUrl/command?dir=PLAY&track=$track")
            .build()
        wakeTrackClient.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                runOnUi { addVoiceLogEntry("DFPlayer track $track", "HTTP FAILED: ${e.message}") }
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                if (!response.isSuccessful) {
                    runOnUi { addVoiceLogEntry("DFPlayer track $track", "HTTP ${response.code}") }
                }
                response.close()
            }
        })
    }

    private fun normWake(s: String): String = s.lowercase().filter { it.isLetter() }

    private fun wakeAliasSet(): Set<String> =
        (wakeAliasesRaw.split(',', ';', '\n').map { normWake(it) }.filter { it.length >= 3 } + "rustech").toSet()

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return dp[b.length]
    }

    private fun isWakeToken(joined: String, aliases: Set<String>): Boolean {
        if (joined.length < 3) return false
        if (joined in aliases) return true
        // Malapit sa "rustech" (hal. rastek, rustic): hanggang 2 pagkakamali, para sa mga salitang 5+ letra
        if (joined.length >= 5 && levenshtein(joined, "rustech") <= 2) return true
        // Malapit sa mahabang alias (hal. "prostat" ~ "prostate"): 1 pagkakamali lang
        return aliases.any { it.length >= 7 && levenshtein(joined, it) <= 1 }
    }

    /**
     * Hinahanap ang wake word sa unang salita (o pangalawa kung "hey/okay" ang una; kasama ang
     * dalawang magkatabing salita gaya ng "class tech"). Ibinabalik ang NATITIRANG teksto pagkatapos
     * nito ("" kung wake word lang), o null kung walang wake word.
     */
    private fun stripWakeWord(text: String): String? {
        val tokens = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        val aliases = wakeAliasSet()
        val maxStart = if (tokens[0].lowercase() in wakeFillers) 1 else 0
        for (start in 0..maxStart) {
            for (n in 2 downTo 1) {
                if (start + n > tokens.size) continue
                val joined = normWake(tokens.subList(start, start + n).joinToString(""))
                if (isWakeToken(joined, aliases)) {
                    return tokens.drop(start + n).joinToString(" ")
                }
            }
        }
        return null
    }

    /**
     * Ibinabalik ang mga alternative na ipoproseso (wala nang wake word), o null kung wala nang gagawin
     * (wake word lang ang sinabi, o natutulog ang robot at walang wake word).
     */
    private fun applyWakeGate(rawCandidates: List<String>, rawHeard: String): List<String>? {
        // Kagigising lang mula sa tulog (maaga, mula sa partial) at naka-OFF ang wake word sa settings:
        // huwag ipasa sa utos ang "Rustech" na final result.
        if (!wakeEnabled && earlyAckPending && System.currentTimeMillis() - earlyAckTime < 5000L) {
            val earlyRests = rawCandidates.map { stripWakeWord(it) }
            if (earlyRests.any { it != null }) {
                earlyAckPending = false
                val rem = earlyRests.filterNotNull().filter { it.isNotBlank() }
                return if (rem.isEmpty()) null else rem
            }
        }
        if (!wakeEnabled) {
            // Naka-OFF ang wake gate (hindi kailangan ng "Rustech" para sa utos), PERO kapag sinabi mo pa rin
            // ang "Rustech" at wala siyang nakikitang tao (nakatalikod), hahanapin ka niya - hindi mo na
            // kailangang sabihin ang "hanapin mo ako".
            val offRests = rawCandidates.map { stripWakeWord(it) }
            if (offRests.any { it != null }) {
                val offRem = offRests.filterNotNull().filter { it.isNotBlank() }
                if (offRem.isEmpty()) {
                    if (personSearchBlockedReason() == null) {
                        performWakeAck(rawHeard, early = false)   // "Po? Sandali, hahanapin kita." + hanap-tao
                        return null
                    }
                } else {
                    startSearchOnWakeWithCommand(rawHeard, offRem)
                }
            }
            return rawCandidates
        }
        val now = System.currentTimeMillis()
        val windowMs = wakeWindowSec * 1000L

        val rests = rawCandidates.map { stripWakeWord(it) }
        if (rests.any { it != null }) {
            awakeUntil = now + windowMs
            // Nasagot na ba agad (mula sa partial result) ang wake word na ito?
            val ackedEarly = earlyAckPending && now - earlyAckTime < 5000L
            earlyAckPending = false
            val remainders = rests.filterNotNull().filter { it.isNotBlank() }
            if (remainders.isEmpty()) {
                // "Rustech" lang - gising na, hintayin ang utos
                if (ackedEarly) {
                    addVoiceLogEntry(rawHeard, "🔔 wake word (nasagot na agad)")
                } else {
                    performWakeAck(rawHeard, early = false)
                }
                return null
            }
            // May kasamang utos ("Rustech, kumusta ka?"): kung wala siyang nakikitang tao (nakatalikod),
            // umikot na rin para hanapin ka habang sinasagot/ginagawa ang utos.
            startSearchOnWakeWithCommand(rawHeard, remainders)
            return remainders
        }
        if (now < awakeUntil) {
            awakeUntil = now + windowMs   // bawat tinanggap na utos ay nagpapahaba ng window
            return rawCandidates
        }
        addVoiceLogEntry(rawHeard, "na-ignore (walang wake word)")
        return null
    }

    /** Tinawag ang wake word = tapos na ang "huwag kang malikot" mode. */
    private fun unlockWheelsOnWake(heard: List<String>) {
        // "Rustech, huwag kang malikot" sa iisang pangungusap: huwag mag-unlock (ila-lock din lang)
        val isLockCommand = heard.any {
            val t = it.lowercase()
            (t.contains("likot") || t.contains("magalaw")) && Regex("\\b(huwag|wag)\\b").containsMatchIn(t)
        }
        if (!isLockCommand && heard.any { stripWakeWord(it) != null }) sendCommandToEsp32("STAY_OFF")
    }

    private fun handleVoiceCommand(rawCandidates: List<String>) {
        val rawHeard = rawCandidates.firstOrNull() ?: return
        unlockWheelsOnWake(rawCandidates)

        // SLEEP MODE: tulog ang robot - ang wake word LANG ang papansinin, KAHIT naka-OFF ang wake word sa settings.
        var wokeWithCommand: List<String>? = null
        if (robotSleeping) {
            val sleepRests = rawCandidates.map { stripWakeWord(it) }
            if (sleepRests.none { it != null }) {
                addVoiceLogEntry(rawHeard, "😴 natutulog (walang wake word)")
                return
            }
            wakeUpFromSleep(rawHeard, early = false)
            val rem = sleepRests.filterNotNull().filter { it.isNotBlank() }
            if (rem.isEmpty()) return            // "Rustech" lang - gising na
            if (hasStopWord(rem)) {
                addVoiceLogEntry(rawHeard, doVoiceStop(rem))
                return
            }
            wokeWithCommand = rem                // may kasamang utos ("Rustech, kumusta?") - ituloy
        }

        // GAME MODE: naglalaro - ang "ayaw ko na maglalaro" LANG ang papansinin (hindi kailangan ng wake word)
        if (gameModeActive) {
            val exitPhrases = phraseList(gameExitPhrasesRaw) +
                (if (gameKind == GameKind.CHESS) chessCoach.exitPhrases() else emptyList())
            if (exitPhrases.isNotEmpty() && rawCandidates.any { t -> exitPhrases.any { t.lowercase().contains(it) } }) {
                addVoiceLogEntry(rawHeard, "🎮 labas sa laro")
                exitGameMode("voice")
            } else {
                addVoiceLogEntry(rawHeard, "🎮 naglalaro (hindi pinansin)")
            }
            return
        }

        // 0) KALIGTASAN: STOP ang pinakaunang tsine-check sa LAHAT ng alternatives, bago ang Gemini,
        // custom commands, o kahit anong ibang pagtutugma - lokal at agad, hindi dumadaan sa internet.
        // HINDI kailangan ng wake word ang STOP - gumagana ito PALAGI.
        if (hasStopWord(rawCandidates)) {
            noteInteraction("hinto")   // "hinto" = tunay na interaction -> reset ang sleep timer
            addVoiceLogEntry(rawHeard, doVoiceStop(rawCandidates))
            if (wakeEnabled) awakeUntil = System.currentTimeMillis() + wakeWindowSec * 1000L
            return
        }

        // 0b) WAKE WORD: natutulog ang robot hangga't walang "Rustech" (o alias nito)
        val candidates = wokeWithCommand ?: applyWakeGate(rawCandidates, rawHeard) ?: return
        val heardText = candidates.firstOrNull() ?: return
        // Kapag naka-ON ang wake word, ang paglampas sa gate = kinausap talaga ang robot. Kapag naka-OFF, lahat ng
        // narinig ay lumalampas - kaya HINDI ito binibilang (baka ingay/usapan lang sa paligid) maliban kung may
        // wake word o tumugma sa lokal na utos (tingnan sa ibaba).
        if (wakeEnabled || candidates.any { stripWakeWord(it) != null }) noteInteraction("utos (wake gate)")

        // "huwag kang malikot" / "power meter" - mauuna sa Gemini at sa ibang utos
        tryHandleRobotModeCommand(candidates)?.let { result ->
            noteInteraction("lokal na utos")
            addVoiceLogEntry(heardText, result)
            return
        }

        // "hanapin mo ako" / "humarap ka" - lokal (gumagana kahit naka-off ang Gemini)
        tryHandleFindPersonCommand(candidates)?.let { result ->
            noteInteraction("lokal na utos")
            addVoiceLogEntry(heardText, result)
            return
        }

        // "ikuwento mo ang nakikita mo" / "wag ka nang magkomento" - i-on/i-off ang kusang paningin
        tryHandleObserveToggleCommand(candidates)?.let { result ->
            noteInteraction("lokal na utos")
            addVoiceLogEntry(heardText, result)
            return
        }

        // "matulog ka muna" - sleep mode (lokal; mauuna sa Gemini)
        tryHandleSleepCommand(candidates)?.let { result ->
            noteInteraction("lokal na utos")
            addVoiceLogEntry(heardText, result)
            return
        }

        // "mag laro tayo" - Game Mode (lokal; mauuna sa Gemini)
        tryHandleGameStartCommand(candidates)?.let { result ->
            noteInteraction("lokal na utos")
            addVoiceLogEntry(heardText, result)
            return
        }

        // "set alarm to 7pm" / "cancel alarm" / "anong alarm ko" - lokal (ang ESP32 ang may hawak ng alarm)
        tryHandleAlarmCommand(candidates)?.let { result ->
            noteInteraction("lokal na utos")
            addVoiceLogEntry(heardText, result)
            return
        }

        val useGemini = geminiEnabled && geminiApiKey.isNotBlank() &&
            System.currentTimeMillis() >= geminiCooldownUntil &&
            geminiUsedToday() < geminiDailyLimit

        // Walang Gemini (naka-off, walang key, o cooldown): dating lokal na behavior.
        if (!useGemini) {
            val reason = when {
                !geminiEnabled -> ""
                geminiApiKey.isBlank() -> tr(" (walang Gemini API key)")
                geminiUsedToday() >= geminiDailyLimit -> tr(" (naabot ang daily limit ng Gemini)")
                else -> " (Gemini cooldown)"
            }
            val localResult = processVoiceCommand(candidates)
            if (localResult != "walang tumugma") noteInteraction("lokal na utos")
            addVoiceLogEntry(heardText, localResult + reason)
            return
        }

        // (Ang STOP ay hawak na sa pinakataas ng function na ito - step 0.)

        // 1b) Display switch (camera/mata) - lokal din, hindi kailangan ng Gemini.
        tryHandleDisplayCommand(candidates)?.let { result ->
            noteInteraction("lokal na utos")
            addVoiceLogEntry(heardText, result)
            return
        }

        // 1c) "Take a picture" - lokal din, hindi kailangan ng Gemini.
        tryHandlePhotoCommand(candidates)?.let { result ->
            noteInteraction("lokal na utos")
            addVoiceLogEntry(heardText, result)
            return
        }

        // 2) Maiikling eksaktong utos (hal. "sayaw", "abante") - lokal at instant, gaya ng dati.
        val exact = findExactCustomCommand(candidates)
        if (exact != null) {
            flashCommandEyes(exact)
            speak(exact.randomReply())
            if (exact.action.isNotBlank()) executeEsp32Actions(exact.action, userCommand = true)
            noteInteraction("custom command")
            addVoiceLogEntry(heardText, "custom: \"${exact.trigger}\"")
            return
        }

        // 2b) Vision question (hal. "ano nakikita mo", "ano ginagawa ko") - hiwalay na Gemini
        // call na may kasamang larawan mula sa camera.
        tryHandleVisionCommand(candidates)?.let { result ->
            noteInteraction("lokal na utos")
            addVoiceLogEntry(heardText, result)
            return
        }

        // 3) Lahat ng iba - kay Rustech (Gemini) na.
        // Masyadong maikli (hal. "ah", "eh" mula sa ingay) - huwag nang gumastos ng Gemini call.
        if (!isAcceptableShortReply(heardText)) {
            addVoiceLogEntry(heardText, "na-ignore (masyadong maikli)")
            return
        }
        if (geminiBusy) {
            queueGeminiUtterance(candidates, heardText, "nag-iisip pa si Rustech")
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastGeminiRequestTime < geminiMinIntervalMs) {
            queueGeminiUtterance(candidates, heardText, "masyadong mabilis")
            return
        }
        askGemini(candidates)
    }

    /**
     * "ipakita mo ang camera" / "mag-switch sa camera" -> lumipat ang DISPLAY papuntang camera preview.
     * "balik sa mata" / "ipakita ang mata" -> bumalik sa RoboEyes. Ito ang parehong toggle na nasa
     * Menu > Display switch - hindi ito tinanggal, dalawa lang ang paraan papuntang parehong setting.
     */
    private fun tryHandleDisplayCommand(candidates: List<String>): String? {
        for (text in candidates) {
            val mentionsCamera = text.contains("camera") || text.contains("kamera")
            val mentionsEyes = hasWord(text, "mata", "eyes", "roboeyes")
            val hasSwitchIntent = text.contains("ipakita") || text.contains("ilagay") || text.contains("ilipat") || text.contains("switch") ||
                text.contains("palitan") || text.contains("lumipat") || text.contains("tignan") ||
                text.contains("balik")

            if (mentionsCamera && hasSwitchIntent) {
                showRoboEyes = false
                applyDisplayMode()
                playTransitionCue("ipakita ang camera", "dfplayer play 47", tr("Sige, ipapakita ko na ang camera."))
                return "display: camera"
            }
            if (mentionsEyes && hasSwitchIntent) {
                showRoboEyes = true
                applyDisplayMode()
                speakTransitionCue("balik sa mata", tr("Sige, babalik na sa mata."))
                return "display: eyes"
            }
        }
        return null
    }

    /** Custom command na halos eksakto ang sinabi (hindi kasama sa mahabang usapan). */
    private fun findExactCustomCommand(candidates: List<String>): CommandStore.VoiceCommand? {
        for (text in candidates) {
            val cmd = commandStore.findMatch(text) ?: continue
            val words = text.trim().split(Regex("\\s+")).size
            val triggerWords = cmd.triggerVariants()
                .filter { text.contains(it) }
                .maxOfOrNull { it.trim().split(Regex("\\s+")).size } ?: continue
            if (words <= triggerWords + 1) return cmd
        }
        return null
    }

    private fun askGemini(candidates: List<String>) {
        val heardText = candidates.first()
        lastUserTalkTime = System.currentTimeMillis()
        geminiBusy = true
        lastGeminiRequestTime = System.currentTimeMillis()
        bumpGeminiCount()
        statusText.text = tr("🧠 Nag-iisip... ({0})", heardText)
        roboEyesView.flashMood(RoboEyesView.Mood.THINKING, 20_000L)

        geminiBrain.ask(
            apiKey = geminiApiKey,
            model = geminiModel,
            heard = candidates.take(3),
            situation = buildGeminiSituation()
        ) { result ->
            runOnUi {
                geminiBusy = false
                when (result) {
                    is GeminiBrain.Result.Ok -> onGeminiReply(heardText, result.reply)
                    is GeminiBrain.Result.Fail -> onGeminiFail(candidates, result)
                }
            }
        }
    }

    /**
     * "ano nakikita mo", "ano ginagawa ko", atbp -> hiwalay na Gemini call (geminiBrain.see())
     * na may kasamang aktwal na larawan mula sa camera - hindi ito bahagi ng regular na
     * usapan/history, kaya hiwalay ito sa normal na askGemini().
     */
    private fun tryHandleVisionCommand(candidates: List<String>): String? {
        val question = candidates.firstOrNull { text -> visionTriggerPhrases.any { text.contains(it) } }
            ?: return null

        if (geminiBusy) return "na-ignore (nag-iisip pa si Rustech)"
        val now = System.currentTimeMillis()
        if (now - lastGeminiRequestTime < geminiMinIntervalMs) return "na-ignore (masyadong mabilis)"

        askGeminiVision(question)
        return "gemini_vision: \"$question\""
    }

    private fun askGeminiVision(question: String) {
        geminiBusy = true
        lastGeminiRequestTime = System.currentTimeMillis()
        bumpGeminiCount()
        statusText.text = tr("👁️ Tumitingin... ({0})", question)
        roboEyesView.flashMood(RoboEyesView.Mood.THINKING, 20_000L)

        // Kailangan ng live camera view para may makuhang larawan - lumipat muna papuntang
        // camera kung nasa mata (RoboEyes) pa, gamit ang parehong transition cue.
        if (showRoboEyes) {
            showRoboEyes = false
            applyDisplayMode()
            playTransitionCue("ipakita ang camera", "dfplayer play 47", tr("Sandali lang, tumitingin ako..."))
        }

        pendingVisionCapture = { bitmap ->
            val imageBase64 = bitmapToBase64Jpeg(bitmap)
            geminiBrain.see(
                apiKey = geminiApiKey,
                model = geminiModel,
                imageBase64 = imageBase64,
                question = question,
                situation = buildGeminiSituation()
            ) { result ->
                runOnUi {
                    geminiBusy = false
                    when (result) {
                        is GeminiBrain.Result.Ok -> onGeminiReply(question, result.reply, allowAction = false)
                        is GeminiBrain.Result.Fail -> onGeminiFail(listOf(question), result)
                    }
                    // Pagkatapos "makita" at masagot, bumalik ng tahimik sa mata (RoboEyes) -
                    // walang dagdag na cue/tunog dito, dahil nasabi na ang sagot mismo kanina.
                    returnToEyesAfterVision()
                }
            }
        }
    }

    private fun returnToEyesAfterVision() {
        rootLayout.postDelayed({
            if (!showRoboEyes) {
                showRoboEyes = true
                applyDisplayMode()
            }
        }, 6000)
    }

    /**
     * Sinusubukang gumawa ng BAGO at IBA-IBA na linya kay Gemini (geminiBrain.sayLine())
     * base sa isinalaysay na sitwasyon - para sa mga pagkakataon na dating parehong salita lang
     * palagi (greeting, transition cue). Kung naka-OFF ang Gemini, walang API key, busy pa sa
     * ibang request, naabot na ang daily limit, o nabigo ang request - gagamitin ang "fallback"
     * (yung orihinal na naka-hardcode na linya) sa halip, kaya laging may boses pa rin.
     */
    private val recentDynamicLines = ArrayList<String>()   // mga huling sinabi ni Gemini (para hindi umulit)
    private fun rememberDynamicLine(text: String) {
        synchronized(recentDynamicLines) {
            recentDynamicLines.add(text.take(160))
            while (recentDynamicLines.size > 8) recentDynamicLines.removeAt(0)
        }
    }

    private fun sayDynamicOrFallback(situationCue: String, fallback: String, onSpoken: ((String) -> Unit)? = null) {
        val now = System.currentTimeMillis()
        val canCallGemini = geminiEnabled && geminiApiKey.isNotBlank() && !geminiBusy &&
            now - lastGeminiRequestTime >= geminiMinIntervalMs &&
            now >= geminiCooldownUntil && geminiUsedToday() < geminiDailyLimit

        if (!canCallGemini) {
            speak(fallback)
            onSpoken?.invoke(fallback)
            return
        }

        geminiBusy = true
        lastGeminiRequestTime = now
        bumpGeminiCount()
        val askedAt = now
        val avoidLines = synchronized(recentDynamicLines) { recentDynamicLines.toList() }
        geminiBrain.sayLine(geminiApiKey, geminiModel, situationCue, recentLines = avoidLines) { result ->
            runOnUi {
                geminiBusy = false
                // Habang ginagawa ang linya, may nagsalita na o kinausap na si Rustech? Huwag nang isingit.
                if (isSpeaking || elevenLabsBusy || geminiBusy || queuedGeminiCandidates != null ||
                    lastUserTalkTime > askedAt || lastRobotReplyTime > askedAt) {
                    addVoiceLogEntry("💬 linya", "hindi na isiningit (may usapan)")
                    return@runOnUi
                }
                when (result) {
                    is GeminiBrain.Result.Ok -> {
                        val text = result.reply.text.trim()
                        val spoken = if (text.isNotEmpty()) text else fallback
                        speak(spoken)
                        rememberDynamicLine(spoken)
                        onSpoken?.invoke(spoken)
                    }
                    is GeminiBrain.Result.Fail -> {
                        speak(fallback)
                        onSpoken?.invoke(fallback)
                    }
                }
            }
        }
    }

    // Ang listahan ng Mga Utos na ipinakita kay Gemini (naka-numero). Ang "CMD:3" ay tumutukoy sa ika-3 dito.
    // Nauuna ang may kilos (action), para kasya sa prompt ang mahahalaga.
    @Volatile private var geminiCommandSnapshot: List<CommandStore.VoiceCommand> = emptyList()

    private fun geminiCommandList(): List<CommandStore.VoiceCommand> =
        commandStore.all().sortedByDescending { it.action.isNotBlank() }

    /** Mga built-in na kakayahan ng app na pinili ni Gemini (TAKE_PHOTO, LOOK, SLEEP, atbp.). */
    private fun runGeminiAppAction(action: String, heardText: String) {
        val navBusy = navActive || navCalibrating || navTestMode
        when (action) {
            "TAKE_PHOTO" -> takePictureWithTransition()
            "SHOW_CAMERA" -> { showRoboEyes = false; applyDisplayMode() }
            "SHOW_EYES" -> { showRoboEyes = true; applyDisplayMode() }
            "LOOK" -> rootLayout.postDelayed({ if (!geminiBusy && !shuttingDown) askGeminiVision(heardText) }, 300)
            "SLEEP" -> if (!navBusy) runAfterSpeech { enterSleepMode("gemini") }
            "PLAY_GAME" -> if (!navBusy) runAfterSpeech { enterGameMode("gemini") }
            "PLAY_CHESS" -> if (!navBusy) runAfterSpeech { enterGameMode("gemini", GameKind.CHESS) }
        }
    }

    private fun onGeminiReply(heardText: String, reply: GeminiBrain.Reply, allowAction: Boolean = true) {
        roboEyesView.clearFlash() // tapos na mag-isip
        val text = reply.text.trim()
        // Sa vision Q&A (allowAction = false), pinipilit nating "NONE" kahit ano pa ang ibalik
        // ni Gemini - puro impormasyon lang dapat ang sagot dito, hindi galaw/STOP papunta sa
        // ESP32 (na may sariling voice announcement ang ESP32 firmware kapag natanggap ang STOP).
        val action = if (allowAction) reply.action.uppercase() else "NONE"
        // TAKE_PHOTO at LOOK ay may sariling boses (transition cue / sagot ng vision) - huwag nang dobleng magsalita.
        val ownVoice = allowAction && (action == "TAKE_PHOTO" || action == "LOOK")

        if (text.isEmpty() && action == "NONE") {
            statusText.text = tr("[MIC] (hindi para sa akin) {0}", heardText)
            addVoiceLogEntry(heardText, "gemini: hindi pinansin")
            return
        }

        statusText.text = (if (reply.badge.isNotEmpty()) "${reply.badge} " else "") + "🤖 Rustech: $text"
        if (allowAction && geminiMemoryEnabled && reply.remember.isNotBlank()) {
            if (robotMemory.add(currentRecognizedName, reply.remember)) {
                addVoiceLogEntry("🧬 alaala", reply.remember.take(80))
            }
        }
        if (text.isNotEmpty()) {
            lastRobotReplyTime = System.currentTimeMillis()
            if (allowAction) applyGeminiMood(reply, text)
            if (!ownVoice) speak(text)
            // Ang sagot sa vision ("ano nakikita mo") ay hiwalay na call - isulat din sa history para
            // makapag-follow-up ka ("ano pa?", "anong kulay niya?").
            if (!allowAction) geminiBrain.noteExchange("[tumingin ka sa camera] $heardText", text)
        }
        if (allowAction && action == "FIND_PERSON") startPersonSearch(heardText)
        if (allowAction && action in GeminiBrain.APP_ACTIONS) runGeminiAppAction(action, heardText)

        // "CMD:n" = isa sa Mga Utos ni idol (hal. play music) - ang EKSAKTONG action na ginawa niya ang gagawin.
        val cmdNo = if (allowAction) GeminiBrain.CMD_ACTION.matchEntire(action)?.groupValues?.get(1)?.toIntOrNull() else null
        val cmd = cmdNo?.let { geminiCommandSnapshot.getOrNull(it - 1) }
        if (cmd != null && cmd.action.isNotBlank()) {
            flashCommandEyes(cmd)
            executeEsp32Actions(cmd.action, userCommand = true)
        }

        val espAction = when (action) {
            "NONE" -> null
            "FIND_PERSON" -> null
            "STOP" -> "FORCE_STOP"
            else -> when {
                action in GeminiBrain.ALLOWED_ACTIONS -> action
                // Smart home: tatanggapin LAMANG kung eksaktong action na ginawa mismo ni idol sa Mga Utos.
                // Hindi puwedeng mag-imbento si Gemini ng sariling HOME: action.
                isOwnerDefinedHomeAction(action) -> action
                else -> null
            }
        }
        if (espAction != null) {
            flashCommandEyes()
            executeEsp32Actions(espAction)
        }

        val cmdLabel = if (cmd != null) " → utos: \"${cmd.trigger.split("||").first().trim()}\"" else ""
        addVoiceLogEntry(heardText, "gemini${if (reply.badge.isNotEmpty()) " ${reply.badge}" else ""} → \"${text.take(70)}\" [$action${if (reply.mood.isNotEmpty()) "/${reply.mood}" else ""}]$cmdLabel")
    }

    private fun onGeminiFail(candidates: List<String>, fail: GeminiBrain.Result.Fail) {
        roboEyesView.clearFlash()
        roboEyesView.flashMood(RoboEyesView.Mood.SAD, 2500L) // malungkot kapag nabigo si Gemini
        val heardText = candidates.first()
        when (fail.kind) {
            GeminiBrain.FailKind.RATE_LIMIT -> geminiCooldownUntil = System.currentTimeMillis() + 20_000L
            // Puno ang lahat ng model sa Google (503) - mabilis bumalik ito, kaya maikling pahinga lang.
            GeminiBrain.FailKind.BUSY -> geminiCooldownUntil = System.currentTimeMillis() + 15_000L
            else -> {}
        }

        // Fallback: subukan ang dating lokal na pagtutugma para gumana pa rin ang mga utos.
        val local = processVoiceCommand(candidates)
        val label = "gemini FAILED [${fail.kind}] ${fail.detail}"
        addVoiceLogEntry(heardText, if (local == "walang tumugma") label else "$label → lokal: $local")

        if (local == "walang tumugma") {
            val now = System.currentTimeMillis()
            if (now - lastGeminiErrorSpeakTime > 15_000L) {
                lastGeminiErrorSpeakTime = now
                speak(
                    when (fail.kind) {
                        GeminiBrain.FailKind.RATE_LIMIT -> tr("Sandali lang, napagod ang utak ko. Mamaya ulit tayo mag-usap.")
                        GeminiBrain.FailKind.BUSY -> tr("Sandali lang, puno ng tao sa Google ngayon. Subukan ulit mamaya.")
                        GeminiBrain.FailKind.NETWORK -> tr("Wala akong signal ngayon, hindi ako makapag-isip nang malalim.")
                        GeminiBrain.FailKind.BAD_KEY -> tr("Mukhang may mali sa API key ko. Pakitingnan sa menu.")
                        GeminiBrain.FailKind.BLOCKED -> tr("Hmm, hindi ko masagot yan. Iba na lang.")
                        else -> tr("May gumulo sa utak ko. Ulitin mo nga.")
                    }
                )
            }
        }
    }

    /** OPM at "huwag kang malikot" - lokal palagi, kaya HINDI dapat umabot kay Gemini. */
    private fun tryHandleRobotModeCommand(candidates: List<String>): String? {
        // "power meter" / "opm mode" -> simulan ang OPM sa robot (hindi "opm" lang, baka OPM na kanta)
        if (candidates.any { val t = it.lowercase(); t.contains("power meter") || t.contains("opm mode") }) {
            opmSpokenRaw = null
            speak("Sige idol, sinusukat ko na.")
            sendCommandToEsp32("OPM")
            return "opm mode"
        }
        // "huwag kang malikot" = lock ang gulong; "pwede ka nang maglikot" = balik sa dati
        val heard = candidates.map { it.lowercase() }
        val bawal = Regex("\\b(huwag|wag)\\b")
        if (heard.any { bawal.containsMatchIn(it) && (it.contains("likot") || it.contains("magalaw")) }) {
            sendCommandToEsp32("STAY_ON")
            speak("Hindi ako maglilikot. Dito lang ako, maghihintay ng mga iuutos mo.")
            return "huwag malikot"
        }
        if (heard.any { !bawal.containsMatchIn(it) && (it.contains("maglikot") || it.contains("gumalaw ka na") ||
                    (it.contains("pwede") && it.contains("gumalaw"))) }) {
            sendCommandToEsp32("STAY_OFF")
            speak("Yehey! Pwede na ulit akong gumalaw.")
            return "pwede nang maglikot"
        }
        return null
    }

    private fun processVoiceCommand(candidates: List<String>): String {
        // STOP muna sa lahat ng alternatives - bago ang custom match o kaliwa/kanan (dati per-candidate
        // ang pagkakasunod, kaya "kaliwa" sa #1 ay nauuna sa "hinto" sa #2)
        if (hasStopWord(candidates)) return doVoiceStop(candidates)
        tryHandleDisplayCommand(candidates)?.let { return it }
        tryHandlePhotoCommand(candidates)?.let { return it }
        tryHandleRobotModeCommand(candidates)?.let { return it }
        for (text in candidates) {
            val custom = commandStore.findMatch(text)
            if (custom != null) {
                flashCommandEyes(custom)
                speak(custom.randomReply())
                if (custom.action.isNotBlank()) {
                    executeEsp32Actions(custom.action, userCommand = true)
                }
                return "custom: \"${custom.trigger}\""
            }

            when {
                hasWord(text, "kaliwa", "pakaliwa", "left") -> {
                    flashCommandEyes()
                    speak(tr("Lilikot sa kaliwa."))
                    sendTimedCommand("LEFT", voiceMovementDurationMs)
                    return "LEFT"
                }
                hasWord(text, "kanan", "pakanan", "right") -> {
                    flashCommandEyes()
                    speak(tr("Lilikot sa kanan."))
                    sendTimedCommand("RIGHT", voiceMovementDurationMs)
                    return "RIGHT"
                }
                text.contains("sino ako") || text.contains("sino po ako") || text.contains("sino ba ako") -> {
                    val name = currentRecognizedName
                    val reply = when {
                        name != null -> tr("Ikaw ay si {0}!", name)
                        appState == AppState.CAMERA -> tr("Hindi pa kita kilala. Pwede mo akong i-enroll.")
                        else -> tr("Wala akong nakikitang tao ngayon.")
                    }
                    speak(reply)
                    return "sino ako"
                }
                text.contains("sino ka") || text.contains("ano pangalan mo") ||
                text.contains("ano ngalan mo") || text.contains("ano name mo") ||
                text.contains("sino ka ba") || text.contains("pangalan mo") || text.contains("name mo") -> {
                    val RustechReplies = listOf(
                        tr("Ako ay si Rustech.. Ang laruan mo na ROBOT!"),
                        tr("Ako ay si Rustech, ang kaibigan mo!"),
                        tr("Ako si Rustech! Handang maglingkod at makipaglaro sa 'yo."),
                        tr("Rustech ang pangalan ko, ang paborito mong robot companion!"),
                        tr("Ako si Rustech, ang AI robot na laging handang tumulong sa 'yo!")
                    )
                    speak(RustechReplies.random())
                    return "sino ka"
                }
            }
        }
        return "walang tumugma"
    }

    private fun addVoiceLogEntry(heard: String, result: String) {
        voiceLog.add(0, Triple(System.currentTimeMillis(), heard, result))
        if (voiceLog.size > voiceLogMaxSize) {
            voiceLog.removeAt(voiceLog.size - 1)
        }
    }

    private fun showVoiceLogDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 24)
        }

        if (voiceLog.isEmpty()) {
            container.addView(TextView(this).apply {
                text = tr("Wala pang narinig na boses sa session na ito.")
                setPadding(0, 0, 0, 24)
            })
        } else {
            val timeFormat = SimpleDateFormat("hh:mm:ss a", Locale.getDefault())
            for ((timestamp, heard, result) in voiceLog) {
                container.addView(TextView(this).apply {
                    text = "${timeFormat.format(Date(timestamp))} — \"$heard\" → $result"
                    textSize = 12f
                    setPadding(0, 8, 0, 8)
                })
            }
        }

        val scrollView = ScrollView(this).apply { addView(container) }

        ModernDialog()
            .setTitle("🗒️ Voice Log")
            .setView(scrollView)
            .setPositiveButton("I-clear") { _, _ -> voiceLog.clear() }
            .setNegativeButton(tr("Isara"), null)
            .showImmersive()
    }

    /**
     * Nililista ang mga available na boses ng lokal na Android/Google TTS engine, para masubukan
     * at mapili ng user kung alin ang gusto - wala talagang direktang paraan ang Android para
     * malaman kung babae o lalaki ang isang boses bago ito i-preview (walang "gender" field ang
     * Voice class), kaya pakinggan muna bawat isa.
     */
    private fun showLocalVoiceDialog() {
        val engine = tts
        if (engine == null) {
            ModernDialog()
                .setTitle(tr("🗣️ Boses (Lokal na TTS)"))
                .setMessage(tr("Hindi pa handa ang lokal na TTS engine. Subukan ulit mamaya."))
                .setPositiveButton(tr("Sige"), null)
                .showImmersive()
            return
        }

        val allVoices = try { engine.voices?.toList() ?: emptyList() } catch (e: Exception) { emptyList() }
        if (allVoices.isEmpty()) {
            ModernDialog()
                .setTitle(tr("🗣️ Boses (Lokal na TTS)"))
                .setMessage(tr("Walang nakitang listahan ng boses sa TTS engine ng phone mo."))
                .setPositiveButton(tr("Sige"), null)
                .showImmersive()
            return
        }

        fun isFilipino(v: Voice) = v.locale.language in listOf("fil", "tl")
        val filipinoVoices = allVoices.filter { isFilipino(it) && !it.isNetworkConnectionRequired }
        val filipinoNetworkVoices = allVoices.filter { isFilipino(it) && it.isNetworkConnectionRequired }
        val otherVoices = allVoices.filter { !isFilipino(it) }.sortedBy { it.locale.toString() }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 24, 32, 16)
        }

        container.addView(TextView(this).apply {
            text = tr("I-tap ang ▶️ para pakinggan ang bawat boses. Kapag nahanap mo yung gusto mo, i-tap ang ✅ Piliin. (Walang paraan ang Android para malaman kung babae o lalaki ang boses nang hindi pinapakinggan muna.)")
            textSize = 12f
            setPadding(0, 0, 0, 20)
        })

        fun addVoiceRow(voice: Voice, label: String) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 8, 0, 8)
            }
            row.addView(TextView(this@MainActivity).apply {
                text = label
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                gravity = Gravity.CENTER_VERTICAL
            })
            row.addView(Button(this@MainActivity).apply {
                text = "▶️"
                textSize = 12f
                isAllCaps = false
                setOnClickListener {
                    val previous = engine.voice
                    engine.voice = voice
                    engine.speak(tr("Kumusta, ako si Rustech!"), TextToSpeech.QUEUE_FLUSH, null, "voice_preview")
                    // Ibalik ang dating gamit na boses pagkatapos ng ilang segundo - preview lang ito.
                    if (previous != null) {
                        rootLayout.postDelayed({ engine.voice = previous }, 3000)
                    }
                }
            })
            row.addView(Button(this@MainActivity).apply {
                text = tr("✅ Piliin")
                textSize = 12f
                isAllCaps = false
                setOnClickListener {
                    selectedTtsVoiceName = voice.name
                    engine.voice = voice
                    statusText.text = tr("🗣️ Napiling boses: {0}", voice.name)
                }
            })
            container.addView(row)
        }

        if (filipinoVoices.isNotEmpty()) {
            container.addView(TextView(this).apply {
                text = "🇵🇭 Filipino/Tagalog (offline):"
                textSize = 13f
                setPadding(0, 8, 0, 4)
            })
            filipinoVoices.forEach { addVoiceRow(it, it.name) }
        }
        if (filipinoNetworkVoices.isNotEmpty()) {
            container.addView(TextView(this).apply {
                text = tr("🇵🇭 Filipino/Tagalog (kailangan ng internet):")
                textSize = 13f
                setPadding(0, 16, 0, 4)
            })
            filipinoNetworkVoices.forEach { addVoiceRow(it, it.name) }
        }
        if (otherVoices.isNotEmpty()) {
            container.addView(TextView(this).apply {
                text = tr("🌐 Iba pang wika/boses (kung sakaling wala kang Filipino options):")
                textSize = 13f
                setPadding(0, 16, 0, 4)
            })
            otherVoices.take(30).forEach { addVoiceRow(it, "${it.locale} - ${it.name}") }
        }

        val scrollView = ScrollView(this).apply { addView(container) }

        ModernDialog()
            .setTitle(tr("🗣️ Boses (Lokal na TTS)"))
            .setView(scrollView)
            .setNegativeButton(tr("Isara")) { _, _ ->
                // Siguraduhing naka-apply ang napiling boses (hindi yung ginamit lang sa preview).
                if (selectedTtsVoiceName.isNotBlank()) {
                    val match = allVoices.firstOrNull { it.name == selectedTtsVoiceName }
                    if (match != null) engine.voice = match
                }
            }
            .showImmersive()
    }

    // ---------- TTS (Filipino voice gamit ang Android TextToSpeech / Google TTS) ----------

    private fun initTts(enginePackage: String?) {
        tts = if (enginePackage != null) {
            TextToSpeech(this, { status -> onTtsInit(status, enginePackage) }, enginePackage)
        } else {
            TextToSpeech(this) { status -> onTtsInit(status, null) }
        }
    }

    private fun onTtsInit(status: Int, enginePackage: String?) {
        if (status != TextToSpeech.SUCCESS) {
            // Walang Google TTS sa phone - gamitin ang default engine.
            if (enginePackage != null) {
                tts?.shutdown()
                initTts(null)
            }
            return
        }
        val engine = tts ?: return

        val filipinoOk = applyTtsLanguage()
        engine.setSpeechRate(ttsRate)
        engine.setPitch(ttsPitch)

        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                // Pang-ESP32 voice (synthesizeToFile) - hindi ito tumutunog sa phone, hindi dapat gumalaw ang mic
                if (utteranceId != null) espSynCallbacks.remove(utteranceId)?.let { it(true); return }
                // Huling piraso lang ng sagot ang nag-a-unpause ng mic.
                if (utteranceId?.endsWith("_last") == true) scheduleMicResume()
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId != null) espSynCallbacks.remove(utteranceId)?.let { it(false); return }
                scheduleMicResume()
            }
        })
        ttsReady = true

        if (!filipinoOk) {
            runOnUi {
                statusText.text = tr("⚠️ Walang Filipino voice ang TTS. I-install ang Filipino sa Settings > Text-to-speech (Google).")
            }
        }
    }

    // Kaunting pagitan bago ibalik ang mic para hindi marinig ng robot ang dulo ng sarili niyang boses.
    private fun scheduleMicResume() {
        runOnUi {
            ttsHandler.removeCallbacks(resumeMicRunnable)
            ttsHandler.postDelayed(resumeMicRunnable, 300L)
        }
    }

    // ======================= BOSES NG ROBOT (pitch at bilis ng TTS ng phone) =======================
    // Taasan ang pitch at bilisan nang kaunti = mas cute/cartoon na boses (parang maliit na robot).
    // Para sa boses ng PHONE lang (Google TTS). Ang ElevenLabs ay may sarili nitong boses/voice ID.
    private var ttsPitch: Float
        get() = prefs.getFloat("tts_pitch", 1.0f).coerceIn(0.5f, 2.0f)
        set(value) { prefs.edit().putFloat("tts_pitch", value.coerceIn(0.5f, 2.0f)).apply() }
    private var ttsRate: Float
        get() = prefs.getFloat("tts_rate", 1.0f).coerceIn(0.5f, 2.0f)
        set(value) { prefs.edit().putFloat("tts_rate", value.coerceIn(0.5f, 2.0f)).apply() }

    private fun applyTtsVoiceParams() {
        tts?.setPitch(ttsPitch)
        tts?.setSpeechRate(ttsRate)
    }

    private fun showRobotVoiceDialog() {
        val oldPitch = ttsPitch
        val oldRate = ttsRate

        fun toProgress(v: Float) = ((v - 0.5f) * 100f).toInt().coerceIn(0, 150)
        fun fromProgress(p: Int) = 0.5f + p / 100f

        val pitchLabel = TextView(this).apply { setPadding(0, 16, 0, 0) }
        val rateLabel = TextView(this).apply { setPadding(0, 16, 0, 0) }
        fun refreshLabels(pitch: Float, rate: Float) {
            pitchLabel.text = tr("Pitch (taas ng boses): {0}", String.format("%.2f", pitch))
            rateLabel.text = tr("Bilis: {0}", String.format("%.2f", rate))
        }

        val pitchBar = SeekBar(this).apply { max = 150; progress = toProgress(oldPitch) }
        val rateBar = SeekBar(this).apply { max = 150; progress = toProgress(oldRate) }
        val listener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                refreshLabels(fromProgress(pitchBar.progress), fromProgress(rateBar.progress))
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        }
        pitchBar.setOnSeekBarChangeListener(listener)
        rateBar.setOnSeekBarChangeListener(listener)
        refreshLabels(oldPitch, oldRate)

        fun preset(label: String, pitch: Float, rate: Float) = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener {
                pitchBar.progress = toProgress(pitch)
                rateBar.progress = toProgress(rate)
            }
        }
        val presetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(preset(tr("Normal"), 1.0f, 1.0f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(preset(tr("🤖 Cute"), 1.5f, 1.1f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(preset(tr("🐿️ Sobrang cute"), 1.8f, 1.2f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(preset(tr("Malalim"), 0.7f, 0.95f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }

        val testButton = Button(this).apply {
            text = tr("▶  Subukan ang boses")
            isAllCaps = false
            setOnClickListener {
                ttsPitch = fromProgress(pitchBar.progress)   // isinasave na para marinig agad (ibabalik kung Cancel)
                ttsRate = fromProgress(rateBar.progress)
                applyTtsVoiceParams()
                // Laging boses ng phone ang test, kahit naka-ON ang ElevenLabs
                ensureMaxMediaVolume()
                speakWithLocalTts(applyPronunciations(cleanForSpeech(tr("Kumusta! Ako si Rustech, ang robot mo."))))
            }
        }

        val elevenNote = TextView(this).apply {
            text = tr("⚠️ Naka-ON ang ElevenLabs, kaya iyon ang boses sa normal na usapan; ang boses ng phone ay gagamitin lang kapag nag-fail ito. Para laging marinig ang setting na ito, i-OFF ang ElevenLabs. Ang ▶ Subukan ay laging boses ng phone.")
            textSize = 12f
            setPadding(0, 16, 0, 0)
            visibility = if (elevenLabsEnabled && elevenLabsApiKey.isNotBlank()) View.VISIBLE else View.GONE
        }
        val hint = TextView(this).apply {
            text = tr("Taasan ang pitch (mga 1.5) at bilisan nang kaunti para sa cute na boses ng maliit na robot.")
            textSize = 12f
            setPadding(0, 0, 0, 8)
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 16)
            addView(hint)
            addView(presetRow)
            addView(pitchLabel)
            addView(pitchBar)
            addView(rateLabel)
            addView(rateBar)
            addView(testButton)
            addView(elevenNote)
        }

        ModernDialog()
            .setTitle(tr("🎚️ Boses ng Robot"))
            .setView(box)
            .setPositiveButton(tr("I-save")) { _, _ ->
                ttsPitch = fromProgress(pitchBar.progress)
                ttsRate = fromProgress(rateBar.progress)
                applyTtsVoiceParams()
                statusText.text = tr("Na-save ang boses ng robot")
            }
            .setNegativeButton("Cancel") { _, _ ->
                ttsPitch = oldPitch      // ibalik ang dati kung na-test lang
                ttsRate = oldRate
                applyTtsVoiceParams()
            }
            .showImmersive()
    }

    // ======================= BIGKAS NG MGA PANGALAN =======================
    // Ang TTS (phone o ElevenLabs) ang bumibigkas, hindi si Gemini - kaya ang solusyon ay palitan ang pagkaka-SPELL
    // ng salita bago ito basahin ng TTS ("Shantal" -> "Shan-tal"). Ang nakikita sa screen ay hindi nagbabago.
    // Isang linya bawat isa: Salita=Paano-bigkasin. Naka-edit sa Menu > Bigkas ng Pangalan.
    private val defaultPronunciations = "Shantal=Shan-tal"
    private var pronunciationsRaw: String
        get() = prefs.getString("tts_pronunciations", null) ?: defaultPronunciations
        set(value) { prefs.edit().putString("tts_pronunciations", value).apply() }

    private fun pronunciationPairs(): List<Pair<String, String>> =
        pronunciationsRaw.lines().mapNotNull { line ->
            val i = line.indexOf('=')
            if (i <= 0) null else line.substring(0, i).trim() to line.substring(i + 1).trim()
        }.filter { it.first.isNotEmpty() && it.second.isNotEmpty() }

    private fun applyPronunciations(text: String): String {
        var out = text
        for ((word, say) in pronunciationPairs()) {
            // buong salita lang, hindi sensitibo sa laki ng letra (kasama ang "Shantal's", "shantal!")
            out = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(word) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
                .replace(out, Regex.escapeReplacement(say))
        }
        return out
    }

    private fun showPronunciationDialog() {
        val note = TextView(this).apply {
            text = tr("Isang linya bawat pangalan: Salita=Paano-bigkasin. Halimbawa kung \"shantol\" ang bigkas ng robot sa Shantal, subukan ang Shan-tal, Shantahl, Shantaal, o Shan tal hanggang tumama. Hindi nagbabago ang nakasulat sa screen, ang boses lang.")
            textSize = 12f
            setPadding(0, 0, 0, 16)
        }
        val input = EditText(this).apply {
            hint = "Shantal=Shan-tal"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 4
            setText(pronunciationsRaw)
        }
        val testButton = Button(this).apply {
            text = tr("▶  Subukan ang unang linya")
            isAllCaps = false
            setOnClickListener {
                pronunciationsRaw = input.text.toString()   // isinasave na para marinig agad ang bago
                val word = pronunciationPairs().firstOrNull()?.first
                if (word == null) {
                    statusText.text = tr("Maglagay muna ng linya, hal. Shantal=Shan-tal")
                } else {
                    speak("Kumusta, $word!")
                }
            }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 16)
            addView(note)
            addView(input)
            addView(testButton)
        }
        ModernDialog()
            .setTitle(tr("🗣️ Bigkas ng Pangalan"))
            .setView(box)
            .setPositiveButton(tr("I-save")) { _, _ ->
                pronunciationsRaw = input.text.toString()
                statusText.text = tr("Na-save ang bigkas ng mga pangalan")
            }
            .setNegativeButton("Cancel", null)
            .showImmersive()
    }

    private fun cleanForSpeech(raw: String): String {
        return raw
            .replace(Regex("[\\x{1F000}-\\x{1FFFF}\\x{2600}-\\x{27BF}\\x{FE0F}]"), "")
            .replace(Regex("[*_#`~]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    // Hinahati sa maiikling piraso (bawat pangungusap) para mabilis magsimulang magsalita at natural ang pahinga.
    private fun splitForSpeech(text: String): List<String> {
        val sentences = text.split(Regex("(?<=[.!?…])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (sentence in sentences) {
            if (sb.isNotEmpty() && sb.length + sentence.length > 180) {
                out.add(sb.toString())
                sb.clear()
            }
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(sentence)
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out.flatMap { if (it.length > 3500) it.chunked(3500) else listOf(it) }
    }

    /**
     * @param force = true kapag preview/testing (hal. "Subukan ang reaksyon" sa Pit Sensor) -
     *                nagsasalita kahit naka-OFF ang App TTS, para may marinig agad sa test.
     */
    private fun speak(phrase: String, force: Boolean = false) {
        if (!force && !appTtsEnabled) return
        val clean = SpeechNumbers.toEnglish(applyPronunciations(cleanForSpeech(phrase)))   // lahat ng numero = English
        if (clean.isEmpty()) return

        // Nagsasalita habang gising? Ibalik ang follow-up window pagkatapos (tingnan ang resumeMicRunnable)
        if (wakeEnabled && System.currentTimeMillis() < awakeUntil) extendWakeOnResume = true

        // V5.6.0: boses sa ESP32 speaker (MAX98357A) kung naka-ON at maabot
        if (speakViaEsp(clean)) return

        ensureMaxMediaVolume()

        if (elevenLabsEnabled && elevenLabsApiKey.isNotBlank()) {
            speakWithElevenLabs(clean)
        } else {
            speakWithLocalTts(clean)
        }
    }

    /** Siguraduhing naka-max ang STREAM_MUSIC volume ng phone bago magsalita, kahit may ibang
     * app o proseso na nagpaliit dito - para gamit ang buong lakas ng volume slider. */
    private fun isWiredHeadphoneConnected(am: AudioManager): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { d ->
            d.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                d.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                d.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET
        }
    }

    private fun ensureMaxMediaVolume() {
        try {
            val am = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return
            // Huwag i-max kapag may naka-plug na earphone/headset - delikado sa tenga.
            // (Bluetooth speaker ay hindi kasama dito; tuloy ang max para sa robot speaker.)
            if (isWiredHeadphoneConnected(am)) return
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (am.getStreamVolume(AudioManager.STREAM_MUSIC) < max) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, max, 0)
            }
        } catch (e: Exception) {
            // hindi kritikal - basta hindi mag-crash
        }
    }

    // ======================= BOSES SA ESP32 (MAX98357A) =======================
    // Kapag naka-ON, ang boses (ElevenLabs o Android TTS) ay ginagawang PCM at ipinapadala sa ESP32 sa WiFi
    // (TCP 8765, tingnan ang EspVoiceClient / robot_voice.h) para doon patugtugin sa MAX98357A - mas malakas.
    // Kung hindi maabot ang ESP32, awtomatikong babalik sa boses ng phone (at susubukan ulit pagkalipas ng 30s).
    private val espVoice by lazy { EspVoiceClient() }
    private val espWork = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val espSynCallbacks = java.util.concurrent.ConcurrentHashMap<String, (Boolean) -> Unit>()
    @Volatile private var espVoiceFailUntil = 0L
    @Volatile private var espSpeakSeq = 0              // bawat bagong sagot ay may bagong numero; ang luma ay hindi na gagalaw
    @Volatile private var espVoiceReady = false      // galing sa /ping ("|VOX=1") - may voice module ang firmware
    private val espVoiceRate = 22050
    private var espVoiceEnabled: Boolean
        get() = prefs.getBoolean("esp_voice", false)
        set(value) { prefs.edit().putBoolean("esp_voice", value).apply() }

    private fun espVoiceHost(): String = esp32BaseUrl.removePrefix("http://").substringBefore(":")

    /** true = hinawakan na ng ESP voice ang pagsasalita; false = ituloy ang normal na boses ng phone. */
    private fun speakViaEsp(clean: String): Boolean {
        if (!espVoiceEnabled || System.currentTimeMillis() < espVoiceFailUntil) return false
        ttsHandler.removeCallbacks(resumeMicRunnable)
        isSpeaking = true
        setMicPaused(true)
        armMicWatchdog(clean, 25_000L)
        val useEleven = elevenLabsEnabled && elevenLabsApiKey.isNotBlank()
        val seq = ++espSpeakSeq
        obtainPcmForEsp(clean, useEleven) { pcm ->
            if (seq != espSpeakSeq) return@obtainPcmForEsp          // may mas bago nang sagot - itapon ito
            if (pcm == null) {
                runOnUi { espFallback(clean, useEleven, tr("walang nagawang audio"), blockEsp = false) }
            } else {
                sendPcmToEsp(pcm, clean, useEleven, seq, 0)
            }
        }
        return true
    }

    private fun espFallback(clean: String, useEleven: Boolean, reason: String, blockEsp: Boolean) {
        if (blockEsp) espVoiceFailUntil = System.currentTimeMillis() + 30_000L
        addVoiceLogEntry("ESP voice", "$reason - gamit muna ang boses ng phone")
        if (useEleven) speakWithElevenLabs(clean) else speakWithLocalTts(clean)
    }

    private fun obtainPcmForEsp(clean: String, useEleven: Boolean, cb: (PcmUtil.Pcm?) -> Unit) {
        if (!useEleven) {
            synthLocalPcm(clean, cb)
            return
        }
        fetchElevenMp3(clean) { mp3 ->
            if (mp3 == null) {
                synthLocalPcm(clean, cb)        // naubos/walang net ang ElevenLabs - lokal na boses pa rin, sa ESP32 pa rin
            } else {
                espWork.execute {
                    val pcm = PcmUtil.decodeToMono(mp3)
                    if (pcm == null) synthLocalPcm(clean, cb) else cb(pcm)
                }
            }
        }
    }

    private fun fetchElevenMp3(clean: String, cb: (ByteArray?) -> Unit) {
        val cached = readElevenCache(clean)
        if (cached != null) {
            cb(cached)
            return
        }
        val json = JSONObject().apply {
            put("text", clean)
            put("model_id", "eleven_multilingual_v2")
            put("voice_settings", JSONObject().apply {
                put("stability", 0.5)
                put("similarity_boost", 0.75)
            })
        }
        val request = Request.Builder()
            .url("https://api.elevenlabs.io/v1/text-to-speech/$elevenLabsVoiceId")
            .addHeader("xi-api-key", elevenLabsApiKey)
            .addHeader("Accept", "audio/mpeg")
            .post(json.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        ttsClient.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                addVoiceLogEntry("ElevenLabs TTS", "HTTP FAILED: ${e.message} - lokal na boses sa ESP32")
                cb(null)
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                val code = response.code
                val bytes = try {
                    if (response.isSuccessful) response.body?.bytes() else null
                } catch (e: Exception) {
                    null
                } finally {
                    response.close()
                }
                if (bytes != null && bytes.isNotEmpty()) {
                    writeElevenCache(clean, bytes)
                    cb(bytes)
                } else {
                    addVoiceLogEntry("ElevenLabs TTS", "HTTP $code - lokal na boses sa ESP32")
                    runOnUi { statusText.text = tr("⚠️ ElevenLabs error ({0}) - gamit muna lokal na TTS", code) }
                    cb(null)
                }
            }
        })
    }

    /** Gawing PCM (22050 Hz mono) ang boses ng Android TTS gamit ang synthesizeToFile (hindi tutunog sa phone). */
    private fun synthLocalPcm(clean: String, cb: (PcmUtil.Pcm?) -> Unit) {
        val engine = tts
        if (engine == null || !ttsReady) { cb(null); return }
        applyTtsVoiceParams()
        val chunks = splitForSpeech(clean)
        if (chunks.isEmpty()) { cb(null); return }

        val base = "espsyn_${System.currentTimeMillis()}"
        val ids = chunks.indices.map { "${base}_$it" }
        val files = ids.map { File(cacheDir, "$it.wav") }
        val remaining = java.util.concurrent.atomic.AtomicInteger(chunks.size)
        val failed = java.util.concurrent.atomic.AtomicBoolean(false)
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)

        fun finish() {
            if (!finished.compareAndSet(false, true)) return
            espWork.execute {
                try {
                    if (failed.get()) { cb(null); return@execute }
                    val parts = files.map { f -> if (f.exists()) PcmUtil.parseWav(f.readBytes()) else null }
                    if (parts.any { it == null }) { cb(null); return@execute }
                    val resampled = parts.map { PcmUtil.resample(it!!.samples, it.sampleRate, espVoiceRate) }
                    val out = ShortArray(resampled.sumOf { it.size })
                    var o = 0
                    for (r in resampled) { System.arraycopy(r, 0, out, o, r.size); o += r.size }
                    cb(PcmUtil.Pcm(out, espVoiceRate))
                } catch (e: Exception) {
                    cb(null)
                } finally {
                    files.forEach { it.delete() }
                }
            }
        }

        fun oneDone(ok: Boolean) {
            if (!ok) failed.set(true)
            if (remaining.decrementAndGet() <= 0) finish()
        }

        chunks.forEachIndexed { i, chunk ->
            espSynCallbacks[ids[i]] = { ok -> oneDone(ok) }
            val r = engine.synthesizeToFile(chunk, null, files[i], ids[i])
            if (r != TextToSpeech.SUCCESS) {
                espSynCallbacks.remove(ids[i])
                oneDone(false)
            }
        }
        // Proteksyon: kung hindi tumugon ang TTS engine
        ttsHandler.postDelayed({
            if (!finished.get()) {
                ids.forEach { espSynCallbacks.remove(it) }
                failed.set(true)
                finish()
            }
        }, 15_000L)
    }

    private fun sendPcmToEsp(pcm: PcmUtil.Pcm, clean: String, useEleven: Boolean, seq: Int, attempt: Int) {
        val shorts = PcmUtil.normalize(PcmUtil.resample(pcm.samples, pcm.sampleRate, espVoiceRate))
        val bytes = PcmUtil.toLittleEndianBytes(shorts)
        val durMs = bytes.size * 1000L / (espVoiceRate * 2L)
        runOnUi {
            // Eksaktong tantiya ng haba ng pagsasalita (ang 'D' mula sa ESP32 ang karaniwang magbabalik ng mic)
            ttsHandler.removeCallbacks(resumeMicRunnable)
            ttsHandler.postDelayed(resumeMicRunnable, durMs + 6_000L)
        }
        espVoice.send(espVoiceHost(), bytes, espVoiceRate) { outcome ->
            runOnUi {
                if (seq != espSpeakSeq) return@runOnUi              // luma na ito - may bago nang sagot
                when (outcome) {
                    is EspVoiceClient.Outcome.Done -> {
                        ttsHandler.removeCallbacks(resumeMicRunnable)
                        ttsHandler.postDelayed(resumeMicRunnable, 450L)   // hayaang mawala ang echo ng speaker bago makinig
                    }
                    is EspVoiceClient.Outcome.NotStarted -> {
                        if (!outcome.connected) {
                            // Talagang hindi maabot ang ESP32 (offline) - boses ng phone muna, subukan ulit pagkalipas ng 30s
                            espFallback(clean, useEleven, tr("hindi maabot ang ESP32 voice ({0})", outcome.reason), blockEsp = true)
                        } else if (attempt < 2) {
                            // Nakakonekta pero busy/hindi pa tumutugon (hal. tinatapos pa ang nakaraang boses) - ulitin
                            ttsHandler.postDelayed({
                                if (seq == espSpeakSeq) sendPcmToEsp(pcm, clean, useEleven, seq, attempt + 1)
                            }, 400L)
                        } else {
                            // Online ang ESP32 pero ayaw tumugon - HUWAG lumipat sa phone (iwas palipat-lipat ng speaker)
                            addVoiceLogEntry("ESP voice", "hindi tumugon ang ESP32 (${outcome.reason}) - nilaktawan ang boses na ito")
                            scheduleMicResume()
                        }
                    }
                    is EspVoiceClient.Outcome.Interrupted -> {
                        addVoiceLogEntry("ESP voice", "naputol: ${outcome.reason}")
                        scheduleMicResume()
                    }
                }
            }
        }
    }

    /** Test tone sa MAX98357A (hindi kailangan ng app audio) - para tingnan kung tama ang wiring. */
    private fun sendEspVoiceTest(btn: TextView) {
        btn.text = tr("⏳ Sinusubukan...")
        val req = Request.Builder().url("$esp32BaseUrl/command?dir=VOICE_TEST").build()
        httpClient.newCall(req).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                runOnUi { btn.text = tr("❌ Hindi maabot ang ESP32") }
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                val ok = response.use { it.isSuccessful && (it.body?.string() ?: "").startsWith("OK") }
                runOnUi {
                    btn.text = if (ok) tr("🔔 Tumunog ba? (pindutin ulit para ulitin)")
                    else tr("⚠️ Walang voice module - i-flash ang V5.6.0 firmware")
                }
            }
        })
    }

    private fun speakWithLocalTts(clean: String) {
        if (!ttsReady) return
        applyTtsVoiceParams()
        val chunks = splitForSpeech(clean)
        if (chunks.isEmpty()) return

        ttsHandler.removeCallbacks(resumeMicRunnable)
        isSpeaking = true
        setMicPaused(true)
        armMicWatchdog(clean)

        val base = "utt_${System.currentTimeMillis()}"
        chunks.forEachIndexed { i, chunk ->
            val id = if (i == chunks.lastIndex) "${base}_last" else "${base}_$i"
            val mode = if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            tts?.speak(chunk, mode, null, id)
        }
    }

    /**
     * ElevenLabs TTS via REST API - mas natural/magandang boses kaysa sa lokal na Android TTS,
     * pero may FREE TIER LIMIT (character quota kada buwan). Kapag OFF ang toggle, walang API
     * key, o may nangyaring error (naubos na quota, mali ang key, walang internet), awtomatikong
     * babalik ito sa speakWithLocalTts() - hindi tuluyang matatahimik ang robot.
     */
    private fun speakWithElevenLabs(clean: String) {
        ttsHandler.removeCallbacks(resumeMicRunnable)
        isSpeaking = true
        setMicPaused(true)
        armMicWatchdog(clean, 15_000L)   // + hanggang 15s para sa network
        elevenLabsBusy = true

        // Maiikling linya ("Po?", "Opo?") ay naka-cache na sa phone - walang network round-trip
        val cached = readElevenCache(clean)
        if (cached != null) {
            runOnUi { playElevenLabsAudio(cached, clean) }
            return
        }

        val json = JSONObject().apply {
            put("text", clean)
            put("model_id", "eleven_multilingual_v2")
            put("voice_settings", JSONObject().apply {
                put("stability", 0.5)
                put("similarity_boost", 0.75)
            })
        }
        val body = json.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url("https://api.elevenlabs.io/v1/text-to-speech/$elevenLabsVoiceId")
            .addHeader("xi-api-key", elevenLabsApiKey)
            .addHeader("Accept", "audio/mpeg")
            .post(body)
            .build()

        ttsClient.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                runOnUi {
                    elevenLabsBusy = false
                    addVoiceLogEntry("ElevenLabs TTS", "HTTP FAILED: ${e.message} - fallback sa lokal na TTS")
                    speakWithLocalTts(clean)
                }
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                if (!response.isSuccessful) {
                    // Kadalasang dahilan dito: naubos na ang free tier (401/429) o mali ang API key/voice ID.
                    runOnUi {
                        elevenLabsBusy = false
                        addVoiceLogEntry("ElevenLabs TTS", "HTTP ${response.code} - fallback sa lokal na TTS")
                        statusText.text = tr("⚠️ ElevenLabs error ({0}) - gamit muna lokal na TTS", response.code)
                    }
                    response.close()
                    runOnUi { speakWithLocalTts(clean) }
                    return
                }

                val audioBytes = try {
                    response.body?.bytes()
                } catch (e: Exception) {
                    null
                } finally {
                    response.close()
                }

                if (audioBytes == null || audioBytes.isEmpty()) {
                    runOnUi {
                        elevenLabsBusy = false
                        addVoiceLogEntry("ElevenLabs TTS", "Walang laman ang sagot - fallback sa lokal na TTS")
                        speakWithLocalTts(clean)
                    }
                    return
                }

                writeElevenCache(clean, audioBytes)
                runOnUi { playElevenLabsAudio(audioBytes, clean) }
            }
        })
    }

    // ---------- ElevenLabs cache para sa maiikling linya (wake replies, atbp.) ----------
    private val elevenCacheDir: File
        get() = File(filesDir, "tts_cache").also { it.mkdirs() }

    private fun elevenCacheFile(text: String): File {
        val md = java.security.MessageDigest.getInstance("MD5")
        val key = md.digest("$elevenLabsVoiceId|eleven_multilingual_v2|$text".toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(elevenCacheDir, "el_$key.mp3")
    }

    private fun readElevenCache(text: String): ByteArray? = try {
        elevenCacheFile(text).takeIf { it.exists() && it.length() > 0 }?.readBytes()
    } catch (_: Exception) { null }

    private fun writeElevenCache(text: String, bytes: ByteArray) {
        if (text.length > 60 || bytes.isEmpty()) return
        try {
            elevenCacheFile(text).writeBytes(bytes)
            val files = elevenCacheDir.listFiles()?.sortedBy { it.lastModified() } ?: return
            if (files.size > 80) files.take(files.size - 80).forEach { it.delete() }   // limitahan ang dami
        } catch (_: Exception) {}
    }

    @Volatile private var elevenPrefetchDone = false

    /** Kunin na nang maaga ang mga fixed na sagot sa wake word, para instant na ang unang "Po?". */
    private fun prefetchElevenLabsPhrases() {
        if (elevenPrefetchDone || !elevenLabsEnabled || elevenLabsApiKey.isBlank()) return
        elevenPrefetchDone = true
        val phrases = (wakeReplies + tr("Po? Sandali, hahanapin kita."))
            .map { applyPronunciations(cleanForSpeech(it)) }
            .filter { it.isNotEmpty() && readElevenCache(it) == null }
        phrases.forEachIndexed { i, phrase ->
            // pahinto-hinto (hindi sabay-sabay) para hindi mabigla ang ElevenLabs/network
            ttsHandler.postDelayed({ fetchElevenLabsToCache(phrase) }, 2000L * (i + 1))
        }
    }

    private fun fetchElevenLabsToCache(phrase: String) {
        if (shuttingDown || !elevenLabsEnabled || elevenLabsApiKey.isBlank()) return
        val json = JSONObject().apply {
            put("text", phrase)
            put("model_id", "eleven_multilingual_v2")
            put("voice_settings", JSONObject().apply {
                put("stability", 0.5)
                put("similarity_boost", 0.75)
            })
        }
        val body = json.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url("https://api.elevenlabs.io/v1/text-to-speech/$elevenLabsVoiceId")
            .addHeader("xi-api-key", elevenLabsApiKey)
            .addHeader("Accept", "audio/mpeg")
            .post(body)
            .build()
        ttsClient.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                val bytes = try { if (response.isSuccessful) response.body?.bytes() else null } catch (e: Exception) { null }
                response.close()
                if (bytes != null) writeElevenCache(phrase, bytes)
            }
        })
    }

    private fun playElevenLabsAudio(audioBytes: ByteArray, fallbackText: String) {
        try {
            armMicWatchdog(fallbackText)   // dumating na ang audio - tantiyahin na ang haba ng pagsasalita
            val tempFile = File(cacheDir, "elevenlabs_${System.currentTimeMillis()}.mp3")
            FileOutputStream(tempFile).use { it.write(audioBytes) }

            elevenLabsLoudnessEnhancer?.release()
            elevenLabsLoudnessEnhancer = null
            elevenLabsPlayer?.release()
            elevenLabsPlayer = MediaPlayer().apply {
                setDataSource(tempFile.absolutePath)
                setOnPreparedListener { mp ->
                    // Dagdag na "loudness" LAGPAS sa 100% system volume - kailangan ng aktwal
                    // na audioSessionId ng MediaPlayer na ito, kaya dito lang natin ito ikakabit,
                    // pagkatapos ma-prepare, bago tumugtog.
                    if (elevenLabsVolumeBoostDb > 0) {
                        try {
                            val enhancer = LoudnessEnhancer(mp.audioSessionId)
                            enhancer.setTargetGain(elevenLabsVolumeBoostDb * 100) // dB -> millibel
                            enhancer.enabled = true
                            elevenLabsLoudnessEnhancer = enhancer
                        } catch (e: Exception) {
                            // ilang phone/OEM audio chip ay hindi sumusuporta sa effect na ito -
                            // hindi kritikal, tutuloy lang nang walang extra boost.
                        }
                    }
                    mp.start()
                }
                setOnCompletionListener {
                    elevenLabsBusy = false
                    elevenLabsLoudnessEnhancer?.release()
                    elevenLabsLoudnessEnhancer = null
                    it.release()
                    tempFile.delete()
                    scheduleMicResume()
                }
                setOnErrorListener { mp, _, _ ->
                    elevenLabsBusy = false
                    elevenLabsLoudnessEnhancer?.release()
                    elevenLabsLoudnessEnhancer = null
                    mp.release()
                    tempFile.delete()
                    scheduleMicResume()
                    true
                }
                prepareAsync()
            }
        } catch (e: Exception) {
            elevenLabsBusy = false
            addVoiceLogEntry("ElevenLabs TTS", "Playback error: ${e.message} - fallback sa lokal na TTS")
            speakWithLocalTts(fallbackText)
        }
    }

    private fun handleNoFace() {
        // Habang umiikot sa paghahanap (SWEEP), ang search loop ang may hawak ng motor - huwag i-STOP dito
        if (!(personSearchActive && personSearchPhase == PersonSearchPhase.SWEEP)) {
            sendCommandThrottled("STOP")
        }
        val now = System.currentTimeMillis()
        if (now - lastPersonSeenTime > personTimeoutMs) {
            runOnUi { showEyesUi() }
        } else {
            runOnUi { roboEyesView.setMood(RoboEyesView.Mood.SEARCHING) }
        }
    }

    // ---------- Face alignment + quality + voting (accuracy upgrade) ----------
    // Standard ArcFace/MobileFaceNet 112x112 template para sa mata
    private val alignLeftEyeX = 38.2946f
    private val alignRightEyeX = 73.5318f
    private val alignEyeY = 51.6f

    /** Ibalik ang 112x112 na naka-align na mukha, o null kung kulang ang landmarks. */
    private fun alignFace(rawBitmap: Bitmap, rotation: Int, face: Face): Bitmap? {
        val le = face.getLandmark(FaceLandmark.LEFT_EYE)?.position ?: return null
        val re = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position ?: return null

        // PATAYO NA ang bitmap (nai-rotate na ng ImageUtils.imageProxyToBitmap) at upright din ang coordinates ng ML Kit.
        // HUWAG nang i-rotate ulit - dati doble ang rotate kaya sa 180° (baliktad na landscape) baliktad ang crop at palpak ang recognition.
        val upright = rawBitmap

        // Ang may mas maliit na x ang kaliwang mata sa larawan (iwas sa kalituhan ng LEFT/RIGHT)
        val p1 = if (le.x <= re.x) le else re
        val p2 = if (le.x <= re.x) re else le

        val srcDx = p2.x - p1.x
        val srcDy = p2.y - p1.y
        val srcDist = Math.hypot(srcDx.toDouble(), srcDy.toDouble()).toFloat()
        if (srcDist < 20f) return null // masyadong maliit/malabo ang mukha

        val dstDist = alignRightEyeX - alignLeftEyeX
        val scale = dstDist / srcDist
        val angle = Math.toDegrees(Math.atan2(srcDy.toDouble(), srcDx.toDouble())).toFloat()

        val matrix = Matrix().apply {
            postTranslate(-p1.x, -p1.y)
            postRotate(-angle)
            postScale(scale, scale)
            postTranslate(alignLeftEyeX, alignEyeY)
        }

        val out = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(upright, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    /** Skip kung masyadong naka-side, tilted, o maliit ang mukha. */
    private fun isGoodQuality(face: Face): Boolean {
        return Math.abs(face.headEulerAngleY) < 25f &&
               Math.abs(face.headEulerAngleZ) < 30f &&
               face.boundingBox.width() >= 60
    }

    // Temporal voting: kailangan 2 sa huling 3 recognition na pareho ang pangalan
    private val recentMatches = mutableListOf<FaceStore.MatchResult?>()
    private val voteWindow = 3
    private val votesNeeded = 2

    private fun voteMatch(match: FaceStore.MatchResult?): FaceStore.MatchResult? {
        recentMatches.add(match)
        while (recentMatches.size > voteWindow) recentMatches.removeAt(0)
        val groups = recentMatches.filterNotNull().groupBy { it.name }
        val best = groups.maxByOrNull { it.value.size } ?: return null
        if (best.value.size < votesNeeded) return null
        return FaceStore.MatchResult(best.key, best.value.map { it.similarity }.average().toFloat())
    }

    // Buffer ng mga huling "hindi kilalang" embeddings - isasama lahat sa enroll para maraming samples
    private val recentUnknownEmbeddings = mutableListOf<Pair<Long, FloatArray>>()
    private val unknownBufferMax = 8
    private val unknownBufferMaxAgeMs = 8000L

    private fun rememberUnknownEmbedding(e: FloatArray) {
        val now = System.currentTimeMillis()
        recentUnknownEmbeddings.removeAll { now - it.first > unknownBufferMaxAgeMs }
        recentUnknownEmbeddings.add(Pair(now, e))
        while (recentUnknownEmbeddings.size > unknownBufferMax) recentUnknownEmbeddings.removeAt(0)
    }

    private fun adjustBoxForRotation(box: Rect, frameWidth: Int, frameHeight: Int, rotationDegrees: Int): Rect {
        return when (rotationDegrees) {
            90 -> Rect(frameHeight - box.bottom, box.left, frameHeight - box.top, box.right)
            180 -> Rect(frameWidth - box.right, frameHeight - box.bottom, frameWidth - box.left, frameHeight - box.top)
            270 -> Rect(box.top, frameWidth - box.right, box.bottom, frameWidth - box.left)
            else -> box
        }
    }

    private fun computeCommand(box: Rect, frameWidth: Int): String {
        val faceWidthRatio = box.width().toFloat() / frameWidth.toFloat()
        if (faceWidthRatio > closeFaceWidthRatio) {
            return "BACKWARD"
        }

        val faceCenterX = box.centerX()
        val screenCenterX = frameWidth / 2

        val centerDeadzoneWidth = (frameWidth / 3.5 / 2).toInt()

        val leftBoundary = screenCenterX - centerDeadzoneWidth
        val rightBoundary = screenCenterX + centerDeadzoneWidth

        return when {
            faceCenterX < leftBoundary -> "RIGHT"
            faceCenterX > rightBoundary -> "LEFT"
            faceWidthRatio < tooFarFaceWidthRatio -> "STOP"
            faceWidthRatio < farFaceWidthRatio -> "FORWARD"
            else -> "STOP"
        }
    }

    private val SERVO_MAX_ANGLE = 160      // pinakamataas na tilt ng servo (mas mataas = mas pataas ang tingin)
    private val SERVO_START_ANGLE = 80f     // panimulang anggulo

    // ---------- IDLE HEAD SCAN (taas-baba ng ulo kapag 1 minutong walang nakitang tao) ----------
    // Dahan-dahang pag-taas/baba ng ulo gamit ang parehong navServoA/navServoB na naka-calibrate
    // na sa Nav settings mo (kaya awtomatikong magkatugma ang itaas/ibaba na galaw sa totoong
    // limitasyon ng servo rig mo - hindi tayo gagamit ng bagong hulaan na anggulo).
    private val personMissingScanThresholdMs = 60_000L  // 1 minuto bago magsimula ang pag-scan
    private val headScanMoveDurationMs = 3000L           // 3 segundo bawat taas o baba = 6 segundo lahat-lahat
    private val headScanStepIntervalMs = 50L             // laki ng bawat hakbang (para smooth, hindi biglaan)
    // Hiwalay na mga anggulo para sa head-scan (hindi na gamit ang navServoA/B), para malaya
    // nating ma-adjust ito nang hindi naaapektuhan ang calibration ng Nav settings mo. Base sa
    // computeServoAngle() mo: mas MATAAS na numero = mas PATAAS ang tingin. I-adjust lang itong
    // dalawang numero (0-160) kung kailangan pang i-tweak ang dating ng galaw.
    private val headScanUpAngle = 138    // mas malapit sa SERVO_MAX_ANGLE (160) = mas pataas
    private val headScanDownAngle = 15   // mas malapit sa 0 = mas pababa
    @Volatile private var headScanActive = false
    private val headScanHandler = Handler(android.os.Looper.getMainLooper())
    private var servoTopRatio: Float
        get() = prefs.getFloat("servo_top_ratio", 0.15f)
        set(value) { prefs.edit().putFloat("servo_top_ratio", value).apply() }

    private var servoBottomRatio: Float
        get() = prefs.getFloat("servo_bottom_ratio", 0.70f)
        set(value) { prefs.edit().putFloat("servo_bottom_ratio", value).apply() }

    private var smoothedServoAngle: Float = 0f

    // FACE TRACKING NG SERVO (hinto-at-hintay / step-and-settle - ang OPTIMIZED version): nasa servo
    // ang camera, kaya ang nakikita ng camera ay laging huli sa aktwal na galaw (delay ng network +
    // servo + frame). Kapag tuloy-tuloy ang pagtatama habang gumagalaw pa ang servo, nalalampasan
    // ang mukha (overshoot/likot). Kaya: isang maliit na hakbang lang bawat ~400ms, tapos HINTAY
    // munang tumigil ang servo at mag-update ang frame bago tumingin ulit.
    private val servoTargetRatio = 0.5f        // 0.5 = eksaktong gitna ng frame; 0.42 = medyo mataas (mata sa gitna)
    private val servoDirection = 1f           // kapag baliktad ang galaw, gawing -1f
    private val servoCameraFovDeg = 45f       // tinatayang vertical FOV ng camera (para gawing degrees ang error)
    private val servoStepGain = 0.65f         // gaano karaming porsyento ng error ang itatama bawat hakbang
    private val servoMaxStepDeg = 10f         // pinakamalaking hakbang bawat ~250ms (dating 5 bawat 400ms - ~3x mas mabilis)
    private val servoDeadbandRatio = 0.06f    // sakop ng "gitna" (fraction ng taas ng frame) - dito hihinto
    private val servoStepIntervalMs = 250L    // pagitan ng bawat hakbang (dating 400ms)
    private var outputServoAngle = -1f        // -1 = wala pang naitakda
    private var lastServoStepTime = 0L

    private fun computeServoAngle(box: Rect, frameHeight: Int): Int {
        val verticalRatio = box.centerY().toFloat() / frameHeight.toFloat()
        if (outputServoAngle < 0f) outputServoAngle = SERVO_START_ANGLE

        val now = System.currentTimeMillis()
        if (now - lastServoStepTime >= servoStepIntervalMs) {
            lastServoStepTime = now
            val error = servoTargetRatio - verticalRatio   // positibo = mukha nasa itaas ng gitna -> itaas ang servo
            if (kotlin.math.abs(error) > servoDeadbandRatio) {
                val errorDeg = error * servoCameraFovDeg * servoDirection
                val step = (errorDeg * servoStepGain).coerceIn(-servoMaxStepDeg, servoMaxStepDeg)
                outputServoAngle = (outputServoAngle + step).coerceIn(0f, SERVO_MAX_ANGLE.toFloat())
            }
        }
        smoothedServoAngle = outputServoAngle
        return Math.round(outputServoAngle)
    }

    private fun sendCommandThrottled(command: String, servoAngle: Int? = null) {
        val now = System.currentTimeMillis()
        if (robotSleeping || gameModeActive) return   // tulog o naglalaro: walang tracking motor/servo command
        if (now < pitReactionUntil) return   // nagre-react sa pit: huwag gumalaw/ibalik ang servo hanggang matapos
        if (now < gestureReactionUntil) return   // nagre-react sa hand gesture (vibrate): huwag munang agawin ng face tracking ang motor
        if (now - lastSendTime < sendIntervalMs) return
        lastSendTime = now
        sendCommandToEsp32(command, servoAngle)
    }

    /**
     * Tinitignan bawat 1 segundo kung karapat-dapat nang mag-"idle head scan" ang robot -
     * 1 minutong walang nakitang tao, nasa RoboEyes/idle talaga (hindi habang may camera
     * tracking, nav mode, kumukuha ng litrato, o tumitingin kay Gemini). Kapag may natuklasan
     * na tao ulit o may ibang nangyayaring aktibidad, tumitigil agad ang scan.
     */
    // Kailan natapos (o huling na-abort) ang pinakahuling scan cycle - ginagamit para hintayin
    // muna ang isa pang buong minuto bago pumayag ng panibagong scan (hindi dapat paulit-ulit
    // agad-agad).
    private var lastHeadScanEndTime = 0L

    private val headScanWatcherRunnable = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            val idleTooLong = now - lastPersonSeenTime > personMissingScanThresholdMs

            // May nakita na palang tao habang kasalukuyang nag-i-scan pa - itigil agad, huwag
            // na tapusin ang buong 4 segundong galaw.
            // (Kasama ang Game Mode at Sleep Mode: dapat nakatigil ang servo - hindi na mag-i-scan.)
            val servoMustStay = gameModeActive || robotSleeping || now < pitReactionUntil
            if (headScanActive && (!idleTooLong || servoMustStay)) {
                headScanActive = false
                lastHeadScanEndTime = now
            }

            val cooldownPassed = now - lastHeadScanEndTime > personMissingScanThresholdMs
            val eligible = idleTooLong && cooldownPassed && appState == AppState.EYES && showRoboEyes &&
                !navActive && !navCalibrating && !navTestMode &&
                !pendingPhotoCapture && pendingVisionCapture == null && !personSearchActive &&
                !servoMustStay

            if (eligible && !headScanActive) {
                headScanActive = true
                runHeadScanCycle()
            }
            headScanHandler.postDelayed(this, 1000)
        }
    }

    /** Isang beses lang na taas (navServoB) saka baba (navServoA), mga 4 segundo lahat-lahat
     * (2 segundo bawat direksyon) - pagkatapos, titigil at maghihintay ng isa pang minuto
     * (sa headScanWatcherRunnable) bago pumayag ulit ng bagong scan. */
    private fun runHeadScanCycle() {
        if (!headScanActive) return
        animateServoTo(headScanUpAngle, headScanMoveDurationMs) {
            if (!headScanActive) return@animateServoTo
            animateServoTo(headScanDownAngle, headScanMoveDurationMs) {
                // Tapos na ang isang buong cycle (~4 segundo) - itigil at i-mark kung kailan ito
                // natapos, para masimulan ang paghihintay ng isa pang minuto.
                headScanActive = false
                lastHeadScanEndTime = System.currentTimeMillis()
            }
        }
    }

    /** Dahan-dahang ililipat ang servo mula sa kasalukuyang anggulo papunta sa targetAngle sa
     * loob ng durationMs, sa pamamagitan ng maliliit na hakbang - para "dahan-dahan" talaga ang
     * galaw, hindi biglaang tumalon. */
    private fun animateServoTo(targetAngle: Int, durationMs: Long, onDone: () -> Unit) {
        val startAngle = if (outputServoAngle >= 0f) outputServoAngle else SERVO_START_ANGLE
        val steps = (durationMs / headScanStepIntervalMs).toInt().coerceAtLeast(1)
        var stepCount = 0

        val stepRunnable = object : Runnable {
            override fun run() {
                if (!headScanActive) return
                stepCount++
                val t = stepCount.toFloat() / steps.toFloat()
                val angle = (startAngle + (targetAngle - startAngle) * t).coerceIn(0f, SERVO_MAX_ANGLE.toFloat())
                outputServoAngle = angle
                smoothedServoAngle = angle
                sendCommandToEsp32("STOP", Math.round(angle))
                if (stepCount < steps) {
                    headScanHandler.postDelayed(this, headScanStepIntervalMs)
                } else {
                    onDone()
                }
            }
        }
        headScanHandler.post(stepRunnable)
    }

    private fun startEspHeartbeat() {
        pingHandler.removeCallbacks(pingRunnable)
        pingHandler.post(pingRunnable)
    }

    /**
     * Ang ESP32 ay sumasagot na ng "PONG|<STATE>" (hal. "PONG|MOVING"). Ginagamit ito ng app para malaman
     * kung kailan papasok/lalabas sa Camera Nav mode, kahit galing sa voice module / Bluetooth ang AUTO.
     * (Ang lumang firmware na "PONG" lang ang sagot ay hindi papasok sa nav mode.)
     */
    // ---------- OPM: basahin nang malakas ang value galing sa /ping ----------
    private var opmPrevRaw: String? = null
    private var opmSpokenRaw: String? = null
    private var opmSpokenMs = 0L

    private fun opmLevel(raw: String): String {
        val v = raw.toFloatOrNull() ?: return raw          // "LOS" o "SAT"
        return when {
            v > -10f -> "HIGH"
            v >= -24f -> "GOOD"
            v >= -30f -> "WARN"
            else -> "WEAK"
        }
    }

    private fun handleOpmReading(body: String) {
        val raw = body.split("|").firstOrNull { it.startsWith("OPM=") }?.substringAfter("=")?.trim()
        if (raw == null) {                                   // tapos na ang OPM mode
            opmPrevRaw = null
            opmSpokenRaw = null
            return
        }
        val prev = opmPrevRaw
        opmPrevRaw = raw
        statusText.text = if (raw.toFloatOrNull() != null) "📶 OPM: $raw dBm" else "📶 OPM: $raw"

        // Hintayin munang steady (2 magkasunod na basa) para hindi mali ang masabi
        val v = raw.toFloatOrNull()
        val p = prev?.toFloatOrNull()
        val steady = if (v != null && p != null) kotlin.math.abs(v - p) <= 0.5f else raw == prev
        if (!steady || isSpeaking) return

        val last = opmSpokenRaw
        val now = System.currentTimeMillis()
        val lastV = last?.toFloatOrNull()
        val changed = last == null || opmLevel(last) != opmLevel(raw) ||
            (v != null && lastV != null && kotlin.math.abs(v - lastV) >= 1f && now - opmSpokenMs >= 6000L)
        if (!changed) return

        opmSpokenRaw = raw
        opmSpokenMs = now
        speak(opmPhrase(raw))
    }

    private fun opmPhrase(raw: String): String {
        if (raw == "LOS") return "Walang readings idol. L O S."
        if (raw == "SAT") return "Saturated idol. Sobrang lakas ng signal."
        val number = (if (raw.startsWith("-")) "negative " else "") + raw.removePrefix("-").replace(".", " point ")
        val remark = when (opmLevel(raw)) {
            "GOOD" -> "Maganda ang signal."
            "WARN" -> "Medyo mahina na, i-check mo."
            "WEAK" -> "Mahina ang signal."
            else -> "Masyadong malakas ang signal."
        }
        return "O P M reading, $number d B m. $remark"
    }

    private fun pingEsp32() {
        if (pingInFlight) return
        pingInFlight = true
        // "tts=1" = ang app ang magbabasa ng OPM, kaya huwag nang tumunog ang DFPlayer ng robot
        val q = if (appTtsEnabled) "?tts=1" else ""
        val request = Request.Builder().url("$esp32BaseUrl/ping$q").build()
        navClient.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                pingInFlight = false
                runOnUi { onEspPingResult(null) }
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                val body = try { response.use { it.body?.string() } } catch (e: Exception) { null }
                pingInFlight = false
                runOnUi { onEspPingResult(body) }
            }
        })
    }

    /**
     * Kapag matagal nang walang sagot ang ESP32, hanapin ito sa WiFi. Kung ISA lang ang nakita, awtomatikong
     * ilalagay ang bagong IP. Kung higit sa isa, hindi pipili ang app (baka ibang robot) - sa IP settings pipili si idol.
     */
    private fun maybeAutoFindEsp32() {
        if (!esp32AutoFind || autoFindBusy) return
        val now = System.currentTimeMillis()
        if (now - autoFindLastMs < autoFindBackoffMs) return
        autoFindLastMs = now
        autoFindBusy = true
        val current = esp32BaseUrl.removePrefix("http://")
        val started = Esp32Finder.scanAsync(current) { found ->
            runOnUi {
                autoFindBusy = false
                val others = found.filter { it.ip != current }
                when {
                    found.any { it.ip == current } -> pingFailCount = 0 // sumasagot na pala
                    others.size == 1 -> {
                        esp32BaseUrl = others[0].ip
                        pingFailCount = 0
                        autoFindBackoffMs = 60_000L
                        statusText.text = tr("🔎 Nahanap ang robot sa {0} - na-update ang IP", others[0].ip)
                        addVoiceLogEntry("auto-hanap ng ESP32", others[0].ip)
                    }
                    others.size > 1 -> {
                        autoFindBackoffMs = (autoFindBackoffMs * 2).coerceAtMost(600_000L)
                        statusText.text = tr("May {0} posibleng robot sa WiFi - piliin sa IP settings (Hanapin)", others.size.toString())
                    }
                    else -> autoFindBackoffMs = (autoFindBackoffMs * 2).coerceAtMost(600_000L)
                }
            }
        }
        if (!started) autoFindBusy = false
    }

    @Volatile private var espSleepingLast = false   // huling nabasang estado: tulog ba ang ESP32?

    private fun onEspPingResult(body: String?) {
        if (body == null) {
            pingFailCount++
            if (navActive && pingFailCount >= 5) exitNavMode(tr("nawala ang link sa robot"))
            if (pingFailCount >= 8) maybeAutoFindEsp32() // ~8 segundong walang sagot
            return
        }
        pingFailCount = 0
        autoFindBackoffMs = 60_000L // nakakonekta - i-reset ang paghihintay
        handleOpmReading(body)

        // "PONG|MOVING" o "PONG|MOVING|PIT=L" - ang STATE lang ang kukunin
        val state = if (body.startsWith("PONG|")) body.substringAfter("|").substringBefore("|").trim() else ""
        val inNavState = state == "MOVING" || state.startsWith("AVOIDING")

        // Natutulog ba ang ESP32 mismo? (hal. maraming pit trigger = "stuck" -> STATE_SLEEPING_IR). Kapag pumasok
        // ito sa sleep, sabay ding matutulog ang app. Edge-trigger lang (hindi uulit-ulitin habang tulog pa).
        val espSleeping = state == "SLEEPING_IR" || state == "SLEEP_ALERT" || state == "SLEEP_ULTRASONIC_OSC"
        if (espSleeping && !espSleepingLast) {
            if (gameModeActive) exitGameMode("esp32 natulog", announce = false)
            if (!robotSleeping) enterSleepMode("ESP32 natulog (pit/stuck)")
        }
        espSleepingLast = espSleeping

        if (inNavState) {
            navNonMovingPolls = 0
            if (!navActive && navEnabled) {
                if (obstacleAnalyzer != null) {
                    enterNavMode()
                } else {
                    // MOVING na ang robot pero wala pang depth model - ipaalam para hindi mukhang "walang nangyayari"
                    if (!depthModelBusy) setupDepthModel()   // low-end: ngayon lang ilo-load
                    statusText.text = if (depthModelBusy) {
                        tr("⏳ Camera Nav: hinihintay ang depth model...")
                    } else {
                        tr("⚠️ Camera Nav: walang depth model (tignan ang error sa taas / i-restart ang app)")
                    }
                }
            }
        } else if (navActive) {
            navNonMovingPolls++
            if (navNonMovingPolls >= 2) exitNavMode(tr("hindi na MOVING ang robot"))
        }
    }

    // Baligtad ang ikot ng robot sa voice commands ("kaliwa" -> kanan ang liko), kaya default ay ON.
    // Isang daanan lang ito ng LAHAT ng voice movement (local "kaliwa/kanan", Gemini action, at custom
    // command na LEFT/RIGHT). HINDI apektado ang face tracking at Camera Nav - may kanya-kanya silang logic.
    private var voiceInvertTurn: Boolean
        get() = prefs.getBoolean("voice_invert_turn", true)
        set(value) { prefs.edit().putBoolean("voice_invert_turn", value).apply() }

    private fun sendTimedCommand(command: String, durationMs: Long) {
        cancelPersonSearch()
        voiceOverrideActive = true
        val handler = Handler(mainLooper)
        val endTime = System.currentTimeMillis() + durationMs
        val dir = if (voiceInvertTurn) {
            when (command.uppercase()) {
                "LEFT" -> "RIGHT"
                "RIGHT" -> "LEFT"
                else -> command
            }
        } else command
        val runnable = object : Runnable {
            override fun run() {
                sendCommandToEsp32(dir)
                if (System.currentTimeMillis() < endTime) {
                    handler.postDelayed(this, 300)
                } else {
                    sendCommandToEsp32("STOP")
                    voiceOverrideActive = false
                }
            }
        }
        handler.post(runnable)
    }

    private fun sendCommandToEsp32(command: String, servoAngle: Int? = null, attempt: Int = 0) {
        command.uppercase().let { c ->
            if (c in movementActions || c == "DANCE" || c == "SHAKING") lastMotionTime = System.currentTimeMillis()
        }
        var url = "$esp32BaseUrl/command?dir=$command"
        if (servoAngle != null) {
            url += "&servo=$servoAngle"
        }
        val request = Request.Builder().url(url).build()

        val isAuto = command.equals("AUTO", ignoreCase = true)
        val isForceStop = command.startsWith("FORCE_STOP", ignoreCase = true)   // pati ang "FORCE_STOP&track=N"

        // Kritikal na utos (AUTO / FORCE_STOP): gamitin ang navClient - maikli ang timeout at hiwalay na
        // dispatcher, para hindi maiipit sa mga naka-hang na movement/DFPlayer request ng httpClient.
        val client = if (isAuto || isForceStop) navClient else httpClient

        client.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                // Ang FORCE_STOP ay hindi puwedeng mawala nang tahimik - subukan ulit (hanggang 3 beses)
                if (isForceStop && attempt < 2 && !shuttingDown) {
                    pingHandler.postDelayed({ sendCommandToEsp32(command, servoAngle, attempt + 1) }, 300L)
                }
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                if (!isAuto && !isForceStop) {
                    response.close()
                    return
                }
                // Camera Nav: kapag tinanggap ng ESP32 ang AUTO -> pasok agad sa nav mode;
                // kapag FORCE_STOP -> labas agad (hindi na hihintayin ang susunod na ping)
                val body = try { response.use { it.body?.string() } } catch (e: Exception) { null }
                if (body != null && body.startsWith("OK")) {
                    runOnUi {
                        if (isAuto) enterNavMode() else exitNavMode("FORCE_STOP")
                    }
                }
            }
        })
    }

    // ---------- CAMERA NAV: pag-analyze ng frames at pagpapadala ng hints ----------

    private fun rotateBitmap(src: Bitmap, degrees: Int): Bitmap {
        if (degrees % 360 == 0) return src
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
    }

    // ---------- TAKE A PICTURE ----------

    /**
     * Nag-a-apply ng "transition cue" (DFPlayer track sa robot + TTS sa phone) tuwing may
     * paglilipat ng display (mata <-> camera) o pagkuha ng litrato. Kung may custom command sa
     * CommandStore na ang trigger ay "nakapaloob" sa canonicalKey (dinagdag mo via app "Mga
     * Utos"), gagamitin ang sarili niyang action/reply sa halip na default - configurable
     * nang walang kailangang mag-rebuild ng app.
     */
    private fun playTransitionCue(canonicalKey: String, defaultAction: String, defaultReply: String) {
        val custom = commandStore.findMatch(canonicalKey)
        val action = custom?.action?.takeIf { it.isNotBlank() } ?: defaultAction
        val customReply = custom?.randomReply()?.takeIf { it.isNotBlank() }

        executeEsp32Actions(action)

        when {
            // Sarili mong na-configure na linya (hindi naka-hardcode ng app) - laging ito muna.
            customReply != null -> speak(customReply)
            // Walang custom override at naka-ON ang Gemini - subukang gawing bago/iba-iba.
            geminiEnabled -> sayDynamicOrFallback(situationCueFor(canonicalKey), defaultReply)
            else -> speak(defaultReply)
        }
    }

    /**
     * Kagaya ng playTransitionCue() pero WALANG DFPlayer/ESP32 track - TTS na lang. Ginagamit
     * ito SPESIPIKO sa paglipat PABALIK sa mata (RoboEyes): ang DFPlayer track 47 ay naka-laan
     * na lang sa paglipat PAPUNTANG camera, para may malinaw na pagkakaiba ang dalawang
     * direksyon ng transition.
     */
    private fun speakTransitionCue(canonicalKey: String, defaultReply: String) {
        val custom = commandStore.findMatch(canonicalKey)
        val customReply = custom?.randomReply()?.takeIf { it.isNotBlank() }

        when {
            customReply != null -> speak(customReply)
            geminiEnabled -> sayDynamicOrFallback(situationCueFor(canonicalKey), defaultReply)
            else -> speak(defaultReply)
        }
    }

    /** Maikling paglalarawan ng sitwasyon, ipinapasa kay Gemini (sayLine) para bumuo ng bagong
     * linya tungkol sa kasalukuyang ginagawang transition. */
    private fun situationCueFor(canonicalKey: String): String = when (canonicalKey) {
        "ipakita ang camera" ->
            "Lilipat ka ngayon mula sa mata/idle screen mo papuntang live camera view, dahil inutusan kang ipakita ang camera - sabihin mo ito nang maikli at masaya, parang totoong inaanunsyo mo habang ginagawa mo."
        "balik sa mata" ->
            "Babalik ka ngayon mula sa camera view papuntang mata/idle screen mo - sabihin mo ito nang maikli at natural."
        "kuha ng litrato" ->
            "Kukuha ka ngayon ng litrato gamit ang camera mo - sabihin mo ito nang masaya bago ka kumuha, parang totoong inaanunsyo mo."
        else ->
            "Sabihin mo ang isang maikli at masayang linya tungkol sa ginagawa mong aksyon ngayon."
    }

    /**
     * "kuha ng litrato" / "take a picture" -> lumilipat sa camera (kung nasa RoboEyes pa),
     * nagpapatugtog ng DFPlayer track bilang audio cue habang naglilipat, tapos kukunin ang
     * susunod na camera frame bilang litrato.
     */
    // Mas malawak na pagkilala sa "kuhaan mo ako ng litrato", "picturan mo ako", "selfie tayo", atbp.
    private val photoNounRegex = Regex("\\b(litrato|letrato|picture|pictures|pic|pik|photo|foto|selfie|larawan|kodak)\\b")
    private val photoVerbRegex = Regex("\\b(kuha|kumuha|kuhaan|kuhanan|kunan|kunin|kuhain|kuhanin|take|magpicture|mag picture|picture|selfie)\\b")
    private val photoDirectRegex = Regex("\\b(picturan|piktyuran|pikturan|kodakan|litratuhan|magselfie|mag selfie|selfie tayo|picture tayo|pa picture|papicture|picture mo kami)\\b")
    private val photoQuestionRegex = Regex("\\b(paano|how|bakit|why|nasaan|saan|where|ano ang nasa|anong nasa|nasa litrato)\\b")

    private fun isPhotoRequest(raw: String): Boolean {
        val t = raw.lowercase()
        if (photoTriggerPhrases.any { t.contains(it) }) return true
        if (photoDirectRegex.containsMatchIn(t)) return true
        if (photoQuestionRegex.containsMatchIn(t)) return false   // tanong tungkol sa litrato, hindi utos
        return photoNounRegex.containsMatchIn(t) && photoVerbRegex.findAll(t).any { v ->
            // ang "picture"/"selfie" ay pareho ng noun at verb - kailangan ng ibang salita bilang noun
            v.value != "picture" && v.value != "selfie" || photoNounRegex.findAll(t).count() >= 2
        }
    }

    private fun tryHandlePhotoCommand(candidates: List<String>): String? {
        for (text in candidates) {
            if (isPhotoRequest(text)) {
                takePictureWithTransition()
                return "take_picture"
            }
        }
        return null
    }

    private fun takePictureWithTransition() {
        if (showRoboEyes) {
            showRoboEyes = false
            applyDisplayMode()
        }
        playTransitionCue("kuha ng litrato", "dfplayer play 47", tr("Kunan na kita ng litrato, ngiti ka!"))
        // bigyan ng oras ang display na maka-switch sa camera preview bago kunin ang frame
        rootLayout.postDelayed({ pendingPhotoCapture = true }, 600)
    }

    private fun capturePhotoFromFrame(imageProxy: ImageProxy) {
        pendingPhotoCapture = false
        try {
            val bitmap = ImageUtils.imageProxyToBitmap(imageProxy)
            val upright = bitmap   // nai-rotate na ng imageProxyToBitmap - huwag nang i-rotate ulit
            runOnUi { showCapturedPhoto(upright) }
            savePhotoToGallery(upright)
        } catch (e: Exception) {
            e.printStackTrace()
            runOnUi { statusText.text = tr("Hindi nakuha ang litrato ({0})", e.javaClass.simpleName) }
        } finally {
            imageProxy.close()
        }
    }

    private fun showCapturedPhoto(bitmap: Bitmap) {
        capturedPhotoView.setImageBitmap(bitmap)
        capturedPhotoView.visibility = View.VISIBLE
        // ipakita ng 5 segundo, tapos itago at bumalik sa mata (RoboEyes) - hindi lang basta
        // ibabalik sa live camera preview.
        rootLayout.postDelayed({
            capturedPhotoView.visibility = View.GONE
            if (!showRoboEyes) {
                showRoboEyes = true
                applyDisplayMode()
                speakTransitionCue("balik sa mata", tr("Sige, babalik na sa mata."))
            }
        }, 5000)
    }

    private fun savePhotoToGallery(bitmap: Bitmap) {
        try {
            val filename = "Rustech_${System.currentTimeMillis()}.jpg"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Rustech")
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            uri?.let {
                contentResolver.openOutputStream(it)?.use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /** Kagaya ng capturePhotoFromFrame() pero para sa "paningin" ni Gemini - hindi ise-save sa
     * gallery o ipapakita sa screen, dadaan lang sa onCaptured() callback papunta kay Gemini. */
    private fun captureFrameForVision(imageProxy: ImageProxy, onCaptured: (Bitmap) -> Unit) {
        try {
            val bitmap = ImageUtils.imageProxyToBitmap(imageProxy)
            val upright = bitmap   // nai-rotate na ng imageProxyToBitmap - huwag nang i-rotate ulit
            runOnUi { onCaptured(upright) }
        } catch (e: Exception) {
            e.printStackTrace()
            runOnUi {
                geminiBusy = false
                statusText.text = tr("Hindi nakuha ang larawan para kay Gemini ({0})", e.javaClass.simpleName)
            }
        } finally {
            imageProxy.close()
        }
    }

    private fun bitmapToBase64Jpeg(bitmap: Bitmap): String {
        val stream = java.io.ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, if (PerfMode.lowEnd) 70 else 80, stream)
        return android.util.Base64.encodeToString(stream.toByteArray(), android.util.Base64.NO_WRAP)
    }

    private fun processNavFrame(imageProxy: ImageProxy) {
        val analyzer = obstacleAnalyzer
        val now = System.currentTimeMillis()
        if (analyzer == null || now - lastNavAnalysisTime < navAnalysisIntervalMs || now < navServoSettleUntil) {
            imageProxy.close()
            return
        }
        lastNavAnalysisTime = now

        try {
            val bitmap = ImageUtils.imageProxyToBitmap(imageProxy)
            val upright = bitmap   // nai-rotate na ng imageProxyToBitmap - huwag nang i-rotate ulit
            // Sa test/calibrate, laging tilt A lang ang gamit. Sa totoong nav, sumusunod sa kasalukuyang servo pose.
            val pose = if (navScanEnabled && navActive && !navCalibrating && !navTestMode) navPose else 0
            val cfg = ObstacleAnalyzer.Config(
                blockThreshold = navBlockThreshold,
                rowTop = navRowTopPercent / 100f,
                rowBottom = navRowBottomPercent / 100f
            )
            val result = analyzer.analyze(upright, pose, cfg, now)
            if (result != null) runOnUi { onNavResult(result) }
        } catch (e: Exception) {
            e.printStackTrace()
            runOnUi { statusText.text = "NAV error: ${e.javaClass.simpleName}: ${e.message}" }
        } finally {
            imageProxy.close()
        }
    }

    private fun onNavResult(r: ObstacleAnalyzer.Result) {
        // Huling result na dumating pagkatapos lumabas sa nav/test/calibrate - huwag i-overwrite ang status
        if (!navActive && !navCalibrating && !navTestMode) return
        val now = System.currentTimeMillis()

        val label = when (r.decision) {
            ObstacleAnalyzer.Decision.CLEAR -> "TULOY"
            ObstacleAnalyzer.Decision.LEFT -> "LIKO KALIWA"
            ObstacleAnalyzer.Decision.RIGHT -> "LIKO KANAN"
            ObstacleAnalyzer.Decision.BACK -> "ATRAS"
        }
        val prefix = when {
            navCalibrating -> "🎯 CALIBRATE"
            navTestMode -> "🧪 TEST"
            else -> "🧭 NAV"
        }
        statusText.text = String.format(
            Locale.US, "%s  L%.2f  C%.2f  R%.2f  (T%.2f)  servo %d → %s%s",
            prefix, r.left, r.center, r.right, navBlockThreshold,
            if (navScanEnabled && navPose == 1) navServoB else navServoA,
            label, if (r.flat) "  [flat]" else ""
        )

        if (navCalibrating) {
            navCalibSamples.add(r.center)
            if (now >= navCalibEndTime) finishNavCalibration()
            return
        }

        if (navActive && !navTestMode) {
            navLastDecision = r.decision
            navLastDecisionTime = now

            // Servo scan: palitan ang tilt A <-> B; hintayin munang tumigil ang servo bago mag-analyze ulit
            if (navScanEnabled && now - lastNavPoseSwitch > navPoseSwitchMs) {
                navPose = 1 - navPose
                lastNavPoseSwitch = now
                navServoSettleUntil = now + 500L
            }
        }
    }

    private fun sendNavHint(decision: ObstacleAnalyzer.Decision) {
        val name = when (decision) {
            ObstacleAnalyzer.Decision.CLEAR -> "NAV_CLEAR"
            ObstacleAnalyzer.Decision.BACK -> "NAV_BACK"
            ObstacleAnalyzer.Decision.LEFT -> if (navInvert) "NAV_RIGHT" else "NAV_LEFT"
            ObstacleAnalyzer.Decision.RIGHT -> if (navInvert) "NAV_LEFT" else "NAV_RIGHT"
        }
        val angle = if (navScanEnabled && navPose == 1) navServoB else navServoA
        val now = System.currentTimeMillis()

        // Ipadala agad kapag nagbago ang desisyon/servo; kung pareho pa rin, keep-alive lang bawat ~400ms
        val changed = name != lastNavHintName || angle != lastNavServoAngle
        if (!changed && now - lastNavHintSentTime < navKeepAliveMs) return
        // Huwag mag-pile up: kapag may hint pang hinihintay ang sagot, laktawan ito (susunod na cycle na)
        if (navHintInFlight) return

        lastNavHintName = name
        lastNavHintSentTime = now
        lastNavServoAngle = angle
        navHintInFlight = true

        val request = Request.Builder().url("$esp32BaseUrl/command?dir=$name&servo=$angle").build()
        navClient.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                navHintInFlight = false
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.close()
                navHintInFlight = false
            }
        })
    }

    private fun enterNavMode() {
        if (navActive || !navEnabled) return
        val analyzer = obstacleAnalyzer ?: return
        val now = System.currentTimeMillis()

        analyzer.reset()
        navActive = true
        navNonMovingPolls = 0
        navPose = 0
        lastNavPoseSwitch = now
        navLastDecision = ObstacleAnalyzer.Decision.CLEAR
        navLastDecisionTime = now
        lastNavHintName = ""
        lastNavHintSentTime = 0L
        navHintInFlight = false
        navServoSettleUntil = now + 500L
        roboEyesView.setMood(RoboEyesView.Mood.ALERT)
        statusText.text = "🧭 NAV mode: camera obstacle avoidance"

        navHandler.removeCallbacksAndMessages(null)
        navHandler.post(navSendRunnable)
    }

    private fun exitNavMode(reason: String) {
        if (!navActive) return
        navActive = false
        navHandler.removeCallbacksAndMessages(null)
        smoothedServoAngle = lastNavServoAngle.toFloat()
        outputServoAngle = smoothedServoAngle
        showEyesUi()
        statusText.text = "🧭 NAV off ($reason)"
    }

    private fun startNavTest() {
        if (obstacleAnalyzer == null) {
            setupDepthModel()
            statusText.text = tr("❌ Wala pang depth model (hintayin ang download/load)")
            return
        }
        obstacleAnalyzer?.reset()
        navTestUntil = System.currentTimeMillis() + 180_000L
        navTestMode = true
        sendCommandToEsp32("STOP", navServoA) // itakda ang tilt ng camera (gumagana kapag BOOT_WAIT)
        statusText.text = tr("🧪 Nav TEST (3 min): tignan ang L/C/R, walang utos sa robot")
    }

    private fun stopNavTest() {
        if (!navTestMode) return
        navTestMode = false
        if (!navActive) showEyesUi()
    }

    private fun startNavCalibration() {
        if (obstacleAnalyzer == null) {
            setupDepthModel()
            statusText.text = tr("❌ Wala pang depth model (hintayin ang download/load)")
            return
        }
        navTestMode = false
        statusText.text = tr("🎯 Calibrate: ilagay ang robot ~30cm sa harap ng harang. Magsisimula sa 4 segundo...")
        sendCommandToEsp32("STOP", navServoA) // itakda ang tilt ng camera (gumagana kapag BOOT_WAIT)
        rootLayout.postDelayed({
            obstacleAnalyzer?.reset()
            navCalibSamples.clear()
            navCalibEndTime = System.currentTimeMillis() + 2500L
            navCalibrating = true
        }, 4000L)
    }

    private fun finishNavCalibration() {
        navCalibrating = false
        if (navCalibSamples.size < 3) {
            statusText.text = tr("❌ Calibrate: kulang ang samples, subukan ulit")
            return
        }
        val avg = navCalibSamples.average().toFloat()
        navBlockThreshold = (avg * 0.92f).coerceIn(0.50f, 0.95f)
        obstacleAnalyzer?.reset()
        showEyesUi()
        statusText.text = String.format(
            Locale.US, tr("🎯 Na-calibrate: danger threshold = %.2f (center avg %.2f)"), navBlockThreshold, avg
        )
    }

    // ---------- CAMERA NAV: depth model (MiDaS small) - auto-download isang beses ----------

    private fun setupDepthModel() {
        if (depthModelBusy || obstacleAnalyzer != null) return
        depthModelBusy = true
        Thread {
            try {
                val modelFile = File(filesDir, depthModelFileName)
                if (!modelFile.exists() || modelFile.length() < depthModelMinBytes) {
                    // 1) kung nilagay mo sa assets/midas_small.tflite, iyon ang gagamitin
                    // 2) kung wala, i-download mula sa GitHub (~66MB, isang beses lang)
                    if (!tryCopyDepthModelFromAssets(modelFile)) {
                        downloadDepthModel(modelFile)
                    }
                }
                val analyzer = ObstacleAnalyzer(modelFile)
                if (shuttingDown) {
                    analyzer.close()   // na-destroy na ang activity habang naglo-load - huwag mag-leak
                } else {
                    obstacleAnalyzer = analyzer
                    runOnUi { statusText.text = tr("🧭 Depth model handa (camera obstacle avoidance)") }
                }
            } catch (e: Throwable) {
                e.printStackTrace()
                runOnUi { statusText.text = "❌ Depth model: ${e.javaClass.simpleName}: ${e.message}" }
            } finally {
                depthModelBusy = false
            }
        }.start()
    }

    private fun tryCopyDepthModelFromAssets(target: File): Boolean {
        return try {
            assets.open(depthModelFileName).use { input ->
                FileOutputStream(target).use { output -> input.copyTo(output) }
            }
            target.length() >= depthModelMinBytes
        } catch (e: Exception) {
            false
        }
    }

    private fun downloadDepthModel(target: File) {
        runOnUi { statusText.text = tr("⬇️ Dina-download ang depth model (~66MB, isang beses lang)...") }

        val partFile = File(filesDir, "$depthModelFileName.part")
        val request = Request.Builder().url(depthModelUrl).build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw java.io.IOException("HTTP ${response.code}")
            val body = response.body ?: throw java.io.IOException("Walang response body")

            val totalBytes = body.contentLength()
            var downloadedBytes = 0L
            var lastUpdate = 0L

            body.byteStream().use { input ->
                FileOutputStream(partFile).use { output ->
                    val buffer = ByteArray(16384)
                    var bytesRead: Int
                    while (input.read(buffer).also { bytesRead = it } != -1) {
                        output.write(buffer, 0, bytesRead)
                        downloadedBytes += bytesRead
                        val now = System.currentTimeMillis()
                        if (totalBytes > 0 && now - lastUpdate > 500) {
                            lastUpdate = now
                            val percent = (downloadedBytes * 100 / totalBytes).toInt()
                            runOnUi { statusText.text = tr("⬇️ Dina-download ang depth model... {0}%", percent) }
                        }
                    }
                }
            }
        }

        if (partFile.length() < depthModelMinBytes) {
            partFile.delete()
            throw java.io.IOException("Kulang ang na-download na model file")
        }
        target.delete()
        if (!partFile.renameTo(target)) throw java.io.IOException("Hindi ma-save ang depth model")
    }

    private fun showNavSettingsDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 24)
        }

        val modelStatus = TextView(this).apply {
            text = if (obstacleAnalyzer != null) {
                tr("✅ Depth model: handa")
            } else {
                tr("⏳ Depth model: hindi pa handa (dina-download / nilo-load...)")
            }
            textSize = 12f
            setPadding(0, 0, 0, 16)
        }

        val enabledSwitch = Switch(this).apply {
            text = tr("🧭  Gamitin ang camera bilang obstacle sensor (habang AUTO)")
            isChecked = navEnabled
            setPadding(0, 16, 0, 16)
        }
        val scanSwitch = Switch(this).apply {
            text = tr("↕️  Servo scan (palitan ang tilt A ↔ B)")
            isChecked = navScanEnabled
            setPadding(0, 16, 0, 16)
        }
        val invertSwitch = Switch(this).apply {
            text = tr("↔️  I-invert ang kaliwa/kanan (kung mali ang liko)")
            isChecked = navInvert
            setPadding(0, 16, 0, 16)
        }
        val testSwitch = Switch(this).apply {
            text = tr("🧪  Test mode (live scores, WALANG utos sa robot, 3 min)")
            isChecked = navTestMode
            setPadding(0, 16, 0, 16)
        }

        val servoAInput = EditText(this).apply {
            hint = "Servo tilt A (0-160), default 30"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(navServoA.toString())
        }
        val servoBInput = EditText(this).apply {
            hint = "Servo tilt B (0-160), default 55"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(navServoB.toString())
        }
        val thresholdInput = EditText(this).apply {
            hint = "Danger threshold (0.50-0.95), default 0.75"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(String.format(Locale.US, "%.2f", navBlockThreshold))
        }

        val rowTopInput = EditText(this).apply {
            hint = tr("Band itaas % (default 30)")
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(navRowTopPercent.toString())
        }
        val rowBottomInput = EditText(this).apply {
            hint = tr("Band baba % (default 75)")
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(navRowBottomPercent.toString())
        }

        val calibrateButton = Button(this).apply {
            text = tr("🎯  Calibrate danger (harang ~30cm)")
            isAllCaps = false
        }

        container.addView(modelStatus)
        container.addView(enabledSwitch)
        container.addView(scanSwitch)
        container.addView(invertSwitch)
        container.addView(testSwitch)
        container.addView(TextView(this).apply { text = tr("Tilt A (nakatingin pababa / malapit na sahig):"); setPadding(0, 24, 0, 0) })
        container.addView(servoAInput)
        container.addView(TextView(this).apply { text = tr("Tilt B (mas nakatingin sa unahan / malayo):"); setPadding(0, 24, 0, 0) })
        container.addView(servoBInput)
        container.addView(TextView(this).apply { text = tr("Danger threshold (mas mababa = mas maaga mag-iwas):"); setPadding(0, 24, 0, 0) })
        container.addView(thresholdInput)
        container.addView(TextView(this).apply { text = tr("Band na sinusuri (% ng taas ng larawan, 0 = itaas): itaas at baba"); setPadding(0, 24, 0, 0) })
        container.addView(rowTopInput)
        container.addView(rowBottomInput)
        container.addView(TextView(this).apply {
            text = tr("Kung hindi makatingin pababa ang camera at kisame/pader ang nakikita, ibaba ang band (hal. 45 at 90).")
            textSize = 11f
        })
        container.addView(calibrateButton)
        container.addView(TextView(this).apply {
            text = tr("Tip: sa Test mode, tignan ang L / C / R sa taas. Ilagay ang robot ~30cm sa harap ng harang - dapat lumampas sa threshold ang C. Sa bukas na daan, dapat mas mababa ang C. Kung baligtad ang liko ng robot, i-ON ang Invert. Ang score ay RELATIVE, kaya i-Calibrate kapag nagpalit ng sahig/ilaw.")
            textSize = 11f
            setPadding(0, 16, 0, 0)
        })

        val scrollView = ScrollView(this).apply { addView(container) }

        var dialogRef: android.app.Dialog? = null
        calibrateButton.setOnClickListener {
            dialogRef?.dismiss()
            startNavCalibration()
        }

        dialogRef = ModernDialog()
            .setTitle("🧭 Camera Nav (obstacle avoidance)")
            .setView(scrollView)
            .setPositiveButton(tr("I-save")) { _, _ ->
                navEnabled = enabledSwitch.isChecked
                navScanEnabled = scanSwitch.isChecked
                navInvert = invertSwitch.isChecked
                servoAInput.text.toString().toIntOrNull()?.let { navServoA = it }
                servoBInput.text.toString().toIntOrNull()?.let { navServoB = it }
                thresholdInput.text.toString().toFloatOrNull()?.let { navBlockThreshold = it }
                val newTop = rowTopInput.text.toString().toIntOrNull()
                val newBottom = rowBottomInput.text.toString().toIntOrNull()
                if (newTop != null && newBottom != null && newBottom - newTop >= 15) {
                    navRowTopPercent = newTop
                    navRowBottomPercent = newBottom
                }

                if (testSwitch.isChecked) startNavTest() else stopNavTest()
                if (!navEnabled && navActive) exitNavMode(tr("naka-OFF ang Camera Nav"))
                if (!testSwitch.isChecked) statusText.text = tr("Na-save ang Camera Nav settings")
            }
            .setNegativeButton(tr("Isara"), null)
            .showImmersive()
    }

    // ---------- Enroll UI ----------

    private fun showGeminiSettingsDialog() {
        val kit = settingsKit
        val page = kit.page()
        val keyOk = geminiApiKey.isNotBlank()
        val memCount = robotMemory.count()

        kit.add(
            page,
            kit.hero(
                "🧠", "Gemini AI", tr("Utak ni Rustech"),
                listOf(
                    kit.chip(if (geminiEnabled && keyOk) "● ON" else "○ OFF", geminiEnabled && keyOk),
                    kit.chip("🌐 Search", geminiSearchEnabled),
                    kit.chip("📰 Balita", geminiNewsEnabled),
                    kit.chip("🧬 $memCount", geminiMemoryEnabled && memCount > 0),
                    kit.chip(geminiModel.take(26), false)
                )
            ),
            0
        )

        // ---------- 1) Utak ----------
        val secBrain = kit.section("🧠", tr("Utak"), tr("Gaano katalino at ka-buhay ang usapan"))
        val enabledRow = kit.switchRow(tr("Gamitin si Gemini (matalinong usapan)"), null, geminiEnabled)
        val searchRow = kit.switchRow(
            tr("🌐 Internet search (Google)"),
            tr("Para sa balita, presyo, panahon, score at iba pang bagong impormasyon. Kusa lang itong gagamitin kapag kailangan ng tanong; kung hindi suportado ng model o naubos, babalik sa normal na sagot."),
            geminiSearchEnabled
        )
        val broadRow = kit.switchRow(
            tr("🔎 Parang Google (hanapin sa internet ang halos lahat ng tanong)"),
            tr("Kapag ON, hahanapin ni Rustech sa internet ang mga tanong na sino/ano/saan/kailan/magkano at iba pang katotohanan - hindi lang balita at presyo. Kailangang naka-ON ang Internet search sa itaas. Mas tumpak, pero mas mabagal ng ilang segundo at mas mabilis maubos ang free quota ng Gemini."),
            geminiBroadSearch
        )
        val newsRow = kit.switchRow(
            tr("📰 Balita sa Pilipinas (news feed)"),
            tr("Kapag nagtanong ka ng \"ano ang balita\" o \"balita tungkol sa...\", babasahin ni Rustech ang pinakabagong headline mula sa Google News Philippines (may backup na Inquirer, Manila Bulletin at Rappler) at ibabalita sa iyo. Sabihin ang \"ano pa\" para sa susunod na balita. Headline lang ang nababasa niya, hindi ang buong artikulo."),
            geminiNewsEnabled
        )
        val moodRow = kit.switchRow(
            tr("😊 Mata na sumasabay sa sagot"),
            tr("Pipili si Gemini ng expression (masaya, malungkot, gulat, in love...) habang sinasabi ang sagot."),
            geminiMoodEyes
        )
        val memRow = kit.switchRow(
            tr("🧬 Alaala tungkol sa kausap"),
            tr("Tatandaan ni Rustech ang mga sinabi mo tungkol sa sarili mo (paboritong pagkain, pangalan ng alaga...). Naka-save lang sa phone na ito at hindi kasama sa Export."),
            geminiMemoryEnabled
        )
        kit.add(secBrain.body, enabledRow.view, 6)
        kit.add(secBrain.body, searchRow.view, 0)
        kit.add(secBrain.body, broadRow.view, 0)
        kit.add(secBrain.body, newsRow.view, 0)
        kit.add(secBrain.body, moodRow.view, 0)
        kit.add(secBrain.body, memRow.view, 0)
        if (memCount > 0) {
            val facts = robotMemory.factsFor(currentRecognizedName).takeLast(4)
            if (facts.isNotEmpty()) {
                kit.add(
                    secBrain.body,
                    kit.note(tr("Naaalala ko ngayon: ") + facts.joinToString("; "), SettingsKit.INFO),
                    8
                )
            }
            var armed = false
            kit.add(
                secBrain.body,
                kit.actionButton(tr("🗑️ Burahin ang alaala ({0})", memCount), danger = true) { btn ->
                    if (!armed) {
                        armed = true
                        btn.text = tr("Sigurado ka? Pindutin ulit para burahin")
                    } else {
                        robotMemory.clearAll()
                        btn.text = tr("✅ Nabura na ang alaala")
                        btn.isEnabled = false
                        btn.alpha = 0.5f
                        statusText.text = tr("🧠 Nabura ang alaala ni Rustech")
                    }
                },
                8
            )
        }
        kit.add(page, secBrain.card, 12)

        // ---------- 2) Koneksyon ----------
        val secKey = kit.section("🔑", tr("Koneksyon"), tr("API key, model at daily limit"), 0x335B8CFF)
        kit.add(
            secKey.body,
            kit.usageBar(
                geminiUsedToday(), geminiDailyLimit,
                tr("📊 Nagamit ngayong araw: {0} / {1}", geminiUsedToday(), geminiDailyLimit)
            ),
            6
        )
        kit.add(secKey.body, kit.note(tr("Nagre-reset tuwing midnight sa California (~4 PM sa Pilipinas tuwing Disyembre, ~3 PM kapag summer)."), SettingsKit.INFO), 6)
        val keyField = kit.field(
            tr("API key (kunin sa aistudio.google.com)"), "AIza...", geminiApiKey, secret = true
        )
        val modelField = kit.field(
            "Model", GeminiBrain.DEFAULT_MODEL, geminiModel,
            helper = tr("Default: 2.5 Flash. Kapag busy (503), naubos ang quota (429), o wala na ang model, kusang sasalo ang 3.1/3.5 Flash-Lite at 3.8 Flash — hindi mo na kailangang magpalit manually.")
        )
        val modelChips = kit.chips(
            listOf(
                GeminiBrain.DEFAULT_MODEL, "gemini-3.5-flash-lite", "gemini-3.6-flash", "gemini-3.8-flash",
                "gemini-3.1-flash-lite", "gemini-2.5-flash-lite"
            )
        ) { picked -> modelField.edit.setText(picked) }
        val limitField = kit.field(
            tr("Daily limit (tingnan sa AI Studio, hal. 500)"), "500", geminiDailyLimit.toString(), numeric = true
        )
        kit.add(secKey.body, keyField.view, 10)
        kit.add(secKey.body, modelField.view, 12)
        kit.add(secKey.body, modelChips, 8)
        kit.add(secKey.body, limitField.view, 12)
        kit.add(
            secKey.body,
            kit.note(tr("Ang STOP ay laging lokal at agad. Kapag walang internet o naubos ang free quota, babalik sa dating lokal na mga utos."), SettingsKit.INFO),
            10
        )
        kit.add(page, secKey.card, 12)

        // ---------- 3) Boses ----------
        val secVoice = kit.section("🔊", tr("Boses"), tr("Paano nagsasalita ang robot"), 0x33FFB84D)
        val ttsRow = kit.switchRow(
            tr("🔊 Gamitin ang App TTS (Filipino voice)"),
            tr("OFF ito kapag ang boses ng ESP32/DFPlayer na ang gagamitin, para hindi magsabay ang dalawang audio."),
            appTtsEnabled
        )
        val elevenRow = kit.switchRow(
            tr("🎙️ Gamitin ang ElevenLabs (mas natural na boses)"),
            tr("May FREE TIER LIMIT ang ElevenLabs. Pag naubos o may error, AWTOMATIKONG babalik sa lokal na Android TTS habang naka-ON pa ang switch na ito."),
            elevenLabsEnabled
        )
        val elevenKeyField = kit.field(
            tr("ElevenLabs API key (kunin sa elevenlabs.io)"), "sk_...", elevenLabsApiKey, secret = true
        )
        val elevenVoiceField = kit.field(
            "Voice ID (default: Rachel)", DEFAULT_ELEVENLABS_VOICE_ID, elevenLabsVoiceId
        )
        val boostSlider = kit.slider(
            tr("🔊 Extra Volume Boost"),
            tr("Lagpas sa system volume. 0 = walang dagdag. Mas mataas = mas malakas, pero posibleng mag-crackle depende sa speaker."),
            0, 40, elevenLabsVolumeBoostDb, " dB"
        )
        val espRow = kit.switchRow(
            tr("📡 Ilabas ang boses sa ESP32 speaker"),
            tr("Ipapadala ng app ang boses sa ESP32 (MAX98357A) sa WiFi para mas malakas ang labas. Kailangang naka-ON ang App TTS. Kung hindi maabot ang ESP32, babalik muna sa boses ng phone."),
            espVoiceEnabled
        )
        val espTestBtn = kit.actionButton(tr("🔔 Test tone sa ESP32")) { btn -> sendEspVoiceTest(btn as TextView) }
        kit.add(secVoice.body, espRow.view, 6)
        kit.add(
            secVoice.body,
            kit.note(
                if (espVoiceReady) tr("✅ Nakita ng app ang voice module ng ESP32 firmware.")
                else tr("ℹ️ Hindi pa nakikita ang voice module sa ESP32 (|VOX=1 sa /ping). I-flash ang V5.6.0 firmware at i-wire ang MAX98357A."),
                if (espVoiceReady) SettingsKit.ACCENT else SettingsKit.INFO
            ),
            6
        )
        kit.add(secVoice.body, espTestBtn, 8)
        kit.add(secVoice.body, kit.divider(), 6)
        kit.add(secVoice.body, ttsRow.view, 6)
        kit.add(secVoice.body, elevenRow.view, 0)
        kit.add(secVoice.body, elevenKeyField.view, 8)
        kit.add(secVoice.body, elevenVoiceField.view, 10)
        kit.add(secVoice.body, boostSlider.view, 10)
        kit.add(page, secVoice.card, 12)

        ModernDialog()
            .setView(kit.scroll(page))
            .setPositiveButton("Save") { _, _ ->
                geminiEnabled = enabledRow.isChecked
                geminiSearchEnabled = searchRow.isChecked
                geminiBroadSearch = broadRow.isChecked
                geminiNewsEnabled = newsRow.isChecked
                geminiMoodEyes = moodRow.isChecked
                geminiMemoryEnabled = memRow.isChecked
                appTtsEnabled = ttsRow.isChecked
                elevenLabsEnabled = elevenRow.isChecked
                espVoiceEnabled = espRow.isChecked
                elevenLabsApiKey = elevenKeyField.text
                elevenLabsVoiceId = elevenVoiceField.text
                elevenLabsVolumeBoostDb = boostSlider.value
                geminiApiKey = keyField.text
                geminiModel = modelField.text
                limitField.text.trim().toIntOrNull()?.let { geminiDailyLimit = it }
                geminiCooldownUntil = 0L
                statusText.text = if (geminiEnabled && geminiApiKey.isNotBlank())
                    tr("🧠 Gemini naka-on ({0})", geminiModel) else tr("🧠 Gemini naka-off")
            }
            .setNeutralButton(tr("I-reset ang usapan")) { _, _ ->
                geminiBrain.resetConversation()
                statusText.text = tr("🧠 Nabura na ang memorya ng usapan")
            }
            .setNegativeButton("Cancel", null)
            .showImmersive()
        kit.staggerIn(page)
    }

    // ======================= ALARM (ESP32 main.cpp V5.5.0) =======================
    // Ang ESP32 ang may hawak at nagti-trigger ng alarm (tutunog kahit patay ang app). Ang app ay taga-set (boses o screen),
    // taga-tingin, at taga-patay. Tingnan ang AlarmApi.kt (HTTP) at AlarmVoice.kt (pag-intindi ng boses).
    private val alarmApi by lazy { AlarmApi(httpClient) { esp32BaseUrl } }
    @Volatile private var alarmRinging = false
    @Volatile private var alarmPollInFlight = false
    private var alarmRingDialog: android.app.Dialog? = null
    private var lastAlarmTimeSyncAt = 0L

    /** DFPlayer track na tutugtog pagkatapos mag-set ng alarm (0 = wala). Nakatakda sa Menu > ⏰ Alarm. */
    private var alarmSetTrack: Int
        get() = prefs.getInt("alarm_set_track", 0)
        set(value) { prefs.edit().putInt("alarm_set_track", value.coerceIn(0, 255)).apply() }

    /** DFPlayer track (speaker ng robot) na tutunog KAPAG TUMUNOG ang alarm. 0 = buzzer lang. 255 = MUSIC. Menu > ⏰ Alarm. */
    private var alarmRingTrack: Int
        get() = prefs.getInt("alarm_ring_track", 0)
        set(value) { prefs.edit().putInt("alarm_ring_track", value.coerceIn(0, 255)).apply() }

    /** true = speaker lang ang tutunog (walang buzzer) - kung walang napiling track, MUSIC (255) ang gagamitin. */
    private var alarmRingSpeakerOnly: Boolean
        get() = prefs.getBoolean("alarm_ring_speaker_only", false)
        set(value) { prefs.edit().putBoolean("alarm_ring_speaker_only", value).apply() }

    /**
     * Piliin ang tunog ng alarm: (track, buzz). Sinabi mo man sa boses/dialog ang track ay mananaig iyon; kung wala,
     * ang default sa Menu > Alarm. Ang buzzer ay papatayin lang kung "speaker lang" (at laging may track kung ganoon,
     * para hindi tahimik ang alarm).
     */
    private fun resolveAlarmSound(trackAsked: Int, noBuzzerAsked: Boolean): Pair<Int, Boolean> {
        val track = if (trackAsked > 0) trackAsked else alarmRingTrack
        val buzz = !(noBuzzerAsked || alarmRingSpeakerOnly)
        return track to buzz
    }

    /** Dagdag sa sinasabi ng robot: ano ang tutunog. */
    private fun alarmSoundSuffix(track: Int, buzz: Boolean): String = when {
        // V5.7.0: pinapatay lang ng firmware ang buzzer kung sigurado ang speaker (alarm tone ng ESP32 o MUSIC)
        !buzz && (track == 255 || (espAlarmToneFw && alarmToneEnabled)) -> " " + tr("Speaker lang ang tutunog, walang buzzer!")
        !buzz && track > 0 -> " " + tr("Tutunog din ang speaker kasabay ng buzzer!")
        track == 255 -> " " + tr("May music pa at buzzer!")
        track > 0 -> " " + tr("Tutunog din ang speaker kasabay ng buzzer!")
        else -> ""
    }

    /**
     * Patugtugin ang track na napili mo para sa "naka-set na ang alarm". Hindi ito naka-mute ng Gemini/TTS setting
     * (ikaw mismo ang pumili ng track), at minamarkahan ang mic na "nagsasalita ang robot" para hindi marinig ng sarili.
     * Ibinabalik ang true kung may naka-set na track (ibig sabihin, hindi na kailangan ang TTS na kumpirmasyon).
     */
    private fun playAlarmSetTrack(track: Int = alarmSetTrack): Boolean {
        if (track <= 0) return false
        markDfSpeaking(track)
        val request = Request.Builder().url("$esp32BaseUrl/command?dir=PLAY&track=$track").build()
        httpClient.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                runOnUi { addVoiceLogEntry("⏰ track $track", "HTTP FAILED: ${e.message}") }
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.close()
            }
        })
        return true
    }

    private val alarmPollRunnable = object : Runnable {
        override fun run() {
            if (shuttingDown) return
            try { pollAlarm() } catch (_: Throwable) { }
            pitHandler.postDelayed(this, 2000L)
        }
    }

    // ======================= ALARM TONE SA SPEAKER NG ESP32 =======================
    // Kapag tumunog ang alarm ng robot, ipapadala ng app ang malakas na alarm tone (PCM) sa SPEAKER ng ESP32 - ang
    // parehong daan ng boses ng robot (TCP 8765 -> robot_voice.h -> PCM5102A/PAM8403). Mas malakas ito kaysa sa buzzer.
    // Inuulit ang 3-segundong tono hangga't tumutunog ang alarm; titigil kapag pinatay/na-snooze. Kailangan: firmware na
    // may voice module ("VOX=1" sa /ping) at naka-bukas ang app sa parehong WiFi. Nananatili ang buzzer bilang backup.
    private var alarmToneEnabled: Boolean
        get() = prefs.getBoolean("alarm_tone_enabled", true)
        set(value) { prefs.edit().putBoolean("alarm_tone_enabled", value).apply() }
    private var alarmToneStyle: Int
        get() = prefs.getInt("alarm_tone_style", AlarmTone.STYLE_BEEP).coerceIn(0, 2)
        set(value) { prefs.edit().putInt("alarm_tone_style", value.coerceIn(0, 2)).apply() }
    private var alarmToneVolume: Int
        get() = prefs.getInt("alarm_tone_volume", 90).coerceIn(30, 100)
        set(value) { prefs.edit().putInt("alarm_tone_volume", value.coerceIn(30, 100)).apply() }

    // V5.7.0: kapag ang firmware ay may "AT=1" sa /ping, ang ESP32 mismo ang gumagawa ng alarm tone (tumutunog kahit patay ang app)
    // at hindi na magpapadala ang app ng sarili nitong tono. Ang config (on/style/vol) ay ipinapadala sa ESP32.
    @Volatile private var espAlarmToneFw = false
    private var espAlarmToneSynced = false
    private fun pushAlarmToneCfg() {
        if (!espAlarmToneFw) return
        alarmApi.tone(alarmToneEnabled, alarmToneStyle, alarmToneVolume) { _, _ -> }
    }

    @Volatile private var alarmToneSentAt = 0L
    @Volatile private var alarmToneActive = false
    private var alarmToneFailLogged = false

    /** Tinatawag sa bawat poll (2s) habang tumutunog ang alarm, at kapag nagsimula ito. */
    private fun alarmToneTick() {
        if (!alarmToneEnabled || !alarmRinging || shuttingDown) return
        if (espAlarmToneFw) return      // ang ESP32 na mismo ang gumagawa ng tono
        if (!espVoiceReady) {
            if (!alarmToneFailLogged) {
                alarmToneFailLogged = true
                addVoiceLogEntry("⏰ speaker", "walang voice module ang firmware (VOX=1) - buzzer lang")
            }
            return
        }
        if (isSpeaking) return                                   // wag putulin ang sinasabi ng robot
        val now = System.currentTimeMillis()
        if (now - alarmToneSentAt < AlarmTone.SEGMENT_MS + 800L) return   // may tumutugtog pa
        sendAlarmToneSegment()
    }

    private fun sendAlarmToneSegment() {
        alarmToneSentAt = System.currentTimeMillis()
        alarmToneActive = true
        val pcm = AlarmTone.generate(alarmToneStyle, alarmToneVolume)
        espVoice.send(espVoiceHost(), pcm, AlarmTone.RATE) { outcome ->
            runOnUi {
                when (outcome) {
                    is EspVoiceClient.Outcome.Done -> {
                        // Tapos ang segment: ituloy agad (walang puwang) hangga't tumutunog
                        if (alarmRinging && alarmToneActive) { alarmToneSentAt = 0L; alarmToneTick() }
                    }
                    is EspVoiceClient.Outcome.NotStarted, is EspVoiceClient.Outcome.Interrupted -> {
                        alarmToneSentAt = 0L   // subukan ulit sa susunod na poll
                        if (!alarmToneFailLogged) {
                            alarmToneFailLogged = true
                            addVoiceLogEntry("⏰ speaker", "hindi nakapag-play ang speaker ng ESP32 - uulitin ko")
                        }
                    }
                }
            }
        }
    }

    private fun stopAlarmTone() {
        if (alarmToneActive) {
            alarmToneActive = false
            alarmToneSentAt = 0L
            try { espVoice.cancel() } catch (_: Throwable) { }   // titigil agad ang tunog sa ESP32
        }
        alarmToneFailLogged = false
    }

    /** Kada 2s: tingnan sa /ping kung tumutunog ang alarm ("|ALARM=1") at kung may tamang oras na ang ESP32 ("|TV=1"). */
    private fun pollAlarm() {
        if (alarmPollInFlight) return
        alarmPollInFlight = true
        val request = Request.Builder().url("$esp32BaseUrl/ping").build()
        navClient.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                alarmPollInFlight = false
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                val body = try { response.use { it.body?.string() } } catch (e: Exception) { null }
                alarmPollInFlight = false
                runOnUi { onAlarmPollResult(body) }
            }
        })
    }

    private fun onAlarmPollResult(body: String?) {
        val parts = body?.split("|")?.map { it.trim() } ?: return
        if (parts.firstOrNull() != "PONG") return
        val ringing = parts.contains("ALARM=1")
        espVoiceReady = parts.contains("VOX=1")   // V5.6.0: may voice module ang firmware
        val fwTone = parts.contains("AT=1")        // V5.7.0: kayang gumawa ng alarm tone ang firmware mismo
        if (!fwTone) { espAlarmToneFw = false; espAlarmToneSynced = false }
        else {
            espAlarmToneFw = true
            if (!espAlarmToneSynced) { espAlarmToneSynced = true; pushAlarmToneCfg() }   // itugma ang config ng ESP32 sa app
        }
        if (ringing && !alarmRinging) onAlarmRingStart()
        if (!ringing && alarmRinging) onAlarmRingEnd()
        if (ringing) alarmToneTick()
        // Walang NTP ang ESP32 (walang internet / bagong boot): ibigay ang oras ng phone para tumunog ang mga alarm.
        if (parts.contains("TV=0")) syncEspTimeIfNeeded()
    }

    private fun syncEspTimeIfNeeded() {
        val now = System.currentTimeMillis()
        if (now - lastAlarmTimeSyncAt < 30_000L) return
        lastAlarmTimeSyncAt = now
        alarmApi.syncTime { _, _ -> }
    }

    /** I-sync muna ang oras (ina-apply lang ng ESP32 kung wala itong tamang oras), saka ituloy ang [next]. */
    private fun alarmSyncThen(next: () -> Unit) {
        alarmApi.syncTime { _, _ -> next() }
    }

    private fun onAlarmRingStart() {
        alarmRinging = true
        addVoiceLogEntry("⏰", tr("Tumutunog ang alarm ng robot"))
        statusText.text = tr("⏰ Tumutunog ang alarm! Sabihin ang \"hinto\" para patayin.")
        try { if (robotSleeping) wakeUpFromSleep("⏰ alarm", early = false) } catch (_: Throwable) { }
        if (Build.VERSION.SDK_INT >= 27) {
            try { setShowWhenLocked(true); setTurnScreenOn(true) } catch (_: Throwable) { }
        }
        alarmRingDialog?.let { if (it.isShowing) it.dismiss() }
        alarmToneTick()   // tono sa speaker ng ESP32 (kung naka-ON sa Menu > Alarm)
        alarmRingDialog = ModernDialog()
            .setTitle(tr("⏰ Alarm!"))
            .setMessage(tr("Tumutunog ang alarm ng robot."))
            .setPositiveButton(tr("Patayin")) { _, _ ->
                alarmApi.stop { _, _ -> runOnUi { onAlarmRingEnd() } }
            }
            .setNeutralButton(tr("Snooze 5 min")) { _, _ ->
                alarmApi.snooze(5) { _, _ ->
                    runOnUi {
                        onAlarmRingEnd()
                        statusText.text = tr("⏰ Snooze: tutunog ulit pagkalipas ng 5 minuto")
                    }
                }
            }
            .showImmersive()
    }

    private fun onAlarmRingEnd() {
        alarmRinging = false
        stopAlarmTone()
        alarmRingDialog?.let { if (it.isShowing) it.dismiss() }
        alarmRingDialog = null
    }

    // ---------- Boses ----------

    /** "set alarm to 7pm" / "cancel alarm" / "anong alarm ko" / "patayin ang alarm" / "snooze alarm" - lokal, hindi dumadaan sa Gemini. */
    private fun tryHandleAlarmCommand(candidates: List<String>): String? {
        val intent = candidates.firstNotNullOfOrNull { AlarmVoiceParser.parse(it) } ?: return null
        return when (intent) {
            is AlarmIntent.Set -> {
                // Sasabihin AGAD ng robot ang oras na ise-set niya ("Sige, i-set ko ang alarm ng alas 7 ng umaga"),
                // hindi na hihintayin ang sagot ng ESP32. Kung may napiling track sa Menu > Alarm, ang track pa rin
                // ang kumpirmasyon (gaya ng dati), at sa English mode ay ang dating sagot.
                val preConfirmed = !isEnglish && alarmSetTrack <= 0
                if (preConfirmed) {
                    val line = alarmPreConfirmLine(intent)
                    alarmLastPreLine = line
                    statusText.text = "⏰ $line"
                    speak(line)
                }
                val (ringTrack, ringBuzz) = resolveAlarmSound(intent.track, intent.noBuzzer)
                alarmSyncThen {
                    alarmApi.set(intent.hour, intent.minute, intent.days, intent.once, track = ringTrack, buzz = ringBuzz) { st, err ->
                        runOnUi { onAlarmSetResult(intent, st, err, preConfirmed) }
                    }
                }
                "⏰ mag-set ng alarm sa ${AlarmFormat.time(intent.hour, intent.minute)}"
            }
            is AlarmIntent.Delete -> {
                alarmApi.list { st, err -> runOnUi { onAlarmDeletePlan(intent, st, err) } }
                "⏰ burahin ang alarm"
            }
            is AlarmIntent.Snooze -> {
                alarmApi.snooze(intent.minutes) { st, err ->
                    runOnUi {
                        if (st == null) { alarmSpeakError(err); return@runOnUi }
                        onAlarmRingEnd()
                        speak(tr("Sige, tutunog ulit pagkalipas ng {0} minuto.", intent.minutes.toString()))
                    }
                }
                "⏰ snooze ${intent.minutes} min"
            }
            AlarmIntent.StopRinging -> {
                alarmApi.stop { st, err ->
                    runOnUi {
                        if (st == null) { alarmSpeakError(err); return@runOnUi }
                        onAlarmRingEnd()
                        speak(tr("Napatay ko na ang alarm."))
                    }
                }
                "⏰ patayin ang alarm"
            }
            AlarmIntent.ListAlarms -> {
                alarmApi.list { st, err ->
                    runOnUi {
                        if (st == null) { alarmSpeakError(err); return@runOnUi }
                        val on = st.alarms.filter { it.enabled }
                        if (on.isEmpty()) speak(tr("Wala kang naka-set na alarm."))
                        else speak(tr("May {0} kang alarm: {1}.", on.size.toString(), AlarmFormat.spokenList(on)))
                    }
                }
                "⏰ listahan ng alarm"
            }
            AlarmIntent.NeedTime -> {
                speak(tr("Anong oras ang alarm? Sabihin mo, halimbawa, set alarm to 7 PM."))
                "⏰ walang oras na narinig"
            }
        }
    }

    private fun alarmSpeakError(err: String?, afterCurrentSpeech: Boolean = false) {
        addVoiceLogEntry("⏰", err ?: "error")
        statusText.text = "⏰ " + (err ?: tr("Hindi maabot ang robot"))
        val line = tr("Pasensya na, hindi ko maabot ang alarm ng robot.")
        if (afterCurrentSpeech) pitHandler.postDelayed({ speakWhenIdle(line) }, 1200L) else speak(line)
    }

    /** Hintayin munang matapos ang kasalukuyang sinasabi ng robot bago magsalita (hindi mapuputol ang naunang linya). */
    private fun speakWhenIdle(text: String, tries: Int = 30) {
        if (shuttingDown) return
        if (!isSpeaking || tries <= 0) { speak(text); return }
        pitHandler.postDelayed({ speakWhenIdle(text, tries - 1) }, 400L)
    }

    // ----- Pasalitang kumpirmasyon ng alarm (Tagalog) -----
    private val alarmPreConfirmTemplates = listOf(
        "Sige, i-set ko ang alarm {0}.",
        "Okay, ise-set ko na ang alarm {0}.",
        "Sige po, alarm {0}. Akong bahala!",
        "Noted! Ise-set ko ang alarm {0}.",
        "Copy! Alarm {0}, ise-set ko na.",
        "Walang problema, i-set ko ang alarm {0}.",
        "Sige idol, alarm {0}. Ise-set ko na ngayon din.",
        "Game! I-set natin ang alarm {0}."
    )
    private val alarmPreConfirmPicker = ConversationStarters.NoRepeat(4)
    private var alarmLastPreLine = ""

    /** "ng alas 7 ng umaga" / "bukas ng alas 7 ng umaga" / "araw-araw ng alas 6 ng umaga" / "tuwing Lunes hanggang Biyernes ng alas 6 ng umaga" */
    private fun alarmSpokenWhen(intent: AlarmIntent.Set): String {
        val time = AlarmFormat.spokenTagalog(intent.hour, intent.minute)
        val mask = intent.days and 0x7F
        val cal = java.util.Calendar.getInstance()
        if (mask == 0) {
            if (!intent.once) return "araw-araw ng $time"
            val nowMin = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
            // Lumipas na ang oras ngayong araw? Bukas na ang susunod na tutunog
            return if (intent.hour * 60 + intent.minute <= nowMin) "bukas ng $time" else "ng $time"
        }
        cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
        val tomorrowBit = 1 shl (cal.get(java.util.Calendar.DAY_OF_WEEK) - 1)
        if (intent.once && mask == tomorrowBit) return "bukas ng $time"
        return "${AlarmFormat.spokenDays(intent.days, intent.once)} ng $time"
    }

    /** "Sige, i-set ko ang alarm ng alas 7 ng umaga." (o "... gigisingin kita pagkalipas ng 30 minuto, mga alas 7:30 ng gabi.") */
    private fun alarmPreConfirmLine(intent: AlarmIntent.Set): String {
        var line = if (intent.relativeMinutes != null) {
            "Sige, gigisingin kita pagkalipas ng ${intent.relativeMinutes} minuto, mga ${AlarmFormat.spokenTagalog(intent.hour, intent.minute)}."
        } else {
            alarmPreConfirmPicker.pick(alarmPreConfirmTemplates).replace("{0}", alarmSpokenWhen(intent))
        }
        val (ringTrack, ringBuzz) = resolveAlarmSound(intent.track, intent.noBuzzer)
        line += alarmSoundSuffix(ringTrack, ringBuzz)
        return line
    }

    private fun onAlarmSetResult(intent: AlarmIntent.Set, st: AlarmState?, err: String?, preConfirmed: Boolean = false) {
        if (st == null) { alarmSpeakError(err, afterCurrentSpeech = preConfirmed); return }
        val t = AlarmFormat.time(intent.hour, intent.minute)
        var msg = when {
            !isEnglish && intent.relativeMinutes != null ->
                tr("Sige, gigisingin kita pagkalipas ng {0} minuto, mga {1}.", intent.relativeMinutes.toString(),
                    AlarmFormat.spokenTagalog(intent.hour, intent.minute))
            !isEnglish -> tr("Sige, naka-set na ang alarm {0}.", alarmSpokenWhen(intent))
            intent.relativeMinutes != null ->
                tr("Sige, gigisingin kita pagkalipas ng {0} minuto, mga {1}.", intent.relativeMinutes.toString(), t)
            intent.days == 0 && intent.once -> tr("Sige, naka-set na ang alarm sa {0}.", t)
            else -> tr("Sige, naka-set na ang alarm sa {0}, {1}.", t, AlarmFormat.days(intent.days, intent.once))
        }
        val (ringTrack, ringBuzz) = resolveAlarmSound(intent.track, intent.noBuzzer)
        msg += alarmSoundSuffix(ringTrack, ringBuzz)
        val warn = if (!st.timeValid) tr("Pero wala pang tamang oras ang robot, kaya hindi pa tutunog.") else ""
        if (preConfirmed) {
            // Nasabi na ang kumpirmasyon bago pa ang sagot ng ESP32 - ang babala lang ang idadagdag (pagkatapos ng linya)
            statusText.text = "⏰ $alarmLastPreLine $warn".trim()
            if (warn.isNotEmpty()) pitHandler.postDelayed({ speakWhenIdle(warn) }, 1200L)
            return
        }
        statusText.text = "⏰ $msg $warn".trim()
        // May napiling track sa menu: ANG TRACK LANG ang kumpirmasyon (walang TTS na sasabay para hindi magkagulo ang boses).
        // Ang babala lang (kapag may problema) ay sasabihin PAGKATAPOS ng clip.
        if (playAlarmSetTrack()) {
            if (warn.isNotEmpty()) {
                val wait = (dfSpeakingUntil - System.currentTimeMillis()).coerceIn(0L, 20_000L)
                pitHandler.postDelayed({ if (!shuttingDown) speak(warn) }, wait)
            }
        } else {
            speak("$msg $warn".trim())
        }
    }

    private fun onAlarmDeletePlan(intent: AlarmIntent.Delete, st: AlarmState?, err: String?) {
        if (st == null) { alarmSpeakError(err); return }
        if (intent.all) {
            alarmApi.deleteAll { s2, e2 ->
                runOnUi { if (s2 == null) alarmSpeakError(e2) else speak(tr("Binura ko ang lahat ng alarm.")) }
            }
            return
        }
        val targets: List<EspAlarm>
        val label: String
        val hourReq = intent.hour
        val minReq = intent.minute
        if (hourReq != null && minReq != null) {
            targets = st.alarms.filter {
                it.minute == minReq && (if (intent.hour12Only) it.hour % 12 == hourReq else it.hour == hourReq)
            }
            label = if (intent.hour12Only) "${if (hourReq == 0) 12 else hourReq}:${minReq.toString().padStart(2, '0')}"
            else AlarmFormat.time(hourReq, minReq)
        } else {
            targets = if (st.alarms.size == 1) st.alarms else emptyList()
            label = ""
            if (st.alarms.isEmpty()) { speak(tr("Wala kang naka-set na alarm.")); return }
            if (st.alarms.size > 1) {
                speak(tr("Marami kang alarm. Sabihin kung anong oras ang buburahin, o sabihin ang burahin lahat ng alarm."))
                return
            }
        }
        if (targets.isEmpty()) {
            speak(tr("Walang alarm sa {0}.", label))
            return
        }
        deleteAlarmsSequentially(targets.map { it.id }) { e ->
            runOnUi {
                if (e != null) alarmSpeakError(e)
                else speak(if (label.isEmpty()) tr("Binura ko na ang alarm.") else tr("Binura ko ang alarm sa {0}.", label))
            }
        }
    }

    /** Isa-isa (ang web server ng ESP32 ay hindi maaasahan sa sabay-sabay na request). */
    private fun deleteAlarmsSequentially(ids: List<Int>, done: (String?) -> Unit) {
        if (ids.isEmpty()) { done(null); return }
        alarmApi.delete(ids.first()) { st, err ->
            if (st == null) done(err) else deleteAlarmsSequentially(ids.drop(1), done)
        }
    }

    // ---------- Screen: Menu > ⏰ Alarm ----------

    private fun showAlarmDialog() {
        val statusLine = TextView(this).apply {
            textSize = 12f
            text = tr("Kinukuha ang listahan mula sa robot...")
            setPadding(0, 0, 0, 12)
        }
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var refresh: () -> Unit = {}
        var triedSync = false

        val addButton = android.widget.Button(this).apply {
            text = tr("➕ Magdagdag ng alarm")
            setAllCaps(false)
            setOnClickListener {
                android.app.TimePickerDialog(this@MainActivity, { _, h, m ->
                    showAlarmOptionsDialog(h, m) { refresh() }
                }, 7, 0, false).show()
            }
        }
        // Track na tutugtog pagkatapos mag-set ng alarm (boses man o screen)
        val confirmLabel = TextView(this).apply {
            text = tr("🔊 Track na tutugtog pagkatapos mag-set ng alarm (DFPlayer, 0 = wala):")
            textSize = 12f
            setPadding(0, 24, 0, 4)
        }
        val confirmInput = EditText(this).apply {
            hint = tr("Numero ng track (0 = wala)")
            inputType = InputType.TYPE_CLASS_NUMBER
            if (alarmSetTrack > 0) setText(alarmSetTrack.toString())
        }
        val confirmSave = android.widget.Button(this).apply {
            text = tr("💾 I-save")
            setAllCaps(false)
            setOnClickListener {
                val n = confirmInput.text.toString().trim().toIntOrNull()?.coerceIn(0, 255) ?: 0
                alarmSetTrack = n
                statusLine.text = if (n > 0) tr("Na-save: track {0} ang tutugtog pagkatapos mag-set ng alarm", n.toString())
                else tr("Na-save: walang track (TTS na lang ang kumpirmasyon)")
            }
        }
        val confirmTest = android.widget.Button(this).apply {
            text = tr("▶ Test")
            setAllCaps(false)
            setOnClickListener {
                val n = confirmInput.text.toString().trim().toIntOrNull()?.coerceIn(0, 255) ?: 0
                if (n > 0) playAlarmSetTrack(n) else statusLine.text = tr("Maglagay muna ng track number")
            }
        }
        val confirmRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(confirmSave)
            addView(confirmTest)
        }
        // Default na tunog KAPAG TUMUNOG ang alarm (voice o screen): speaker ng robot kasabay ng buzzer, o speaker lang
        val ringLabel = TextView(this).apply {
            text = tr("🔔 Tunog kapag tumunog ang alarm - DFPlayer track sa speaker ng robot (0 = buzzer lang, 255 = MUSIC):")
            textSize = 12f
            setPadding(0, 32, 0, 4)
        }
        val ringInput = EditText(this).apply {
            hint = tr("Numero ng track (0 = buzzer lang)")
            inputType = InputType.TYPE_CLASS_NUMBER
            if (alarmRingTrack > 0) setText(alarmRingTrack.toString())
        }
        val ringSpeakerOnlySw = Switch(this).apply {
            text = tr("🔕 Speaker lang (walang buzzer) - mas malakas at mas malinis ang tunog")
            isChecked = alarmRingSpeakerOnly
            setPadding(0, 12, 0, 8)
        }
        val ringNote = TextView(this).apply {
            text = tr("Kapag OFF, tutunog ang speaker KASABAY ng buzzer. Kapag ON, papatayin ang buzzer kung may alarm tone ng ESP32 (o MUSIC) na tutunog - kung wala, tutunog pa rin ang buzzer para hindi mananahimik ang alarm. Sa bagong alarm lang ito mag-aapply - i-set ulit ang mga luma. Masasabi rin sa boses: \"speaker lang\" o \"walang buzzer\".")
            textSize = 11f
            setPadding(0, 0, 0, 8)
        }
        val ringSave = android.widget.Button(this).apply {
            text = tr("💾 I-save")
            setAllCaps(false)
            setOnClickListener {
                val n = ringInput.text.toString().trim().toIntOrNull()?.coerceIn(0, 255) ?: 0
                alarmRingTrack = n
                alarmRingSpeakerOnly = ringSpeakerOnlySw.isChecked
                val (t, b) = resolveAlarmSound(0, false)
                statusLine.text = tr("Na-save: tutunog ang {0}", when {
                    !b -> tr("speaker lang (track {0})", t.toString())
                    t > 0 -> tr("speaker (track {0}) kasabay ng buzzer", t.toString())
                    else -> tr("buzzer lang")
                })
            }
        }
        val ringTest = android.widget.Button(this).apply {
            text = tr("▶ Test speaker")
            setAllCaps(false)
            setOnClickListener {
                val n = ringInput.text.toString().trim().toIntOrNull()?.coerceIn(0, 255) ?: 0
                if (n > 0) playAlarmSetTrack(n) else statusLine.text = tr("Maglagay muna ng track number (o gamitin ang ▶ Test alarm tone sa ibaba)")
            }
        }
        val ringRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(ringSave)
            addView(ringTest)
        }
        // Alarm tone sa SPEAKER ng ESP32 (galing sa app) - mas malakas kaysa buzzer
        val toneTitle = TextView(this).apply {
            text = tr("📢 Alarm tone sa speaker ng ESP32 (mas malakas kaysa buzzer)")
            textSize = 14f
            setPadding(0, 40, 0, 4)
        }
        val toneSwitch = Switch(this).apply {
            text = tr("Patunugin ang alarm tone sa speaker ng robot")
            isChecked = alarmToneEnabled
            setOnCheckedChangeListener { _, on -> alarmToneEnabled = on; pushAlarmToneCfg() }
        }
        val toneStyles = listOf(
            tr("🔔 Beep-beep (alarm clock)"), tr("🚨 Sirena"), tr("🎵 Melody (pa-taas)")
        )
        val toneGroup = android.widget.RadioGroup(this).apply { orientation = android.widget.RadioGroup.VERTICAL }
        val toneButtons = toneStyles.mapIndexed { i, label ->
            android.widget.RadioButton(this).apply {
                id = View.generateViewId()
                text = label
                isChecked = (alarmToneStyle == i)
                setOnClickListener { alarmToneStyle = i; pushAlarmToneCfg() }
            }
        }
        toneButtons.forEach { toneGroup.addView(it) }
        val toneVolLabel = TextView(this).apply {
            text = tr("Lakas ng tono: {0}%", alarmToneVolume.toString())
            textSize = 12f
            setPadding(0, 12, 0, 0)
        }
        val toneVolBar = android.widget.SeekBar(this).apply {
            max = 70                          // 30..100%
            progress = alarmToneVolume - 30
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, p: Int, fromUser: Boolean) {
                    toneVolLabel.text = tr("Lakas ng tono: {0}%", (p + 30).toString())
                    if (fromUser) alarmToneVolume = p + 30
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) { pushAlarmToneCfg() }
            })
        }
        val toneTest = android.widget.Button(this).apply {
            text = tr("▶ Test alarm tone")
            setAllCaps(false)
            setOnClickListener {
                if (espAlarmToneFw) {
                    // V5.7.0: ang ESP32 mismo ang gagawa ng tono (parehong tunog ng tutunog sa alarm)
                    alarmApi.toneTest(alarmToneStyle, alarmToneVolume) { st, err ->
                        runOnUi {
                            statusLine.text = if (st != null) tr("Tumutunog ang test sa speaker ng robot (4 segundo)")
                                              else (err ?: tr("Hindi maabot ang robot"))
                        }
                    }
                } else if (!espVoiceReady) {
                    statusLine.text = tr("Walang voice module ang firmware ng robot (kailangan ang VOX=1) o hindi pa nakakonekta")
                } else {
                    espVoice.send(espVoiceHost(), AlarmTone.generate(alarmToneStyle, alarmToneVolume), AlarmTone.RATE) { }
                    statusLine.text = tr("Tumutunog ang test sa speaker ng robot (3 segundo)")
                }
            }
        }
        val toneNote = TextView(this).apply {
            text = tr("Kapag V5.7.0 pataas ang firmware (may \"AT=1\"), ang ESP32 mismo ang gumagawa ng tono at tumutunog ito kahit patay ang app. Sa lumang firmware, ang app ang magpapadala ng tono (kailangang bukas ang app at nasa parehong WiFi). Nananatili ang buzzer bilang backup maliban kung naka-ON ang \"Speaker lang\". Titigil ang tono kapag pinatay o na-snooze ang alarm.")
            textSize = 11f
            setPadding(0, 8, 0, 8)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 16)
            addView(statusLine)
            addView(listBox)
            addView(addButton)
            addView(confirmLabel)
            addView(confirmInput)
            addView(confirmRow)
            addView(ringLabel)
            addView(ringInput)
            addView(ringSpeakerOnlySw)
            addView(ringNote)
            addView(ringRow)
            addView(toneTitle)
            addView(toneSwitch)
            addView(toneGroup)
            addView(toneVolLabel)
            addView(toneVolBar)
            addView(toneTest)
            addView(toneNote)
        }
        val scroll = ScrollView(this).apply { addView(box) }

        refresh = {
            runOnUi { statusLine.text = tr("Kinukuha ang listahan mula sa robot...") }
            alarmApi.list { st, err ->
                if (st != null && !st.timeValid && !triedSync) {
                    triedSync = true
                    alarmApi.syncTime { _, _ -> refresh() }
                } else {
                    runOnUi { renderAlarmList(st, err, statusLine, listBox) { refresh() } }
                }
            }
        }
        refresh()

        ModernDialog()
            .setTitle(tr("⏰ Alarm ng Robot"))
            .setMessage(tr("Ang robot ang tumutunog ng alarm, kahit patay ang app. Pwede ka ring mag-set gamit ang boses: \"set alarm to 7 PM\"."))
            .setView(scroll)
            .setPositiveButton(tr("Isara"), null)
            .showImmersive()
    }

    private fun renderAlarmList(st: AlarmState?, err: String?, statusLine: TextView, listBox: LinearLayout, refresh: () -> Unit) {
        listBox.removeAllViews()
        if (st == null) {
            statusLine.text = "⚠️ " + (err ?: tr("Hindi maabot ang robot"))
            return
        }
        val fmt = java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("GMT+08:00")
        }
        val clock = if (st.timeValid) tr("🕒 Oras ng robot: {0}", fmt.format(java.util.Date(st.nowEpoch * 1000L)))
        else tr("🕒 Wala pang tamang oras ang robot (walang internet?)")
        statusLine.text = clock + (if (st.snooze) "  ·  💤 snooze" else "")

        if (st.ringing) {
            listBox.addView(android.widget.Button(this).apply {
                text = tr("🔕 Patayin ang tumutunog")
                setAllCaps(false)
                setOnClickListener { alarmApi.stop { _, _ -> runOnUi { onAlarmRingEnd(); refresh() } } }
            })
        }
        if (st.alarms.isEmpty()) {
            listBox.addView(TextView(this).apply {
                text = tr("Walang alarm. Pindutin ang ➕ o sabihin: \"set alarm to 7 PM\".")
                textSize = 13f
                setPadding(0, 12, 0, 12)
            })
            return
        }
        for (a in st.alarms) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 8, 0, 8)
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            val sw = Switch(this).apply {
                text = AlarmFormat.time(a.hour, a.minute) + "\n" + AlarmFormat.days(a.days, a.once) +
                    (if (a.label.isNotBlank()) " · ${a.label}" else "") +
                    AlarmFormat.sound(a.track, a.buzz).let { if (it.isEmpty()) "" else " · $it" }
                textSize = 15f
                isChecked = a.enabled
                setOnCheckedChangeListener { _, checked ->
                    alarmApi.enable(a.id, checked) { s2, e2 ->
                        if (s2 == null) runOnUi { statusLine.text = "⚠️ " + (e2 ?: "") }
                    }
                }
            }
            row.addView(sw, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(android.widget.Button(this).apply {
                text = "🗑"
                setAllCaps(false)
                setOnClickListener { alarmApi.delete(a.id) { _, _ -> refresh() } }
            })
            listBox.addView(row)
        }
    }

    /** Pagkatapos pumili ng oras: araw, ulitin ba, pangalan, at (opsyonal) DFPlayer track. */
    private fun showAlarmOptionsDialog(hour: Int, minute: Int, onDone: () -> Unit) {
        val names = listOf("Lin", "Lun", "Mar", "Miy", "Huw", "Biy", "Sab")
        val checks = names.map { n -> android.widget.CheckBox(this).apply { text = n } }
        val daysRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            checks.forEach { addView(it) }
        }
        val daysScroll = android.widget.HorizontalScrollView(this).apply { addView(daysRow) }
        val repeatSwitch = Switch(this).apply {
            text = tr("🔁 Ulit-ulitin (tuwing). OFF = isang beses lang")
            isChecked = false
            setPadding(0, 12, 0, 8)
        }
        val labelInput = EditText(this).apply {
            hint = tr("Pangalan (opsyonal)")
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
        }
        val trackInput = EditText(this).apply {
            hint = tr("DFPlayer track (0 = gamitin ang default sa Menu > Alarm, 255 = MUSIC)")
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val speakerOnlySwitch = Switch(this).apply {
            text = tr("🔕 Speaker lang (walang buzzer)")
            isChecked = alarmRingSpeakerOnly
            setPadding(0, 12, 0, 8)
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 16)
            addView(TextView(this@MainActivity).apply {
                text = tr("Mga araw (wala = kahit anong araw):")
                textSize = 12f
            })
            addView(daysScroll)
            addView(repeatSwitch)
            addView(labelInput)
            addView(trackInput)
            addView(speakerOnlySwitch)
        }
        ModernDialog()
            .setTitle(tr("⏰ Alarm sa {0}", AlarmFormat.time(hour, minute)))
            .setView(box)
            .setPositiveButton(tr("I-set")) { _, _ ->
                var mask = 0
                checks.forEachIndexed { i, c -> if (c.isChecked) mask = mask or (1 shl i) }
                if (mask == 0x7F) mask = 0
                val once = !repeatSwitch.isChecked
                val askedTrack = trackInput.text.toString().trim().toIntOrNull()?.coerceIn(0, 255) ?: 0
                val (track, buzz) = resolveAlarmSound(askedTrack, speakerOnlySwitch.isChecked)
                val label = labelInput.text.toString().trim()
                alarmSyncThen {
                    alarmApi.set(hour, minute, mask, once, track, label, buzz = buzz) { st, err ->
                        runOnUi {
                            if (st == null) alarmSpeakError(err)
                            else {
                                statusText.text = "⏰ " + tr("Naka-set: {0}", AlarmFormat.time(hour, minute))
                                playAlarmSetTrack()   // track na napili sa Menu > ⏰ Alarm (kung meron)
                            }
                            onDone()
                        }
                    }
                }
            }
            .setNegativeButton(tr("Cancel"), null)
            .showImmersive()
    }

    private fun showIpSettingDialog() {
        val input = EditText(this).apply {
            hint = tr("hal. 192.168.1.25 o 192.168.43.100")
            inputType = InputType.TYPE_CLASS_TEXT
            setText(esp32BaseUrl.removePrefix("http://"))
        }
        val findStatus = TextView(this).apply { textSize = 12f }
        val findButton = android.widget.Button(this).apply {
            text = tr("🔎 Hanapin ang robot sa WiFi")
            setAllCaps(false)
            setOnClickListener {
                findStatus.text = tr("Hinahanap sa WiFi... (ilang segundo)")
                val started = Esp32Finder.scanAsync(input.text.toString().trim()) { found ->
                    runOnUi {
                        when {
                            found.isEmpty() -> findStatus.text = tr("Walang nakitang robot. Naka-on ba ito at nasa parehong WiFi?")
                            found.size == 1 -> {
                                input.setText(found[0].ip)
                                findStatus.text = tr("✅ Nahanap: {0} - pindutin ang Save", found[0].ip)
                            }
                            else -> {
                                input.setText(found[0].ip)
                                findStatus.text = tr("May {0} nahanap: {1}. Ang una ang inilagay - tiyaking ito ang robot mo.",
                                    found.size.toString(), found.joinToString(", ") { it.ip })
                            }
                        }
                    }
                }
                if (!started) findStatus.text = tr("Naghahanap pa - maghintay sandali")
            }
        }
        val autoSwitch = android.widget.Switch(this).apply {
            text = tr("Awtomatikong hanapin ang robot kapag nawala ang koneksyon")
            isChecked = esp32AutoFind
            setOnCheckedChangeListener { _, checked -> esp32AutoFind = checked }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 16)
            addView(input)
            addView(findButton)
            addView(findStatus)
            addView(autoSwitch)
        }

        ModernDialog()
            .setTitle(tr("I-set ang IP Address ng Robot"))
            .setMessage(tr("Tignan sa OLED screen ng robot o Serial Monitor ang kasalukuyang IP nito bago i-save."))
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val newIp = input.text.toString().trim()
                if (newIp.isNotEmpty()) {
                    esp32BaseUrl = newIp
                    statusText.text = tr("IP na-update: {0}", newIp)
                }
            }
            .setNegativeButton("Cancel", null)
            .showImmersive()
    }

    private fun showDistanceSettingsDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 24)
        }

        val closeInput = EditText(this).apply {
            hint = "close (default 0.40)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(closeFaceWidthRatio.toString())
        }
        val farInput = EditText(this).apply {
            hint = "far (default 0.23)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(farFaceWidthRatio.toString())
        }
        val tooFarInput = EditText(this).apply {
            hint = "too far (default 0.15)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(tooFarFaceWidthRatio.toString())
        }

        container.addView(TextView(this).apply { text = tr("Close (BACKWARD kapag lumagpas dito):") })
        container.addView(closeInput)
        container.addView(TextView(this).apply { text = tr("Far (FORWARD kapag mas mababa dito):"); setPadding(0, 24, 0, 0) })
        container.addView(farInput)
        container.addView(TextView(this).apply { text = tr("Too Far (STOP/give up kapag mas mababa dito):"); setPadding(0, 24, 0, 0) })
        container.addView(tooFarInput)
        container.addView(TextView(this).apply {
            text = tr("Tip: dapat close > far > too far. Mas mababa = mas maagang mag-react ang robot.")
            textSize = 11f
            setPadding(0, 16, 0, 0)
        })

        val scrollView = ScrollView(this).apply { addView(container) }

        ModernDialog()
            .setTitle("📏 Distance Settings")
            .setView(scrollView)
            .setPositiveButton(tr("I-save")) { _, _ ->
                val newClose = closeInput.text.toString().toFloatOrNull()
                val newFar = farInput.text.toString().toFloatOrNull()
                val newTooFar = tooFarInput.text.toString().toFloatOrNull()

                if (newClose != null && newFar != null && newTooFar != null &&
                    newClose > newFar && newFar > newTooFar
                ) {
                    closeFaceWidthRatio = newClose
                    farFaceWidthRatio = newFar
                    tooFarFaceWidthRatio = newTooFar
                    statusText.text = tr("Na-update ang distance settings")
                } else {
                    statusText.text = tr("Invalid values — dapat close > far > too far")
                }
            }
            .setNeutralButton(tr("I-reset sa default")) { _, _ ->
                closeFaceWidthRatio = 0.40f
                farFaceWidthRatio = 0.23f
                tooFarFaceWidthRatio = 0.15f
                statusText.text = tr("Na-reset sa default ang distance settings")
            }
            .setNegativeButton("Cancel", null)
            .showImmersive()
    }

    private fun showVoiceTurnDialog() {
        val invertSwitch = Switch(this).apply {
            text = tr("↔️  I-baliktad ang kaliwa/kanan ng voice commands")
            isChecked = voiceInvertTurn
            setPadding(0, 16, 0, 16)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 16)
        }
        box.addView(invertSwitch)

        ModernDialog()
            .setTitle(tr("🔄 Ikot (Voice)"))
            .setMessage(tr("Para sa mga utos na \"kaliwa\" / \"kanan\" (kasama ang galing kay Gemini at ang custom commands na LEFT/RIGHT). Kung mali pa rin ang ikot ng robot, i-toggle ito. Hindi naaapektuhan ang face tracking at Camera Nav (may sariling invert ang Camera Nav)."))
            .setView(box)
            .setPositiveButton(tr("I-save")) { _, _ ->
                voiceInvertTurn = invertSwitch.isChecked
                statusText.text = if (voiceInvertTurn) tr("🔄 Baligtad na ang kaliwa/kanan ng voice") else tr("🔄 Normal na ang kaliwa/kanan ng voice")
            }
            .setNegativeButton("Cancel", null)
            .showImmersive()
    }

    private fun showWakeWordDialog() {
        val enabledSwitch = Switch(this).apply {
            text = tr("🔔  Gamitin ang wake word (kailangang sabihin muna ang \"Rustech\")")
            isChecked = wakeEnabled
            setPadding(0, 16, 0, 16)
        }
        val aliasInput = EditText(this).apply {
            hint = "rustech, roasted, prostate, plastic, class tech"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 3
            setText(wakeAliasesRaw)
        }
        val addHeardButton = Button(this).apply {
            text = tr("➕  Idagdag ang mga huling na-ignore (i-review bago i-save)")
            isAllCaps = false
            setOnClickListener {
                val known = wakeAliasSet()
                val extra = voiceLog
                    .filter { it.third.startsWith("na-ignore (walang wake word)") }
                    .take(10)
                    .mapNotNull { entry -> entry.second.trim().split(Regex("\\s+")).firstOrNull() }
                    .map { normWake(it) }
                    .filter { it.length >= 3 && it !in known }
                    .distinct()
                if (extra.isEmpty()) {
                    statusText.text = tr("Wala pang bagong maidadagdag mula sa Voice Log")
                } else {
                    val current = aliasInput.text.toString().trim().trimEnd(',')
                    aliasInput.setText((if (current.isEmpty()) "" else "$current, ") + extra.joinToString(", "))
                }
            }
        }
        val windowInput = EditText(this).apply {
            hint = tr("Segundo (5-120), default 15")
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(wakeWindowSec.toString())
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 16)
        }
        box.addView(enabledSwitch)
        box.addView(TextView(this).apply {
            text = tr("Mga salitang tatanggapin bilang \"Rustech\" (pinaghihiwalay ng kuwit):")
            setPadding(0, 24, 0, 0)
        })
        box.addView(aliasInput)
        box.addView(addHeardButton)
        box.addView(TextView(this).apply {
            text = tr("Gaano katagal gising pagkatapos ng wake word / sagot ng robot (segundo):")
            setPadding(0, 24, 0, 0)
        })
        box.addView(windowInput)
        val personSearchSwitch = Switch(this).apply {
            text = tr("🔍  Hanapin ang tao kapag tinawag (iikot ang robot kung wala siyang nakikita)")
            isChecked = personSearchEnabled
            setPadding(0, 32, 0, 16)
        }
        box.addView(personSearchSwitch)
        val soundSearchSwitch = Switch(this).apply {
            text = tr("🔊  Hanapin ang nagsasalita (kapag may narinig na boses pero wala siyang nakikitang tao, kahit walang wake word)")
            isChecked = soundSearchEnabled
            setPadding(0, 16, 0, 16)
        }
        box.addView(soundSearchSwitch)

        // Eyes mood kapag tinawag ang wake word
        box.addView(TextView(this).apply {
            text = tr("😊 Eyes mood kapag tinawag ang wake word:")
            setPadding(0, 24, 0, 8)
        })
        val (wakeEyesPicker, getWakeEyesKey) = buildExpressionPicker(wakeEyesKey)
        box.addView(wakeEyesPicker)

        // DFPlayer track (offline mode)
        box.addView(TextView(this).apply {
            text = tr("🔊 DFPlayer track kapag tinawag (para sa offline mode, naka-OFF ang Gemini). Pwedeng marami, pinaghihiwalay ng kuwit - random ang pipiliin. Blangko = TTS ng phone ang sasagot:")
            setPadding(0, 24, 0, 0)
        })
        val wakeTracksInput = EditText(this).apply {
            hint = tr("hal. 12 o 12,13,14")
            inputType = InputType.TYPE_CLASS_TEXT
            setText(wakeTracksRaw)
        }
        box.addView(wakeTracksInput)
        box.addView(Button(this).apply {
            text = tr("▶  Subukan ang unang track")
            isAllCaps = false
            setOnClickListener {
                val first = TrackList.parse(wakeTracksInput.text.toString()).firstOrNull()
                if (first == null) {
                    statusText.text = tr("Maglagay muna ng track number")
                } else {
                    testDfPlayerTrack(first) { ok, msg -> statusText.text = (if (ok) "🔊 " else "⚠️ ") + msg }
                }
            }
        })

        ModernDialog()
            .setTitle("🔔 Wake Word")
            .setMessage(tr("Hindi kilala ni Vosk ang \"Rustech\", kaya naririnig niya ito bilang ibang salita. Idagdag dito ang mga naririnig niya (makikita sa Voice Log bilang \"walang wake word\"). Ang \"hinto/stop\" ay gumagana PALAGI kahit walang wake word."))
            .setView(box)
            .setPositiveButton(tr("I-save")) { _, _ ->
                wakeEnabled = enabledSwitch.isChecked
                personSearchEnabled = personSearchSwitch.isChecked
                soundSearchEnabled = soundSearchSwitch.isChecked
                wakeEyesKey = getWakeEyesKey()
                wakeTracksRaw = wakeTracksInput.text.toString()
                    .split(",").mapNotNull { it.trim().toIntOrNull() }.filter { it > 0 }.joinToString(",")
                val aliases = aliasInput.text.toString().trim()
                wakeAliasesRaw = if (aliases.isBlank()) defaultWakeAliases else aliases
                val sec = windowInput.text.toString().toIntOrNull()
                if (sec != null && sec in 5..120) wakeWindowSec = sec
                awakeUntil = 0L
                statusText.text = if (wakeEnabled) tr("🔔 Wake word naka-on") else tr("Wake word naka-off")
            }
            .setNeutralButton(tr("I-reset ang listahan")) { _, _ ->
                wakeAliasesRaw = defaultWakeAliases
                statusText.text = tr("Na-reset ang listahan ng wake word")
            }
            .setNegativeButton("Cancel", null)
            .showImmersive()
    }

    private fun showMicSensitivityDialog() {
        val input = EditText(this).apply {
            hint = "0-100 (default 50)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText((micConfidenceThreshold * 100).toInt().toString())
        }

        ModernDialog()
            .setTitle("🎤 Mic Sensitivity")
            .setMessage(tr("Minimum confidence (%) bago ituring na valid ang narinig. Mas mataas = mas mahigpit/malinaw kailangan sabihin."))
            .setView(input)
            .setPositiveButton(tr("I-save")) { _, _ ->
                val percent = input.text.toString().toIntOrNull()
                if (percent != null && percent in 0..100) {
                    micConfidenceThreshold = percent / 100f
                    statusText.text = tr("Mic sensitivity na-update: {0}%", percent)
                } else {
                    statusText.text = tr("Invalid value — dapat 0-100")
                }
            }
            .setNeutralButton(tr("I-reset sa default (50%)")) { _, _ ->
                micConfidenceThreshold = 0.5f
                statusText.text = tr("Na-reset sa default ang mic sensitivity")
            }
            .setNegativeButton("Cancel", null)
            .showImmersive()
    }

    private fun showEnrollDialog() {
        val embedding = lastUnknownFaceEmbedding
        if (embedding == null) {
            statusText.text = tr("Wala pang mukha na nakuha, subukan ulit")
            return
        }

        // Kunin ang snapshot ng mga huling frames (iba't ibang anggulo) para maraming samples ang ma-enroll
        val nowMs = System.currentTimeMillis()
        val snapshot = recentUnknownEmbeddings
            .filter { nowMs - it.first <= unknownBufferMaxAgeMs }
            .map { it.second }
        val samples = FaceStore.filterConsistent(if (snapshot.isEmpty()) listOf(embedding) else snapshot)

        val input = EditText(this).apply {
            hint = tr("Pangalan (hal. Rusty)")
            inputType = InputType.TYPE_CLASS_TEXT
        }

        ModernDialog()
            .setTitle(tr("Mag-enroll ng mukha"))
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    faceStore.enroll(name, samples)
                    recentUnknownEmbeddings.clear()
                    statusText.text = tr("Na-enroll: {0}", name)
                    canEnroll = false
                    lastUnknownFaceEmbedding = null
                }
            }
            .setNegativeButton("Cancel", null)
            .showImmersive()
    }

    private fun showManageCommandsDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 24)
        }

        val existing = commandStore.all()
        if (existing.isEmpty()) {
            container.addView(TextView(this).apply {
                text = tr("Wala pang custom na command.")
                setPadding(0, 0, 0, 24)
            })
        } else {
            for (cmd in existing) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                row.addView(TextView(this@MainActivity).apply {
                    val actionPart = if (cmd.action.isNotBlank()) " [ESP32: ${cmd.action}]" else ""
                    val replyDisplay = cmd.reply.replace("||", " / ")
                    val triggerDisplay = cmd.trigger.replace("||", " / ")
                    val exprPart = if (cmd.expression.isNotEmpty()) tr(" [mata: {0}]", expressionLabel(cmd.expression)) else ""
                    text = "\"$triggerDisplay\" -> \"$replyDisplay\"$actionPart$exprPart"
                    textSize = 13f
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                row.addView(Button(this@MainActivity).apply {
                    text = tr("I-edit")
                    textSize = 10f
                    setOnClickListener {
                        showEditCommandDialog(cmd)
                    }
                })
                row.addView(Button(this@MainActivity).apply {
                    text = tr("Tanggalin")
                    textSize = 10f
                    setOnClickListener {
                        commandStore.remove(cmd.trigger)
                        showManageCommandsDialog()
                    }
                })
                container.addView(row)
            }
        }

        container.addView(View(this).apply {
            setBackgroundColor(0xFFCCCCCC.toInt())
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 2)
                .apply { topMargin = 32; bottomMargin = 32 }
        })

        container.addView(TextView(this).apply { text = tr("Magdagdag ng bagong command:") })

        val triggerInput = EditText(this).apply {
            hint = tr("Sasabihin (hiwalayin ng || kung ibat-ibang paraan ng pagsabi)")
            inputType = InputType.TYPE_CLASS_TEXT
        }
        container.addView(triggerInput)
        container.addView(
            TextView(this).apply {
                text = tr("Tip: pwede maglagay ng ibat-ibang paraan ng pagsabi na pinaghihiwalay ng || (hal. \"abante||punta ka sa unahan||forward\") - kahit alin ang sabihin, tutugma pa rin sa parehong command.")
                textSize = 11f
                setPadding(0, 4, 0, 12)
            }
        )
        val replyInput = EditText(this).apply {
            hint = tr("Isasagot ng robot (hiwalayin ng || kung gusto ng ilang variation)")
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val actionInput = EditText(this).apply {
            hint = tr("ESP32 action (opsyonal - hal. LEFT, RIGHT, STOP, dfplayer play N o dfplayer play 12,13,14 (random) - hiwalayin ng || kung gusto ng sabay)")
            // Walang autocapitalize/autocorrect - ang mga ESP32 param na gaya ng "track=" ay
            // case-sensitive, kaya delikado kung baguhin ng keyboard ang unang letra.
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        }
        container.addView(replyInput)
        container.addView(
            TextView(this).apply {
                text = tr("Tip: pwede maglagay ng maraming sagot na pinaghihiwalay ng || (hal. \"sige||ok sige||heto na\") - random na pipiliin ng robot para di paulit-ulit.")
                textSize = 11f
                setPadding(0, 4, 0, 12)
            }
        )
        container.addView(actionInput)
        container.addView(TextView(this).apply { text = tr("Expression ng mata kapag natanggap ang command:"); setPadding(0, 24, 0, 8) })
        val (expressionPicker, getExpression) = buildExpressionPicker("")
        container.addView(expressionPicker)
        container.addView(
            TextView(this).apply {
                text = tr("Default = galit na mata sandali. Wala = hindi gagalaw ang mata.")
                textSize = 11f
                setPadding(0, 4, 0, 0)
            }
        )

        val scrollView = ScrollView(this).apply { addView(container) }

        ModernDialog()
            .setTitle(tr("Mga Voice Command"))
            .setView(scrollView)
            .setPositiveButton(tr("Idagdag")) { _, _ ->
                val trigger = triggerInput.text.toString().trim()
                val reply = replyInput.text.toString().trim()
                val action = actionInput.text.toString().trim()
                if (trigger.isNotEmpty() && reply.isNotEmpty()) {
                    commandStore.add(trigger, reply, action, getExpression())
                    statusText.text = tr("Idinagdag na command: \"{0}\"", trigger)
                }
            }
            .setNegativeButton(tr("Isara"), null)
            .showImmersive()
    }

    private fun showEditCommandDialog(cmd: CommandStore.VoiceCommand) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 24)
        }

        val triggerInput = EditText(this).apply {
            hint = tr("Sasabihin")
            inputType = InputType.TYPE_CLASS_TEXT
            setText(cmd.trigger)
        }
        val replyInput = EditText(this).apply {
            hint = tr("Isasagot ng robot")
            inputType = InputType.TYPE_CLASS_TEXT
            setText(cmd.reply)
        }
        val actionInput = EditText(this).apply {
            hint = tr("ESP32 action (opsyonal)")
            // Walang autocapitalize/autocorrect - case-sensitive ang mga ESP32 param.
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setText(cmd.action)
        }
        container.addView(TextView(this).apply { text = tr("Sasabihin (hiwalayin ng || kung ibat-ibang paraan ng pagsabi):") })
        container.addView(triggerInput)
        container.addView(TextView(this).apply { text = tr("Isasagot ng robot:"); setPadding(0, 24, 0, 0) })
        container.addView(replyInput)
        container.addView(TextView(this).apply { text = "ESP32 action:"; setPadding(0, 24, 0, 0) })
        container.addView(actionInput)
        container.addView(TextView(this).apply { text = tr("Expression ng mata kapag natanggap ang command:"); setPadding(0, 24, 0, 8) })
        val (expressionPicker, getExpression) = buildExpressionPicker(cmd.expression)
        container.addView(expressionPicker)
        container.addView(
            TextView(this).apply {
                text = tr("Default = galit na mata sandali. Wala = hindi gagalaw ang mata.")
                textSize = 11f
                setPadding(0, 4, 0, 0)
            }
        )

        val scrollView = ScrollView(this).apply { addView(container) }

        ModernDialog()
            .setTitle(tr("I-edit ang Command"))
            .setView(scrollView)
            .setPositiveButton(tr("I-save")) { _, _ ->
                val newTrigger = triggerInput.text.toString().trim()
                val newReply = replyInput.text.toString().trim()
                val newAction = actionInput.text.toString().trim()
                if (newTrigger.isNotEmpty() && newReply.isNotEmpty()) {
                    if (newTrigger != cmd.trigger) {
                        commandStore.remove(cmd.trigger)
                    }
                    commandStore.add(newTrigger, newReply, newAction, getExpression())
                    statusText.text = tr("Na-update: \"{0}\"", newTrigger)
                }
                showManageCommandsDialog()
            }
            .setNegativeButton("Cancel") { _, _ -> showManageCommandsDialog() }
            .showImmersive()
    }

    // Sa Android 11+ puwedeng tahimik na tumigil ang mic kapag nasa background ang app. Ipo-pause natin
    // nang malinaw at ibabalik pagbalik, imbes na manatiling "Handa na makinig" na patay na pala.
    override fun onResume() {
        super.onResume()
        KioskManager.onResume(this)   // kung naka-ON ang kiosk: i-lock ulit ang phone sa app na ito
    }

    override fun onStart() {
        super.onStart()
        if (!isSpeaking) setMicPaused(false)
    }

    override fun onStop() {
        setMicPaused(true)
        super.onStop()
    }

    override fun onDestroy() {
        shuttingDown = true
        SelfUpdater.stopAuto()
        stopCloudListening()
        super.onDestroy()
        if (displayListenerRegistered) {
            try { (getSystemService(DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(displayListener) } catch (_: Exception) {}
            displayListenerRegistered = false
        }
        pingHandler.removeCallbacksAndMessages(null)
        navHandler.removeCallbacksAndMessages(null)
        headScanActive = false
        headScanHandler.removeCallbacksAndMessages(null)
        ttsHandler.removeCallbacksAndMessages(null)   // kasama na ang mic watchdog at mic restart
        personSearchHandler.removeCallbacksAndMessages(null)
        geminiQueueHandler.removeCallbacksAndMessages(null)
        earlyWakeHandler.removeCallbacksAndMessages(null)
        sleepMoodHandler.removeCallbacksAndMessages(null)
        autoSleepHandler.removeCallbacksAndMessages(null)
        gameHandler.removeCallbacksAndMessages(null)
        handTracker?.close()
        gestureEngine?.close()
        gestureEngine = null
        gestureExecutor.shutdownNow()
        zzzView.stop()
        observeHandler.removeCallbacksAndMessages(null)
        curiosityHandler.removeCallbacksAndMessages(null)
        pitHandler.removeCallbacksAndMessages(null)

        // Kanselahin ang mga naka-ere pang HTTP request (ang dfThenClient ay kapareho ng dispatcher ng httpClient)
        httpClient.dispatcher.cancelAll()
        navClient.dispatcher.cancelAll()

        // Single-thread ang cameraExecutor: ang mga close() ay papasok sa pila PAGKATAPOS ng kasalukuyang
        // frame, kaya hindi na sinasara ang detector habang ginagamit pa (native crash).
        val analyzer = obstacleAnalyzer
        obstacleAnalyzer = null
        cameraExecutor.execute {
            try { faceDetector.close() } catch (_: Throwable) {}
            try { yoloDetector.close() } catch (_: Throwable) {}
            try { faceEmbedder.close() } catch (_: Throwable) {}
            try { analyzer?.close() } catch (_: Throwable) {}
        }
        cameraExecutor.shutdown()

        tts?.stop()
        tts?.shutdown()
        elevenLabsLoudnessEnhancer?.release()
        elevenLabsPlayer?.release()
        releaseVosk()
        releaseAndroidRecognizer()
    }
}


/**
 * Gumagalaw na "z Z Z" para sa Sleep Mode: tatlong titik na unti-unting lumalaki habang umaakyat pakanan-taas
 * at nawawala, paulit-ulit. Walang ginagawa kapag hindi tulog (GONE at walang animator).
 */
class ZzzView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFD6DEFF.toInt()
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
        textAlign = Paint.Align.CENTER
    }
    private var progress = 0f
    private var animator: ValueAnimator? = null
    private val letters = arrayOf("z", "Z", "Z")

    fun start() {
        visibility = VISIBLE
        if (animator?.isRunning == true) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 3600L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun stop() {
        animator?.cancel()
        animator = null
        visibility = GONE
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        for (i in letters.indices) {
            // bawat titik ay may sariling yugto (naka-stagger) 0..1
            val p = (progress + i / 3f) % 1f
            val alpha = (Math.sin(p * Math.PI).toFloat().coerceIn(0f, 1f) * 255f).toInt()
            paint.alpha = alpha
            paint.textSize = h * (0.20f + 0.09f * i) * (0.75f + 0.5f * p)
            val x = w * (0.12f + 0.62f * p) + i * w * 0.04f
            val y = h * (0.92f - 0.80f * p)
            canvas.drawText(letters[i], x, y, paint)
        }
    }
}
