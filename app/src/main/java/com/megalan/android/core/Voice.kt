package com.megalan.android.core

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class VoiceError(message: String) : Exception(message)

/** Port of communication/voice_notes.py: voice notes are 16-bit mono WAV files. */
object Voice {
    const val RATE = 16000
    const val MIN_SECONDS = 0.5
    const val MAX_SECONDS = 300.0
    const val MAX_BYTES = 10 * 1024 * 1024
    const val MAX_PCM = (MAX_SECONDS * RATE * 2).toInt()

    class Info(val channels: Int, val width: Int, val rate: Int, val frames: Int, val dataStart: Int, val dataLength: Int) {
        val duration get() = frames.toDouble() / maxOf(1, rate)
    }

    fun wav(pcm: ByteArray, rate: Int = RATE): ByteArray {
        val b = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(pcm.size).put(pcm)
        return b.array()
    }

    /** Reads the header strictly. A file whose data is shorter than it claims is rejected. */
    fun parse(data: ByteArray): Info {
        if (data.size < 44 || String(data, 0, 4) != "RIFF" || String(data, 8, 4) != "WAVE") throw VoiceError("This is not a WAV voice note")
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        var at = 12
        var channels = 0; var width = 0; var rate = 0; var format = 0
        while (at + 8 <= data.size) {
            val id = String(data, at, 4)
            val length = b.getInt(at + 4).toLong() and 0xFFFFFFFFL
            val body = at + 8
            if (id == "fmt " && length >= 16 && body + 16 <= data.size) {
                format = b.getShort(body).toInt(); channels = b.getShort(body + 2).toInt()
                rate = b.getInt(body + 4); width = b.getShort(body + 14).toInt() / 8
            } else if (id == "data") {
                if (format != 1 || channels <= 0 || width <= 0) throw VoiceError("This is not a readable WAV file")
                if (body + length > data.size) throw VoiceError("The voice note is truncated or corrupted")
                val frames = (length / (channels * width)).toInt()
                return Info(channels, width, rate, frames, body, (frames * channels * width))
            }
            val next = body + length + (length and 1)
            if (next > data.size) break
            at = next.toInt()
        }
        throw VoiceError("This is not a readable WAV file")
    }

    fun validate(file: File): Info {
        val size = try { file.length() } catch (e: SecurityException) { throw VoiceError("The voice note cannot be read") }
        if (size > MAX_BYTES || size < 64) throw VoiceError("Voice note size is out of range")
        val info = parse(file.readBytes())
        if (info.channels != 1 || info.width != 2 || info.rate !in 8000..48000) throw VoiceError("Voice notes must be 16-bit mono audio")
        if (info.duration < MIN_SECONDS * 0.5 || info.duration > MAX_SECONDS) throw VoiceError("Voice note length is out of range")
        return info
    }

    /** Peak per bucket (0..1) from the real samples; silence gives zeros. */
    fun peaks(data: ByteArray, bars: Int = 48): List<Float> {
        val info = parse(data)
        val b = ByteBuffer.wrap(data, info.dataStart, info.dataLength).order(ByteOrder.LITTLE_ENDIAN)
        val n = info.frames
        if (n == 0) return List(bars) { 0f }
        val step = maxOf(1, n / bars)
        val raw = List(bars) { i ->
            var peak = 0
            for (k in i * step until minOf((i + 1) * step, n)) peak = maxOf(peak, Math.abs(b.getShort(info.dataStart + k * 2).toInt()))
            peak / 32768f
        }
        val top = raw.max()
        return if (top > 0.01f) raw.map { it / top } else List(bars) { 0f }
    }

    fun duration(seconds: Double): String {
        val s = Math.round(seconds).toInt()
        return "${s / 60}:${"%02d".format(s % 60)}"
    }
}
