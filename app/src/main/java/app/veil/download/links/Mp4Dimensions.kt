package app.veil.download.links

import java.nio.ByteBuffer

/** Inspects ISO BMFF box headers without buffering video samples or trusting file size fields. */
internal object Mp4Dimensions {
    data class Size(val width:Int,val height:Int) {
        val pixels get()=width.toLong()*height
        override fun toString()="${width}×$height"
    }
    /** A continuation starts at a box boundary, either in the file or within the original moov. */
    data class Cursor(val offset:Long=0,val movieEnd:Long?=null)
    data class Header(val size:Size?,val next:Cursor?=null)
    private const val FTYP=0x66747970
    private const val MOOV=0x6d6f6f76
    private const val TRAK=0x7472616b
    private const val TKHD=0x746b6864

    fun inspect(bytes:ByteArray,total:Long,cursor:Cursor=Cursor()):Header? {
        val offset=cursor.offset
        val data=ByteBuffer.wrap(bytes)
        if(bytes.size<8 || (offset==0L && data.getInt(4)!=FTYP))return null
        var best:Size?=null
        var next:Cursor?=null
        fun scan(start:Int,limit:Int,parent:Int,parentEnd:Long) {
            var at=start
            while(at<=limit-8) {
                val kind=data.getInt(at+4)
                var length=data.getInt(at).toLong() and 0xffffffffL
                var body=at+8
                if(length==1L){
                    if(body>limit-8)return
                    length=data.getLong(body)
                    body+=8
                }else if(length==0L)length=(limit-at).toLong()
                if(length<body-at || length>Long.MAX_VALUE-at-offset)return
                val end=at+length
                val absoluteEnd=offset+end
                if(parentEnd>0 && absoluteEnd>parentEnd)return
                val available=minOf(end,limit.toLong()).toInt()
                when {
                    parent==0 && kind==MOOV -> scan(body,available,MOOV,absoluteEnd)
                    parent==MOOV && kind==TRAK -> scan(body,available,TRAK,absoluteEnd)
                    parent==TRAK && kind==TKHD && available-body>=84 -> {
                        val dims=when(data.get(body).toInt()){
                            0->body+76
                            1->body+88
                            else->return
                        }
                        if(dims<=available-8){
                            val width=data.getInt(dims) ushr 16
                            val height=data.getInt(dims+4) ushr 16
                            val size=Size(width,height)
                            if(width in 1..16384 && height in 1..16384 && size.pixels>(best?.pixels?:0L))best=size
                        }
                    }
                }
                // Skip a large mdat before moov or a large audio track before the video track.
                // If a track header straddles the read boundary, start again at the track itself.
                if(best==null && next==null && total>0 && end>limit-8 && parent!=TRAK){
                    val resume=if((kind==TRAK || kind==MOOV) && available-body<112 && end>limit)offset+at else absoluteEnd
                    if(resume>offset && resume<=parentEnd-8 && resume<=Long.MAX_VALUE-65535)
                        next=Cursor(resume,parentEnd.takeIf{parent==MOOV})
                }
                if(end>=limit)return
                at=end.toInt()
            }
        }
        scan(0,bytes.size,if(cursor.movieEnd==null)0 else MOOV,cursor.movieEnd?:total)
        return Header(best,next.takeIf{best==null})
    }
}
