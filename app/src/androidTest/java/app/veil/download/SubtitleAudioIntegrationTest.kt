package app.veil.download

import android.content.Intent
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.DocumentsContract
import android.view.accessibility.AccessibilityNodeInfo
import androidx.media3.ui.SubtitleView
import app.veil.ui.SettingsPage
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.browser.*
import app.veil.core.*
import app.veil.subtitle.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.io.File

class SubtitleAudioIntegrationTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var server: FixtureServer
    private lateinit var settings: JSONObject
    private val tree = DocumentsContract.buildTreeDocumentUri("app.veil.test.documents","root")
    private val owned = mutableListOf<DownloadTask>()
    private var before = emptySet<Uri>()
    private var language = ""
    private var createdVault = false
    private val privateCode = "subtitle regression private 123"
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        language = AppLanguage.tag
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java)) as MainActivity
        app = (activity.application as VeilApp).state; server = FixtureServer(instrument.context.assets)
        withContext(Dispatchers.Main) {
            settings = app.prefs.backupSettings(true); app.prefs.autoClear = false; app.prefs.autoExport = false
            app.prefs.noScreenshots = false; app.prefs.downloadWifiOnly = false; app.prefs.downloadMegabytes = 0
            app.nav.clear(); app.closePreview(); app.browser.closeAll(); app.browser.newTab()
        }
        ready { !app.downloads.loading }; before = documents()
    }
    @After fun cleanup() = runBlocking<Unit> {
        if (createdVault && app.vault.opened == null) {
            withContext(Dispatchers.Default) { check(app.vault.unlock(privateCode)) }
            withContext(Dispatchers.Main) { app.downloads.privateOpened() }
            ready { app.downloads.tasks.any { it.vault } || app.downloads.privateError.isNotBlank() }
        }
        withContext(Dispatchers.Main) {
            app.closePreview(); app.nav.clear(); owned.filter { it in app.downloads.tasks }.forEach { app.downloads.delete(it) }
            if (createdVault) { app.lockVault(); app.vault.destroy() }
            app.prefs.restoreSettings(settings); AppLanguage.select(activity,language); app.applyAppearance(); app.browser.closeAll(); activity.finish()
        }
        (documents()-before).forEach { DocumentsContract.deleteDocument(activity.contentResolver,it) }
        ready { activity.isDestroyed }
        server.close()
    }
    private suspend fun ready(check: () -> Boolean) = withTimeout(60000) { while (!withContext(Dispatchers.Main) { check() }) delay(50) }
    private fun documents(): Set<Uri> = activity.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree,"root"),
        arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),null,null,null)!!.use { rows -> buildSet {
            while (rows.moveToNext()) add(DocumentsContract.buildDocumentUriUsingTree(tree,rows.getString(0)))
        } }
    private fun name(uri: Uri): String = activity.contentResolver.query(uri,arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),null,null,null)!!.use { it.moveToFirst(); it.getString(0) }
    private fun resource(path: String,mime: String = "video/mp4",kind: ResourceKind = ResourceKind.VIDEO) = Resource(server.base+"/"+path,mime,-1,kind,
        mapOf("Cookie" to "fixture=source"),server.base+"/page/source","Fixture",false)
    private suspend fun download(resource: Resource): DownloadTask {
        val task = withContext(Dispatchers.Main) { app.downloads.enqueue(resource) }.also { owned += it }
        ready { task.state in listOf(DownloadState.COMPLETE,DownloadState.FAILED) }
        assertEquals(task.error,DownloadState.COMPLETE,task.state); return task
    }
    private fun read(task: DownloadTask,parts: List<Extent>): ByteArray = DecryptedInput(app.downloads.store,task,parts).use { it.readBytes() }
    private fun media(uri: Uri): Pair<List<String>,Long> {
        val extractor = MediaExtractor()
        try {
            activity.contentResolver.openFileDescriptor(uri,"r")!!.use { extractor.setDataSource(it.fileDescriptor) }
            val mimes = (0 until extractor.trackCount).map { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty() }
            val duration = (0 until extractor.trackCount).maxOf { extractor.getTrackFormat(it).getLong(MediaFormat.KEY_DURATION) }
            return mimes to duration
        } finally { extractor.release() }
    }
    private fun label(text: String): AccessibilityNodeInfo? {
        instrument.uiAutomation.clearCache()
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null || !node.isVisibleToUser) return null
            if (node.text?.toString() == text || node.contentDescription?.toString() == text) return node
            return (0 until node.childCount).firstNotNullOfOrNull { find(node.getChild(it)) }
        }
        return find(instrument.uiAutomation.rootInActiveWindow)
    }
    private suspend fun tap(text: String) {
        ready { label(text) != null }
        var item = label(text)
        while (item != null && !item.isClickable) item = item.parent
        assertTrue("Cannot tap $text",item?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
    }
    private fun subtitleText(): String {
        fun find(view: android.view.View): String {
            if (view is SubtitleView) return view.contentDescription?.toString().orEmpty()
            return (view as? android.view.ViewGroup)?.let { group -> (0 until group.childCount).map { find(group.getChildAt(it)) }.joinToString() }.orEmpty()
        }
        return android.view.inspector.WindowInspector.getGlobalWindowViews().joinToString { find(it) }
    }
    @Test fun ccSelectionUsesEncryptedTracksAndKeepsTimeWhenSeeking() = runBlocking<Unit> {
        val task = download(resource("subtitle-audio/aac.mp4"))
        server.add("sub/player.vtt","WEBVTT\n\n00:00.000 --> 00:01.000\nFirst caption\n\n00:01.000 --> 00:02.000\nSecond caption\n".toByteArray())
        val source = resource("sub/player.vtt","text/vtt",ResourceKind.SUBTITLE)
        withContext(Dispatchers.Main) { app.downloads.attachSubtitle(task,SubtitleTrack(source.url,"en","English"),source); app.previewTask = task }
        ready { app.playback.nativePlayer != null }
        withContext(Dispatchers.Main) { app.playback.nativePlayer!!.pause(); app.playback.nativePlayer!!.seekTo(250) }
        tap(tr(R.string.subtitle_title)); tap("English")
        ready { subtitleText().contains("First caption") }
        withContext(Dispatchers.Main) { app.playback.nativePlayer!!.seekTo(1250) }
        ready { subtitleText().contains("Second caption") }
        tap(tr(R.string.subtitle_title)); tap(tr(R.string.subtitle_off))
        ready { !subtitleText().contains("caption") }
    }
    @Test fun audioExportsPreserveFormatsAndHaveNoVideoTrack() = runBlocking<Unit> {
        for ((path,mime,extension) in listOf(Triple("subtitle-audio/aac.mp4","video/mp4","m4a"),
            Triple("ts/index.m3u8","application/vnd.apple.mpegurl","m4a"),
            Triple("separate/master.m3u8","application/vnd.apple.mpegurl","m4a"),
            Triple("dash/index.mpd","application/dash+xml","m4a"),
            Triple("subtitle-audio/opus.webm","video/webm","webm"),Triple("subtitle-audio/vorbis.webm","video/webm","webm"))) {
            val task = download(resource(path,mime))
            val info = withContext(Dispatchers.IO) { AudioExport.inspect(app.downloads.store,task) }
            assertNotNull(path,info); assertEquals(path,extension,info!!.extension)
            val ticket = Exporter(activity,app.downloads.store).reserve(task).apply { audioExport = info }
            try {
                val uri = app.downloads.exports.toFolder(ticket,tree)
                val (mimes,duration) = media(uri)
                assertEquals(path,1,mimes.size); assertTrue(path,mimes.single().startsWith("audio/"))
                assertTrue("$path duration=$duration",duration in 1_500_000..5_000_000)
                assertTrue(name(uri).endsWith(".$extension"))
            } finally { ticket.key.fill(0); ticket.authorized = false }
        }
        val mp3 = download(resource("subtitle-audio/original.mp3","audio/mpeg",ResourceKind.AUDIO))
        val ticket = Exporter(activity,app.downloads.store).reserve(mp3).apply { audioExport = AudioExport.inspect(app.downloads.store,mp3) }
        try {
            assertNotNull(ticket.audioExport)
            val result = app.downloads.exports.toFolder(ticket,tree)
            assertArrayEquals(server.bytes("subtitle-audio/original.mp3"),activity.contentResolver.openInputStream(result)!!.use { it.readBytes() })
        } finally { ticket.key.fill(0); ticket.authorized = false }
        val silent = download(resource("subtitle-audio/silent.mp4"))
        assertNull(withContext(Dispatchers.IO) { AudioExport.inspect(app.downloads.store,silent) })
    }
    @Test fun hlsSubtitlesMergeEncryptPersistAndExportAsSiblingSrt() = runBlocking<Unit> {
        server.add("sub/master.m3u8",("#EXTM3U\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"English\",LANGUAGE=\"en\",URI=\"subs.m3u8\"\n"+
            "#EXT-X-STREAM-INF:BANDWIDTH=300000,RESOLUTION=160x90,SUBTITLES=\"subs\"\n../ts/index.m3u8\n").toByteArray())
        server.add("sub/subs.m3u8","#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2.0,\n0.vtt\n#EXTINF:2.0,\n1.vtt\n#EXT-X-ENDLIST\n".toByteArray())
        for (i in 0..1) server.add("sub/$i.vtt","WEBVTT\nX-TIMESTAMP-MAP=LOCAL:00:00:00.000,MPEGTS:${900000+i*180000}\n\n00:00.250 --> 00:01.500\nCaption $i\n".toByteArray())
        val task = download(resource("sub/master.m3u8","application/vnd.apple.mpegurl"))
        assertFalse(task.subtitleFailed); assertEquals(1,task.subtitles.size)
        val saved = task.subtitles.single(); assertEquals("en",saved.language)
        val clear = withContext(Dispatchers.IO) { read(task,saved.parts) }
        try { assertEquals(listOf(250000L,2250000L),SubtitleText.parse(SubtitleText.decode(clear)).map { it.startUs }) }
        finally { clear.fill(0) }
        val reopened = withContext(Dispatchers.IO) { app.downloads.store.initialize().first { it.id == task.id } }
        assertEquals(saved,reopened.subtitles.single()); reopened.key.fill(0)
        val uri = app.downloads.exports.toFolder(Exporter(activity,app.downloads.store).reserve(task),tree)
        val sibling = (documents()-before).first { name(it) == name(uri).substringBeforeLast('.')+".srt" }
        val srt = activity.contentResolver.openInputStream(sibling)!!.bufferedReader().use { it.readText() }
        assertTrue(srt.contains("00:00:02,250 --> 00:00:03,500")); assertTrue(srt.contains("Caption 1"))
    }
    @Test fun standaloneAssNormalizesAndManualBindingKeepsTheSourceTiming() = runBlocking<Unit> {
        val source = "[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\nDialogue: 0,0:00:00.25,0:00:01.50,Default,,0,0,0,,{\\b1}Bound\\NCaption\n"
        server.add("sub/manual.ass",source.toByteArray())
        val subtitle = download(resource("sub/manual.ass","text/x-ass",ResourceKind.SUBTITLE))
        assertTrue(subtitle.name.endsWith(".vtt")); assertTrue(String(read(subtitle,subtitle.parts)).startsWith("WEBVTT"))
        val video = download(resource("subtitle-audio/aac.mp4"))
        val track = SubtitleTrack(server.base+"/sub/manual.ass","en","Manual","text/x-ass")
        withContext(Dispatchers.Main) { app.downloads.attachSubtitle(video,track,resource("sub/manual.ass","text/x-ass",ResourceKind.SUBTITLE)) }
        assertEquals("Bound\nCaption",SubtitleText.parse(String(read(video,video.subtitles.single().parts))).single().text)
        val config = androidx.media3.datasource.DataSpec.Builder().setUri("veil://${video.id}/sub/${track.id}.vtt").build()
        val data = EncryptedSource(app.downloads.store,video)
        try {
            val length = data.open(config).toInt(); val bytes = ByteArray(length); assertEquals(length,data.read(bytes,0,length))
            assertTrue(String(bytes).contains("Bound")); bytes.fill(0)
        } finally { data.close() }
    }
    @Test fun dashTextAdaptationsAndTtmlKeepLanguageAndTiming() = runBlocking<Unit> {
        val mpd = String(server.bytes("dash/index.mpd")).replace("</Period>","""
            <AdaptationSet contentType="text" mimeType="text/vtt" lang="en">
              <Representation id="sub-vtt" bandwidth="100"><BaseURL>captions.vtt</BaseURL></Representation>
            </AdaptationSet>
            <AdaptationSet contentType="text" mimeType="application/ttml+xml" lang="ja">
              <Representation id="sub-ttml" bandwidth="100"><BaseURL>captions.ttml</BaseURL></Representation>
            </AdaptationSet></Period>
        """.trimIndent())
        server.add("dash/subtitled.mpd",mpd.toByteArray())
        server.add("dash/captions.vtt","WEBVTT\n\n00:00.500 --> 00:02.500\nDASH caption\n".toByteArray())
        server.add("dash/captions.ttml","""<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="00:00:00.750" end="00:00:02.750">日本語</p></div></body></tt>""".toByteArray())
        val task = download(resource("dash/subtitled.mpd","application/dash+xml"))
        assertFalse(task.subtitleFailed); assertEquals(setOf("en","ja"),task.subtitles.map { it.language }.toSet())
        val cues = task.subtitles.associate { it.language to SubtitleText.parse(String(read(task,it.parts))) }
        assertEquals(500000L,cues.getValue("en").single().startUs)
        assertEquals("日本語",cues.getValue("ja").single().text); assertEquals(750000L,cues.getValue("ja").single().startUs)
        val fragmented = server.bytes("subtitle-audio/fragmented.mp4")
        assertEquals("Fragmented caption",SubtitleSamples.fragmented(fragmented,0,2000000,0).single().text)
    }
    @Test fun subtitleControlsTranslateAndRetainSettingsAndSessions() = runBlocking<Unit> {
        val task = download(resource("subtitle-audio/aac.mp4"))
        val ordinary = withContext(Dispatchers.Main) { app.browser.newTab() }
        val private = withContext(Dispatchers.Main) { app.browser.newTab(vault = true) }
        for ((index,tag) in listOf("en","zh-Hans","zh-Hant","ja","ru","ko").withIndex()) {
            withContext(Dispatchers.Main) {
                AppLanguage.select(activity,tag); app.prefs.theme = if (index%2 == 0) 1 else 2
                app.prefs.interfaceStyle = if (index in 2..3) 1 else 0; app.prefs.eink = index >= 4
                app.prefs.subtitleSize = 20; app.prefs.subtitleBackground = 2; app.previewTask = task
            }
            ready { app.playback.nativePlayer != null }
            tap(tr(R.string.subtitle_title)); ready { label(tr(R.string.subtitle_font_size)) != null }
            assertEquals(20,Prefs(activity).subtitleSize); assertEquals(2,Prefs(activity).subtitleBackground)
            assertSame(ordinary.session,app.browser.tabs.first { it.id == ordinary.id }.session)
            assertSame(private.session,app.browser.tabs.first { it.id == private.id }.session)
            withContext(Dispatchers.Main) { app.closePreview() }
            ready { app.playback.nativePlayer == null }
        }
        withContext(Dispatchers.Main) { AppLanguage.select(activity,"zh-Hans") }
    }
    @Test fun privateSubtitlesAreNotInTheOrdinaryIndexAndRevokeOnLock() = runBlocking<Unit> {
        assertFalse("Use a dedicated emulator without a configured private space",app.vault.exists())
        withContext(Dispatchers.Default) { check(app.vault.setCode("",privateCode)); createdVault = true; check(app.vault.unlock(privateCode)) }
        withContext(Dispatchers.Main) { app.downloads.privateOpened() }
        server.add("sub/private.vtt","WEBVTT\n\n00:00.000 --> 00:01.000\nPrivate caption\n".toByteArray())
        val source = SubtitleTrack(server.base+"/sub/private.vtt","en","Private")
        val task = download(resource("subtitle-audio/aac.mp4").copy(vault = true,subtitles = listOf(source)))
        assertEquals(1,task.subtitles.size)
        assertTrue(app.downloads.store.initialize().none { it.id == task.id })
        withContext(Dispatchers.Main) { app.previewTask = task; app.lockVault() }
        assertNull(app.previewTask); assertFalse(task.authorized)
        val data = EncryptedSource(app.downloads.store,task)
        try { assertThrows(IllegalStateException::class.java) { data.open(androidx.media3.datasource.DataSpec.Builder().setUri("veil://${task.id}/sub/${source.id}.vtt").build()) } }
        finally { data.close() }
        withContext(Dispatchers.Default) { check(app.vault.unlock(privateCode)) }
        withContext(Dispatchers.Main) { app.downloads.privateOpened() }
        ready { app.downloads.tasks.any { it.id == task.id } }
        val restored = app.downloads.tasks.first { it.id == task.id }
        assertEquals("Private caption",SubtitleText.parse(String(read(restored,restored.subtitles.single().parts))).single().text)
        owned.remove(task); owned += restored
    }
}
