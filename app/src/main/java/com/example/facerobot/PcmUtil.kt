package com.example.facerobot

import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Mga gamit para gawing PCM (signed 16-bit, mono) ang boses bago ipadala sa ESP32:
 *  - decodeToMono(): MP3 (ElevenLabs) -> PCM gamit ang MediaCodec ng phone
 *  - parseWav():     WAV ng Android TTS (synthesizeToFile) -> PCM
 *  - resample():     pababa/pataas sa target na sample rate (22050 Hz)
 *  - normalize():    palakasin hanggang malapit sa clipping (mas malakas ang labas sa speaker)
 */
object PcmUtil {

    class Pcm(val samples: ShortArray, val sampleRate: Int)

    // ---------------------------------------------------------------- MP3 / anumang audio -> mono PCM
    fun decodeToMono(audio: ByteArray): Pcm? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(object : MediaDataSource() {
                override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                    if (position >= audio.size) return -1
                    val n = minOf(size, audio.size - position.toInt())
                    System.arraycopy(audio, position.toInt(), buffer, offset, n)
                    return n
                }
                override fun getSize(): Long = audio.size.toLong()
                override fun close() {}
            })

            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    trackIndex = i; format = f; break
                }
            }
            if (trackIndex < 0 || format == null) return null
            extractor.selectTrack(trackIndex)

            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            var rate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 1
            val out = ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var guard = 0

            while (!outputDone && guard++ < 200_000) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx >= 0 -> {
                        if (info.size > 0) {
                            val ob = codec.getOutputBuffer(outIdx)!!
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            val chunk = ByteArray(info.size)
                            ob.get(chunk)
                            out.write(chunk)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val nf = codec.outputFormat
                        if (nf.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (nf.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                }
            }

            val raw = out.toByteArray()
            if (raw.size < 4) return null
            val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            val total = raw.size / 2
            val ch = channels.coerceAtLeast(1)
            val frames = total / ch
            val mono = ShortArray(frames)
            for (f in 0 until frames) {
                var sum = 0
                for (c in 0 until ch) sum += bb.getShort((f * ch + c) * 2).toInt()
                mono[f] = (sum / ch).toShort()
            }
            return Pcm(mono, rate)
        } catch (e: Exception) {
            return null
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    // ---------------------------------------------------------------- WAV (Android TTS synthesizeToFile)
    fun parseWav(bytes: ByteArray): Pcm? {
        if (bytes.size < 44) return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" || String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null
        var pos = 12
        var rate = 22050
        var channels = 1
        var bits = 16
        var dataStart = -1
        var dataLen = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = bb.getInt(pos + 4)
            val body = pos + 8
            if (id == "fmt " && body + 16 <= bytes.size) {
                channels = bb.getShort(body + 2).toInt()
                rate = bb.getInt(body + 4)
                bits = bb.getShort(body + 14).toInt()
            } else if (id == "data") {
                dataStart = body
                // Ang ilang writer ay naglalagay ng 0 o -1 na haba - kunin ang buong natitira
                dataLen = if (size <= 0 || body + size > bytes.size) bytes.size - body else size
                break
            }
            if (size < 0) break
            pos = body + size + (size and 1)
        }
        if (dataStart < 0 || bits != 16 || channels < 1) return null
        val frames = dataLen / 2 / channels
        val mono = ShortArray(frames)
        for (f in 0 until frames) {
            var sum = 0
            for (c in 0 until channels) sum += bb.getShort(dataStart + (f * channels + c) * 2).toInt()
            mono[f] = (sum / channels).toShort()
        }
        return Pcm(mono, rate)
    }

    // ---------------------------------------------------------------- resample
    fun resample(src: ShortArray, srcRate: Int, dstRate: Int): ShortArray {
        if (srcRate == dstRate || src.isEmpty()) return src
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val outLen = (src.size / ratio).toInt().coerceAtLeast(1)
        val out = ShortArray(outLen)
        if (ratio > 1.0) {
            // pababa: average ng mga sample sa bawat window (simpleng low-pass para iwas aliasing)
            for (i in 0 until outLen) {
                val a = (i * ratio).toInt()
                val b = minOf(src.size, ((i + 1) * ratio).toInt().coerceAtLeast(a + 1))
                var sum = 0L
                for (k in a until b) sum += src[k]
                out[i] = (sum / (b - a)).toShort()
            }
        } else {
            // pataas: linear interpolation
            for (i in 0 until outLen) {
                val pos = i * ratio
                val i0 = pos.toInt().coerceIn(0, src.size - 1)
                val i1 = (i0 + 1).coerceAtMost(src.size - 1)
                val frac = pos - i0
                out[i] = (src[i0] * (1.0 - frac) + src[i1] * frac).toInt().toShort()
            }
        }
        return out
    }

    // ---------------------------------------------------------------- normalize
    /** Palakasin hanggang [targetPeak] (0..1 ng full scale), pero hindi lalagpas sa [maxGain]x. */
    fun normalize(samples: ShortArray, targetPeak: Float = 0.9f, maxGain: Float = 4f): ShortArray {
        var peak = 0
        for (s in samples) { val a = if (s < 0) -s.toInt() else s.toInt(); if (a > peak) peak = a }
        if (peak < 200) return samples                       // halos tahimik - huwag palakasin ang ingay
        val gain = minOf(maxGain, targetPeak * 32767f / peak)
        if (gain <= 1.02f && gain >= 0.98f) return samples
        val out = ShortArray(samples.size)
        for (i in samples.indices) {
            val v = (samples[i] * gain).toInt()
            out[i] = v.coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    fun toLittleEndianBytes(samples: ShortArray): ByteArray {
        val bb = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) bb.putShort(s)
        return bb.array()
    }
}
