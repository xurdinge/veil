package app.veil.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

data class RecognizedText(val text:String,val bounds:RectF)
data class TextFrame(val width:Int,val height:Int,val blocks:List<RecognizedText>)

/** Single worker owns this instance. Only immutable OCR model files are written to disk. */
class TextRecognition(private val context:Context):AutoCloseable {
    companion object {
        val sources=listOf("en","zh-Hans","zh-Hant","ja","ko","ru")
        private val models=mapOf("en" to "eng","zh-Hans" to "chi_sim","zh-Hant" to "chi_tra","ja" to "jpn","ko" to "kor","ru" to "rus")
        private val hyphenBreak=Regex("([A-Za-z])-\\s*\\n\\s*([a-z])")
        private val cjkSpaces=Regex("([\\u3040-\\u30ff\\u3400-\\u9fff\\uf900-\\ufaff]) +([\\u3040-\\u30ff\\u3400-\\u9fff\\uf900-\\ufaff])")
        private val beforeCjkPunct=Regex(" +([，。！？；：、）》」』】])")
        private val afterCjkPunct=Regex("([，。！？；：、）》」』】]) +([\\u3040-\\u30ff\\u3400-\\u9fff\\uf900-\\ufaff（《「『【])")
        private val afterCjkOpen=Regex("([（《「『【]) +")
        private val multiSpace=Regex("[ \\t]+")

        private fun isCjkNoSpace(ch:Char):Boolean=
            ch.code in 0x3040..0x30ff||ch.code in 0x3400..0x9fff||ch.code in 0xf900..0xfaff||
                ch in "，。！？；：、（）《》「」『』【】"

        /**
         * Normalizes raw Tesseract paragraph output so NMT receives coherent sentences instead of
         * broken visual lines or spurious spaces between CJK characters.
         */
        fun cleanParagraph(raw:String):String {
            val normalized=raw.replace("\r\n","\n").replace('\r','\n').replace(hyphenBreak,"$1$2")
            val lines=normalized.split('\n').map{it.trim()}.filter{it.isNotEmpty()}
            if(lines.isEmpty())return ""
            val joined=buildString{
                lines.forEachIndexed{index,line->
                    if(index>0){
                        val prev=this.last()
                        val next=line.first()
                        if(!isCjkNoSpace(prev)||!isCjkNoSpace(next))append(' ')
                    }
                    append(line)
                }
            }
            // Applying cjkSpaces twice collapses alternating single-character gaps ("欢 迎 使 用").
            return joined
                .replace(cjkSpaces,"$1$2")
                .replace(cjkSpaces,"$1$2")
                .replace(beforeCjkPunct,"$1")
                .replace(afterCjkPunct,"$1$2")
                .replace(afterCjkOpen,"$1")
                .replace(multiSpace," ")
                .trim()
        }

        /** Groups sparse detections into visual rows and sorts each row left-to-right. */
        internal fun <T> sortByReadingOrder(
            items:List<T>,
            top:(T)->Float,
            bottom:(T)->Float,
            left:(T)->Float,
        ):List<T> {
            if(items.size<=1)return items
            val ordered=items.sortedWith(compareBy<T>(top).thenBy(left))
            data class Row(val entries:MutableList<T>,var top:Float,var bottom:Float)
            val rows=mutableListOf<Row>()
            for(item in ordered){
                val itemTop=top(item);val itemBottom=bottom(item)
                val itemHeight=(itemBottom-itemTop).coerceAtLeast(1f)
                val last=rows.lastOrNull()
                if(last!=null){
                    val rowHeight=(last.bottom-last.top).coerceAtLeast(1f)
                    val overlap=minOf(last.bottom,itemBottom)-maxOf(last.top,itemTop)
                    val centerDiff=kotlin.math.abs((last.top+last.bottom)/2f-(itemTop+itemBottom)/2f)
                    val minHeight=minOf(itemHeight,rowHeight)
                    if(overlap>=minHeight*0.4f||centerDiff<=minHeight*0.5f){
                        last.entries+=item
                        last.top=minOf(last.top,itemTop)
                        last.bottom=maxOf(last.bottom,itemBottom)
                        continue
                    }
                }
                rows+=Row(mutableListOf(item),itemTop,itemBottom)
            }
            return rows.flatMap{row->row.entries.sortedBy(left)}
        }

        /** Rotates a still 90° clockwise without recycling [bitmap] while Compose may still render it. */
        fun rotate90(bitmap:Bitmap):Bitmap=
            Bitmap.createBitmap(bitmap,0,0,bitmap.width,bitmap.height,Matrix().apply{postRotate(90f)},true)

        suspend fun image(source:ScanSource):Bitmap {
            val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            source.open().use{BitmapFactory.decodeStream(it,null,bounds)}
            require(bounds.outWidth>0&&bounds.outHeight>0&&bounds.outWidth.toLong()*bounds.outHeight<=120_000_000)
            var sample=1
            while(maxOf(bounds.outWidth,bounds.outHeight)/sample>4000)sample*=2
            currentCoroutineContext().ensureActive()
            val original=source.open().use{BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply{inSampleSize=sample;inPreferredConfig=Bitmap.Config.ARGB_8888})}?:error("image")
            try{
                val orientation=runCatching{source.open().use{ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL)}}.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
                val matrix=Matrix().apply{when(orientation){
                    2->setScale(-1f,1f);3->setRotate(180f);4->setScale(1f,-1f)
                    5->{setRotate(90f);postScale(-1f,1f)};6->setRotate(90f)
                    7->{setRotate(90f);postScale(1f,-1f)};8->setRotate(270f)
                }}
                val oriented=if(matrix.isIdentity)original else Bitmap.createBitmap(original,0,0,original.width,original.height,matrix,true).also{if(it!==original)original.recycle()}
                return bounded(oriented)
            }catch(e:Throwable){original.recycle();throw e}
        }
        /** Keep stills detailed enough for small print, while bounding native OCR memory. */
        fun bounded(bitmap:Bitmap):Bitmap {
            val scale=minOf(1f,3200f/maxOf(bitmap.width,bitmap.height))
            if(scale==1f)return bitmap
            return Bitmap.createScaledBitmap(bitmap,(bitmap.width*scale).toInt().coerceAtLeast(1),(bitmap.height*scale).toInt().coerceAtLeast(1),true).also{if(it!==bitmap)bitmap.recycle()}
        }
    }
    @Volatile private var api:TessBaseAPI?=null
    private val lifetime=Any()
    private var language=""
    private fun model(code:String):String {
        val name=requireNotNull(models[code])
        val directory=File(context.noBackupFilesDir,"ocr/tessdata").apply{mkdirs()}
        for(id in listOf(name,"eng").distinct()){
            val file=File(directory,"$id.traineddata")
            if(!file.isFile){
                val temporary=File(directory,"$id.tmp")
                try{
                    context.assets.open("ocr/$id.traineddata").use{input->temporary.outputStream().use(input::copyTo)}
                    check(temporary.renameTo(file))
                }finally{temporary.delete()}
            }
        }
        return if(name=="eng")name else "$name+eng"
    }
    suspend fun read(bitmap:Bitmap,source:String):TextFrame {
        currentCoroutineContext().ensureActive()
        if(language!=source){
            close()
            val engine=TessBaseAPI()
            synchronized(lifetime){api=engine}
            check(engine.init(File(context.noBackupFilesDir,"ocr").absolutePath,model(source),TessBaseAPI.OEM_LSTM_ONLY))
            engine.setVariable("user_defined_dpi","150")
            language=source
        }
        val engine=checkNotNull(api)
        data class Candidate(val block:RecognizedText,val confidence:Float)
        suspend fun pass(mode:Int,threshold:Int=0):List<Candidate>{
            currentCoroutineContext().ensureActive()
            engine.pageSegMode=mode
            engine.setVariable("thresholding_method",threshold.toString())
            try{
            engine.setImage(bitmap)
            engine.getHOCRText(0)
            currentCoroutineContext().ensureActive()
            val output=mutableListOf<Candidate>();var length=0
            engine.resultIterator?.let{iterator->
                try{
                    iterator.begin()
                    do{
                        val level=TessBaseAPI.PageIteratorLevel.RIL_PARA
                        val text=cleanParagraph(iterator.getUTF8Text(level).orEmpty())
                        val box=iterator.getBoundingRect(level)
                        val letters=text.count{it.isLetter()}
                        val confidence=iterator.confidence(level)
                        val meaningful=letters>=3||letters>=1&&text.any{it.code in 0x3040..0x9fff||it.code in 0xac00..0xd7af}||letters>=1&&confidence>=75
                        if(meaningful&&confidence>=35&&box.width()>0&&box.height()>0){
                            if(length>=32000)break
                            val bounded=text.take(32000-length)
                            output+=Candidate(RecognizedText(bounded,RectF(box)),confidence);length+=bounded.length
                        }
                    }while(output.size<256&&iterator.next(TessBaseAPI.PageIteratorLevel.RIL_PARA))
                }finally{iterator.delete()}
            }
            return output
            }finally{engine.clear()}
        }
        fun score(items:List<Candidate>)=items.sumOf{it.block.text.count(Char::isLetter)*it.confidence.toDouble()}
        // A still can afford both document and sparse layouts. Select the more
        // complete reading instead of mixing duplicate/overlapping detections.
        val document=pass(TessBaseAPI.PageSegMode.PSM_AUTO)
        val sparse=pass(TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT)
        var sparseChosen=score(sparse)>score(document)
        var best=if(sparseChosen)sparse else document
        if(best.isEmpty()||best.map{it.confidence}.average()<55){
            val contrast=pass(TessBaseAPI.PageSegMode.PSM_AUTO,2)
            if(score(contrast)>score(best)){best=contrast;sparseChosen=false}
        }
        val blocks=best.map{it.block}.let{items->
            if(sparseChosen)sortByReadingOrder(items,{it.bounds.top},{it.bounds.bottom},{it.bounds.left}) else items
        }
        return TextFrame(bitmap.width,bitmap.height,blocks)
    }
    /** Tesseract exposes stop specifically for cancellation from another thread. */
    fun stop(){synchronized(lifetime){api?.stop()}}
    override fun close(){synchronized(lifetime){api?.recycle();api=null;language=""}}
}
