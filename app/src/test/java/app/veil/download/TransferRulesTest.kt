package app.veil.download

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class TransferRulesTest {
    @Test fun concurrencyUpdatesKeepActiveLeasesAndApplyToQueuedTasks() = runBlocking {
        val gate = TransferGate()
        gate.update(DownloadRules(simultaneous = 2,connections = 4),true)
        val first = gate.acquire(false) {}; val second = gate.acquire(false) {}
        val queued = async(start = CoroutineStart.UNDISPATCHED) { gate.acquire(false) {} }
        assertFalse(queued.isCompleted)
        gate.update(DownloadRules(simultaneous = 1,connections = 8),true)
        first.close(); yield(); assertFalse(queued.isCompleted)
        second.close()
        val admitted = withTimeout(1000) { queued.await() }
        assertEquals(4,first.connections); assertEquals(8,admitted.connections)
        admitted.close()
    }
    @Test fun wifiWaitsAndRecordingsAreExemptWithoutInterruptingExistingTasks() = runBlocking {
        val gate = TransferGate()
        gate.update(DownloadRules(wifiOnly = true),false)
        var waiting = false
        val queued = async(start = CoroutineStart.UNDISPATCHED) { gate.acquire(false) { waiting = it } }
        assertTrue(waiting); assertFalse(queued.isCompleted)
        val recording = gate.acquire(true) {}
        gate.update(DownloadRules(wifiOnly = true),true)
        val task = withTimeout(1000) { queued.await() }; assertFalse(waiting)
        gate.update(DownloadRules(wifiOnly = true),false)
        val blocked = async(start = CoroutineStart.UNDISPATCHED) { task.awaitNetwork { waiting = it } }
        assertTrue(waiting); assertFalse(blocked.isCompleted)
        recording.awaitNetwork { assertFalse(it) }
        gate.update(DownloadRules(wifiOnly = false),false)
        withTimeout(1000) { blocked.await() }
        task.close(); recording.close()
        val active = gate.acquire(false) {}
        gate.update(DownloadRules(wifiOnly = true),false)
        withTimeout(1000) { active.awaitNetwork { assertFalse(it) } }
        active.close()
    }
    @Test fun allConnectionsShareAByteBudgetAndUnlimitedTakesEffect() = runBlocking {
        val limiter = ByteRateLimiter()
        limiter.update(1)
        val began = System.nanoTime()
        coroutineScope { List(4) { async(Dispatchers.Default) { repeat(4) { limiter.acquire(65536) } } }.awaitAll() }
        val seconds = (System.nanoTime()-began)/1e9
        assertTrue("Shared 1 MB/s cap took $seconds seconds",seconds >= .90 && seconds < 4)
        val blocked = async(start = CoroutineStart.UNDISPATCHED) { limiter.acquire(1024*1024) }
        limiter.update(0)
        withTimeout(250) { blocked.await() }
    }
    @Test fun cancelledWaitersDoNotOccupyDownloadSlots() = runBlocking {
        val gate = TransferGate(); gate.update(DownloadRules(simultaneous = 1),true)
        val active = gate.acquire(false) {}
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { gate.acquire(false) {} }
        waiting.cancelAndJoin(); active.close()
        withTimeout(1000) { gate.acquire(false) {} }.close()
    }
}
