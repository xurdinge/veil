package app.veil.download.links

import java.net.URI
import java.util.Locale

enum class SharePlatform { DOUYIN, BILIBILI, XIAOHONGSHU, DOUBAO }

/** Input may be a whole share message. Never interpret an executable URI as a download. */
object DownloadLink {
    private val address=Regex("(https?\\\\?://|magnet:\\?)[^\\s<>\"“”]+",RegexOption.IGNORE_CASE)
    fun extract(text:String):String {
        require(text.length<=32768)
        val match=address.find(text.trim())?:throw LinkFailure(LinkError.INVALID)
        // Some rich-text editors escape the colon in the scheme. Leave the signed URL untouched.
        val prefix=match.groupValues[1]
        val found=prefix.replace("\\","")+match.value.substring(prefix.length)
            .trimEnd('。','，','；','！','？',')',']','}','）','】','、',',',';')
        if(found.startsWith("magnet:",true)) {
            val uri=runCatching{URI(found)}.getOrNull()?:throw LinkFailure(LinkError.INVALID)
            val parameters=uri.rawSchemeSpecificPart.removePrefix("?").split('&')
            if(parameters.none{it.startsWith("xt=urn:btih:",true)})
                throw LinkFailure(if(parameters.any{it.startsWith("xt=urn:btmh:",true)})LinkError.UNSUPPORTED else LinkError.INVALID)
            return found
        }
        return http(found)?:throw LinkFailure(LinkError.INVALID)
    }
    fun http(value:String):String?=runCatching {
        val uri=URI(if(value.startsWith("//"))"https:$value" else value)
        if(uri.scheme?.lowercase(Locale.ROOT) !in setOf("http","https")||uri.host.isNullOrBlank()||uri.userInfo!=null||
            value.any{it=='\r'||it=='\n'||it=='\u0000'})null else uri.toASCIIString()
    }.getOrNull()
    fun platform(url:String):SharePlatform? {
        val host=runCatching{URI(url).host?.lowercase(Locale.ROOT)}.getOrNull()?:return null
        fun domain(vararg names:String)=names.any{host==it||host.endsWith(".$it")}
        return when {
            domain("douyin.com","iesdouyin.com")->SharePlatform.DOUYIN
            domain("bilibili.com","b23.tv","bili2233.cn")->SharePlatform.BILIBILI
            domain("xiaohongshu.com","xhslink.com")->SharePlatform.XIAOHONGSHU
            domain("doubao.com")->SharePlatform.DOUBAO
            else->null
        }
    }
}

enum class LinkError { INVALID, UNSUPPORTED, LOGIN, NO_MEDIA, NETWORK, TOO_LARGE }
class LinkFailure(val reason:LinkError):Exception(reason.name)
