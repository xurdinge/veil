package app.veil.download

import app.veil.download.links.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ShareLinksTest {
    @Test fun escapedShareTextAndPlainTextResolveToTheSameShortLink(){
        val url="https://v.douyin.com/example/"
        val share="5.10 复制打开抖音，看看【示例的作品】视频 # 日记... https\\://v.douyin.com/example/ b@a.At 05/12 :9pm Rkc:/"
        assertEquals(url,DownloadLink.extract(share))
        assertEquals(url,DownloadLink.extract(share.replace("\\://","://")))
        assertThrows(LinkFailure::class.java){DownloadLink.extract("https\\://name:pass@example.com/test")}
    }
    @Test fun shareTextAndPlatformDomainsAreValidated(){
        assertEquals("https://v.douyin.com/example/",DownloadLink.extract("8.43 复制打开 https://v.douyin.com/example/ Q@X.zT"))
        assertEquals(SharePlatform.BILIBILI,DownloadLink.platform("https://bili2233.cn/ep123"))
        assertNull(DownloadLink.platform("https://douyin.com.attacker.example/video/1"))
        assertTrue(DownloadLink.extract("magnet:?xt=urn:btih:0123456789012345678901234567890123456789").startsWith("magnet:"))
        for(value in listOf("javascript:alert(1)","file:///tmp/file","https://user:secret@example.com/file")){
            assertThrows(LinkFailure::class.java){DownloadLink.extract(value)}
        }
        assertThrows(LinkFailure::class.java){DownloadLink.extract("magnet:?xt=urn:btmh:1220abcd")}
    }
    @Test fun platformStreamsKeepSeparateAudioAndNeverChooseWatermarkedDownload(){
        val dy=JSONObject("""{"aweme_detail":{"aweme_id":"123","desc":"a title","video":{"play_addr":{"url_list":["https://media.example/play?id=1"]},"download_addr":{"url_list":["https://media.example/playwm?id=1"]}}}}""")
        val result=ShareMedia.douyin(dy,"https://www.douyin.com/video/123",true)
        assertEquals(1,result.size);assertTrue(result[0].resource.vault);assertFalse(result[0].resource.url.contains("playwm"))
        val official=JSONObject("""{"aweme_id":"123","desc":"original","video":{"play_addr":{"url_list":["https://aweme.snssdk.com/aweme/v1/playwm/?video_id=123&ratio=720p"]}}}""")
        assertEquals("https://aweme.snssdk.com/aweme/v1/play/?video_id=123&ratio=720p",ShareMedia.douyin(official,"https://www.douyin.com/video/123",false).single().resource.url)
        val bi=JSONObject("""{"data":{"dash":{"video":[{"codecid":7,"height":1080,"baseUrl":"https://cdn.example/v.m4s"},{"codecid":7,"height":720,"base_url":"https://cdn.example/720.m4s"}],"audio":[{"bandwidth":100,"baseUrl":"https://cdn.example/a.m4s"}]}}}""")
        val variants=ShareMedia.bilibili(bi,"https://www.bilibili.com/video/BV123","video",false)
        assertEquals(2,variants.size);assertEquals("https://cdn.example/a.m4s",variants[0].resource.audioUrl)
        assertEquals("1080p",variants[0].quality)
        assertTrue(ShareMedia.bilibili(JSONObject("""{"durl":[{"url":"https://cdn.example/1.mp4"},{"url":"https://cdn.example/2.mp4"}]}"""),"https://www.bilibili.com/","x",false).isEmpty())
    }
    @Test fun lateDoubaoHydrationUsesOriginalImageAndExcludesAvatars(){
        val data=JSONObject("""{"data":{"message_snapshot":{"message_list":[{"content_block":[{"content":{"creation_block":{"creations":[{"image":{"image_ori_raw":{"url":"https://img.example/image_raw.png?sig=keep"},"image_thumb":{"url":"https://img.example/watermark.png"}}}]}}}]}]},"user":{"image":"https://img.example/avatar.png"}}}""")
        data.put("message","<generated> keep JSON text </generated>")
        val args=org.json.JSONArray().put("thread_token/page").put(org.json.JSONArray().put(JSONObject().put("key","shareInfo").put("routerDataFnArgs",org.json.JSONArray().put(data.toString()))))
        val html="<script data-fn-name=\"mergeLoaderData\" data-fn-args=\""+args.toString().replace("&","&amp;").replace("\"","&quot;")+"\"></script>"
        val media=ShareMedia.documents(html).flatMap{ShareMedia.doubao(it,"https://www.doubao.com/thread/token",false)}
        assertEquals(1,media.size);assertEquals("https://img.example/image_raw.png?sig=keep",media.single().resource.url)
        assertEquals("image/png",media.single().resource.mime)
    }
    @Test fun xiaohongshuNewHydrationReturnsPhotoAndPreservesUndefinedInText(){
        val html="""<script>window.__SETUP_SERVER_STATE__={"unavailable":undefined,"LAUNCHER_SSR_STORE_PAGE_DATA":{"noteData":{"type":"normal","title":"undefined is text","imageList":[{"fileId":"notes_pre_post/original123","url":"https://img.example/watermarked.jpg"}]}}};</script>"""
        val roots=ShareMedia.documents(html)
        assertEquals(1,roots.size)
        val media=ShareMedia.xiaohongshu(roots.single(),"https://www.xiaohongshu.com/explore/123?xsec_token=keep",false)
        assertEquals(1,media.size);assertTrue(media.single().filename.startsWith("undefined is text"));assertTrue(media.single().resource.page.contains("xsec_token=keep"))
        assertEquals("https://sns-img-bd.xhscdn.com/notes_pre_post/original123",media.single().resource.url)
        val displayOnly=JSONObject("""{"imageList":[{"url":"https://img.example/watermarked.jpg"}]}""")
        assertTrue(ShareMedia.xiaohongshu(displayOnly,"https://www.xiaohongshu.com/explore/123",false).isEmpty())
    }
    @Test fun xiaohongshuDoesNotSubstituteARecommendedNote(){
        val root=JSONObject("""{"note":{"noteDetailMap":{"other":{"note":{"noteId":"other","type":"normal","imageList":[{"urlDefault":"https://img.example/other.jpg"}]}}}}}""")
        assertTrue(ShareMedia.xiaohongshu(root,"https://www.xiaohongshu.com/explore/requested",false).isEmpty())
        val direct=JSONObject("""{"noteId":"other","imageList":[{"urlDefault":"https://img.example/other.jpg"}]}""")
        assertTrue(ShareMedia.xiaohongshu(direct,"https://www.xiaohongshu.com/explore/requested",false).isEmpty())
    }
}
