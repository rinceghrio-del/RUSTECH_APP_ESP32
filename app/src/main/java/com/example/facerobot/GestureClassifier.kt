package com.example.facerobot

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Mga hand gesture na nakikilala ng robot habang nagta-track ng mukha.
 *
 * POINT_LEFT / POINT_RIGHT = ang direksyon na TINUTURO NI USER mula sa pananaw NIYA (selfie / salamin):
 * 👈 = POINT_LEFT (sariling kaliwa ni user), 👉 = POINT_RIGHT.
 */
enum class HandGesture { NONE, POINT_LEFT, POINT_RIGHT, MIDDLE_FINGER, THUMBS_UP, OPEN_PALM, FINGER_HEART, TWO_HAND_HEART }

/**
 * Puro math lang (walang Android / MediaPipe) - ang input ay ang 21 hand landmarks sa PIXEL coordinates
 * ng PATAYO at HINDI naka-mirror na frame (yung ibinigay sa MediaPipe). Para madaling ma-test at ma-tune.
 *
 * Landmark indices (MediaPipe): 0 wrist | thumb 1-4 | index 5-8 | middle 9-12 | ring 13-16 | pinky 17-20
 * (bawat daliri: MCP, PIP, DIP, TIP).
 *
 * Paano nalalaman kung nakataas ang daliri: ratio = layo(wrist -> tip) / layo(wrist -> MCP).
 * Tuwid na daliri ~1.6-2.0 (kahit nakahiga ang kamay); nakakuyom ~0.7-1.1. Ang EXTENDED_RATIO ang hangganan
 * (I-TUNE kung kailangan). Hindi nagbabago kahit iikot ang kamay dahil layo lang ang sinusukat.
 */
object GestureClassifier {
    // I-TUNE: mas mataas = kailangang mas tuwid ang daliri para mabilang na "nakataas".
    private const val EXTENDED_RATIO = 1.45f
    // Ang tip ay dapat mas malayo sa wrist kaysa sa PIP ng ganito (proteksyon laban sa nakabaluktot na daliri).
    private const val TIP_BEYOND_PIP = 1.10f
    // I-TUNE: thumb nakalabas kung ang layo ng tip sa index MCP ay ganito karami ng sukat ng palad.
    private const val THUMB_OUT_RATIO = 0.60f
    // Gaano ka-pahalang ang turo (|dx| >= HORIZ_FACTOR * |dy|, ~40 degrees). Mas mataas = mas mahigpit.
    private const val HORIZ_FACTOR = 1.2f
    // Gaano ka-patayo ang daliri para sa middle finger / bukas na palad (cos ng anggulo mula sa patayo).
    private const val UPRIGHT_COS = 0.6f

    // FINGER_HEART (oppa sign): magkadikit ang dulo ng thumb at index (mas maliit = mas mahigpit).
    private const val FINGER_HEART_TIPS = 0.30f
    // Dapat nakataas ang dalawang dulo (layo mula wrist / sukat ng palad) - para hindi mapagkamalan ang kuyom na kamao.
    private const val FINGER_HEART_REACH = 1.25f
    // TWO_HAND_HEART: pinagdikit ang dalawang thumb tip at dalawang index tip (layo / sukat ng palad).
    private const val HEART_TIPS_TOUCH = 0.70f
    // Dapat mas mataas ang index tips kaysa thumb tips ng ganito karaming palad (hugis puso: itaas = index, ibaba = thumb).
    private const val HEART_VERTICAL_GAP = 0.25f

    private class P(val x: Float, val y: Float)

    private fun d(a: P, b: P) = hypot(a.x - b.x, a.y - b.y)

    /** Alin sa index/middle/ring/pinky ang tuwid (nakataas). */
    private fun fingerStates(xs: FloatArray, ys: FloatArray): BooleanArray {
        val wrist = P(xs[0], ys[0])
        val ext = BooleanArray(4)
        for (f in 0..3) {
            val mcp = P(xs[5 + f * 4], ys[5 + f * 4])
            val pip = P(xs[6 + f * 4], ys[6 + f * 4])
            val tip = P(xs[8 + f * 4], ys[8 + f * 4])
            val wristToTip = d(wrist, tip)
            ext[f] = wristToTip / d(wrist, mcp).coerceAtLeast(1f) >= EXTENDED_RATIO &&
                wristToTip > TIP_BEYOND_PIP * d(wrist, pip)
        }
        return ext
    }

    /**
     * 🫶 Heart gamit ang DALAWANG kamay: magkadikit ang thumb tips (ibaba) at index tips (itaas), at kuyom ang
     * ibang daliri (para hindi mapagkamalan ang magkadaop na palad / dasal). Pixel coordinates, hindi naka-mirror.
     */
    fun isTwoHandHeart(axs: FloatArray, ays: FloatArray, bxs: FloatArray, bys: FloatArray): Boolean {
        if (axs.size < 21 || bxs.size < 21) return false
        val palm = ((hypot(axs[0] - axs[9], ays[0] - ays[9]) + hypot(bxs[0] - bxs[9], bys[0] - bys[9])) / 2f).coerceAtLeast(1f)
        val thumbs = hypot(axs[4] - bxs[4], ays[4] - bys[4]) / palm
        val indexes = hypot(axs[8] - bxs[8], ays[8] - bys[8]) / palm
        if (thumbs > HEART_TIPS_TOUCH || indexes > HEART_TIPS_TOUCH) return false
        val topY = (ays[8] + bys[8]) / 2f
        val bottomY = (ays[4] + bys[4]) / 2f
        if (bottomY - topY < HEART_VERTICAL_GAP * palm) return false
        // Hindi dasal/palakpak: sa bawat kamay, hindi hihigit sa 1 ang tuwid sa middle/ring/pinky
        for ((xs, ys) in listOf(axs to ays, bxs to bys)) {
            val e = fingerStates(xs, ys)
            if (listOf(e[1], e[2], e[3]).count { it } > 1) return false
        }
        return true
    }

    fun classify(xs: FloatArray, ys: FloatArray, mirrorX: Boolean): HandGesture {
        if (xs.size < 21 || ys.size < 21) return HandGesture.NONE
        fun p(i: Int) = P(xs[i], ys[i])

        val wrist = p(0)
        val palm = d(wrist, p(9)).coerceAtLeast(1f)

        // 0 = index, 1 = middle, 2 = ring, 3 = pinky
        val ext = fingerStates(xs, ys)
        val index = ext[0]; val middle = ext[1]; val ring = ext[2]; val pinky = ext[3]

        val thumbOut = d(p(4), p(5)) / palm >= THUMB_OUT_RATIO

        // --- MIDDLE FINGER: gitnang daliri lang ang nakataas, nakaturo pataas ---
        if (middle && !index && !ring && !pinky) {
            if (uprightCos(p(9), p(12)) >= UPRIGHT_COS) return HandGesture.MIDDLE_FINGER
        }

        // --- FINGER HEART (oppa sign): magkadikit ang dulo ng thumb at index, nakataas, kuyom ang tatlong daliri ---
        if (!middle && !ring && !pinky) {
            val tips = d(p(4), p(8)) / palm
            val reach = minOf(d(wrist, p(4)), d(wrist, p(8))) / palm
            if (tips < FINGER_HEART_TIPS && reach >= FINGER_HEART_REACH) return HandGesture.FINGER_HEART
        }

        // --- TURO (👈 / 👉): index lang ang nakataas, pahalang ang direksyon. Kahit nakalabas o hindi ang thumb ---
        if (index && !middle && !ring && !pinky) {
            val dx = p(8).x - p(5).x
            val dy = p(8).y - p(5).y
            if (abs(dx) >= HORIZ_FACTOR * abs(dy)) {
                // dx < 0 = papunta sa kaliwa ng RAW na frame. Kapag naka-mirror (front cam, selfie view), kabaligtaran.
                val towardLeft = if (mirrorX) dx > 0 else dx < 0
                return if (towardLeft) HandGesture.POINT_LEFT else HandGesture.POINT_RIGHT
            }
        }

        // --- THUMBS UP: thumb lang ang nakalabas at nakaturo pataas, kuyom ang apat na daliri ---
        if (thumbOut && !index && !middle && !ring && !pinky) {
            val tip = p(4); val mcp = p(2)
            val up = mcp.y - tip.y
            if (up > 0.6f * palm && abs(tip.x - mcp.x) < up && tip.y < p(5).y) return HandGesture.THUMBS_UP
        }

        // --- BUKAS NA PALAD (kaway): apat na daliri + thumb nakalabas, nakataas ---
        if (index && middle && ring && pinky && thumbOut) {
            if (uprightCos(p(9), p(12)) >= UPRIGHT_COS) return HandGesture.OPEN_PALM
        }

        return HandGesture.NONE
    }

    /** cos ng anggulo ng (base -> tip) mula sa PATAAS na direksyon (1 = tuwid pataas, 0 = pahalang, <0 = pababa). */
    private fun uprightCos(base: P, tip: P): Float {
        val len = hypot(tip.x - base.x, tip.y - base.y)
        if (len < 1f) return -1f
        return (base.y - tip.y) / len   // y ay pababa sa image, kaya base.y - tip.y > 0 = pataas
    }
}
