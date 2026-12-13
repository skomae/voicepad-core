package com.voicepad.recorder

import android.content.Context
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Handler
import android.os.Looper

/**
 * Nudges [AudioRecorder] to look at the microphone again: on every change in the
 * system's recording configurations (API 24+), and every couple of seconds, since
 * a stream can go quiet without any configuration changing.
 *
 * Below API 29 there is no way to ask for the current list — only callbacks, once
 * something changes — so on Android 8 and 9 this only reports changes that
 * happen after recording started.
 */
internal class MicBusyMonitor(context: Context, private val onPoll: () -> Unit) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var callback: AudioManager.AudioRecordingCallback? = null

    private val tick = object : Runnable {
        override fun run() {
            onPoll()
            handler.postDelayed(this, PERIOD_MS)
        }
    }

    fun start() {
        if (callback == null) {
            val cb = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) = onPoll()
            }
            // A phone without a working audio service shouldn't lose the recording over this.
            runCatching { audioManager.registerAudioRecordingCallback(cb, handler) }.onSuccess { callback = cb }
        }
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    fun stop() {
        handler.removeCallbacks(tick)
        callback?.let { runCatching { audioManager.unregisterAudioRecordingCallback(it) } }
        callback = null
    }

    private companion object {
        const val PERIOD_MS = 2_000L
    }
}
