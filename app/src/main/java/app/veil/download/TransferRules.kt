package app.veil.download

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlin.math.ceil
import kotlin.math.min

data class DownloadRules(val wifiOnly: Boolean = false,val simultaneous: Int = 2,val connections: Int = 4,val megabytes: Int = 0) {
    init { require(simultaneous in 1..5 && connections in 1..8 && megabytes in listOf(0,1,2,5,10)) }
}

/** Admission changes do not revoke existing leases. Each admitted task keeps its connection count. */
internal class TransferGate {
    private val changed = MutableStateFlow(0L)
    private var rules = DownloadRules()
    private var unmetered = false
    private var running = 0
    @Synchronized fun update(value: DownloadRules,network: Boolean) { rules = value; unmetered = network; changed.value++ }
    suspend fun acquire(exempt: Boolean,onWaiting: (Boolean) -> Unit): Lease {
        while (true) {
            val version = changed.value
            val admitted = synchronized(this) {
                val blocked = rules.wifiOnly && !exempt && !unmetered
                onWaiting(blocked)
                if (!blocked && running < rules.simultaneous) { running++; Lease(rules.connections,rules.wifiOnly && !exempt) } else null
            }
            if (admitted != null) return admitted
            changed.first { it != version }
        }
    }
    inner class Lease(val connections: Int,private val wifiOnly: Boolean) : AutoCloseable {
        private var closed = false
        suspend fun awaitNetwork(onWaiting: (Boolean) -> Unit) {
            while (true) {
                val version = changed.value
                val blocked = synchronized(this@TransferGate) { wifiOnly && rules.wifiOnly && !unmetered }
                onWaiting(blocked)
                if (!blocked) return
                changed.first { it != version }
            }
        }
        override fun close() = synchronized(this@TransferGate) { if (!closed) { closed = true; running--; changed.value++ }; Unit }
    }
}

/** One byte budget shared by all tasks and connections, immediately before encrypted writes. */
internal class ByteRateLimiter(private val clock: () -> Long = System::nanoTime,private val sleep: suspend (Long) -> Unit = { delay(it) }) {
    private var rate = 0L
    private var tokens = 0.0
    private var last = clock()
    @Synchronized fun update(megabytes: Int) {
        val next = megabytes.toLong()*1024*1024
        if (next == rate) return
        rate = next; tokens = capacity(); last = clock()
    }
    private fun capacity() = min(rate/10.0,65536.0)
    suspend fun acquire(bytes: Int) {
        var remaining = bytes.toDouble()
        while (remaining > 0) {
            currentCoroutineContext().ensureActive()
            val wait = synchronized(this) {
                if (rate == 0L) return
                val now = clock()
                tokens = min(capacity(),tokens+(now-last).coerceAtLeast(0)/1e9*rate); last = now
                val granted = min(tokens,remaining); tokens -= granted; remaining -= granted
                if (remaining <= 0) 0L else ceil(min(remaining,capacity())/rate*1000).toLong().coerceAtLeast(1)
            }
            if (wait > 0) sleep(wait)
        }
    }
}
