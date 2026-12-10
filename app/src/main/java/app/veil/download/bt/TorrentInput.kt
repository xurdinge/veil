package app.veil.download.bt

import app.veil.download.links.LinkError
import app.veil.download.links.LinkFailure
import bt.metainfo.MetadataService
import bt.metainfo.Torrent

/** Validate allocation/depth bounds before the upstream bencoding/YAML parser sees untrusted input. */
internal object TorrentInput {
    fun parse(bytes:ByteArray):Torrent {
        validate(bytes,4*1024*1024)
        return try{MetadataService().fromByteArray(bytes)}catch(_:Exception){throw LinkFailure(LinkError.INVALID)}
    }
    fun validate(bytes:ByteArray,limit:Int) {
        if(bytes.size !in 1..limit)throw LinkFailure(LinkError.TOO_LARGE)
        var at=0;var nodes=0
        fun invalid():Nothing=throw LinkFailure(LinkError.INVALID)
        fun item(depth:Int){
            if(depth>32||nodes++>=100000)throw LinkFailure(LinkError.TOO_LARGE)
            if(at>=bytes.size)invalid()
            when(bytes[at].toInt().toChar()){
                'd','l'->{at++;while(at<bytes.size&&bytes[at]!=101.toByte())item(depth+1);if(at>=bytes.size)invalid();at++}
                'i'->{
                    at++;val start=at
                    if(at<bytes.size&&bytes[at]==45.toByte())at++
                    val digits=at
                    while(at<bytes.size&&bytes[at] in 48.toByte()..57.toByte())at++
                    if(at==digits||at-start>20||at>=bytes.size||bytes[at]!=101.toByte())invalid();at++
                }
                in '0'..'9'->{
                    var length=0L
                    while(at<bytes.size&&bytes[at] in 48.toByte()..57.toByte()){
                        length=length*10+(bytes[at]-48);at++
                        if(length>bytes.size)throw LinkFailure(LinkError.TOO_LARGE)
                    }
                    if(at>=bytes.size||bytes[at]!=58.toByte()||length>bytes.size-at-1)invalid()
                    at+=1+length.toInt()
                }
                else->invalid()
            }
        }
        item(0);if(at!=bytes.size)invalid()
    }
}
