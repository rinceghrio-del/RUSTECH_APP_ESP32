package com.example.facerobot

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Gumagawa ng alarm tone (PCM s16le mono 22050 Hz) na ipapadala sa SPEAKER ng ESP32 (parehong daan ng boses ng robot,
 * EspVoiceClient -> robot_voice.h -> PCM5102A/PAM8403). Mas malakas ito kaysa sa buzzer.
 *
 * Maikling segment (3 segundo) ang bawat padala at inuulit hangga't tumutunog ang alarm - ganoon din kahaba ang
 * karaniwang linya ng boses kaya hindi lalampas sa kaya ng firmware. Ang tunog ay "soft-square" (tanh) para mas matindi
 * ang dating sa maliit na speaker kaysa sa purong sine.
 */
object AlarmTone {
    const val RATE = 22050
    const val SEGMENT_MS = 3000L

    const val STYLE_BEEP = 0
    const val STYLE_SIREN = 1
    const val STYLE_MELODY = 2

    /** Bumuo ng isang 3-segundong segment. [volumePercent] 10..100. */
    fun generate(style: Int, volumePercent: Int): ByteArray {
        val n = (RATE * SEGMENT_MS / 1000L).toInt()
        val buf = FloatArray(n)
        when (style) {
            STYLE_SIREN -> siren(buf)
            STYLE_MELODY -> melody(buf)
            else -> beeps(buf)
        }
        val amp = 32767f * (volumePercent.coerceIn(10, 100) / 100f) * 0.95f
        val out = ByteArray(n * 2)
        for (i in 0 until n) {
            val v = (buf[i].coerceIn(-1f, 1f) * amp).toInt()
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }

    /** Isang tono na may maikling attack/release (walang "click"). */
    private fun tone(buf: FloatArray, startSec: Double, durSec: Double, freq: Double, drive: Double) {
        val s0 = (startSec * RATE).toInt()
        val len = (durSec * RATE).toInt()
        val edge = 0.005 * RATE
        for (i in 0 until len) {
            val idx = s0 + i
            if (idx >= buf.size) break
            val env = minOf(1.0, i / edge, (len - i) / edge)
            buf[idx] += (tanh(drive * sin(2.0 * PI * freq * i / RATE)) * env).toFloat()
        }
    }

    /** Klasikong alarm clock: beep-beep-beep-beep ... pause ... */
    private fun beeps(buf: FloatArray) {
        var t = 0.0
        repeat(2) {
            repeat(4) { tone(buf, t, 0.12, 2800.0, 3.0); t += 0.20 }
            t += 0.55
        }
    }

    /** Sirena: taas-baba na 700 Hz <-> 1400 Hz, 4 ikot sa 3 segundo. */
    private fun siren(buf: FloatArray) {
        val cycle = 0.75
        val edge = 0.005 * RATE
        var phase = 0.0
        for (i in buf.indices) {
            val t = i.toDouble() / RATE
            val f = 700.0 + 700.0 * (0.5 - 0.5 * cos(2.0 * PI * t / cycle))
            phase += 2.0 * PI * f / RATE
            val env = minOf(1.0, i / edge, (buf.size - i) / edge)
            buf[i] = (tanh(3.0 * sin(phase)) * env).toFloat()
        }
    }

    /** Pa-taas na melody (C-E-G-C) na inuulit. */
    private fun melody(buf: FloatArray) {
        val notes = doubleArrayOf(1046.5, 1318.5, 1568.0, 2093.0)
        var t = 0.0
        repeat(3) {
            for (f in notes) { tone(buf, t, 0.15, f, 1.6); t += 0.16 }
            t += 0.30
        }
    }
}
