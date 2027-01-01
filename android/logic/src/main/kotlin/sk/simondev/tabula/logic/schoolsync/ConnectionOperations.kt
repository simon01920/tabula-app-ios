package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One operation of a school connection at a time (CALENDAR_LINKS §3): connect, refresh, the answer to a question, a new secret, remove. The next waits
 * for the running one. Each runs to its end in [scope], also when the screen that asked is gone; only its network [request] can be cut,
 * which a leaving operation does. One thread only.
 */
class ConnectionOperations(private val scope: CoroutineScope) {
    private val turn = Mutex()
    private var count = 0
    private var leaving = 0
    private var cut: (() -> Unit)? = null
    private val busy = MutableStateFlow(false)
    /** An operation runs or waits. */
    val isBusy: StateFlow<Boolean> = busy

    /** [leaves] (remove, sign out): at once, also offline; the requests of the operations before it are cut. */
    suspend fun <T> run(leaves: Boolean = false, body: suspend () -> T): T {
        count += 1
        busy.value = true
        if (leaves) {
            leaving += 1
            cut?.invoke()
        }
        return scope.async {
            try {
                turn.withLock {
                    if (leaves) leaving -= 1
                    body()
                }
            } finally {
                count -= 1
                busy.value = count > 0
            }
        }.await()
    }

    /** The network part of the running operation; null when it was cut (what it still does is dropped). */
    suspend fun <T : Any> request(work: suspend () -> T): T? {
        if (leaving > 0) return null
        val answer = CompletableDeferred<T?>()
        val job = scope.launch { answer.completeWith(runCatching { work() }) }
        cut = { answer.complete(null); job.cancel() }
        try {
            return answer.await()
        } finally {
            cut = null
        }
    }
}
