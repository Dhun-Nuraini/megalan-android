package com.megalan.android.net

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

object ScreenSoundState { val muted = kotlinx.coroutines.flow.MutableStateFlow(false) }

/** Plays the sound that comes with a shared screen (PCM16 mono 16 kHz in pieces of 100 ms). Pieces are dropped, never queued, so it stays in step with the picture. */
class ScreenSound {
    private var track: AudioTrack? = null
    private var failed = false

    @Synchronized fun play(pcm: ByteArray) {
        if (ScreenSoundState.muted.value) return
        if (failed || pcm.isEmpty() || pcm.size % 2 != 0) return
        if (track == null) track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(16000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(16000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), 16000))
                .setTransferMode(AudioTrack.MODE_STREAM).build().also { it.play() }
        }.getOrNull().also { if (it == null) failed = true }
        track?.write(pcm, 0, pcm.size, AudioTrack.WRITE_NON_BLOCKING)
    }

    @Synchronized fun release() { runCatching { track?.stop(); track?.release() }; track = null }
}
