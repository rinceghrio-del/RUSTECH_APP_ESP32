package com.example.facerobot

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult

/**
 * Hand gestures (👈 👉 🖕 👍 🖐 🫰 🫶) habang NAGTA-TRACK ang robot ng mukha.
 *
 * Hiwalay ito sa HandGestureTracker (iyon ay para sa Game Mode / pinch). Sariling MediaPipe HandLandmarker
 * ang gamit nito (LIVE_STREAM = async, hindi hinaharangan ang face detection), at ang MainActivity lang ang
 * nagpapasok ng frames sa pagitan ng face detection frames - kaya hindi sila nag-aaway.
 *
 * Kailangan: assets/hand_landmarker.task (nandoon na) at ang MediaPipe tasks-vision dependency (nandoon na).
 *
 * Gamit: start() (background thread) -> detect(bitmapNaPatayo, timestampMs) bawat ~100ms -> onGesture(g)
 * (tinatawag sa thread ng MediaPipe; ilipat sa UI thread sa tumatawag) -> close().
 *
 * Ang onGesture ay TINATAWAG LANG ISANG BESES bawat pagpapakita ng gesture:
 *  - kailangang tuloy-tuloy ang parehong gesture nang STABLE_MS bago ma-trigger (iwas false trigger sa bilis ng galaw)
 *  - pagkatapos ma-trigger, hindi na uulit habang hawak mo pa ang gesture; kailangang mawala/mag-iba nang RELEASE_MS
 */
class HandGestureEngine(
    private val context: Context,
    private val mirrorX: Boolean,
    private val onGesture: (HandGesture) -> Unit,
    private val onError: (String) -> Unit
) {
    companion object {
        const val MODEL_ASSET = "hand_landmarker.task"
        // I-TUNE: mas maliit = mas mabilis ang reaksyon pero mas madaling magkamali.
        private const val STABLE_MS = 350L
        // I-TUNE: gaano katagal dapat mawala ang gesture bago pwedeng mag-trigger ulit ang parehong gesture.
        private const val RELEASE_MS = 700L
        // Kung walang resulta nang ganito katagal (hal. nasa ibang mode), i-reset ang pagbibilang.
        private const val STALE_MS = 600L
    }

    @Volatile
    var ready = false
        private set

    private var landmarker: HandLandmarker? = null
    @Volatile private var frameW = 0
    @Volatile private var frameH = 0
    @Volatile private var lastTimestamp = 0L

    // Debounce state - sa thread lang ng MediaPipe ginagalaw
    private var candidate = HandGesture.NONE
    private var candidateSince = 0L
    private var fired = HandGesture.NONE
    private var firedLastSeen = 0L
    private var lastResultAt = 0L

    /** Ilo-load ang model - tawagin sa background thread. */
    fun start() {
        try {
            val base = BaseOptions.builder().setModelAssetPath(MODEL_ASSET).build()
            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(base)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumHands(2)
                .setMinHandDetectionConfidence(0.5f)
                .setMinHandPresenceConfidence(0.5f)
                .setMinTrackingConfidence(0.5f)
                .setResultListener { result: HandLandmarkerResult, _: MPImage -> handleResult(result) }
                .setErrorListener { e: RuntimeException -> onError(e.message ?: "gesture error") }
                .build()
            landmarker = HandLandmarker.createFromOptions(context, options)
            ready = true
        } catch (t: Throwable) {
            ready = false
            onError(
                if (t.message?.contains(MODEL_ASSET, ignoreCase = true) == true || t is java.io.FileNotFoundException)
                    "Kulang ang assets/$MODEL_ASSET"
                else "Gesture engine error: ${t.javaClass.simpleName}: ${t.message}"
            )
        }
    }

    /** Ipasa ang frame (PATAYO na ang bitmap, HINDI naka-mirror, ARGB_8888). */
    fun detect(bitmap: Bitmap, timestampMs: Long) {
        val lm = landmarker ?: return
        frameW = bitmap.width
        frameH = bitmap.height
        val ts = if (timestampMs > lastTimestamp) timestampMs else lastTimestamp + 1
        lastTimestamp = ts
        try {
            lm.detectAsync(BitmapImageBuilder(bitmap).build(), ts)
        } catch (t: Throwable) {
            onError("Gesture detect error: ${t.javaClass.simpleName}")
        }
    }

    private fun handleResult(result: HandLandmarkerResult) {
        val now = SystemClock.uptimeMillis()
        if (now - lastResultAt > STALE_MS) {
            candidate = HandGesture.NONE
            fired = HandGesture.NONE
        }
        lastResultAt = now

        val w = frameW.toFloat().coerceAtLeast(1f)
        val h = frameH.toFloat().coerceAtLeast(1f)

        // Ang landmarks ay normalized (0..1) - gawing PIXEL para tama ang sukat ng distansya (hindi square ang frame).
        var g = HandGesture.NONE
        val handsXs = ArrayList<FloatArray>()
        val handsYs = ArrayList<FloatArray>()
        for (hand in result.landmarks()) {
            if (hand.size < 21) continue
            handsXs.add(FloatArray(21) { hand[it].x() * w })
            handsYs.add(FloatArray(21) { hand[it].y() * h })
        }
        // 🫶 Dalawang kamay na heart ang unang sinusuri
        if (handsXs.size >= 2 && GestureClassifier.isTwoHandHeart(handsXs[0], handsYs[0], handsXs[1], handsYs[1])) {
            g = HandGesture.TWO_HAND_HEART
        } else {
            for (i in handsXs.indices) {
                val found = GestureClassifier.classify(handsXs[i], handsYs[i], mirrorX)
                if (found != HandGesture.NONE) { g = found; break }
            }
        }

        // Hawak pa ba ang gesture na kaka-trigger lang? Kapag nawala/nag-iba nang RELEASE_MS, pwede na ulit.
        if (fired != HandGesture.NONE) {
            if (g == fired) firedLastSeen = now
            else if (now - firedLastSeen > RELEASE_MS) fired = HandGesture.NONE
        }

        if (g == HandGesture.NONE || g == fired) {
            candidate = HandGesture.NONE
            return
        }
        if (g != candidate) {
            candidate = g
            candidateSince = now
            return
        }
        if (now - candidateSince >= STABLE_MS) {
            fired = g
            firedLastSeen = now
            candidate = HandGesture.NONE
            onGesture(g)
        }
    }

    fun close() {
        ready = false
        try { landmarker?.close() } catch (_: Throwable) { }
        landmarker = null
    }
}
