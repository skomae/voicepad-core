package com.voicepad.speechoutput

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** One thing to say. [done] resolves once played, fails if the clip couldn't be made, cancels if dropped. */
internal class Request(
    val id: String,
    val text: String,
    val language: String,
    val done: CompletableDeferred<Unit> = CompletableDeferred(),
)

/**
 * What the queue needs from the audio side. Internal so JVM tests can substitute a fake
 * player and pin the queue's order, toggle, failure and cancellation rules without Android.
 */
internal interface Player {
    /**
     * Makes the clip for [request] if it isn't cached and plays it. Calls [onGenerating]
     * with true when the clip has to be made and false once making is done; calls
     * [onPlaying] with true while sound is coming out and false when it stops or fails.
     */
    suspend fun play(request: Request, onGenerating: (Boolean) -> Unit, onPlaying: (Boolean) -> Unit)

    /** Stops and releases whatever is audible, synchronously; nothing is heard after it returns. */
    fun stop()
}

/**
 * The request queue and its rules: [say] replaces everything (and saying the same id
 * again toggles it off), [enqueue] appends in FIFO order, [stop] clears synchronously.
 *
 * Dropped requests — queued ones and the one currently playing — have their [Request.done]
 * cancelled with [CancellationException], so a caller waiting to retry a failed line never
 * hangs forever on a line that was stopped or replaced.
 */
internal class SpeechQueue(
    private val scope: CoroutineScope,
    private val player: Player,
    private val onActive: (String?) -> Unit,
    private val onGenerating: (Boolean) -> Unit,
    private val onPlaying: (Boolean) -> Unit,
    private val onError: (Throwable) -> Unit,
    private val log: (String, Throwable?) -> Unit,
) {
    private val queue = ArrayDeque<Request>()
    private var currentJob: Job? = null
    private var currentRequest: Request? = null
    private var activeId: String? = null

    /** Says [text] now, replacing anything playing or queued. Saying the same [id] again stops it. */
    fun say(id: String, text: String, language: String) {
        val wasThis = activeId == id
        stop()
        if (!wasThis) {
            queue += Request(id, text, language)
            next()
        }
    }

    /**
     * Says [text] after whatever is already playing or queued. The deferred completes once the
     * clip has been played, fails if the line couldn't be made, and is cancelled if [stop] or a
     * replacing [say] drops it.
     */
    fun enqueue(id: String, text: String, language: String): CompletableDeferred<Unit> {
        val request = Request(id, text, language)
        queue += request
        if (currentJob?.isActive != true) next()
        return request.done
    }

    /** Stops now: queue and current request dropped (deferreds cancelled), player released. */
    fun stop() {
        val dropped = ArrayList<Request>(queue.size + 1)
        while (queue.isNotEmpty()) dropped += queue.removeFirst()
        currentRequest?.let { dropped += it }
        currentRequest = null
        val job = currentJob
        currentJob = null
        job?.cancel()
        val cause = CancellationException("speech stopped")
        for (request in dropped) request.done.cancel(cause)
        player.stop()
        activeId = null
        onActive(null)
        onGenerating(false)
        onPlaying(false)
    }

    private fun next() {
        val request = queue.removeFirstOrNull()
        if (request == null) {
            activeId = null
            onActive(null)
            onGenerating(false)
            onPlaying(false)
            return
        }
        activeId = request.id
        currentRequest = request
        onActive(request.id)
        // LAZY so currentJob is assigned before the body can finish inline (a fake player
        // may return without ever suspending).
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                player.play(
                    request,
                    onGenerating = { onGenerating(it) },
                    onPlaying = { onPlaying(it) },
                )
                onGenerating(false)
                request.done.complete(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                request.done.completeExceptionally(e)
                log("couldn't say '${request.text}' as '${request.language}'", e)
                onGenerating(false)
                onError(e)
            }
            currentRequest = null
            currentJob = null
            next()
        }
        currentJob = job
        job.start()
    }
}
