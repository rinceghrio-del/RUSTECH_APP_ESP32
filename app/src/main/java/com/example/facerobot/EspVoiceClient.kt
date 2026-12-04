package com.example.facerobot

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors

/**
 * Nagpapadala ng boses (PCM) sa ESP32 para doon patugtugin (MAX98357A) - tingnan ang robot_voice.h sa firmware.
 *
 * PROTOCOL (TCP, port 8765): 12-byte header "RVOX" + ver + 0 + rate(u16) + bytes(u32), tapos PCM s16le mono.
 * Sagot ng ESP32: 'K' = ok (ipadala na ang PCM), 'E' = mali ang header, 'D' = tapos na ang pagtugtog.
 * Ang cancel() ay isinasara ang socket = agad na titigil ang tunog sa ESP32.
 */
class EspVoiceClient {

    companion object {
        const val PORT = 8765
        private const val CONNECT_TIMEOUT_MS = 1500
        private const val HANDSHAKE_TIMEOUT_MS = 3000
        private const val CHUNK = 4096
    }

    sealed class Outcome {
        /** Tapos na ang pagtugtog sa ESP32 (natanggap ang 'D'). */
        object Done : Outcome()
        /** Hindi nagsimula. connected=false: hindi maabot ang ESP32 (offline). connected=true: nakakonekta pero hindi tumugon/busy. */
        data class NotStarted(val reason: String, val connected: Boolean = false) : Outcome()
        /** Nagsimula na pero naputol - HUWAG nang ulitin sa phone (maririnig nang dalawang beses). */
        data class Interrupted(val reason: String) : Outcome()
    }

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "EspVoiceClient").apply { isDaemon = true } }
    @Volatile private var socket: Socket? = null
    @Volatile private var generation = 0

    /** Isara ang kasalukuyang koneksyon (kung meron) - titigil ang tunog sa ESP32. */
    fun cancel() {
        generation++
        try { socket?.close() } catch (_: IOException) {}
        socket = null
    }

    /**
     * Ipadala ang [pcm] (s16le mono) na may [sampleRate]. Ang [onOutcome] ay tatawagin sa background thread.
     */
    fun send(host: String, pcm: ByteArray, sampleRate: Int, onOutcome: (Outcome) -> Unit) {
        cancel()                       // palitan ang kasalukuyan - ang ESP32 ay nagpa-preempt din
        val gen = generation
        executor.execute {
            val s = Socket()
            socket = s
            var started = false
            var connected = false
            try {
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(host, PORT), CONNECT_TIMEOUT_MS)
                connected = true
                s.soTimeout = HANDSHAKE_TIMEOUT_MS

                val header = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).apply {
                    put('R'.code.toByte()); put('V'.code.toByte()); put('O'.code.toByte()); put('X'.code.toByte())
                    put(1)                              // version
                    put(0)                              // reserved
                    putShort(sampleRate.toShort())      // u16 (hanggang 48000 ay kasya)
                    putInt(pcm.size)
                }.array()

                val out = s.getOutputStream()
                val inp = s.getInputStream()
                out.write(header)
                out.flush()

                val status = inp.read()
                if (status != 'K'.code) {
                    onOutcome(Outcome.NotStarted("tinanggihan ng ESP32 (${if (status < 0) "walang sagot" else status.toChar().toString()})", connected = true))
                    return@execute
                }
                started = true

                var off = 0
                while (off < pcm.size) {
                    if (gen != generation) return@execute      // na-cancel (bagong boses) - tahimik, walang callback
                    val n = minOf(CHUNK, pcm.size - off)
                    out.write(pcm, off, n)
                    off += n
                }
                out.flush()

                // Hintayin ang 'D' (tapos na ang pagtugtog). Ang haba ng audio + palugit.
                val playMs = pcm.size.toLong() * 1000L / (sampleRate.toLong() * 2L)
                s.soTimeout = (playMs + 6000L).coerceAtMost(120_000L).toInt()
                val done = inp.read()
                if (gen != generation) return@execute      // na-cancel (bagong boses) - tahimik, walang callback
                if (done == 'D'.code) onOutcome(Outcome.Done)
                else onOutcome(Outcome.Interrupted("walang 'D' mula sa ESP32"))
            } catch (e: SocketTimeoutException) {
                if (gen != generation) return@execute
                onOutcome(if (started) Outcome.Interrupted("timeout") else Outcome.NotStarted("timeout", connected))
            } catch (e: IOException) {
                if (gen != generation) return@execute      // sinadyang isinara (cancel / bagong boses)
                onOutcome(if (started) Outcome.Interrupted(e.message ?: "io") else Outcome.NotStarted(e.message ?: "io", connected))
            } finally {
                try { s.close() } catch (_: IOException) {}
                if (socket === s) socket = null
            }
        }
    }
}
