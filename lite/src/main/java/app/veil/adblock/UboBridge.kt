package app.veil.adblock

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import android.content.Context
import android.net.Uri
import app.veil.core.Prefs
import app.veil.core.LoginSites
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray

object UboBridge {
    class Failure(val code: String) : Exception(code)
    private val changes = MutableSharedFlow<JSONObject>(extraBufferCapacity = 32)
    val events = changes.asSharedFlow()
    var connected by mutableStateOf(false)
        private set
    private val scope = CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var flush: Job? = null
    private var selectionId = 0L
    private val tickets = mutableMapOf<String,Long>()
    var listOverrides by mutableStateOf<Map<String,Boolean>>(emptyMap())
        private set
    var selectionSnapshot by mutableStateOf<JSONObject?>(null)
        private set
    var selectionError by mutableStateOf<Exception?>(null)
        private set
    var compiling by mutableStateOf(false)
        private set

    /** Accepted taps survive leaving settings; newer intent is never overwritten by an old reply. */
    fun selectLists(edits: Map<String,Boolean>) {
        val ticket = ++selectionId
        edits.keys.forEach { tickets[it] = ticket }
        listOverrides = listOverrides+edits; selectionError = null
        if (flush?.isActive == true) return
        flush = scope.launch {
            while (listOverrides.isNotEmpty()) {
                delay(180)
                val batch = listOverrides
                val version = selectionId
                try { selectionSnapshot = command("select",JSONObject().put("changes",JSONObject(batch))) }
                catch (e: Exception) { selectionError = e }
                finally {
                    val completed = batch.keys.filter { (tickets[it] ?: 0L) <= version }.toSet()
                    completed.forEach(tickets::remove)
                    listOverrides = listOverrides-completed
                }
            }
        }
    }

    private data class ListInfo(val key:String,val title:String,val group:String,val local:String?,val remote:String?,val custom:Boolean = false)
    private val gate = Mutex()
    private val lists = linkedMapOf<String,ListInfo>()
    private val counts = mutableMapOf<String,Int>()
    private val defaults = linkedSetOf<String>()
    private val selected = linkedSetOf<String>()
    private val blocked = AtomicLong()
    private lateinit var context: Context
    private lateinit var folder: File
    private lateinit var config: JSONObject
    private var progress = FilterUpdate()
    private var lastUpdate = 0L
    private var lastAttempt = 0L
    private val storage get() = context.getSharedPreferences("filters",Context.MODE_PRIVATE)
    private val auto get() = config.getJSONObject("userSettings").optBoolean("autoUpdate",true)
    private val hours get() = config.getJSONObject("userSettings").optInt("veilUpdateHours",24).coerceIn(1,168)
    private var user = ""
    private var revision = ""
    @Volatile private var index = FilterIndex()
    @Volatile private var trust = emptySet<String>()
    @Volatile var enabled = false
    val ready = CompletableDeferred<Unit>()
    fun init(ctx: Context,prefs: Prefs) {
        context = ctx.applicationContext
        enabled = prefs.adblock
        folder = File(ctx.noBackupFilesDir,"filters")
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    folder.mkdirs()
                    val obj = JSONObject(ctx.assets.open("extensions/ublock/assets/assets.json").bufferedReader().use { it.readText() })
                    for (key in obj.keys()) {
                        val info = obj.getJSONObject(key)
                        if (info.optString("content") != "filters") continue
                        val links = info.optJSONArray("contentURL")?.strings() ?: listOf(info.optString("contentURL"))
                        val remote = links.firstOrNull { it.startsWith("https://") }
                        val local = links.firstOrNull { it.startsWith("assets/") }
                        if (remote == null && local == null) continue
                        lists[key] = ListInfo(key,info.optString("title",key),info.optString("group","unknown"),local,remote)
                        if (!info.optBoolean("off") && local != null) defaults.add(key)
                    }
                    lists["user-filters"] = ListInfo("user-filters","","user",null,null)
                    defaults += "user-filters"
                    blocked.set(storage.getLong("blocked",0))
                    lastUpdate = storage.getLong("last",0)
                    lastAttempt = storage.getLong("attempt",System.currentTimeMillis())
                    if (!storage.contains("attempt")) storage.edit().putLong("attempt",lastAttempt).apply()
                    config = runCatching { JSONObject(storage.getString("config",null)!!).also(UboConfig::validate) }.getOrElse {
                        JSONObject().put("v",1).put("userSettings",JSONObject()).put("hiddenSettings",JSONObject())
                            .put("selectedFilterLists",JSONArray(defaults)).put("importedLists",JSONArray()).put("userFilters","")
                            .put("whitelist",JSONArray()).put("permanentRules",JSONArray())
                    }
                    applyConfig()
                    compile()
                }
                connected = true
                ready.complete(Unit)
                while (true) {
                    if (enabled && auto && System.currentTimeMillis()-lastAttempt >= hours*3600000L) runCatching { command("update") }
                    delay(60000)
                }
            } catch (e: Exception) { ready.completeExceptionally(e); selectionError = e }
        }
    }
    fun trustedSite(host:String) = trust.firstOrNull { it == host || host.endsWith(".$it") }
    fun trusted(host:String) = trustedSite(host) != null
    fun block(url:String,page:String,type:String,count:Boolean = true):Boolean {
        if (!enabled || trusted(Uri.parse(page).host.orEmpty()) || !index.blocks(url,page,type)) return false
        if (count) {
            val n = blocked.incrementAndGet()
            if (n % 10 == 1L) scope.launch {
                delay(1000)
                storage.edit().putLong("blocked",blocked.get()).apply()
            }
        }
        return true
    }
    fun cosmetic(page:String,host:String,tokens:List<String>? = null) =
        if (!enabled || trusted(Uri.parse(page).host.orEmpty())) "" else index.css(host,tokens)
    private fun JSONArray.strings() = (0 until length()).map { getString(it) }
    private fun digest(value:String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun file(key:String) = File(folder,digest(key))
    private fun addList(url:String) {
        lists[url] = ListInfo(url,url,"custom",null,url,true)
    }
    private fun applyConfig() {
        lists.entries.removeAll { it.value.custom }
        config.getJSONArray("importedLists").strings().forEach(::addList)
        selected.clear()
        selected.addAll(config.getJSONArray("selectedFilterLists").strings().filter { it in lists })
        trust = config.getJSONArray("whitelist").strings().toSet()
        user = config.getString("userFilters")
    }
    private fun persist() {
        config.put("selectedFilterLists",JSONArray(selected)).put("userFilters",user)
            .put("whitelist",JSONArray(trust)).put("importedLists",JSONArray(lists.values.filter { it.custom }.map { it.key }))
        UboConfig.validate(config)
        storage.edit().putString("config",config.toString()).putLong("last",lastUpdate).putLong("attempt",lastAttempt).apply()
    }
    private fun compile() {
        val next = FilterIndex()
        for (key in selected) {
            val info = lists[key] ?: continue
            val disk = file(key)
            val input = when {
                key == "user-filters" -> user.byteInputStream()
                disk.isFile -> disk.inputStream()
                info.local != null -> context.assets.open("extensions/ublock/"+info.local)
                else -> continue
            }
            counts[key] = input.bufferedReader().useLines(next::compile)
        }
        revision = digest(user)
        index = next
    }
    private fun fetch(list: ListInfo) {
        val url = list.remote ?: throw Failure("url")
        if (!url.startsWith("https://")) throw Failure("url")
        val connection = URL(url).openConnection() as HttpURLConnection
        val dst = file(list.key)
        val tmp = File(folder,dst.name+".tmp")
        try {
            connection.connectTimeout = 10000; connection.readTimeout = 20000; connection.useCaches = false
            require(connection.responseCode == 200 && connection.url.protocol == "https")
            connection.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val bytes = ByteArray(16384)
                    var total = 0
                    while (true) {
                        val n = input.read(bytes)
                        if (n < 0) break
                        total += n
                        require(total <= 24000000)
                        out.write(bytes,0,n)
                    }
                    require(total > 0)
                }
            }
            require(tmp.bufferedReader().use { it.readLine()?.trim()?.startsWith("<") == false })
            check(tmp.renameTo(dst))
        } finally { tmp.delete(); connection.disconnect() }
    }
    private fun progressJson() = JSONObject().put("event","progress").put("updating",progress.updating).put("done",progress.done).put("total",progress.total).put("failed",progress.failed)
    private fun snapshot():JSONObject {
        val entries = JSONArray()
        for ((key,list) in lists) {
            entries.put(JSONObject().put("key",key).put("title",list.title).put("group",list.group).put("custom",list.custom)
                .put("count",counts[key] ?: -1).put("updated",file(key).lastModified()).put("enabled",key in selected))
        }
        val elements = JSONArray()
        user.lines().forEachIndexed { i,rule -> if ("##" in rule && !rule.startsWith("!")) elements.put(JSONObject().put("line",i).put("rule",rule)) }
        return JSONObject().put("lists",entries).put("defaults",JSONArray(defaults)).put("whitelist",JSONArray(trust)).put("whitelistDefault",JSONArray())
            .put("blocked",blocked.get()).put("lastUpdate",lastUpdate).put("autoUpdate",auto).put("interval",hours).put("intervalLocked",false)
            .put("progress",progressJson()).put("user",JSONObject().put("enabled","user-filters" in selected).put("content",user).put("revision",revision).put("elements",elements))
    }
    private fun update(listsToFetch:List<ListInfo>) {
        lastAttempt = System.currentTimeMillis()
        var failed = 0
        progress = FilterUpdate(true,0,listsToFetch.size)
        changes.tryEmit(progressJson())
        for ((i,info) in listsToFetch.withIndex()) {
            try { fetch(info); lastUpdate = System.currentTimeMillis() } catch (_: Exception) { failed++ }
            progress = FilterUpdate(i+1 < listsToFetch.size,i+1,listsToFetch.size,failed)
            changes.tryEmit(progressJson())
        }
        if (listsToFetch.isEmpty()) progress = FilterUpdate()
    }
    suspend fun command(name: String,arguments:JSONObject = JSONObject()):JSONObject {
        ready.await()
        return withContext(Dispatchers.IO) {
            gate.withLock {
                var rebuild = false
                val a = arguments
                when (name) {
                    "snapshot","stats" -> return@withLock snapshot()
                    "backupConfig" -> return@withLock JSONObject(config.toString())
                    "restoreConfig" -> {
                        val incoming = JSONObject(a.getJSONObject("config").toString())
                        UboConfig.validate(incoming)
                        if (a.optBoolean("merge")) {
                            for (k in listOf("selectedFilterLists","whitelist","importedLists","permanentRules"))
                                incoming.put(k,JSONArray((config.getJSONArray(k).strings()+incoming.getJSONArray(k).strings()).distinct()))
                            incoming.put("userFilters",(user.lines()+incoming.getString("userFilters").lines()).distinct().joinToString("\n"))
                        }
                        UboConfig.validate(incoming)
                        config = incoming
                        applyConfig(); rebuild = true
                    }
                    "trust" -> {
                        val text = a.getString("site")
                        val site = Uri.parse(if ("://" in text) text else "https://$text").host?.lowercase() ?: throw Failure("site")
                        if (LoginSites.normalize(site) == null) throw Failure("site")
                        trust = if (a.optBoolean("remove")) trust-site else trust+site
                    }
                    "automatic" -> config.getJSONObject("userSettings").put("autoUpdate",a.getBoolean("enabled"))
                    "interval" -> config.getJSONObject("userSettings").put("veilUpdateHours",a.getInt("hours"))
                    "select" -> {
                        val edits = a.getJSONObject("changes")
                        val missing = mutableListOf<ListInfo>()
                        for (key in edits.keys()) {
                            val list = lists[key] ?: continue
                            if (edits.getBoolean(key)) {
                                if (list.remote != null && list.local == null && !file(key).isFile) missing.add(list)
                            }
                        }
                        for (list in missing) fetch(list)
                        for (key in edits.keys()) if (key in lists) {
                            if (edits.getBoolean(key)) selected += key else selected -= key
                        }
                        rebuild = true
                    }
                    "removeList" -> {
                        val key = a.getString("key")
                        require(lists[key]?.custom == true)
                        file(key).delete(); lists.remove(key); selected -= key; rebuild = true
                    }
                    "importList" -> {
                        val url = a.getString("url").trim()
                        val uri = Uri.parse(url)
                        if (uri.scheme != "https" || uri.host == null || uri.userInfo != null || uri.fragment != null || url.length > 8192) throw Failure("url")
                        fetch(ListInfo(url,url,"custom",null,url,true))
                        addList(url); selected += url; rebuild = true
                    }
                    "saveRules","removeElement" -> {
                        if (a.getString("expected") != revision) throw Failure("conflict")
                        if (name == "removeElement") {
                            val line = a.getInt("line")
                            val lines = user.lines().toMutableList()
                            if (lines.getOrNull(line) != a.getString("rule")) throw Failure("conflict")
                            lines.removeAt(line)
                            user = lines.joinToString("\n")
                        } else {
                            val content = a.getString("content")
                            if (content.toByteArray().size > 1024*1024) throw Failure("size")
                            val validation = JSONArray()
                            val checker = FilterIndex()
                            content.lines().forEachIndexed { i,line -> if (!checker.add(line.trim())) validation.put(i+1) }
                            if (validation.length() > 0) return@withLock JSONObject().put("validation",validation)
                            user = content; selected += "user-filters"
                        }
                        rebuild = true
                    }
                    "update" -> { update(selected.mapNotNull { lists[it] }.filter { it.remote != null }); rebuild = true }
                    else -> throw Failure("command")
                }
                if (rebuild) {
                    compiling = true
                    try { compile() } finally { compiling = false }
                }
                persist()
                changes.tryEmit(JSONObject().put("event","changed"))
                snapshot()
            }
        }
    }
}
