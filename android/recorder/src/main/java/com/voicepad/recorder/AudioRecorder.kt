package com.voicepad.recorder

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.AudioRouting
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.File
import kotlin.math.max

/**
 * Captures the microphone as 16 kHz mono float samples (what Whisper and
 * Parakeet expect), keeps them in memory for live transcription and writes a
 * 16-bit WAV alongside.
 *
 * It can also record several channels at once (a stereo wireless mic kit, a
 * multi-channel USB interface, or a phone's own two mics): each channel is kept
 * separately for [channelSamples], while [samples] and the WAV get their average.
 *
 * A recording can be paused (microphone closed, file untouched), restarted
 * (microphone rebuilt, recording untouched) and split into several files, all
 * without ending it. It also notices when another app takes the microphone —
 * see [micBusy] — and says so, but never decides what to do about it.
 *
 * The microphone itself is the app's to arrange, and these calls belong on one
 * thread (the main one), apart from the reads and the callbacks noted below.
 */
class AudioRecorder(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    companion object {
        const val SAMPLE_RATE = WavFile.SAMPLE_RATE

        /** Most channels recorded at once (USB interfaces can offer many). */
        const val MAX_CHANNELS = 8

        /** How much is read at a time: 100 ms, and so the meters' granularity. */
        const val READ_BLOCK_FRAMES = SAMPLE_RATE / 10

        /** Weak signals have to be seen this many times (about 6 s) before they count. */
        private const val CONFIRM_TICKS = 3
    }

    @Volatile private var session = SessionState.Idle
    @Volatile private var pipeline: CapturePipeline? = null
    @Volatile private var record: AudioRecord? = null
    private var thread: Thread? = null
    private var preferred: AudioDeviceInfo? = null
    @Volatile private var source = AudioSources.NEAR_FIELD
    private var requestedChannels = 1
    private var noiseSuppressor: NoiseSuppressor? = null
    private var monitor: MicBusyMonitor? = null

    /** The reactive backstops, kept as signals as well as [captureError] text. */
    @Volatile private var readStalled = false
    @Volatile private var openFailed = false
    private var invalidTicks = 0
    private var routedMissingTicks = 0

    /** A recording is under way (paused or not). */
    val isRunning: Boolean get() = session.running

    /** The microphone is closed for now; the recording, its file and its positions carry on. */
    val isPaused: Boolean get() = session.paused

    /** Set if capture itself failed (the microphone stopped delivering audio). */
    @Volatile var captureError: String? = null
        private set

    /** Set if the audio file could not be written (e.g. storage full); capture carries on in memory. */
    val writeError: String? get() = pipeline?.writeError

    /** Live level 0..1. */
    val level: Float get() = pipeline?.level ?: 0f

    /** Live level 0..1 of each channel (one entry when recording mono). */
    val channelLevels: FloatArray get() = pipeline?.channelLevels ?: FloatArray(channelCount)

    /** Channels actually being recorded (Android may give fewer than asked for). */
    @Volatile var channelCount: Int = 1
        private set

    /** Name of the mic actually in use, as reported by Android's routing. */
    @Volatile var routedDeviceName: String? = null
        private set

    /** Called (on the main thread) when Android moves recording to another mic. */
    var onRoutingChanged: (() -> Unit)? = null

    /**
     * True while something else has the microphone: another recording, a call,
     * the system mute. The recording is left alone — stopping, pausing or
     * starting a new one is the app's decision.
     */
    @Volatile var micBusy: Boolean = false
        private set

    /** Why [micBusy] is set, in words fit for the screen; null when it isn't. */
    @Volatile var micBusyReason: String? = null
        private set

    /** Called on the main thread when [micBusy] changes. */
    var onMicBusyChanged: ((Boolean, String?) -> Unit)? = null

    /** Samples recorded so far (including ones discarded from memory). */
    val sampleCount: Int get() = pipeline?.total ?: 0

    /** Audio still held in memory (the rest is on disk); what a cut gives back. */
    val bufferedSamples: Int get() = pipeline?.buffered ?: 0

    /**
     * @param audioSource from [AudioSources]: close-talk voice recognition
     *   normally, room-sound capture for background voices.
     * @param channels how many microphone channels to record; throws if the
     *   microphone can't provide that many (check [channelCount] afterwards,
     *   Android may also quietly give fewer).
     */
    fun start(
        file: File,
        preferredDevice: AudioDeviceInfo? = null,
        audioSource: Int = AudioSources.NEAR_FIELD,
        channels: Int = 1,
    ) {
        val next = session.start() ?: return
        session = next
        preferred = preferredDevice
        source = audioSource
        requestedChannels = channels.coerceIn(1, MAX_CHANNELS)
        var recorder: AudioRecord? = null
        try {
            val opened = openRecord()
            recorder = opened
            channelCount = opened.channelCount.coerceIn(1, MAX_CHANNELS)
            pipeline = CapturePipeline(file, channelCount)
            captureError = null
            readStalled = false
            openFailed = false
            invalidTicks = 0
            routedMissingTicks = 0
            publish(MicBusy.Verdict.Clear)
            startCapture(opened)
        } catch (e: Throwable) {
            // Undo, so a retry (e.g. with fewer channels) starts cleanly.
            session = SessionState.Idle
            record = null
            runCatching { recorder?.release() }
            pipeline = null
            publish(MicBusy.decide(MicBusy.Signals(recording = true, openFailed = true)))
            throw IllegalStateException(
                if (requestedChannels > 1) "This microphone can't record $requestedChannels channels."
                else "The microphone couldn't start — it may be in use by another app.",
                e,
            )
        }
        monitor = MicBusyMonitor(appContext) { pollMicBusy() }.also { it.start() }
    }

    fun stop() {
        if (session.stop() == null) return
        session = SessionState.Idle
        stopCapture()
        monitor?.stop()
        monitor = null
        routedDeviceName = null
        pipeline?.finish()
        readStalled = false
        openFailed = false
        invalidTicks = 0
        routedMissingTicks = 0
        publish(MicBusy.Verdict.Clear)
    }

    /**
     * Closes the microphone without ending the recording (the system's mic
     * indicator goes off), after [silenceSeconds] of silence so whatever was
     * being said is heard as finished. [resume] opens it again.
     */
    fun pause(silenceSeconds: Double = 1.0) {
        val next = session.pause() ?: return
        session = next
        stopCapture()
        pipeline?.let {
            it.appendSilence((silenceSeconds * SAMPLE_RATE).toInt())
            it.silenceMeters()
        }
        // Closing it on purpose isn't another app taking it.
        publish(MicBusy.Verdict.Clear)
    }

    /** Opens the microphone again after [pause]: new audio follows on in the same recording. */
    fun resume() {
        val next = session.resume() ?: return
        try {
            startCapture(openRecord())
        } catch (e: Throwable) {
            // Stay paused, so the app can try again when the microphone is free.
            openFailed = true
            captureError = "The microphone could not be reopened: " + (e.message ?: e.javaClass.simpleName)
            publish(MicBusy.decide(MicBusy.Signals(recording = true, openFailed = true)))
            return
        }
        openFailed = false
        captureError = null
        session = next
        pollMicBusy()
    }

    /**
     * Switches the microphone processing mid-recording (e.g. background
     * voices on/off). Capture pauses for about a tenth of a second; the
     * recording, its file and its positions carry on.
     */
    fun switchSource(audioSource: Int) {
        if (audioSource == source) return
        source = audioSource
        if (session.restart() == null) return
        stopCapture()
        try {
            startCapture(openRecord())
            captureError = null
        } catch (e: Throwable) {
            captureError = "The microphone could not be reopened with that setting: " +
                (e.message ?: e.javaClass.simpleName)
            openFailed = true
        }
        pollMicBusy()
    }

    /**
     * Rebuilds the open microphone without ending the recording: the file and
     * its positions carry on. A watchdog calls this when Android stops
     * delivering audio from an AudioRecord that still claims to be running —
     * only a new AudioRecord brings the stream back.
     */
    fun restartCapture() {
        if (session.restart() == null) return
        stopCapture()
        try {
            startCapture(openRecord())
            captureError = null
            readStalled = false
            openFailed = false
        } catch (e: Throwable) {
            captureError = "The microphone stopped delivering audio and could not be restarted: " +
                (e.message ?: e.javaClass.simpleName)
            openFailed = true
        }
        pollMicBusy()
    }

    /**
     * Splits the recording without stopping the microphone: finishes the
     * current WAV and continues into [file]. Returns the recording position of
     * the split; audio before it is in the old file, audio after it in the new.
     */
    fun switchFile(file: File): Int = pipeline?.switchFile(file) ?: 0

    /** Switches the live recording to [device] (null = system default). */
    fun setPreferredDevice(device: AudioDeviceInfo?) {
        preferred = device
        record?.setPreferredDevice(device)
    }

    /**
     * Frees memory for audio before [position] (it's already transcribed and
     * saved in the WAV), so hour-long recordings don't fill RAM.
     */
    fun discardBefore(position: Int) = pipeline?.discardBefore(position)

    /** Copy of captured samples in [from, to) (recording positions), clamped to what is still in memory. */
    fun samples(from: Int, to: Int): FloatArray = pipeline?.samples(from, to) ?: FloatArray(0)

    /** Like [samples], for one channel; the mono mix when recording a single channel. */
    fun channelSamples(channel: Int, from: Int, to: Int): FloatArray =
        pipeline?.channelSamples(channel, from, to) ?: FloatArray(0)

    /** What the open capture is actually doing, for the microphone panel; null while nothing is open. */
    data class CaptureDetails(
        val source: Int,
        val sampleRate: Int,
        val channels: Int,
        /** AudioRecord's own buffer, in frames. */
        val bufferFrames: Int,
        /** How much is read at a time (and so the meters' granularity). */
        val readBlockFrames: Int,
        val device: AudioDeviceInfo?,
        /** Null when no noise suppressor is attached at all. */
        val noiseSuppressorOn: Boolean?,
        /** The physical microphones in use, as the phone describes them (Android 9+, often empty). */
        val microphones: List<android.media.MicrophoneInfo>,
        val sessionId: Int,
    )

    fun details(): CaptureDetails? {
        val r = record ?: return null
        return runCatching {
            CaptureDetails(
                source = source,
                sampleRate = r.sampleRate,
                channels = r.channelCount,
                bufferFrames = r.bufferSizeInFrames,
                readBlockFrames = READ_BLOCK_FRAMES,
                device = r.routedDevice,
                noiseSuppressorOn = noiseSuppressor?.let { runCatching { it.enabled }.getOrNull() },
                microphones = if (Build.VERSION.SDK_INT >= 28) runCatching { r.activeMicrophones }.getOrDefault(emptyList()) else emptyList(),
                sessionId = r.audioSessionId,
            )
        }.getOrNull()
    }

    @SuppressLint("MissingPermission") // The app asks for RECORD_AUDIO; the manifest asks too.
    private fun openRecord(): AudioRecord {
        val n = requestedChannels
        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .apply {
                when (n) {
                    1 -> setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    2 -> setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    // Beyond stereo, channels are numbered rather than positioned (USB interfaces).
                    else -> setChannelIndexMask((1 shl n) - 1)
                }
            }
            .build()
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, if (n == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_FLOAT
        ).coerceAtLeast(0) * max(1, n / 2)
        val recorder = try {
            AudioRecord.Builder()
                .setAudioSource(source)
                .setAudioFormat(format)
                .setBufferSizeInBytes(max(minBuffer, SAMPLE_RATE * 4 * n / 5)) // ~200 ms of float samples
                .build()
        } catch (e: UnsupportedOperationException) {
            throw IllegalStateException(
                if (n > 1) "This microphone can't record $n channels."
                else "The microphone is unavailable — it may be in use by another app.",
                e,
            )
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            error(
                if (n > 1) "This microphone can't record $n channels."
                else "The microphone is unavailable — it may be in use by another app."
            )
        }
        recorder.setPreferredDevice(preferred)
        recorder.addOnRoutingChangedListener(
            AudioRouting.OnRoutingChangedListener { updateRouting(it) },
            Handler(Looper.getMainLooper()),
        )
        // Noise suppression is tuned for one nearby talker and treats a distant
        // voice as noise to remove; turn it off when capturing the room.
        noiseSuppressor?.release()
        noiseSuppressor = null
        // Not for several channels: a vendor effect on a multi-channel stream is
        // an unusual combination, and a suspect in native crashes seen there.
        if (n == 1 && source != MediaRecorder.AudioSource.VOICE_RECOGNITION && NoiseSuppressor.isAvailable()) {
            noiseSuppressor = runCatching {
                NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = false }
            }.getOrNull()
        }
        return recorder
    }

    private fun startCapture(recorder: AudioRecord) {
        recorder.startRecording()
        record = recorder
        updateRouting(recorder)
        thread = Thread({ readLoop(recorder) }, "voicepad-recorder").apply { start() }
    }

    private fun stopCapture() {
        val old = record
        record = null // the read loop stops after its current buffer
        // Stopping first wakes a read that's waiting for audio (a stalled
        // microphone never delivers the next buffer otherwise).
        old?.let { runCatching { it.stop() } }
        val t = thread
        t?.join(2000)
        thread = null
        // Releasing while the thread is still inside read() crashes natively:
        // if it hasn't come out, leave the recorder to the garbage collector.
        if (t == null || !t.isAlive) old?.release()
        noiseSuppressor?.release()
        noiseSuppressor = null
    }

    private fun readLoop(recorder: AudioRecord) {
        // An exception on this thread would close the whole app; report it instead.
        try {
            capture(recorder)
        } catch (e: Throwable) {
            captureError = "Recording stopped: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun capture(recorder: AudioRecord) {
        val pipeline = this.pipeline ?: return
        val n = pipeline.channelCount
        var failures = 0
        val buffer = FloatArray(READ_BLOCK_FRAMES * n)
        while (isRunning && record === recorder) {
            val readValues = recorder.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
            if (readValues <= 0) {
                if (!isRunning || record !== recorder) break
                // An error, not audio: don't spin at full speed, and give up after ~2 s.
                if (++failures >= 200) {
                    readStalled = true
                    captureError = "The microphone stopped delivering audio (error $readValues) — another app may have taken it."
                    pollMicBusy()
                    break
                }
                Thread.sleep(10)
                continue
            }
            failures = 0
            pipeline.append(buffer, readValues / n)
        }
    }

    private fun updateRouting(routing: AudioRouting) {
        val device = runCatching { routing.routedDevice }.getOrNull()
        routedDeviceName = device?.let {
            InputDeviceNaming.name(it.type, it.productName?.toString().orEmpty(), InputDeviceNaming.addressOf(it))
        }
        onRoutingChanged?.invoke()
    }

    /**
     * Asks every signal what it knows and lets [MicBusy.decide] pick one answer.
     * Called on the main thread by the monitor, and from the capture thread when
     * reads start failing.
     */
    private fun pollMicBusy() {
        if (!isRunning) {
            publish(MicBusy.Verdict.Clear)
            return
        }
        // While paused the microphone is closed on purpose: nothing to report.
        if (isPaused) return

        val r = record
        val sessionId = r?.let { runCatching { it.audioSessionId }.getOrDefault(0) } ?: 0
        val configs = activeRecordings()
        val matched = if (sessionId != 0) configs.count { it.clientAudioSessionId == sessionId } else 0
        val ours = configs.firstOrNull { sessionId != 0 && it.clientAudioSessionId == sessionId }
        val pathSource = ours?.let { runCatching { it.audioSource }.getOrNull() } ?: source

        val invalid = r != null && runCatching { r.recordingState }.getOrDefault(AudioRecord.RECORDSTATE_RECORDING) != AudioRecord.RECORDSTATE_RECORDING
        val routedMissing = r != null && runCatching { r.routedDevice }.getOrNull() == null
        invalidTicks = if (invalid) invalidTicks + 1 else 0
        routedMissingTicks = if (routedMissing) routedMissingTicks + 1 else 0

        publish(
            MicBusy.decide(
                MicBusy.Signals(
                    recording = true,
                    openFailed = openFailed,
                    readStalled = readStalled,
                    silenced = isSilencedByAndroid(ours),
                    diverted = MicBusy.divertedToCall(pathSource, source),
                    othersRecording = MicBusy.othersRecording(configs.size, matched),
                    micMuted = runCatching { audioManager.isMicrophoneMute }.getOrDefault(false),
                    stateInvalid = invalidTicks >= CONFIRM_TICKS,
                    routedDeviceMissing = routedMissingTicks >= CONFIRM_TICKS,
                )
            )
        )
    }

    /** The active recordings, where the platform will say (Android 10+). */
    private fun activeRecordings(): List<AudioRecordingConfiguration> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyList()
        return runCatching { audioManager.activeRecordingConfigurations }.getOrDefault(emptyList())
    }

    /** True when the framework is muting our own capture because of another one (Android 10+). */
    private fun isSilencedByAndroid(ours: AudioRecordingConfiguration?): Boolean {
        if (ours == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return runCatching { ours.isClientSilenced }.getOrDefault(false)
    }

    private fun publish(verdict: MicBusy.Verdict) {
        if (verdict.busy == micBusy && verdict.reason == micBusyReason) return
        micBusy = verdict.busy
        micBusyReason = verdict.reason
        val listener = onMicBusyChanged ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) listener(verdict.busy, verdict.reason)
        else mainHandler.post { listener(verdict.busy, verdict.reason) }
    }
}

/**
 * The microphone settings that suit each kind of capture, as the audio sources
 * [AudioRecorder.start] takes. Which one an app picks stays its own business.
 */
object AudioSources {
    /** Close speech: the noise-suppressing voice-recognition source. */
    const val NEAR_FIELD = MediaRecorder.AudioSource.VOICE_RECOGNITION

    /** A distant loudspeaker: the camcorder setting, tuned for room sound. */
    const val SPEAKER = MediaRecorder.AudioSource.CAMCORDER

    /**
     * Raw, unprocessed audio where the phone offers it — best for room sound and
     * for anything measured later — else the camcorder setting.
     */
    fun roomSound(context: Context): Int {
        val audio = context.getSystemService(AudioManager::class.java)
        val unprocessed = runCatching {
            audio.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        }.getOrDefault(false)
        return if (unprocessed) MediaRecorder.AudioSource.UNPROCESSED else SPEAKER
    }
}
