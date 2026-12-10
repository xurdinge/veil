package app.veil.download

import app.veil.R
import app.veil.BuildConfig
import app.veil.core.tr
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.StatFs
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import app.veil.browser.Resource
import app.veil.core.Prefs
import app.veil.vault.Vault
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.InputStream
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class DownloadManager(private val context: Context, val prefs: Prefs, private val vault: Vault) {
    val store = DownloadStore(context, vault)
    val openings = OpenDownloads(context,store)
    val fetcher = Fetcher(prefs)
    val planner = MediaPlanner(fetcher)
    val exports = ExportOperations(context, store)
    val tasks = mutableStateListOf<DownloadTask>()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val gate = TransferGate()
    private val bandwidth = ByteRateLimiter()
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var unmetered by mutableStateOf(isUnmetered())
    var confirmRecording: (suspend () -> Boolean)? = null
    private val jobs = mutableMapOf<String, Job>()
    private var ready = CompletableDeferred<Unit>()
    private var generation = 0
    private var privateSession = 0
    private var privateVersion = 0
    private var privateLoaded = false
    private var privateReady = CompletableDeferred<Unit>().apply { complete(Unit) }
    private val persistence = Mutex()
    private val subtitleWrites = Mutex()
    var privateError by mutableStateOf("")
        private set
    var loading by mutableStateOf(true)
        private set
    var loadError by mutableStateOf("")
        private set
    var notice by mutableStateOf<DownloadTask?>(null)
    var onChanged: (() -> Unit)? = null
    var onStopCapture: ((DownloadTask) -> Unit)? = null
    val activeCount get() = tasks.count { it.active }
    val automaticExports = AutomaticExports(context,prefs,store,exports,scope)
    // Completion still owns work while the encrypted index is persisted and export is enqueued.
    val working get() = activeCount > 0 || jobs.values.any { it.isActive } || exports.progress != null || automaticExports.running
    val aggregateProgress get() = tasks.filter { it.active }.let { active ->
        val total = active.sumOf { it.total.coerceAtLeast(0) }
        if (total <= 0) 0f else (active.sumOf { it.received }.toFloat() / total).coerceIn(0f, 1f)
    }

    init {
        val callback = object : ConnectivityManager.NetworkCallback() {
            private fun update() { scope.launch { unmetered = isUnmetered() } }
            override fun onAvailable(network: Network) = update()
            override fun onLost(network: Network) = update()
            override fun onCapabilitiesChanged(network: Network,capabilities: NetworkCapabilities) = update()
        }
        connectivity.registerDefaultNetworkCallback(callback)
        scope.launch {
            snapshotFlow { DownloadRules(prefs.downloadWifiOnly,prefs.downloadSimultaneous.coerceIn(1,5),
                prefs.downloadConnections.coerceIn(1,8),prefs.downloadMegabytes.takeIf { it in listOf(0,1,2,5,10) } ?: 0) to unmetered }
                .collect { (rules,network) -> gate.update(rules,network); bandwidth.update(rules.megabytes) }
        }
        exports.onChanged = { changed() }
        automaticExports.onChanged = { changed() }
        val loadedGeneration = generation
        val initialReady = ready
        scope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) { store.initialize() }
                if (generation == loadedGeneration) tasks.addAll(loaded) else loaded.forEach { it.key.fill(0) }
                if (generation == loadedGeneration) loaded.filter { it.capture && it.state != DownloadState.COMPLETE }.forEach { finishInterruptedCapture(it) }
            }
            catch (_: Exception) { if (generation == loadedGeneration) loadError = tr(R.string.ui_could_not_read_downloads) }
            finally { if (generation == loadedGeneration) loading = false; initialReady.complete(Unit) }
        }
    }

    fun find(resource: Resource): DownloadTask? = tasks.firstOrNull { it.resource.url == resource.url && it.vault == resource.vault }

    /** Generated PNGs never enter the network queue or a plaintext staging directory. */
    suspend fun saveGeneratedImage(bytes: ByteArray,private: Boolean): DownloadTask {
        require(bytes.size in 8..(8*1024*1024))
        val epoch = store.currentEpoch(); val requestedGeneration = generation; val session = privateSession
        val opened = vault.opened
        ready.await()
        if (loadError.isNotEmpty()) throw DownloadFailure(loadError)
        if (private) privateReady.await()
        fun checkAccess() {
            check(requestedGeneration == generation && epoch == store.currentEpoch())
            if (private) check(opened != null && vault.opened === opened && session == privateSession && privateLoaded)
        }
        checkAccess()
        withContext(Dispatchers.IO) { store.ensureMaster(epoch) }
        checkAccess()
        val id = UUID.randomUUID().toString()
        val resource = Resource("veil-generated:qr/$id","image/png",bytes.size.toLong(),app.veil.browser.ResourceKind.IMAGE,
            emptyMap(),"",tr(R.string.qr_code),private)
        val task = DownloadTask(id,private,CryptoFile.key(),System.currentTimeMillis(),resource)
        task.privateSlot = if (private) checkNotNull(vault.opened).slot else -1
        task.name = "QR-$id.png"
        var pending: DownloadStore.Pending? = null
        try {
            val extent = withContext(Dispatchers.IO) {
                checkSpace(bytes.size.toLong())
                val write = store.begin(task).also { pending = it }
                try { write.writer.write(bytes); store.commit(write,0) } finally { write.writer.close() }
            }
            task.parts = listOf(extent)
            currentCoroutineContext().ensureActive(); checkAccess()
            task.received = extent.length; task.total = extent.length; task.state = DownloadState.COMPLETE
            tasks.add(0,task); persist(); checkAccess(); changed()
            return task
        } catch (e: Throwable) {
            withContext(NonCancellable) {
                tasks.remove(task); task.authorized = false
                withContext(Dispatchers.IO) {
                    pending?.let { runCatching { it.writer.close() }; store.blob(it.id).delete() }
                    store.removeForTask(task); store.destroyKey(task)
                }
                // Remove any record written immediately before a cancellation or lock.
                if (epoch == store.currentEpoch()) persist()
            }
            throw e
        }
    }

    /** MSE bytes enter the same authenticated encrypted store; no cleartext staging file. */
    suspend fun beginCapture(resource: Resource): DownloadTask {
        val epoch = store.currentEpoch(); val session = privateSession; ready.await()
        if (resource.vault) { privateReady.await(); check(vault.opened != null && privateLoaded) }
        withContext(Dispatchers.IO) { store.ensureMaster(epoch) }
        check(epoch == store.currentEpoch())
        if (resource.vault && (session != privateSession || vault.opened == null || !privateLoaded)) throw CancellationException(tr(R.string.ui_private_space_is_locked))
        val task = DownloadTask(UUID.randomUUID().toString(),resource.vault,CryptoFile.key(),System.currentTimeMillis(),resource)
        task.privateSlot = if (resource.vault) checkNotNull(vault.opened).slot else -1
        task.name = safeName(resource.title.ifBlank { tr(R.string.ui_playback_recording) }+".mp4"); task.state = DownloadState.RECORDING
        tasks.add(0,task); persist(); changed(); return task
    }
    suspend fun appendCapture(task: DownloadTask,track: String,mime: String,bytes: ByteArray) {
        require(bytes.size <= 256 * 1024); check(task.authorized && task.state == DownloadState.RECORDING)
        require(track in setOf("v","a")); require(mime.startsWith("video/") || mime.startsWith("audio/"))
        val prior = task.tracks.firstOrNull { it.id == track }
        val parts = prior?.segments?.singleOrNull()?.parts.orEmpty()
        val offset = parts.sumOf { it.length }
        val extent = withContext(Dispatchers.IO) {
            checkSpace(bytes.size.toLong()); val pending = store.begin(task)
            try { bandwidth.acquire(bytes.size); pending.writer.write(bytes); store.commit(pending,offset) }
            finally { pending.writer.close(); bytes.fill(0) }
        }
        if (!task.authorized) {
            withContext(Dispatchers.IO) { store.removeForTask(task) }
            throw CancellationException(tr(R.string.ui_recording_stopped))
        }
        // Wall-clock length so far, kept with the track so an interrupted recording still has a duration.
        val elapsedUs = (System.currentTimeMillis() - task.added).coerceAtLeast(0) * 1000
        val updated = SavedTrack(track,mime,segments = listOf(SavedSegment("capture:$track",parts+extent,durationUs = elapsedUs)))
        task.tracks = (task.tracks.filterNot { it.id == track }+updated).sortedBy { if (it.id == "a") 1 else 0 }
        task.received += extent.length; changed()
    }
    suspend fun finishCapture(task: DownloadTask,durationUs: Long,discard: Boolean = false) {
        if (!task.authorized) return
        if (discard || task.received == 0L) { delete(task); return }
        task.tracks = task.tracks.map { track -> track.copy(segments = track.segments.map { it.copy(durationUs = durationUs.coerceAtLeast(1_000_000)) }) }
        task.total = task.received; task.state = DownloadState.COMPLETE; task.headers = emptyMap(); persist(); changed()
        automaticExports.enqueue(task)
    }

    /**
     * A recording that ended without its player saying so (the page stalled or went away, Veil
     * quit, or the app was killed): keep what was recorded, or drop it if nothing was.
     */
    suspend fun finishInterruptedCapture(task: DownloadTask) {
        if (!task.capture || task.state == DownloadState.COMPLETE) return
        finishCapture(task, task.tracks.maxOfOrNull { t -> t.segments.maxOfOrNull { it.durationUs } ?: 0 } ?: 0)
    }

    suspend fun enqueue(resource: Resource, selection: String = "", incoming: InputStream? = null, filename: String? = null): DownloadTask {
        val requestedGeneration = generation
        val requestedPrivateSession = privateSession
        val storeEpoch = store.currentEpoch()
        ready.await()
        if (loadError.isNotEmpty()) throw DownloadFailure(loadError)
        if (resource.vault && vault.opened == null) throw DownloadFailure(tr(R.string.ui_private_space_is_locked))
        if (resource.vault) {
            privateReady.await()
            if (!privateLoaded) throw DownloadFailure(privateError.ifBlank { tr(R.string.ui_private_space_is_locked) })
        }
        withContext(Dispatchers.IO) { store.ensureMaster(storeEpoch) }
        if (requestedGeneration != generation || (resource.vault && (requestedPrivateSession != privateSession || vault.opened == null))) {
            throw CancellationException(tr(R.string.ui_cleared))
        }
        find(resource)?.let { if (it.selection == selection) { incoming?.close(); return it } }
        val task = DownloadTask(UUID.randomUUID().toString(), resource.vault, CryptoFile.key(), System.currentTimeMillis(), resource)
        task.privateSlot = if (resource.vault) checkNotNull(vault.opened).slot else -1
        task.selection = selection
        task.name = safeName(filename ?: if (resource.playlist || resource.audioUrl.isNotEmpty()) mediaName(resource, 0) else resource.name)
        tasks.add(0, task)
        persist()
        notice = task
        schedule(task, incoming)
        return task
    }

    fun resume(task: DownloadTask) {
        if (!task.authorized || task.state == DownloadState.COMPLETE || jobs[task.id]?.isActive == true) return
        // Fetching a recording's URL would download the page itself; finish it with what it has.
        if (task.capture) { scope.launch { finishInterruptedCapture(task) }; return }
        if (jobs[task.id]?.isCompleted == false) { task.resumeRequested = true; task.state = DownloadState.QUEUED; changed(); return }
        task.error = ""; task.state = DownloadState.QUEUED; schedule(task)
    }

    fun pause(task: DownloadTask) {
        if (!task.active) return
        task.resumeRequested = false
        task.state = DownloadState.PAUSED
        jobs[task.id]?.cancel()
        scope.launch(Dispatchers.IO) { fetcher.cancel(task.id) }
        changed()
    }

    fun stopRecording(task: DownloadTask) {
        if (task.resource.url.contains("#veil-capture-")) onStopCapture?.invoke(task) else task.stopRecording = true
    }

    private fun schedule(task: DownloadTask, incoming: InputStream? = null) {
        task.resumeRequested = false
        task.stopRecording = false
        jobs[task.id] = scope.launch {
            val runningJob = currentCoroutineContext()[Job]
            var speedUpdates: Job? = null
            try {
                // A small manifest inspection identifies live streams before the Wi-Fi gate.
                // Recordings cannot wait for a different network without losing live content.
                var initialPlan = if (task.resource.playlist || task.resource.audioUrl.isNotEmpty())
                    inspectMedia(task) else null
                task.liveRecording = initialPlan?.live == true
                if (task.liveRecording && confirmRecording?.invoke() != true) throw CancellationException("Recording declined")
                val lease = gate.acquire(task.liveRecording) { waiting ->
                    task.state = if (waiting) DownloadState.WAITING_WIFI else DownloadState.QUEUED; changed()
                }
                task.transferLease = lease
                try {
                    task.state = DownloadState.RUNNING; changed()
                    task.transfer.reset(android.os.SystemClock.elapsedRealtime())
                    speedUpdates = launch {
                        while (isActive) { delay(250); task.speed = task.transfer.sample(android.os.SystemClock.elapsedRealtime()) }
                    }
                    var failures = 0
                    while (true) {
                        try {
                            awaitNetwork(task)
                            withContext(Dispatchers.IO) {
                                if (incoming != null) copyExtents(task, incoming, 0, task.total) { recordParts(task, it, sorted = false) }
                                else if (app.veil.download.bt.TorrentEngine.matches(task.resource)) {
                                    checkSpace(task.total.coerceAtLeast(0)*2+CryptoFile.EXTENT)
                                    val importing=java.util.concurrent.atomic.AtomicBoolean(false)
                                    app.veil.download.bt.TorrentEngine.transfer(task,store,
                                        beforeWrite = { n -> awaitNetwork(task);bandwidth.acquire(n);task.transfer.add(n) },
                                        progress = { bytes -> scope.launch { if(task.authorized&&!importing.get()&&task.state==DownloadState.RUNNING)task.received=bytes } },
                                        copy = { input,total ->
                                            importing.set(true)
                                            val old=withContext(Dispatchers.Main){task.parts.also{task.parts=emptyList();task.received=0}}
                                            store.removeBlobs(old)
                                            copyExtents(task,input,0,total,network=false){recordParts(task,it,false)}
                                        })
                                }
                                else if (initialPlan != null || task.resource.playlist || task.resource.audioUrl.isNotEmpty()) {
                                    val first = initialPlan; initialPlan = null; downloadMedia(task,first)
                                } else if (task.resource.kind == app.veil.browser.ResourceKind.SUBTITLE) {
                                    val source = task.resource.subtitles.firstOrNull() ?: app.veil.subtitle.SubtitleTrack(task.resource.url,mime = task.resource.mime)
                                    val bytes = app.veil.subtitle.SubtitleLoader(fetcher,planner).load(task.id,task.resource,source) { awaitNetwork(task) }
                                    try {
                                        task.name = safeName(task.name.substringBeforeLast('.')+".vtt")
                                        store.removeBlobs(task.parts)
                                        task.parts = emptyList(); task.received = 0; task.total = bytes.size.toLong()
                                        copyExtents(task,bytes.inputStream(),0,bytes.size.toLong()) { recordParts(task,it,false) }
                                    } finally { bytes.fill(0) }
                                } else downloadFile(task)
                            }
                            break
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            if (incoming != null) throw e
                            if (e is DownloadFailure && (e.status in listOf(401,403,404,410) || e.drm)) throw e
                            if (failures++ >= 3) throw e
                            delay(1000L shl (failures - 1))
                        }
                    }
                    if (task.authorized) {
                        if (!task.capture) downloadSubtitles(task)
                        task.state = DownloadState.COMPLETE; task.headers = emptyMap(); task.speed = 0
                        task.total = task.received
                        persist()
                        automaticExports.enqueue(task)
                    }
                } finally { task.transferLease = null; lease.close() }
            } catch (_: CancellationException) {
                if (task.authorized && task.state != DownloadState.COMPLETE) task.state = DownloadState.PAUSED
            } catch (e: Exception) {
                if (task.authorized) {
                    // Our own failures carry a translated message; anything else would show a raw
                    // exception text such as "Failed requirement.".
                    if (BuildConfig.DEBUG) android.util.Log.w("VeilDownload", "download failed", e)
                    task.state = DownloadState.FAILED; task.speed = 0
                    task.error = (e as? DownloadFailure)?.message?.takeIf { it.isNotBlank() } ?: tr(R.string.ui_download_failed)
                    persist()
                }
            } finally {
                runCatching { incoming?.close() }
                speedUpdates?.cancel(); task.speed = 0
                withContext(NonCancellable) {
                    withContext(Dispatchers.IO) { fetcher.cancel(task.id) }
                    val owner = jobs[task.id] === runningJob
                    if (owner) jobs.remove(task.id)
                    changed()
                    if (owner && task.authorized && task.resumeRequested && task.state != DownloadState.COMPLETE) resume(task)
                }
            }
        }
        changed()
    }

    private suspend fun downloadFile(task: DownloadTask) {
        val probe = fetcher.get(task.id, task.resource.url, task.headers, 0, 0)
        val total = probe.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
            ?: probe.header("Content-Length")?.toLongOrNull()?.takeIf { probe.status == 200 } ?: -1
        val validator = probe.header("ETag")?.takeIf { !it.startsWith("W/") } ?: probe.header("Last-Modified").orEmpty()
        val ranged = probe.status == 206 && total > 0
        fetcher.release(task.id, probe)
        if (task.parts.isNotEmpty() && (validator.isEmpty() || (task.validator.isNotEmpty() && task.validator != validator))) {
            val old = task.parts
            withContext(Dispatchers.Main) { task.parts = emptyList(); task.received = 0; persist() }
            store.removeBlobs(old)
        }
        task.validator = validator
        withContext(Dispatchers.Main) { task.total = total }
        checkSpace(if (total > 0) (total - task.parts.sumOf { it.length }).coerceAtLeast(0) else CryptoFile.EXTENT.toLong())
        if (ranged && validator.isNotEmpty()) {
            val ranges = missingRanges(task.parts, total)
            val connections = Semaphore(task.transferLease?.connections ?: 4)
            coroutineScope { ranges.map { range -> async { connections.withPermit {
                val response = fetcher.get(task.id, task.resource.url, task.headers, range.first, range.last, validator)
                try {
                    requireRange(response, range.first, range.last, total)
                    copyExtents(task, response.body, range.first, range.last - range.first + 1) { parts ->
                        recordParts(task, parts, sorted = true)
                    }
                } finally { fetcher.release(task.id, response) }
            } } }.awaitAll() }
        } else {
            val offset = task.parts.sumOf { it.length }
            val response = fetcher.get(task.id, task.resource.url, task.headers, offset.takeIf { it > 0 }, validator = validator)
            var start = offset
            if (offset > 0 && response.status != 206) {
                val old = task.parts
                withContext(Dispatchers.Main) { task.parts = emptyList(); task.received = 0; persist() }
                store.removeBlobs(old); start = 0
            }
            try {
                if (response.status == 206) requireRange(response, start, null, total)
                val expected = response.header("Content-Length")?.toLongOrNull() ?: -1
                copyExtents(task, response.body, start, expected) { parts ->
                    recordParts(task, parts, sorted = false)
                }
            } finally { fetcher.release(task.id, response) }
        }
        if (total >= 0 && task.parts.sumOf { it.length } != total) throw DownloadFailure(tr(R.string.ui_the_file_has_not_finished_downloading))
    }

    private suspend fun inspectMedia(task: DownloadTask): MediaPlan {
        var failures = 0
        while (true) {
            try { return withContext(Dispatchers.IO) { planner.load(task.id,task.resource.copy(headers = task.headers),task.selection) } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e is DownloadFailure && (e.status in listOf(401,403,404,410) || e.drm)) throw e
                if (failures++ >= 3) throw e
                delay(1000L shl (failures-1))
            }
        }
    }

    private suspend fun downloadMedia(task: DownloadTask,initialPlan: MediaPlan? = null) {
        val keyCache = mutableMapOf<String, ByteArray>()
        var first = initialPlan
        try {
            do {
                currentCoroutineContext().ensureActive()
                val resource = task.resource.copy(headers = task.headers)
                val plan = first ?: planner.load(task.id, resource, task.selection)
                first = null
                if (plan.live && !task.liveRecording) throw DownloadFailure(tr(R.string.download_live_changed))
                val variant = plan.choose(task.selection)
                withContext(Dispatchers.Main) {
                    task.selection = variant.id
                    task.subtitleSources = (task.subtitleSources+variant.subtitles).distinctBy { it.id }
                    task.state = if (plan.live) DownloadState.RECORDING else DownloadState.RUNNING
                    task.total = if (!plan.live && variant.bitrate > 0 && plan.durationUs > 0) variant.bitrate.toLong() * plan.durationUs / 8_000_000 else -1
                    if (variant.height > 0 && task.tracks.isEmpty()) task.name = safeName(mediaName(resource, variant.height))
                    changed()
                }
                checkSpace(if (task.total > task.received) task.total - task.received else CryptoFile.EXTENT.toLong())
                for (remote in variant.tracks) {
                    if (task.tracks.none { it.id == remote.id }) withContext(Dispatchers.Main) {
                        task.tracks = task.tracks + SavedTrack(remote.id, remote.mime, remote.codecs); persist()
                    }
                }
                val work = variant.tracks.flatMap { remote ->
                    var time = 0L
                    remote.segments.map { segment -> Triple(remote.id, segment, time).also { time += segment.durationUs } }
                }.sortedBy { it.third }
                if (!plan.live) {
                    val positions = variant.tracks.associate { track -> track.id to track.segments.mapIndexed { i, segment -> segment.id to i }.toMap() }
                    for (batch in work.chunked(task.transferLease?.connections ?: 4)) {
                        val pending = batch.filter { (trackId, segment, _) -> task.tracks.first { it.id == trackId }.segments.none { it.id == segment.id } }
                        for ((trackId, segment, _) in pending) {
                            for (item in listOfNotNull(segment.init, segment)) item.keyUrl?.let { url ->
                                if (url !in keyCache) keyCache[url] = fetcher.bytes(task.id, url, MediaPlanner.scopedHeaders(resource, url), 16).also { require(it.size == 16) }
                            }
                            segment.init?.let { init ->
                                if (task.tracks.first { it.id == trackId }.segments.none { it.id == init.id }) saveMediaSegment(task, trackId, init, keyCache)
                            }
                        }
                        coroutineScope { pending.map { (trackId, segment, _) -> async {
                            try { saveMediaSegment(task, trackId, segment, keyCache, positions[trackId]) }
                            catch (e: Throwable) { fetcher.cancel(task.id); throw e }
                        } }.awaitAll() }
                    }
                    break
                }
                var lastEnd = 0L
                var stopAt: Long? = null
                for ((trackId, segment, time) in work) {
                    currentCoroutineContext().ensureActive()
                    if (task.stopRecording && stopAt == null) stopAt = lastEnd
                    if (stopAt != null && time >= stopAt) break
                    val track = task.tracks.first { it.id == trackId }
                    if (track.segments.any { it.id == segment.id }) continue
                    val init = segment.init
                    if (init != null && track.segments.none { it.id == init.id }) {
                        saveMediaSegment(task, trackId, init, keyCache)
                    }
                    saveMediaSegment(task, trackId, segment, keyCache)
                    lastEnd = maxOf(lastEnd, time + segment.durationUs)
                }
                if (!plan.live || task.stopRecording) break
                delay(plan.reloadMs)
            } while (true)
            if (task.tracks.none { it.segments.any { s -> s.durationUs > 0 || s.init == null } }) throw DownloadFailure(tr(R.string.ui_no_downloadable_media))
        } finally { keyCache.values.forEach { it.fill(0) } }
    }

    private suspend fun downloadSubtitles(task: DownloadTask) {
        task.subtitleFailed = false
        for (source in task.subtitleSources) {
            if (task.subtitles.any { it.id == source.id }) continue
            try {
                val bytes = withContext(Dispatchers.IO) {
                    app.veil.subtitle.SubtitleLoader(fetcher,planner).load(task.id,task.resource.copy(headers = task.headers),source) { awaitNetwork(task) }
                }
                try { saveSubtitle(task,source,bytes) } finally { bytes.fill(0) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { task.subtitleFailed = true }
        }
    }
    suspend fun attachSubtitle(task: DownloadTask,source: app.veil.subtitle.SubtitleTrack,resource: Resource = task.resource) {
        check(task.authorized && task.state == DownloadState.COMPLETE && !task.capture)
        val owner = "subtitle:${UUID.randomUUID()}"
        try {
            val bytes = withContext(Dispatchers.IO) { app.veil.subtitle.SubtitleLoader(fetcher,planner).load(owner,resource,source) }
            try { saveSubtitle(task,source,bytes) } finally { bytes.fill(0) }
        } finally { withContext(NonCancellable+Dispatchers.IO) { fetcher.cancel(owner) } }
    }
    private suspend fun saveSubtitle(task: DownloadTask,source: app.veil.subtitle.SubtitleTrack,bytes: ByteArray): Unit = subtitleWrites.withLock {
        check(task.authorized && (!task.vault || vault.opened != null))
        if (task.subtitles.any { it.id == source.id }) return
        var pending: DownloadStore.Pending? = null
        var extent: Extent? = null
        try {
            extent = withContext(Dispatchers.IO) {
                checkSpace(bytes.size.toLong())
                val write = store.begin(task).also { pending = it }
                try { bandwidth.acquire(bytes.size); write.writer.write(bytes); store.commit(write,0) } finally { write.writer.close() }
            }
            withContext(Dispatchers.Main) {
                check(task.authorized && (!task.vault || vault.opened != null))
                task.subtitles = task.subtitles+app.veil.subtitle.SavedSubtitle(source.id,source.language,source.label,listOf(extent))
                task.received = task.allParts.sumOf { it.length }
                if (task.state == DownloadState.COMPLETE) task.total = task.received
                persist(); changed()
            }
        } catch (e: Throwable) {
            withContext(NonCancellable+Dispatchers.Main) {
                task.subtitles = task.subtitles.filterNot { it.id == source.id }
                runCatching { persist() }
            }
            withContext(NonCancellable+Dispatchers.IO) {
                extent?.let { store.removeBlobs(listOf(it)) }
                pending?.let { runCatching { it.writer.close() }; store.blob(it.id).delete() }
            }
            throw e
        }
    }
    private suspend fun saveMediaSegment(task: DownloadTask, trackId: String, segment: RemoteSegment, keys: MutableMap<String, ByteArray>, positions: Map<String, Int>? = null) {
        val resource = task.resource.copy(headers = task.headers)
        val response = fetcher.get(task.id, segment.url, MediaPlanner.scopedHeaders(resource, segment.url),
            segment.offset.takeIf { segment.length >= 0 }, if (segment.length >= 0) segment.offset + segment.length - 1 else null)
        val saved = mutableListOf<Extent>()
        try {
            if (segment.length >= 0) requireRange(response, segment.offset, segment.offset + segment.length - 1, -1)
            val input = if (segment.keyUrl != null) {
                val key = keys[segment.keyUrl] ?: fetcher.bytes(task.id, segment.keyUrl, MediaPlanner.scopedHeaders(resource, segment.keyUrl), 16).also {
                    require(it.size == 16); keys[segment.keyUrl] = it
                }
                val iv = segment.iv ?: throw DownloadFailure(tr(R.string.ui_invalid_media_key))
                CipherInputStream(response.body, Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
                    init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
                })
            } else response.body
            copyExtents(task, input, 0, if (segment.keyUrl == null) segment.length else -1) { saved += it }
            withContext(Dispatchers.Main) {
                check(task.authorized)
                val track = task.tracks.first { it.id == trackId }
                val record = SavedSegment(segment.id, saved.toList(), segment.durationUs, segment.init?.id, segment.discontinuity)
                val segments = (track.segments + record).let { records -> if (positions == null) records else records.sortedBy { positions[it.id] ?: -1 } }
                task.tracks = task.tracks.map { if (it.id == trackId) track.copy(segments = segments) else it }
                task.received = task.allParts.sumOf { it.length }; persist()
            }
        } catch (e: Throwable) { store.removeBlobs(saved); throw e }
        finally { fetcher.release(task.id, response) }
    }

    private suspend fun copyExtents(task: DownloadTask, input: InputStream, offset: Long, expected: Long, network:Boolean=true,
        committed: suspend (List<Extent>) -> Unit) {
        var pending: DownloadStore.Pending? = null
        var pos = offset
        var copied = 0L
        val buffer = ByteArray(CryptoFile.BLOCK)
        try {
            while (expected < 0 || copied < expected) {
                currentCoroutineContext().ensureActive()
                check(task.authorized)
                awaitNetwork(task)
                if (pending == null) { checkSpace(CryptoFile.EXTENT.toLong()); pending = store.begin(task) }
                val count = minOf(buffer.size.toLong(), CryptoFile.EXTENT - pending.writer.length,
                    if (expected < 0) Long.MAX_VALUE else expected - copied).toInt()
                val n = input.read(buffer, 0, count)
                if (n < 0) break
                if (n == 0) continue
                if(network){bandwidth.acquire(n);task.transfer.add(n)}
                pending.writer.write(buffer, 0, n); copied += n
                if (pending.writer.length == CryptoFile.EXTENT.toLong()) {
                    val extent = store.commit(pending, pos)
                    pending = null; pos += extent.length
                    if (!task.authorized) { store.removeBlobs(listOf(extent)); throw CancellationException(tr(R.string.ui_cleared)) }
                    committed(listOf(extent))
                }
            }
            if (expected >= 0 && copied != expected) throw DownloadFailure(tr(R.string.ui_connection_interrupted))
        } finally {
            buffer.fill(0)
            val remainder = pending
            if (remainder != null) {
                withContext(NonCancellable) {
                    if (remainder.writer.length > 0 && task.authorized) {
                        val extent = store.commit(remainder, pos)
                        committed(listOf(extent))
                    } else { runCatching { remainder.writer.close() }; store.blob(remainder.id).delete() }
                }
            }
        }
    }

    private suspend fun recordParts(task: DownloadTask, parts: List<Extent>, sorted: Boolean) {
        withContext(Dispatchers.Main) {
            if (task.authorized) {
                val combined = task.parts + parts
                task.parts = if (sorted) combined.sortedBy { it.offset } else combined
                task.received = task.parts.sumOf { it.length }; persist()
            } else withContext(Dispatchers.IO) { store.removeBlobs(parts) }
        }
    }

    suspend fun delete(task: DownloadTask) {
        openings.revokeTask(task.id)
        task.authorized = false
        jobs[task.id]?.cancel()
        withContext(Dispatchers.IO) { fetcher.cancel(task.id) }
        jobs[task.id]?.join()
        withContext(Dispatchers.IO) { store.destroyKey(task) }
        tasks.remove(task)
        persist()
        task.headers = emptyMap()
        withContext(Dispatchers.IO) { store.removeForTask(task) }
        changed()
    }

    suspend fun rename(task: DownloadTask, name: String) { task.name = safeName(name); persist() }

    fun privateOpened() {
        val session = ++privateSession
        privateVersion = store.nextPrivateSession()
        privateLoaded = false; privateError = ""
        val loadedReady = CompletableDeferred<Unit>()
        privateReady.complete(Unit); privateReady = loadedReady
        scope.launch {
            try {
                ready.await()
                val loaded = withContext(Dispatchers.IO) { store.privateTasks() }
                if (vault.opened != null && session == privateSession) {
                    loaded.forEach { task -> if (tasks.none { it.id == task.id }) tasks.add(task) else task.key.fill(0) }
                    privateLoaded = true
                    loaded.filter { it.capture && it.state != DownloadState.COMPLETE && it in tasks }.forEach { finishInterruptedCapture(it) }
                    if (store.hasMaster()) persist() else vault.saveDownloads("[]")
                } else loaded.forEach { it.key.fill(0) }
            } catch (_: Exception) {
                if (session == privateSession) privateError = tr(R.string.ui_could_not_read_downloads)
            } finally { loadedReady.complete(Unit) }
        }
    }

    suspend fun awaitPrivateReady() {
        val session = privateSession
        privateReady.await()
        check(privateLoaded && session == privateSession) { privateError }
        persist()
    }

    suspend fun reapRevokedPrivate() {
        withContext(NonCancellable+Dispatchers.IO) { ready.await(); store.reapRevoked(vault.takeRevokedDownloads()) }
    }

    fun lockPrivate() {
        privateSession++
        privateVersion = store.nextPrivateSession()
        val wasLoaded = privateLoaded
        privateLoaded = false; privateReady.complete(Unit)
        val private = tasks.filter { it.vault }
        if (private.isEmpty()) return
        val unfinished = private.filter { it.state != DownloadState.COMPLETE }
        val closingJobs = private.mapNotNull { jobs[it.id] }
        private.forEach { t -> t.authorized = false; jobs[t.id]?.cancel() }
        // Completed private records stay inside the private payload; unfinished keys are removed first.
        if (wasLoaded && vault.opened != null && !loading && loadError.isEmpty()) {
            val completed = private.filter { it.state == DownloadState.COMPLETE }
            completed.forEach { it.authorized = true }
            store.save(tasks.filter { !it.vault } + completed, privateVersion = privateVersion, opened = vault.opened)
            completed.forEach { it.authorized = false }
        }
        unfinished.forEach { store.destroyKey(it) }
        tasks.removeAll(private.toSet())
        private.forEach { it.key.fill(0); it.headers = emptyMap() }
        scope.launch(Dispatchers.IO) {
            private.forEach { fetcher.cancel(it.id) }
            closingJobs.joinAll()
            unfinished.forEach { store.destroyKey(it); store.removeForTask(it) }
        }
        changed()
    }

    suspend fun destroyPrivate() {
        privateSession++
        privateVersion = store.nextPrivateSession()
        privateLoaded = false; privateReady.complete(Unit)
        ready.await()
        val loaded = withContext(Dispatchers.IO) { store.privateTasks() }
        val private = (tasks.filter { it.vault } + loaded).distinctBy { it.id }
        val closingJobs = private.mapNotNull { jobs[it.id] }
        private.forEach { it.authorized = false; jobs[it.id]?.cancel() }
        tasks.removeAll { it.vault }
        val remaining = tasks.toList()
        val version = privateVersion
        val opened = vault.opened
        val storeEpoch = store.currentEpoch()
        withContext(Dispatchers.IO) { private.forEach { fetcher.cancel(it.id) } }
        closingJobs.joinAll()
        withContext(Dispatchers.IO) {
            if (store.hasMaster()) store.save(remaining, storeEpoch, version, opened) else vault.saveDownloads("[]", opened)
            private.forEach { fetcher.cancel(it.id); store.destroyKey(it); store.removeForTask(it) }
        }
        (private + loaded).forEach { it.key.fill(0); it.headers = emptyMap() }
        changed()
    }

    suspend fun clearIncomplete() { ready.await(); tasks.filter { it.state != DownloadState.COMPLETE }.toList().forEach { delete(it) } }

    /** Explicit browser exit stops transfers and commits their encrypted resume state. */
    suspend fun stopForExit(clear: Boolean) {
        automaticExports.cancel()
        ready.await()
        if (!clear) tasks.filter { it.capture && it.state != DownloadState.COMPLETE }.toList().forEach { finishInterruptedCapture(it) }
        val active = tasks.filter { it.active }.toList()
        val stopping = active.mapNotNull { jobs[it.id] }
        active.forEach { pause(it) }
        withContext(Dispatchers.IO) { active.forEach { fetcher.cancel(it.id) } }
        stopping.joinAll()
        if (clear) clearIncomplete() else persist()
        changed()
    }

    fun wipe() {
        openings.clear()
        automaticExports.cancel()
        generation++
        privateSession++
        privateLoaded = false; privateReady.complete(Unit)
        val resetReady = CompletableDeferred<Unit>()
        ready = resetReady
        val all = tasks.toList()
        all.forEach { it.authorized = false; jobs[it.id]?.cancel(); it.key.fill(0); it.headers = emptyMap() }
        tasks.clear(); notice = null
        if (!loading && loadError.isEmpty() && vault.opened != null) vault.saveDownloads("[]")
        store.eraseAll()
        scope.launch(Dispatchers.IO) { all.forEach { fetcher.cancel(it.id) } }
        // Lazily create a fresh hardware-protected master for the next download.
        loading = false; loadError = ""; resetReady.complete(Unit)
        changed()
    }

    private suspend fun persist() = persistence.withLock {
        // No download key yet (fresh install, or right after clearing): there is nothing to save.
        if (!store.hasMaster()) return@withLock
        val snapshot = tasks.toList()
        val storeEpoch = store.currentEpoch()
        val version = privateVersion.takeIf { privateLoaded }
        val opened = vault.opened
        withContext(Dispatchers.IO) { store.save(snapshot, storeEpoch, version, opened) }
    }
    private fun changed() { onChanged?.invoke() }
    private fun isUnmetered(): Boolean = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    private suspend fun awaitNetwork(task: DownloadTask) = withContext(Dispatchers.Main.immediate) {
        task.transferLease?.awaitNetwork { waiting ->
            if (waiting && task.state != DownloadState.WAITING_WIFI) { task.state = DownloadState.WAITING_WIFI; task.speed = 0; changed() }
            else if (!waiting && task.state == DownloadState.WAITING_WIFI) { task.state = DownloadState.RUNNING; changed() }
        }
    }
    private fun checkSpace(required: Long) {
        if (StatFs(store.directory.absolutePath).availableBytes < required + 16L * 1024 * 1024) throw DownloadFailure(tr(R.string.ui_not_enough_storage))
    }
    private fun requireRange(response: Fetcher.Response, start: Long, end: Long?, total: Long) {
        val range = response.header("Content-Range")?.let { Regex("bytes (\\d+)-(\\d+)/(\\d+|\\*)").matchEntire(it) }
        if (response.status != 206 || range == null || range.groupValues[1].toLong() != start ||
            (end != null && range.groupValues[2].toLong() != end) || (total > 0 && range.groupValues[3] != total.toString())) throw DownloadFailure(tr(R.string.ui_the_server_does_not_support_resuming))
    }
    companion object {
        private fun mediaName(resource: Resource, height: Int): String {
            val base = resource.title.ifBlank { resource.name.substringBeforeLast('.', resource.name) }
            return base + (if (height > 0) "_${height}p" else "") + ".mp4"
        }
        fun safeName(value: String) = value.replace(Regex("[\\x00-\\x1f\\x7f<>:\"/\\\\|?*]"), "_").trim().trim('.').take(160).ifBlank { "download" }
        fun missingRanges(parts: List<Extent>, total: Long): List<LongRange> {
            require(total >= 0)
            val result = mutableListOf<LongRange>()
            var cursor = 0L
            for (part in parts.sortedBy { it.offset } + Extent("", total, 0)) {
                require(part.offset >= cursor && part.offset + part.length <= total)
                while (cursor < part.offset) { val end = minOf(part.offset, cursor + CryptoFile.EXTENT); result += cursor until end; cursor = end }
                cursor = part.offset + part.length
            }
            return result
        }
    }
}
