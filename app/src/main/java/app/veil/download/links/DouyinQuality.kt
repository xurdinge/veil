package app.veil.download.links

import app.veil.download.DownloadFailure
import app.veil.download.Fetcher
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.net.URI

/** A CDN can return a lower tier even for a request labelled "1080p". Rank the actual files. */
internal class DouyinQuality(private val fetcher:Fetcher) {
    private data class Checked(val media:LinkMedia,val dimensions:Mp4Dimensions.Size?)
    private data class Block(val bytes:ByteArray,val total:Long,val url:String)

    private suspend fun block(owner:String,media:LinkMedia,offset:Long):Block? {
        val response=fetcher.get(owner,media.resource.url,media.resource.headers,offset,offset+65535)
        try {
            response.response.setReadTimeoutMillis(3000L)
            val range=response.header("Content-Range")
            if(offset>0 && (response.status!=206 || range?.startsWith("bytes $offset-")!=true))return null
            val total=range?.substringAfterLast('/')?.toLongOrNull()
                ?:response.header("Content-Length")?.toLongOrNull()?.takeIf{response.status==200}?:-1
            val bytes=ByteArray(65536)
            var length=0
            while(length<bytes.size){
                currentCoroutineContext().ensureActive()
                val n=response.body.read(bytes,length,bytes.size-length)
                if(n<=0)break
                length+=n
            }
            return Block(bytes.copyOf(length),total,response.response.uri)
        }finally{fetcher.release(owner,response)}
    }

    private suspend fun probe(owner:String,media:LinkMedia):Checked? {
        val first=block(owner,media,0)?:return null
        val head=Mp4Dimensions.inspect(first.bytes,first.total)?:return null
        val size=head.size?:head.next?.let { next->
            try {
                withTimeoutOrNull<Mp4Dimensions.Size?>(2500){
                    // Use the same CDN object for later offsets. A redirect can pick a different file.
                    val direct=media.copy(resource=media.resource.copy(url=first.url))
                    var cursor=next
                    repeat(2){
                        val part=block(owner,direct,cursor.offset)?:return@withTimeoutOrNull null
                        if(part.total!=first.total)return@withTimeoutOrNull null
                        val header=Mp4Dimensions.inspect(part.bytes,part.total,cursor)?:return@withTimeoutOrNull null
                        header.size?.let{return@withTimeoutOrNull it}
                        cursor=header.next?:return@withTimeoutOrNull null
                    }
                    null
                }
            } catch(e:CancellationException){throw e} catch(_:Exception){null}
        }
        return Checked(media.copy(resource=media.resource.copy(size=first.total),quality=size?.toString().orEmpty(),
            alternatives=emptyList()),size)
    }

    // Only the public playback endpoint accepts a ratio. Never edit a direct CDN address.
    private fun extraTiers(media:LinkMedia):List<LinkMedia> {
        val uri=URI(media.resource.url)
        if(uri.host!="aweme.snssdk.com" || uri.path!="/aweme/v1/play/" || uri.scheme!="https")return emptyList()
        val query=uri.rawQuery?.split('&')?:return emptyList()
        if(query.none{it.startsWith("video_id=")}||query.any{it.substringBefore('=') !in setOf("video_id","ratio","line","media_type","watermark","logo_name")})return emptyList()
        val base=query.filterNot{it.startsWith("ratio=")}.joinToString("&")
        return listOf("1080p","720p","source").filterNot{"ratio=$it" in query}.map { tier->
            val url=media.resource.url.substringBefore('?')+"?"+base+"&ratio="+tier
            media.copy(resource=media.resource.copy(url=url),alternatives=emptyList(),bitrate=0)
        }
    }

    suspend fun bestAvailable(owner:String,items:List<LinkMedia>):List<LinkMedia> = coroutineScope {
        val candidates=(items+items.asSequence().map(::extraTiers).firstOrNull{it.isNotEmpty()}.orEmpty())
            .distinctBy{it.resource.url}.take(12)
        val slots=Semaphore(3)
        // Keep completed probes even if a different CDN hangs. Limit retries per rendition.
        val deadline=android.os.SystemClock.elapsedRealtime()+14500
        val results=candidates.map { candidate->async {
            var failure=LinkError.NO_MEDIA
            for(url in listOf(candidate.resource.url)+candidate.alternatives.take(3)){
                val checked=slots.withPermit {
                    val remaining=deadline-android.os.SystemClock.elapsedRealtime()
                    if(remaining<=0)return@withPermit null
                    try {
                        withTimeoutOrNull(minOf(remaining,5000L)){
                            probe(owner,candidate.copy(resource=candidate.resource.copy(url=url)))
                        }
                    } catch(e:CancellationException){throw e}
                    catch(e:DownloadFailure){failure=if(e.status in listOf(401,403))LinkError.LOGIN else LinkError.NETWORK;null}
                    catch(_:Exception){failure=LinkError.NETWORK;null}
                }
                if(checked!=null)return@async checked to failure
            }
            null to failure
        }}.awaitAll()
        val verified=results.mapNotNull{it.first}.sortedWith(
            compareByDescending<Checked>{it.dimensions?.pixels?:0L}
                .thenByDescending{it.media.bitrate}.thenByDescending{it.media.resource.size})
            .distinctBy{it.dimensions}
        if(verified.isEmpty()){
            val errors=results.map{it.second}
            throw LinkFailure(when {
                LinkError.LOGIN in errors -> LinkError.LOGIN
                LinkError.NETWORK in errors -> LinkError.NETWORK
                else -> LinkError.NO_MEDIA
            })
        }
        verified.map{it.media}
    }
}
