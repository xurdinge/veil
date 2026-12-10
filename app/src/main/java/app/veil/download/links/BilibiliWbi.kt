package app.veil.download.links

import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest

/** WBI parameter signing used by the public web player (same permutation as yt-dlp). */
internal object BilibiliWbi {
    private val order=intArrayOf(46,47,18,2,53,8,23,32,15,50,10,31,58,3,45,35,27,43,5,49,33,9,42,19,29,28,14,39,12,38,41,13,37,48,7,16,24,55,40,61,26,17,0,1,60,51,30,4,22,25,54,21,56,59,6,63,57,62,11,36,20,34,44,52)
    fun sign(parameters:Map<String,String>,image:String,sub:String,seconds:Long=System.currentTimeMillis()/1000):String {
        fun filename(value:String)=URI(value).path.substringAfterLast('/').substringBefore('.')
        val source=filename(image)+filename(sub)
        require(source.length>=64)
        val key=order.map{source[it]}.joinToString("").take(32)
        val query=(parameters+("wts" to seconds.toString())).toSortedMap().entries.joinToString("&"){(name,value)->
            encode(name)+"="+encode(value.filter{it !in "!'()*"})
        }
        val digest=MessageDigest.getInstance("MD5").digest((query+key).toByteArray()).joinToString(""){"%02x".format(it)}
        return "$query&w_rid=$digest"
    }
    private fun encode(value:String)=URLEncoder.encode(value,"UTF-8").replace("+","%20")
}
