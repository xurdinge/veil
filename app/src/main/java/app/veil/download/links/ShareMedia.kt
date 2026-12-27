package app.veil.download.links

import app.veil.browser.Resource
import app.veil.browser.ResourceKind
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

data class LinkMedia(val resource:Resource,val filename:String,val quality:String="",
    val bitrate:Long=0, val alternatives:List<String> = emptyList())
data class LinkResult(val page:String,val title:String,val items:List<LinkMedia>)

/** Parses data, never evaluates share-page JavaScript. Bound traversal and every result URL. */
object ShareMedia {
    private const val MAX_NODES=50000
    fun objects(root:Any?):Sequence<JSONObject> = sequence {
        val queue=ArrayDeque<Pair<Any,Int>>()
        if(root is JSONObject||root is JSONArray)queue.add(root to 0)
        var visited=0
        while(queue.isNotEmpty()&&visited++<MAX_NODES){
            val (value,depth)=queue.removeFirst()
            if(value is JSONObject)yield(value)
            if(depth>=32)continue
            when(value){
                is JSONObject->value.keys().forEach { key->value.opt(key)?.let{if((it is JSONObject||it is JSONArray)&&queue.size+visited<MAX_NODES)queue.add(it to depth+1)} }
                is JSONArray->repeat(value.length()){value.opt(it)?.let{v->if((v is JSONObject||v is JSONArray)&&queue.size+visited<MAX_NODES)queue.add(v to depth+1)}}
            }
        }
    }
    fun array(value:JSONArray?):List<JSONObject> = (0 until (value?.length()?:0)).mapNotNull{value?.optJSONObject(it)}
    private fun url(value:Any?):String?=when(value){
        is String->DownloadLink.http(value.replace("&amp;","&"))
        is JSONObject->listOf("url","src","masterUrl","baseUrl","base_url").firstNotNullOfOrNull{url(value.opt(it))}
            ?:url(value.optJSONArray("url_list"))
        is JSONArray->(0 until value.length()).firstNotNullOfOrNull{url(value.opt(it))}
        else->null
    }
    fun filename(title:String,extension:String):String=title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"),"_").trim().take(100)
        .ifBlank{"download"}.let{if(it.endsWith(".$extension",true))it else "$it.$extension"}
    private fun item(raw:String?,page:String,title:String,private:Boolean,mime:String="video/mp4",quality:String="",audio:String=""):LinkMedia? {
        val address=url(raw)?:return null
        val kind=if(mime.startsWith("image/"))ResourceKind.IMAGE else ResourceKind.VIDEO
        val headers=mapOf("User-Agent" to ShareResolver.DESKTOP_UA,"Referer" to page)
        return LinkMedia(Resource(address,mime,-1,kind,headers,page,title,private,audioUrl=audio),filename(title,if(kind==ResourceKind.IMAGE)imageExtension(address,mime) else "mp4"),quality)
    }
    private fun imageExtension(address:String,mime:String):String=when {
        mime=="image/png"->"png"
        mime=="image/webp"->"webp"
        URI(address).path.endsWith(".png",true)->"png"
        URI(address).path.endsWith(".webp",true)->"webp"
        else->"jpg"
    }
    fun douyinId(page:String):String? = Regex("/(?:video|note)/(\\d+)").find(URI(page).path)?.groupValues?.get(1)
        ?: Regex("[?&](?:modal_id|aweme_id)=(\\d+)").find(page)?.groupValues?.get(1)

    fun douyin(root:JSONObject,page:String,private:Boolean):List<LinkMedia> {
        val expected=douyinId(page)
        val candidates=objects(root).filter{it.has("video")&&(it.has("aweme_id")||it.has("awemeId")||it.has("desc"))&&
            (expected==null||it.optString("aweme_id",it.optString("awemeId"))==expected)}
        val variants=mutableListOf<LinkMedia>()
        for(note in candidates.take(4)){
            val video=note.optJSONObject("video")?:continue
            val title=note.optString("desc").ifBlank{note.optString("aweme_id",expected?:"Douyin")}
            fun collect(source:Any?,rate:JSONObject?=null){
                val addr=source as? JSONObject
                val key=addr?.optString("url_key",addr.optString("urlKey")).orEmpty()
                val gear=rate?.optString("gear_name",rate.optString("gearName")).orEmpty()
                if(key.contains("bytevc2",true)||gear.contains("bytevc2",true)||rate?.optInt("is_bytevc2")==1)return
                val list=addr?.optJSONArray("url_list")?:addr?.optJSONArray("urlList")?:source as? JSONArray
                val urls=(if(list==null)listOfNotNull(url(source)) else
                    (0 until minOf(12,list.length())).mapNotNull{url(list.opt(it))})
                    .mapNotNull(::douyinPlayback).distinct()
                val first=urls.firstOrNull()?:return
                val bitrate=rate?.optLong("bit_rate",rate.optLong("bitRate"))?:0
                // The declared resolution only prioritizes probes. Never display an unverified gear.
                val resolution=minOf(addr?.optInt("width")?:0,addr?.optInt("height")?:0).takeIf{it>0}
                    ?:Regex("""(\d{3,4})p""").find("$key $gear")?.groupValues?.get(1)?.toIntOrNull()
                val media=item(first,page,title,private,quality=resolution?.toString().orEmpty())?:return
                variants+=media.copy(bitrate=bitrate,alternatives=urls.drop(1))
            }
            // Only playback addresses. download_addr may contain the platform watermark.
            for(field in listOf("play_addr_h264","play_addr_bytevc1","play_addr_265","play_addr_h265",
                "playAddrH264","playAddrBytevc1","playAddr265","play_addr","playAddr")) collect(video.opt(field))
            val rates=video.optJSONArray("bit_rate")?:video.optJSONArray("bitRate")
            for(i in 0 until minOf(64,rates?.length()?:0)){
                val rate=rates?.optJSONObject(i)?:continue
                collect(rate.opt("play_addr")?:rate.opt("playAddr"),rate)
            }
            if(expected==null&&variants.isNotEmpty())break
        }
        return variants.sortedWith(compareByDescending<LinkMedia>{it.quality.toIntOrNull()?:0}.thenByDescending{it.bitrate})
            .groupBy{it.resource.url}.values.take(24).map { group->
                group.first().copy(alternatives=group.flatMap{it.alternatives}.distinct().take(4),bitrate=group.maxOf{it.bitrate})
            }
    }
    private fun douyinPlayback(address:String):String? {
        val uri=URI(address)
        if(!uri.path.contains("playwm",true))return address
        // The official share API exposes the playback ID through this endpoint.
        // Only its verified original-video endpoint is eligible for conversion.
        if(uri.host!="aweme.snssdk.com"||uri.path!="/aweme/v1/playwm/")return null
        return "https://aweme.snssdk.com/aweme/v1/play/"+uri.rawQuery?.let{"?$it"}.orEmpty()
    }
    fun xiaohongshu(root:JSONObject,page:String,private:Boolean):List<LinkMedia> {
        val id=Regex("/(?:explore|discovery/item)/([a-zA-Z0-9]+)").find(URI(page).path)?.groupValues?.get(1)
        val map=root.optJSONObject("note")?.optJSONObject("noteDetailMap")
        val note=(if(id!=null)map?.optJSONObject(id)?.optJSONObject("note") else null)
            ?:(if(id==null)map?.keys()?.asSequence()?.firstNotNullOfOrNull{map.optJSONObject(it)?.optJSONObject("note")} else null)
            ?:root.optJSONObject("LAUNCHER_SSR_STORE_PAGE_DATA")?.optJSONObject("noteData")
            ?:root.optJSONObject("__SETUP_SERVER_STATE__")?.optJSONObject("LAUNCHER_SSR_STORE_PAGE_DATA")?.optJSONObject("noteData")
            ?:root.takeIf{it.has("noteId")||it.has("imageList")}
            ?:return emptyList()
        val noteId=note.optString("noteId",note.optString("note_id"))
        if(id!=null&&noteId.isNotBlank()&&noteId!=id)return emptyList()
        val title=note.optString("title").ifBlank{note.optString("desc").take(100)}.ifBlank{id?:"Xiaohongshu"}
        val stream=note.optJSONObject("video")?.optJSONObject("media")?.optJSONObject("stream")
        val videos=listOf("h264","h265","av1").flatMap{codec->array(stream?.optJSONArray(codec)).sortedByDescending{it.optLong("videoBitrate")}
            .mapNotNull{source->item(url(source),page,title,private,quality=source.optInt("height").takeIf{it>0}?.let{"${it}p"}.orEmpty())}}
            .distinctBy{it.resource.url}.take(30)
        if(videos.isNotEmpty())return videos
        if(note.optString("type") !in listOf("normal","image",""))return emptyList()
        return array(note.optJSONArray("imageList")).mapIndexedNotNull{index,image->
            // H5_DTL / urlDefault may contain a platform watermark. Fetch the
            // original object, preserving the notes_pre_post/ path component.
            val fileId=image.optString("fileId").takeIf{value->value.length in 1..256&&value.split('/').all{it.matches(Regex("[A-Za-z0-9_-]+"))}}
            val original=url(image.opt("urlOriginal"))?:fileId?.let{"https://sns-img-bd.xhscdn.com/$it"}
            item(original,page,"$title-${index+1}",private,mime="image/jpeg")
        }.distinctBy{it.resource.url}.take(100)
    }
    fun bilibili(root:JSONObject,page:String,title:String,private:Boolean):List<LinkMedia> {
        val data=root.optJSONObject("data")?:root.optJSONObject("result")?:root
        if(data.optBoolean("is_preview")||data.optInt("is_preview")==1||data.optInt("drm_tech_type")!=0||data.has("drm_token"))return emptyList()
        val dash=data.optJSONObject("dash")
        if(dash!=null){
            val audio=array(dash.optJSONArray("audio")).filter{it.optString("mimeType",it.optString("mime_type")).let{m->m.isBlank()||m=="audio/mp4"}}
                .maxByOrNull{it.optLong("bandwidth")}
            val audioUrl=audio?.let{url(it)}.orEmpty()
            return array(dash.optJSONArray("video")).filter{it.optInt("codecid",7)==7}
                .sortedWith(compareByDescending<JSONObject>{it.optInt("height")}.thenByDescending{it.optLong("bandwidth")})
                .mapNotNull{v->item(url(v),page,title,private,quality="${v.optInt("height")}p",audio=audioUrl)}
                .distinctBy{it.quality}.take(20)
        }
        val progressive=array(data.optJSONArray("durl"))
        // Multi-part progressive streams need a playlist; never silently return only part one.
        if(progressive.size==1)return listOfNotNull(item(url(progressive.single()),page,title,private))
        return emptyList()
    }
    fun doubao(root:JSONObject,page:String,private:Boolean):List<LinkMedia> {
        val result=mutableListOf<LinkMedia>()
        for(node in objects(root)){
            node.optJSONObject("image_ori_raw")?.let{original->
                item(url(original),page,"Doubao-${result.size+1}",private,mime="image/png")?.let(result::add)
            }
            // Only explicit original/download fields. Display thumbnails may contain watermarks.
            for(key in listOf("original_image_url","originalImageUrl","image_url_without_watermark","imageUrlWithoutWatermark")){
                val candidate=url(node.opt(key))?:continue
                val path=URI(candidate).path.lowercase(Locale.ROOT)
                val imageContext=node.has("image")||node.has("image_url")||node.has("imageUrl")||key.contains("image",true)||Regex("\\.(png|jpe?g|webp)$").containsMatchIn(path)
                if(!imageContext)continue
                val title=node.optString("title").ifBlank{"Doubao-${result.size+1}"}
                item(candidate,page,title,private,mime=if(path.endsWith(".png"))"image/png" else "image/jpeg")?.let(result::add)
            }
            // Some share APIs serialize message content as JSON strings.
            for(key in listOf("content","content_json","ext")){
                val embedded=node.opt(key) as? String?:continue
                if(embedded.length<1_000_000&&embedded.trimStart().startsWith("{")){
                    runCatching{JSONObject(embedded)}.getOrNull()?.let{value->
                        // Do not recurse into arbitrary nested serialized messages indefinitely.
                        for(child in objects(value))for(field in listOf("original_image_url","image_url_without_watermark"))
                            item(url(child.opt(field)),page,"Doubao-${result.size+1}",private,mime="image/jpeg")?.let(result::add)
                    }
                }
            }
            if(result.size>=100)break
        }
        return result.distinctBy{it.resource.url}.take(100)
    }
    /** Extract strict JSON script bodies and known hydration assignments, with balanced braces. */
    fun documents(html:String):List<JSONObject> {
        val result=mutableListOf<JSONObject>()
        val scripts=Regex("<script\\b[^>]*>([\\s\\S]*?)</script\\s*>",RegexOption.IGNORE_CASE).findAll(html)
        for(script in scripts){
            val text=script.groupValues[1].trim()
            val raw=when {
                text.startsWith("{")->text
                else->Regex("(?:window\\.)?(?:__INITIAL_STATE__|__SETUP_SERVER_STATE__|__playinfo__|_ROUTER_DATA|__NEXT_DATA__|_SSR_DATA)\\s*=\\s*").find(text)
                    ?.let{balanced(text,it.range.last+1)}
            }
            if(raw!=null)runCatching{JSONObject(normalizeUndefined(raw))}.getOrNull()?.let(result::add)
            if(Regex("\\bid\\s*=\\s*['\"]RENDER_DATA['\"]",RegexOption.IGNORE_CASE).containsMatchIn(script.value.substringBefore('>'))){
                runCatching{JSONObject(URLDecoder.decode(text,"UTF-8"))}.getOrNull()?.let(result::add)
            }
            if(result.size>=50)break
        }
        // Streaming routers place late shareInfo in script attributes, after the
        // initial loaderData placeholder. These are inert JSON arguments, not JS.
        val tags=Regex("<script\\b(?:\"[^\"]*\"|'[^']*'|[^'\">])*>",RegexOption.IGNORE_CASE).findAll(html)
        for(tag in tags){
            if(!tag.value.contains("mergeLoaderData"))continue
            val args=Regex("\\bdata-fn-args\\s*=\\s*(['\"])([\\s\\S]*?)\\1",RegexOption.IGNORE_CASE).find(tag.value)?.groupValues?.get(2)?:continue
            val decoded=decodeAttribute(args)
            val array=runCatching{JSONArray(decoded)}.getOrNull()?:continue
            for(node in objects(array)){
                val params=node.optJSONArray("routerDataFnArgs")?:continue
                repeat(params.length()){index->(params.opt(index) as? String)?.takeIf{it.trimStart().startsWith("{")}
                    ?.let{runCatching{JSONObject(it)}.getOrNull()}?.let(result::add)}
            }
            if(result.size>=100)break
        }
        return result
    }
    private fun decodeAttribute(value:String)=Regex("&(#(?:x[0-9a-fA-F]+|[0-9]+)|quot|amp|apos|lt|gt|nbsp);").replace(value){match->
        val entity=match.groupValues[1]
        when(entity){
            "quot"->"\"";"amp"->"&";"apos"->"'";"lt"->"<";"gt"->">";"nbsp"->"\u00a0"
            else->runCatching{val point=if(entity.startsWith("#x"))entity.substring(2).toInt(16) else entity.substring(1).toInt()
                String(Character.toChars(point))}.getOrDefault(match.value)
        }
    }
    private fun balanced(text:String,start:Int):String? {
        if(text.getOrNull(start)!='{')return null
        var braces=0;var quoted=false;var escape=false
        for(i in start until text.length){val c=text[i]
            if(quoted){if(escape)escape=false else if(c=='\\')escape=true else if(c=='"')quoted=false}
            else if(c=='"')quoted=true else if(c=='{')braces++ else if(c=='}'&&--braces==0)return text.substring(start,i+1)
        }
        return null
    }
    private fun normalizeUndefined(text:String):String {
        val output=StringBuilder();var i=0;var quoted=false;var escape=false
        while(i<text.length){val c=text[i]
            if(!quoted&&text.startsWith("undefined",i)){output.append("null");i+=9;continue}
            output.append(c);i++
            if(quoted){if(escape)escape=false else if(c=='\\')escape=true else if(c=='"')quoted=false}else if(c=='"')quoted=true
        }
        return output.toString()
    }
}
