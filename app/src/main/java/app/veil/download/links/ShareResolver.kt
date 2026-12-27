package app.veil.download.links

import app.veil.browser.Resource
import app.veil.browser.ResourceKind
import app.veil.download.Fetcher
import app.veil.download.DownloadFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

/** Talks only to the requested site and that site's media/API endpoints. No remote parser. */
class ShareResolver(private val fetcher:Fetcher) {
    companion object {
        const val DESKTOP_UA="Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36"
        const val MOBILE_UA="Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"
        private const val LIMIT=8*1024*1024
    }
    suspend fun direct(owner:String,text:String,private:Boolean):LinkMedia=withContext(Dispatchers.IO) {
        val address=DownloadLink.extract(text)
        if(!address.startsWith("http",true))throw LinkFailure(LinkError.UNSUPPORTED)
        val response=fetcher.get(owner,address,emptyMap(),0,0)
        try {
            val mime=response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()?:"application/octet-stream"
            val size=response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                ?:response.header("Content-Length")?.toLongOrNull()?.takeIf{response.status==200}?:-1
            val disposition=response.header("Content-Disposition").orEmpty()
            if(mime in listOf("text/html","application/xhtml+xml")&&!disposition.contains("attachment",true))throw LinkFailure(LinkError.NO_MEDIA)
            val rawName=app.veil.browser.Downloads.fileName(response.response)
            val manifest=mime.contains("mpegurl")||mime.contains("dash+xml")
            val name=if(manifest)rawName.substringBeforeLast('.',rawName)+".mp4" else rawName
            val kind=when {
                mime.startsWith("image/")->ResourceKind.IMAGE
                mime.startsWith("video/")||mime.contains("mpegurl")||mime.contains("dash+xml")->ResourceKind.VIDEO
                mime.startsWith("audio/")->ResourceKind.AUDIO
                else->ResourceKind.OTHER
            }
            LinkMedia(Resource(response.response.uri,mime,size,kind,emptyMap(),address,name,private),name)
        } finally {fetcher.release(owner,response)}
    }
    suspend fun resolve(owner:String,text:String,private:Boolean,session:org.mozilla.geckoview.GeckoSession?=null,sessionPage:String?=null):LinkResult=withContext(Dispatchers.IO) {
        val input=DownloadLink.extract(text)
        val platform=DownloadLink.platform(input)?:throw LinkFailure(LinkError.UNSUPPORTED)
        if(platform==SharePlatform.DOUYIN&&session!=null&&sessionPage!=null){
            return@withContext douyinResult(owner,sessionPage,SharePage.douyin(sessionPage,private,session))
        }
        try {
            val headers=mapOf("User-Agent" to if(platform in listOf(SharePlatform.DOUYIN,SharePlatform.XIAOHONGSHU))MOBILE_UA else DESKTOP_UA)
            val document=try{page(owner,input,headers)}catch(e:DownloadFailure){
                if(platform!=SharePlatform.DOUYIN)throw e
                return@withContext douyinResult(owner,input,SharePage.douyin(input,private))
            }
            if(DownloadLink.platform(document.first)!=platform)throw LinkFailure(LinkError.UNSUPPORTED)
            val canonical=document.first
            val roots=ShareMedia.documents(document.second)
            val items=when(platform){
                SharePlatform.DOUYIN->{
                    var media=roots.flatMap{ShareMedia.douyin(it,canonical,private)}
                    if(media.isEmpty()){
                        val id=ShareMedia.douyinId(canonical)
                        if(id!=null){
                            val mobile=page(owner,"https://www.iesdouyin.com/share/video/$id/",mapOf("User-Agent" to MOBILE_UA))
                            media=ShareMedia.documents(mobile.second).flatMap{ShareMedia.douyin(it,canonical,private)}
                            if(media.isEmpty())media=webRenditions(owner,canonical,private)
                        }
                    }
                    if(media.isEmpty())media=SharePage.douyin(canonical,private)
                    media
                }
                SharePlatform.BILIBILI->bilibili(owner,canonical,roots,private)
                SharePlatform.XIAOHONGSHU->roots.flatMap{ShareMedia.xiaohongshu(it,canonical,private)}
                SharePlatform.DOUBAO->roots.flatMap{ShareMedia.doubao(it,canonical,private)}.ifEmpty{
                    // A streamed share can first contain only a lazy-message
                    // placeholder. Read once more; never return its display thumbnail.
                    val retry=page(owner,canonical,headers)
                    if(DownloadLink.platform(retry.first)!=platform)throw LinkFailure(LinkError.UNSUPPORTED)
                    ShareMedia.documents(retry.second).flatMap{ShareMedia.doubao(it,canonical,private)}
                }
            }.distinctBy{it.resource.url}
            if(items.isEmpty()){
                val gated=Regex("captcha|verify-center|verify_wrap|passport-login",RegexOption.IGNORE_CASE).containsMatchIn(document.second)
                throw LinkFailure(if(gated)LinkError.LOGIN else LinkError.NO_MEDIA)
            }
            if(platform==SharePlatform.DOUYIN)return@withContext douyinResult(owner,canonical,items)
            if(platform==SharePlatform.XIAOHONGSHU)verifyOriginals(owner,items)
            LinkResult(canonical,items.first().resource.title,items)
        } catch(e:CancellationException){throw e}
        catch(e:LinkFailure){throw e}
        catch(e:DownloadFailure){throw LinkFailure(if(e.status==401||e.status==403)LinkError.LOGIN else LinkError.NETWORK)}
        catch(_:Exception){throw LinkFailure(LinkError.NETWORK)}
    }
    private suspend fun webRenditions(owner:String,page:String,private:Boolean):List<LinkMedia> {
        val id=ShareMedia.douyinId(page)?:return emptyList()
        val headers=mapOf("User-Agent" to DESKTOP_UA,"Referer" to "https://www.douyin.com/video/$id")
        return try {
            withTimeoutOrNull(3000) {
                val json=JSONObject(fetcher.text(owner,"https://www.douyin.com/aweme/v1/web/aweme/detail/?aweme_id=$id",headers))
                ShareMedia.douyin(json,page,private)
            }.orEmpty()
        } catch(e:CancellationException){throw e} catch(_:Exception){emptyList()}
    }
    private suspend fun douyinResult(owner:String,page:String,items:List<LinkMedia>):LinkResult {
        val source=items.firstOrNull()?.resource?:throw LinkFailure(LinkError.NO_MEDIA)
        // Mobile shares often expose only a single rendition. Also check the public desktop metadata.
        val extra=if(items.size==1)webRenditions(owner,source.page,source.vault) else emptyList()
        val media=DouyinQuality(fetcher).bestAvailable(owner,items+extra)
        return LinkResult(page,media.first().resource.title,media)
    }
    private suspend fun verifyOriginals(owner:String,items:List<LinkMedia>){
        for(item in items){
            val probe=fetcher.get(owner,item.resource.url,item.resource.headers,0,4095)
            try{
                val type=probe.header("Content-Type").orEmpty()
                if(item.resource.kind==ResourceKind.IMAGE){if(!type.startsWith("image/"))throw LinkFailure(LinkError.NO_MEDIA)}
            }finally{fetcher.release(owner,probe)}
        }
    }
    private suspend fun page(owner:String,address:String,headers:Map<String,String>):Pair<String,String> {
        val response=fetcher.get(owner,address,headers)
        try {
            val bytes=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
            while(true){val n=response.body.read(buffer);if(n<0)break;if(bytes.size()+n>LIMIT)throw LinkFailure(LinkError.TOO_LARGE);bytes.write(buffer,0,n)}
            return response.response.uri to bytes.toString("UTF-8")
        } finally {fetcher.release(owner,response)}
    }
    private suspend fun bilibili(owner:String,page:String,roots:List<JSONObject>,private:Boolean):List<LinkMedia> {
        val episode=Regex("/(?:bangumi/play/)?ep(\\d+)").find(URI(page).path)?.groupValues?.get(1)
        if(episode!=null){
            val headers=mapOf("User-Agent" to DESKTOP_UA,"Referer" to "https://www.bilibili.com/")
            val reply=JSONObject(fetcher.text(owner,"https://api.bilibili.com/pgc/player/web/v2/playurl?ep_id=$episode&fnval=12240&qn=80&fnver=0&fourk=1",headers))
            val data=reply.optJSONObject("result")?:reply.optJSONObject("data")?:reply
            val video=data.optJSONObject("video_info")?:data
            val title=roots.asSequence().flatMap{ShareMedia.objects(it)}.firstNotNullOfOrNull{it.optString("h1Title").takeIf(String::isNotBlank)}?:"ep$episode"
            return ShareMedia.bilibili(video,page,title,private)
        }
        val bvid=Regex("(?:/video/|/)(BV[a-zA-Z0-9]+)").find(URI(page).path)?.groupValues?.get(1)
        val aid=Regex("/video/av(\\d+)",RegexOption.IGNORE_CASE).find(URI(page).path)?.groupValues?.get(1)
        if(bvid==null&&aid==null)throw LinkFailure(LinkError.NO_MEDIA)
        val identity=if(bvid!=null)"bvid=$bvid" else "aid=$aid"
        val headers=mapOf("User-Agent" to DESKTOP_UA,"Referer" to "https://www.bilibili.com/")
        val meta=JSONObject(fetcher.text(owner,"https://api.bilibili.com/x/web-interface/view?$identity",headers))
        if(meta.optInt("code")!=0)throw LinkFailure(if(meta.optInt("code") in listOf(-101,-403,-412))LinkError.LOGIN else LinkError.NO_MEDIA)
        val data=meta.optJSONObject("data")?:throw LinkFailure(LinkError.NO_MEDIA)
        val title=data.optString("title").ifBlank{bvid?:"av$aid"}
        val part=URI(page).rawQuery?.split('&')?.firstOrNull{it.startsWith("p=")}?.substringAfter('=')?.toIntOrNull()?:1
        val pages=data.optJSONArray("pages")
        val cid=pages?.optJSONObject((part-1).coerceAtLeast(0))?.optLong("cid")?.takeIf{it>0}?:data.optLong("cid")
        if(cid<=0)throw LinkFailure(LinkError.NO_MEDIA)
        val embedded=roots.flatMap{ShareMedia.bilibili(it,page,title,private)}
        if(embedded.isNotEmpty())return embedded
        for(fnval in listOf(4048,0)){
            val reply=JSONObject(fetcher.text(owner,"https://api.bilibili.com/x/player/playurl?$identity&cid=$cid&qn=80&fnval=$fnval&fnver=0&fourk=1",headers))
            if(reply.optInt("code")!=0)continue
            val items=ShareMedia.bilibili(reply,page,title,private)
            if(items.isNotEmpty())return items
        }
        val nav=JSONObject(fetcher.text(owner,"https://api.bilibili.com/x/web-interface/nav",headers)).optJSONObject("data")?.optJSONObject("wbi_img")
        if(nav!=null){
            val parameters=mapOf((if(bvid!=null)"bvid" else "aid") to (bvid?:aid!!),"cid" to cid.toString(),"qn" to "80","fnval" to "4048","fnver" to "0","fourk" to "1")
            val query=BilibiliWbi.sign(parameters,nav.getString("img_url"),nav.getString("sub_url"))
            val reply=JSONObject(fetcher.text(owner,"https://api.bilibili.com/x/player/wbi/playurl?$query",headers))
            if(reply.optInt("code")==0)return ShareMedia.bilibili(reply,page,title,private)
        }
        throw LinkFailure(LinkError.NO_MEDIA)
    }
}
