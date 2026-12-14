package com.voicepad.speechoutput

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Says text out loud using the app's local voices when there is one for the language and
 * it's downloaded, otherwise the phone's own text-to-speech.
 *
 * Every clip is cached as a WAV file (keyed by voice, language and text), so saying
 * something again is instant. Requests play one at a time: [say] replaces what's playing
 * (a tap), [enqueue] waits its turn (reading replies aloud in order).
 *
 * The library owns the queue, playback, WAV cache, clip resolution, phone TTS fallback and
 * download state machine. The app brings its voices, wording, and settings behind [Voices],
 * [LocalVoiceEngine] and [Messages].
 */
class SpeechOutput<V : LocalVoiceSpec>(
    private val context: Context,
    private val voices: Voices<V>,
    private val messages: Messages,
    /** Phone-engine locale from a language code; defaults to the shared `yue` -> `zh-HK` rule. */
    private val systemLocale: (String) -> String = ::defaultSystemLocale,
    localVoicesEnabled: Boolean = true,
    private val onLocalVoicesChanged: (Boolean) -> Unit = {},
    private val log: (message: String, error: Throwable?) -> Unit = { m, e -> Log.w("SpeechOutput", m, e) },
    private val cacheBytes: Long = DEFAULT_CACHE_BYTES,
) {
    companion object {
        /** How long the phone's TTS engine gets to answer onInit before we call it missing. */
        private const val SYSTEM_INIT_TIMEOUT_MS = 8_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val cacheDir = File(context.cacheDir, "tts").apply { mkdirs() }
    private val synthMutex = Mutex()
    private val loaded = mutableMapOf<V, LocalVoiceEngine>()
    private val downloads = mutableMapOf<V, Job>()

    private val _state = MutableStateFlow(
        SpeechState(
            useLocalVoices = localVoicesEnabled,
            voices = voices.all.associateWith {
                if (voices.isInstalled(it)) VoiceStatus.Ready else VoiceStatus.NotDownloaded
            },
        )
    )
    val state: StateFlow<SpeechState<V>> = _state.asStateFlow()

    private val queue = SpeechQueue(
        scope = scope,
        player = object : Player {
            override suspend fun play(
                request: Request,
                onGenerating: (Boolean) -> Unit,
                onPlaying: (Boolean) -> Unit,
            ) {
                val clip = clipFor(request.text, request.language) { onGenerating(true) }
                onGenerating(false)
                playClip(clip, onPlaying)
            }

            override fun stop() = releasePlayer()
        },
        onActive = { id -> _state.update { it.copy(activeId = id) } },
        onGenerating = { on -> _state.update { it.copy(generating = on) } },
        onPlaying = { on -> _state.update { it.copy(playing = on) } },
        onError = { e -> _state.update { it.copy(error = e.message ?: "Couldn't speak that.") } },
        log = { message, error -> log(message, error) },
    )

    private var player: MediaPlayer? = null

    /** Says [text] now, replacing anything playing or queued. Saying the same [id] again stops it. */
    fun say(id: String, text: String, language: String) = queue.say(id, text, language)

    /**
     * Says [text] after whatever is already playing or queued. The deferred completes once the
     * clip has been played, fails if the line couldn't be made, and is cancelled if [stop] or a
     * replacing [say] drops it.
     */
    fun enqueue(id: String, text: String, language: String): CompletableDeferred<Unit> =
        queue.enqueue(id, text, language)

    /** Stops now: queue dropped (deferreds cancelled), player released, playing false on return. */
    fun stop() = queue.stop()

    fun dismissError() = _state.update { it.copy(error = null) }

    fun setUseLocalVoices(enabled: Boolean) {
        _state.update { it.copy(useLocalVoices = enabled) }
        onLocalVoicesChanged(enabled)
    }

    // region Playback

    private suspend fun playClip(file: File, onPlaying: (Boolean) -> Unit) = suspendCancellableCoroutine { cont ->
        releasePlayer()
        val mp = MediaPlayer()
        player = mp
        fun finish() {
            if (player === mp) releasePlayer()
            onPlaying(false)
            if (cont.isActive) cont.resume(Unit)
        }
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(file.path)
            mp.setOnCompletionListener { finish() }
            mp.setOnErrorListener { _, _, _ -> finish(); true }
            mp.prepare()
            onPlaying(true)
            mp.start()
        } catch (e: Throwable) {
            finish()
        }
        cont.invokeOnCancellation { scope.launch { if (player === mp) releasePlayer() } }
    }

    private fun releasePlayer() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
    }

    // endregion

    // region Synthesis and cache

    private class LocalResult(val file: File?, val leftOut: List<String>)

    /**
     * The cached clip for [text], synthesising it first if needed. [onSynthesize] runs
     * when there's no cached clip and the voice is about to be made — the UI shows
     * that it's working until the first sound comes out.
     */
    private suspend fun clipFor(text: String, language: String, onSynthesize: () -> Unit = {}): File {
        val local = localVoiceFor(language)
        if (local != null) {
            val result = synthMutex.withLock {
                // Load the engine and prepare the text under the mutex off the main thread:
                // loading a model is heavy and prepare is part of the engine's contract.
                val (engine, prepared) = withContext(Dispatchers.Default) {
                    val eng = loaded[local] ?: voices.engine(local).also { loaded[local] = it }
                    eng to eng.prepare(text)
                }
                val file = cacheFile(cacheDir, local.id, language, prepared)
                if (file.exists()) {
                    file.setLastModified(System.currentTimeMillis())
                    return@withLock LocalResult(file, emptyList())
                }
                onSynthesize()
                val unknown = withContext(Dispatchers.Default) { engine.unknownWords(prepared) }
                // Back on the caller's dispatcher (never Dispatchers.Default): the phone-voice
                // check touches its cache and the TextToSpeech instance under its own lock.
                // Kitten drops words that aren't in its dictionary. Where there's a phone
                // engine that can actually speak the language, let it say the line properly;
                // where there isn't one that can (the Retroid ships with no engine at all,
                // and the Find N6's speaks only Chinese), saying the rest beats saying
                // nothing, as long as the gap gets named.
                if (unknown.isNotEmpty() && systemCanSpeak(language)) {
                    return@withLock LocalResult(null, emptyList())
                }
                val made = withContext(Dispatchers.Default) {
                    engine.synthesize(prepared)?.let { audio ->
                        val tmp = File(file.path + ".part")
                        check(audio.saveNormalized(tmp)) { "Couldn't save speech." }
                        tmp.renameTo(file)
                        file
                    }
                }
                LocalResult(made, unknown)
            }
            if (result.file != null) {
                if (result.leftOut.isNotEmpty()) _state.update { it.copy(error = messages.omittedWords(result.leftOut)) }
                trimCache()
                return result.file
            }
            // Falling through to the phone's voice: worth a line, since on a phone with
            // no TTS engine that is exactly where "isn't available" comes from.
            log("local voice declined ${local.id} for '$text'; falling back to the phone's voice", null)
            return systemClip(text, language, local, onSynthesize)
        } else {
            log("no local voice for '$language'; using the phone's voice for '$text'", null)
        }
        return systemClip(text, language, null, onSynthesize)
    }

    /**
     * The local voice to use for [language], downloading it in the background the first
     * time. Whether a missing voice is downloaded here or offered by the app is the app's
     * call through [Voices.forLanguage]: returning an uninstalled voice opts into the
     * background download, returning null leaves the phone speaking with no download.
     */
    private fun localVoiceFor(language: String): V? {
        if (!_state.value.useLocalVoices) return null
        val voice = voices.forLanguage(language) ?: return null
        if (voices.isInstalled(voice)) return voice
        download(voice)
        return null // the phone's voice speaks until the download is done
    }

    // endregion

    // region Downloads

    /** Starts the app's install for [voice] unless installed or already running. */
    fun download(voice: V) {
        if (voices.isInstalled(voice) || downloads[voice]?.isActive == true) return
        downloads[voice] = scope.launch {
            setVoice(voice, VoiceStatus.Downloading(0.0))
            try {
                var lastPercent = -1
                var lastSource: String? = null
                voices.install(voice) { progress, source ->
                    val percent = (progress * 100).toInt()
                    if (percent != lastPercent || source != lastSource) {
                        lastPercent = percent
                        lastSource = source
                        setVoice(voice, VoiceStatus.Downloading(progress, source))
                    }
                }
                setVoice(voice, VoiceStatus.Ready)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                voices.discard(voice)
                setVoice(voice, VoiceStatus.Failed(e.message ?: "Download failed."))
            }
        }
    }

    /** Installs [voice] and waits (the trip check's "get everything"). */
    suspend fun installNow(voice: V, progress: (Double) -> Unit = {}) {
        if (voices.isInstalled(voice)) return
        downloads[voice]?.let { job ->
            if (job.isActive) {
                job.join()
                if (voices.isInstalled(voice)) return
            }
        }
        setVoice(voice, VoiceStatus.Downloading(0.0))
        try {
            var last = -1
            voices.install(voice) { p, source ->
                progress(p)
                val percent = (p * 100).toInt()
                if (percent != last) {
                    last = percent
                    setVoice(voice, VoiceStatus.Downloading(p, source))
                }
            }
            setVoice(voice, VoiceStatus.Ready)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            voices.discard(voice)
            setVoice(voice, VoiceStatus.Failed(e.message ?: "Download failed."))
            throw e
        }
    }

    /** Whether [voice] is on the phone, ready to speak without the network. */
    fun isInstalled(voice: V): Boolean = voices.isInstalled(voice)

    private fun setVoice(voice: V, status: VoiceStatus) =
        _state.update { it.copy(voices = it.voices + (voice to status)) }

    private fun trimCache() = trimCache(cacheDir, cacheBytes)

    // endregion

    // region Phone text-to-speech

    /** Whether the phone has any text-to-speech engine at all; asked once, it doesn't change. */
    private val systemEngines = AtomicReference<Boolean?>(null)

    private fun hasSystemEngine(): Boolean {
        systemEngines.get()?.let { return it }
        // The documented way to tell whether any engine is installed: the service intent
        // every engine declares. A phone without one (the Retroid Pocket ships bare)
        // never binds and always reports the error below.
        val found = runCatching {
            context.packageManager
                .queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
                .isNotEmpty()
        }.getOrDefault(true)
        systemEngines.set(found)
        return found
    }

    /** Per-language phone-voice check, cached once per language (see [SystemVoiceSupport]). */
    private val systemSupport = SystemVoiceSupport(systemLocale) { tag ->
        if (!hasSystemEngine()) null
        else runCatching { systemTts() }.getOrNull()?.setLanguage(Locale.forLanguageTag(tag))
    }

    private suspend fun systemCanSpeak(language: String): Boolean = systemSupport.canSpeak(language)

    private var system: TextToSpeech? = null
    private var systemReady: CompletableDeferred<Boolean>? = null
    private val systemLock = Mutex()

    /** A clip from the phone's own text-to-speech, cached the same way. */
    private suspend fun systemClip(
        text: String,
        language: String,
        declined: V? = null,
        onSynthesize: () -> Unit = {},
    ): File {
        val file = cacheFile(cacheDir, "system", language, text)
        if (file.exists()) return file.also { it.setLastModified(System.currentTimeMillis()) }
        // A phone with no engine at all (a handheld like the Retroid ships without one)
        // would otherwise have us build a TextToSpeech, wait for onInit to fail, and
        // report "isn't available" — while the line being spoken is only here because
        // the local voice declined it. Say what's actually missing instead.
        if (!hasSystemEngine()) throw IllegalStateException(messages.noSystemVoice(language, declined?.displayName))
        onSynthesize()
        val tts = systemTts()
        val result = tts.setLanguage(Locale.forLanguageTag(systemLocale(language)))
        check(result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED) {
            "This phone has no voice for ${Locale.forLanguageTag(language).getDisplayLanguage(Locale.ENGLISH)}. " +
                "Add one in Android Settings → Text-to-speech."
        }
        val tmp = File(file.path + ".part")
        val utterance = file.name
        val ok = suspendCancellableCoroutine { cont ->
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { if (id == utterance && cont.isActive) cont.resume(true) }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) { if (id == utterance && cont.isActive) cont.resume(false) }
                override fun onError(id: String?, errorCode: Int) { if (id == utterance && cont.isActive) cont.resume(false) }
            })
            if (tts.synthesizeToFile(text, null, tmp, utterance) != TextToSpeech.SUCCESS && cont.isActive) cont.resume(false)
        }
        check(ok && tmp.length() > 44) { "The phone's voice couldn't say that." }
        tmp.renameTo(file)
        trimCache()
        return file
    }

    /**
     * The phone's text-to-speech, initialised once.
     *
     * One caller at a time: two overlapping requests used to build two engines, and
     * the second one replaced the field — when its init reported a failure the caller
     * said "text-to-speech isn't available" while the first engine was still the one
     * doing the talking. A dead engine is released here too, so the next request
     * starts from a clean instance instead of awaiting a deferred that already
     * answered false (which leaked a binder connection per attempt).
     */
    private suspend fun systemTts(): TextToSpeech = systemLock.withLock {
        system?.let { existing -> if (systemReady?.await() == true) return existing }
        // Whatever was here either never came up or answered false: let it go.
        system?.let { stale -> runCatching { stale.shutdown() } }
        system = null
        val ready = CompletableDeferred<Boolean>()
        systemReady = ready
        val tts = TextToSpeech(context) { status -> ready.complete(status == TextToSpeech.SUCCESS) }
        system = tts
        // A phone whose engine never answers onInit would otherwise hang the caller.
        val ok = withTimeoutOrNull(SYSTEM_INIT_TIMEOUT_MS) { ready.await() } == true
        if (!ok) {
            runCatching { tts.shutdown() }
            system = null
            systemReady = null
            throw IllegalStateException("The phone's text-to-speech isn't available.")
        }
        tts
    }

    // endregion
}
