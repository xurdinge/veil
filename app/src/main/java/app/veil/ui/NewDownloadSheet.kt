package app.veil.ui

import app.veil.R
import app.veil.AppState
import app.veil.core.tr
import app.veil.download.DownloadState
import app.veil.download.ResourcePreview
import app.veil.browser.ResourceKind
import app.veil.download.links.*
import app.veil.download.bt.TorrentEngine
import app.veil.ui.theme.*
import app.veil.ui.theme.VeilButton as Button
import app.veil.ui.theme.VeilTextButton as TextButton
import app.veil.ui.theme.VeilProgress as CircularProgressIndicator
import app.veil.ui.theme.VeilCheckbox as Checkbox
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
internal fun NewDownloadSheet(app:AppState,onClose:()->Unit) {
    val private=app.downloadsPrivate
    val scope=rememberCoroutineScope()
    val context=LocalContext.current
    val resolver=remember(app.downloads){ShareResolver(app.downloads.fetcher)}
    val owner=remember{"link:${java.util.UUID.randomUUID()}"}
    val sourceTab=app.browser.tabs.firstOrNull{it.id==app.downloadSourceTabId&&it.vault==private}
    var input by remember{mutableStateOf(if(sourceTab!=null)app.downloadSourceInput else "")}
    var name by remember{mutableStateOf("")}
    var result by remember{mutableStateOf<LinkResult?>(null)}
    var selected by remember{mutableStateOf(setOf<Int>())}
    var error by remember{mutableStateOf<LinkError?>(null)}
    var busy by remember{mutableStateOf(false)}
    var job by remember{mutableStateOf<Job?>(null)}
    DisposableEffect(owner){onDispose{app.downloads.scope.launch(Dispatchers.IO){app.downloads.fetcher.cancel(owner)}}}
    fun reset(value:String){job?.cancel();input=value.take(32768);result=null;selected=emptySet();error=null;busy=false}
    fun failure(e:Exception){error=(e as? LinkFailure)?.reason?:LinkError.NETWORK}
    suspend fun enqueue(items:List<LinkMedia>){
        // Screen disposal cancels parsing; accepted downloads belong to the manager's scope.
        val opened=app.vault.opened
        if(private&&opened==null)throw CancellationException()
        for(item in items){
            if(private&&app.vault.opened!==opened)throw CancellationException()
            val existing=app.downloads.find(item.resource)
            if(existing?.state==DownloadState.FAILED)app.downloads.resume(existing)
            else app.downloads.enqueue(item.resource,filename=if(items.size==1&&name.isNotBlank())name else item.filename)
        }
        requestDownloadNotifications(app)
    }
    fun run(parse:Boolean){
        if(busy)return
        error=null;busy=true
        job=scope.launch{
            try{
                val address=DownloadLink.extract(input)
                if(address.startsWith("magnet:",true)||java.net.URI(address).path.orEmpty().endsWith(".torrent",true)){
                    val resolved=TorrentEngine.inspect(app.downloads.fetcher,owner,address,private)
                    result=resolved;selected=resolved.items.indices.toSet()
                }else if(parse||DownloadLink.platform(address)!=null){
                    val source=app.browser.tabs.firstOrNull{it.id==app.downloadSourceTabId&&it.vault==private}
                        ?.takeIf{input==app.downloadSourceInput&&DownloadLink.platform(it.url)==DownloadLink.platform(address)}
                    val resolved=withTimeout(60000){
                        if(DownloadLink.platform(address)!=null)resolver.resolve(owner,input,private,source?.session,source?.url)
                        else {
                            val media=resolver.direct(owner,input,private)
                            if(media.resource.mime=="application/x-bittorrent")TorrentEngine.inspect(app.downloads.fetcher,owner,media.resource.url,private)
                            else LinkResult(address,media.resource.title,listOf(media))
                        }
                    }
                    result=resolved
                    selected=if(resolved.items.all{it.resource.kind==ResourceKind.IMAGE})resolved.items.indices.toSet() else setOf(0)
                }else{
                    val media=withTimeout(45000){resolver.direct(owner,input,private)}
                    if(media.resource.mime=="application/x-bittorrent"){
                        val resolved=TorrentEngine.inspect(app.downloads.fetcher,owner,media.resource.url,private)
                        result=resolved;selected=resolved.items.indices.toSet()
                    }else {enqueue(listOf(media));onClose()}
                }
            }catch(_:TimeoutCancellationException){error=LinkError.NETWORK}
            catch(e:CancellationException){throw e}
            catch(e:Exception){failure(e)}
            finally{busy=false;withContext(NonCancellable+Dispatchers.IO){app.downloads.fetcher.cancel(owner)}}
        }
    }
    val torrentFile=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        app.pickingFiles=false
        if(uri!=null){busy=true;error=null;job=scope.launch{
            try{
                val bytes=withContext(Dispatchers.IO){context.contentResolver.openInputStream(uri)?.use{stream->
                    val data=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
                    while(true){val n=stream.read(buffer);if(n<0)break;if(data.size()+n>4*1024*1024)throw LinkFailure(LinkError.TOO_LARGE);data.write(buffer,0,n)}
                    data.toByteArray()
                }}?:throw LinkFailure(LinkError.INVALID)
                val resolved=TorrentEngine.inspect(app.downloads.fetcher,owner,"veil-torrent:${java.util.UUID.randomUUID()}",private,bytes)
                input=resolved.title;result=resolved;selected=resolved.items.indices.toSet()
            }catch(e:CancellationException){throw e}catch(e:Exception){failure(e)}finally{busy=false}
        }}
    }
    VeilSheet({job?.cancel();onClose()}){
        Column(Modifier.fillMaxWidth().weight(1f,fill=false).imePadding()){
            Column(Modifier.fillMaxWidth().weight(1f,fill=false).verticalScroll(rememberScrollState())){
            Row(Modifier.fillMaxWidth().heightIn(min=D.bar).padding(horizontal=D.s4),verticalAlignment=Alignment.CenterVertically){
                Text(tr(R.string.download_new),style=T.title,color=C.c.text,modifier=Modifier.weight(1f))
                if(busy)CircularProgressIndicator(Modifier.size(D.icon),color=C.c.accent)
                else IconBtn(Icons.Rounded.FolderOpen,tr(R.string.download_torrent_file),onClick={
                    app.pickingFiles=true
                    try{torrentFile.launch(arrayOf("application/x-bittorrent","application/octet-stream"))}catch(_:Exception){app.pickingFiles=false;error=LinkError.INVALID}
                })
            }
            Column(Modifier.padding(horizontal=D.s4),verticalArrangement=Arrangement.spacedBy(D.s3)){
                Text(tr(R.string.download_link),style=T.caption,color=C.c.textDim)
                FieldBox{PrivateField(input,{if(!busy)reset(it)},Modifier.fillMaxWidth(),hint=tr(R.string.download_link_hint),kind=FieldKind.Url,
                    autoFocus=true,onAction={run(DownloadLink.platform(runCatching{DownloadLink.extract(input)}.getOrDefault(""))!=null)})}
                Text(tr(R.string.download_filename),style=T.caption,color=C.c.textDim)
                FieldBox{PrivateField(name,{name=it.take(160)},Modifier.fillMaxWidth(),hint=tr(R.string.download_filename_hint))}
            }
            error?.let { reason->
                Text(tr(when(reason){
                    LinkError.INVALID->R.string.download_link_invalid
                    LinkError.UNSUPPORTED->R.string.download_parse_unsupported
                    LinkError.LOGIN->R.string.download_parse_login
                    LinkError.NO_MEDIA->R.string.download_parse_empty
                    LinkError.NETWORK->R.string.download_parse_failed
                    LinkError.TOO_LARGE->R.string.ui_resource_is_too_large
                }),style=T.caption,color=C.c.danger,modifier=Modifier.padding(D.s4))
                val address=runCatching{DownloadLink.extract(input)}.getOrNull()
                if(address?.startsWith("http",true)==true)TextButton(onClick={
                    val tab=app.browser.newTab(address,vault=private)
                    app.downloadSourceInput=input;app.downloadSourceTabId=tab.id
                    app.downloadsOpen=false;onClose()
                },modifier=Modifier.padding(horizontal=D.s4)){Text(tr(R.string.download_open_page))}
            }
            result?.let{resolved->
                Spacer(Modifier.height(D.s3));Hairline()
                if(resolved.items.size>1){
                    val checked=selected.size==resolved.items.size
                    TextButton(enabled=!busy,modifier=Modifier.padding(horizontal=D.s4).heightIn(min=D.touch),
                        onClick={selected=if(checked)emptySet() else resolved.items.indices.toSet()}){
                        Text(tr(if(checked)R.string.download_deselect_all else R.string.download_select_all),style=T.bodyStrong)
                    }
                }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max=320.dp)){
                itemsIndexed(resolved.items,key={_,item->item.resource.url}){index,item->
                    ListRow(item.resource.title.ifBlank{item.filename},caption=item.quality.ifBlank{item.filename},
                        leading={Checkbox(index in selected,{selected=if(index in selected)selected-index else selected+index})},
                        trailing=if(TorrentEngine.matches(item.resource))null else ({IconBtn(if(item.resource.kind==ResourceKind.IMAGE)resourceIcon(ResourceKind.IMAGE) else Icons.Rounded.PlayArrow,tr(R.string.download_preview),onClick={onClose();app.previewResource=ResourcePreview(item.resource)})}),
                        onClick={selected=if(index in selected)selected-index else selected+index})
                }
                }
            }
            }
            Row(Modifier.fillMaxWidth().padding(D.s4),horizontalArrangement=Arrangement.spacedBy(D.s3)){
                TextButton(enabled=input.isNotBlank()&&!busy,onClick={run(true)},modifier=Modifier.weight(1f).heightIn(min=D.touch)){
                    Text(tr(R.string.download_parse),style=T.bodyStrong)
                }
                Button(enabled=input.isNotBlank()&&!busy&&(result==null||selected.isNotEmpty()),modifier=Modifier.weight(1f).heightIn(min=D.touch),
                    shape=RoundedCornerShape(S.card),onClick={
                        val resolved=result
                        if(resolved==null)run(false)
                        else {busy=true;job=scope.launch{
                            try{enqueue(resolved.items.filterIndexed{i,_->i in selected});onClose()}
                            catch(e:CancellationException){throw e}
                            catch(e:Exception){failure(e)}finally{busy=false}
                        }}
                    }){Text(tr(R.string.ui_download_action),style=T.bodyStrong)}
            }
        }
    }
}
