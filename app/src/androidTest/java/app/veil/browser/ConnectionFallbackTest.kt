package app.veil.browser

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.diagnostics.NetworkProbeActivity
import app.veil.core.ConnectionPolicy
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError
import java.net.InetAddress
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import kotlin.concurrent.thread

/** Tests actual TLS candidate selection, never accepts invalid certificates. Emulator only. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(org.mozilla.geckoview.ExperimentalGeckoViewApi::class)
class ConnectionFallbackTest {
    @Test fun aTcpConnectionWithoutTlsDoesNotHideAHealthyAlternative()=runBlocking<Unit>{exercise(false)}
    @Test fun anUnresponsiveQuicEndpointFallsBackWithoutReloading()=runBlocking<Unit>{exercise(true)}
    @Test fun multipleQuicAddressesDoNotPostponeAUsableTcpConnection()=runBlocking<Unit>{exercise(true,true)}

    private suspend fun exercise(quicBlackhole:Boolean,multipleAddresses:Boolean=false){
        val instrument=InstrumentationRegistry.getInstrumentation()
        org.junit.Assume.assumeTrue("Run connection fault tests in a dedicated instrumentation process",
            InstrumentationRegistry.getArguments().getString("network_faults")=="true")
        assertTrue("Network fault injection belongs on emulator loopback",android.os.Build.MODEL.contains("sdk",true))
        val activity=instrument.startActivitySync(Intent(instrument.targetContext,NetworkProbeActivity::class.java)
            .putExtra("private",InstrumentationRegistry.getArguments().getString("fault_private")!="false")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NetworkProbeActivity
        val runtime=activity.runtime!!;val session=activity.session!!
        val keyStore=KeyStore.getInstance("PKCS12").apply{
            instrument.context.assets.open("network/server.p12").use{load(it,"fixture".toCharArray())}
        }
        val manager=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply{init(keyStore,"fixture".toCharArray())}
        val ssl=SSLContext.getInstance("TLS").apply{init(manager.keyManagers,null,null)}
        val healthyAddress=if(multipleAddresses)"127.0.0.6"else"127.0.0.1"
        val healthy=ssl.serverSocketFactory.createServerSocket(0,16,InetAddress.getByName(healthyAddress)) as SSLServerSocket
        val stalled=ServerSocket(healthy.localPort,16,InetAddress.getByName("::1"))
        val udp=if(quicBlackhole)DatagramSocket(healthy.localPort,InetAddress.getByName(if(multipleAddresses)"0.0.0.0"else"127.0.0.1"))else null
        val quicAttempts=AtomicInteger()
        val udpThread=udp?.let{socket->thread(isDaemon=true,name="Unresponsive QUIC endpoint"){
            val packet=DatagramPacket(ByteArray(4096),4096)
            while(!socket.isClosed){if(runCatching{socket.receive(packet)}.isFailure)break;quicAttempts.incrementAndGet();packet.length=4096}
        }}
        val sockets=Collections.synchronizedList(mutableListOf<Socket>())
        val requests=AtomicInteger();val accepted=AtomicInteger()
        val args=InstrumentationRegistry.getArguments()
        val tlsDelay=args.getString("fault_tls_delay_ms")?.toLongOrNull()?:0
        val methods=Collections.synchronizedList(mutableListOf<String>())
        val healthyThread=thread(isDaemon=true,name="Healthy TLS candidate"){
            while(!healthy.isClosed){
                val socket=runCatching{healthy.accept()}.getOrNull()?:break;sockets.add(socket)
                thread(isDaemon=true){runCatching{
                    socket.soTimeout=6000
                    if(tlsDelay>0)Thread.sleep(tlsDelay)
                    val reader=socket.getInputStream().bufferedReader()
                    val request=reader.readLine()?:return@runCatching
                    var length=0
                    while(true){val line=reader.readLine()?:break;if(line.isEmpty())break
                        if(line.startsWith("Content-Length:",true))length=line.substringAfter(':').trim().toInt()}
                    repeat(length){reader.read()}
                    if(request.startsWith("GET /ready"))requests.incrementAndGet()
                    methods.add(request.substringBefore(' '))
                    val pageTitle=if(request.startsWith("POST /posted"))"Posted once" else "Healthy connection"
                    val body="<!doctype html><title>$pageTitle</title><p>The usable TLS candidate responded.</p><form method='post' action='/posted'><input name='sample' value='fixture'></form>".toByteArray()
                    socket.getOutputStream().apply{
                        val alternative=if(quicBlackhole)"Alt-Svc: h3=\":${healthy.localPort}\"; ma=60\r\n" else ""
                        write("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${body.size}\r\n${alternative}Connection: close\r\n\r\n".toByteArray());write(body);flush()
                    }
                };runCatching{socket.close()}}
            }
        }
        val stalledThread=thread(isDaemon=true,name="TLS blackhole candidate"){
            while(!stalled.isClosed){val socket=runCatching{stalled.accept()}.getOrNull()?:break;sockets.add(socket);accepted.incrementAndGet()}
        }
        var port:WebExtension.Port?=null
        var extension:WebExtension?=null
        val replies=ConcurrentHashMap<Int,CompletableDeferred<JSONObject>>();var serial=0
        suspend fun command(value:JSONObject){
            val id=++serial;val result=CompletableDeferred<JSONObject>();replies[id]=result
            withContext(Dispatchers.Main){port!!.postMessage(value.put("id",id))}
            val reply=withTimeout(4000){result.await()};assertTrue(reply.optString("error"),reply.getBoolean("ok"))
        }
        val he=InstrumentationRegistry.getArguments().getString("fault_happy_eyeballs")!="false"
        val host="tls-${System.nanoTime()}.network-fixture.test"
        try{
            withContext(Dispatchers.Main){
                GeckoPreferenceController.setGeckoPref("network.trr.mode",5,GeckoPreferenceController.PREF_BRANCH_USER).awaitValue()
                GeckoPreferenceController.clearGeckoUserPref("network.http.happy_eyeballs_enabled").awaitValue()
                if(he){ConnectionPolicy.install();ConnectionPolicy.ready().awaitValue()}
                else GeckoPreferenceController.setGeckoPref("network.http.happy_eyeballs_enabled",false,GeckoPreferenceController.PREF_BRANCH_USER).awaitValue()
                args.getString("fault_delay_multiplier")?.toIntOrNull()?.let {
                    GeckoPreferenceController.setGeckoPref("network.http.happy_eyeballs_connection_attempt_delay_multiplier",it,GeckoPreferenceController.PREF_BRANCH_USER).awaitValue()
                }
                extension=runtime.webExtensionController.installBuiltIn("resource://android/assets/extensions/network-fixture/").awaitValue()
                extension!!.setMessageDelegate(object:WebExtension.MessageDelegate{
                    override fun onConnect(connected:WebExtension.Port){
                        port=connected;connected.setDelegate(object:WebExtension.PortDelegate{
                            override fun onPortMessage(message:Any,source:WebExtension.Port){
                                val msg=message as? JSONObject?:return
                                replies.remove(msg.optInt("id"))?.complete(msg)
                            }
                        })
                    }
                },"veilNetworkFixture")
            }
            withTimeout(5000){while(port==null)delay(10)}
            val ca=instrument.context.assets.open("network/ca.der").use{android.util.Base64.encodeToString(it.readBytes(),android.util.Base64.NO_WRAP)}
            val addresses=if(multipleAddresses)(1..6).map{"127.0.0.$it"}else if(quicBlackhole)listOf("127.0.0.1")else listOf("::1","127.0.0.1")
            val configuration=JSONObject().put("ca",ca).put("host",host).put("addresses",JSONArray(addresses))
            if(multipleAddresses)configuration.put("https",httpsAnswer(host,healthy.localPort,addresses))
            command(configuration)
            var error:WebRequestError?=null;var title=""
            withContext(Dispatchers.Main){
                session.navigationDelegate=object:GeckoSession.NavigationDelegate{
                    override fun onLoadError(s:GeckoSession,uri:String?,problem:WebRequestError):org.mozilla.geckoview.GeckoResult<String>?{error=problem;return null}
                }
                session.contentDelegate=object:GeckoSession.ContentDelegate{override fun onTitleChange(s:GeckoSession,value:String?){title=value.orEmpty()}}
            }
            if(quicBlackhole&&!multipleAddresses){
                withContext(Dispatchers.Main){session.loadUri("https://$host:${healthy.localPort}/prime")}
                withTimeout(5000){while(title!="Healthy connection")delay(10)}
                title=""
            }
            val started=SystemClock.elapsedRealtime()
            withContext(Dispatchers.Main){session.loadUri("https://$host:${healthy.localPort}/ready")}
            val arrived=withTimeoutOrNull((if(multipleAddresses) 1000 else 2000)+tlsDelay){while(requests.get()==0&&error==null)delay(5);requests.get()>0}
            val elapsed=SystemClock.elapsedRealtime()-started
            assertEquals("A dead TLS candidate prevented fallback for ${elapsed}ms (HE=$he, accepted=${accepted.get()}, error=${error?.code})",true,arrived)
            if(!quicBlackhole)assertTrue("The broken IPv6 candidate was not exercised",accepted.get()>0)
            else {withTimeout(2000){while(quicAttempts.get()==0)delay(10)}}
            withTimeout(2000){while(title!="Healthy connection")delay(10)}
            assertEquals("Only the winning candidate may send the HTTP request",1,requests.get())
            // Alt-Svc priming can leave a healthy connection already being established.
            if(!quicBlackhole)assertTrue("A valid slow TLS handshake was abandoned",elapsed>=tlsDelay)
            android.util.Log.i("VeilConnectionTest","Connection fallback ${elapsed}ms HE=$he QUIC=$quicBlackhole")
            withContext(Dispatchers.Main){session.loadUri("javascript:void(document.forms[0].submit())")}
            withTimeout(3000+tlsDelay){while(title!="Posted once")delay(10)}
            assertEquals("Connection racing must not duplicate a POST",1,methods.count{it=="POST"})
            // A trusted certificate still cannot authenticate a name outside its wildcard.
            val wrongName="wrong.name.network-fixture.test"
            command(JSONObject().put("host",wrongName).put("addresses",JSONArray(listOf(healthyAddress))))
            withContext(Dispatchers.Main){session.loadUri("https://$wrongName:${healthy.localPort}/ready")}
            withTimeout(4000+tlsDelay){while(error==null)delay(10)}
            assertEquals(WebRequestError.ERROR_CATEGORY_SECURITY,error?.category)
            assertEquals("Wrong-name TLS must not send a request",1,requests.get())
            error=null
            // Removing fixture trust must restore certificate rejection on a fresh hostname.
            command(JSONObject().put("clear",true))
            val untrusted="untrusted-${System.nanoTime()}.network-fixture.test"
            command(JSONObject().put("host",untrusted).put("addresses",JSONArray(listOf(healthyAddress))))
            withContext(Dispatchers.Main){session.loadUri("https://$untrusted:${healthy.localPort}/ready")}
            withTimeout(4000){while(error==null)delay(10)}
            assertEquals(WebRequestError.ERROR_CATEGORY_SECURITY,error?.category)
            assertEquals("Untrusted TLS must not send a request",1,requests.get())
        }finally{
            if(port!=null)runCatching{command(JSONObject().put("clear",true))}
            withContext(Dispatchers.Main){
                session.stop()
                for(name in listOf("network.trr.mode","network.http.happy_eyeballs_enabled","network.http.happy_eyeballs_connection_attempt_delay_multiplier"))GeckoPreferenceController.clearGeckoUserPref(name).awaitValue()
                extension?.let{runtime.webExtensionController.uninstall(it).awaitValue()}
                activity.finish()
            }
            healthy.close();stalled.close();udp?.close();synchronized(sockets){sockets.forEach{runCatching{it.close()}}}
            healthyThread.join(500);stalledThread.join(500)
            udpThread?.join(500)
        }
    }

    private fun httpsAnswer(host:String,port:Int,addresses:List<String>):JSONArray {
        val record=java.io.ByteArrayOutputStream().apply {
            java.io.DataOutputStream(this).apply {
                writeShort(1);writeByte(0) // ServiceMode, same owner.
                writeShort(1);writeShort(6);write(byteArrayOf(2,104,51,2,104,50)) // h3, h2.
                writeShort(3);writeShort(2);writeShort(port)
                writeShort(4);writeShort(addresses.size*4)
                addresses.forEach { write(InetAddress.getByName(it).address) }
            }
        }.toByteArray()
        val packet=java.io.ByteArrayOutputStream().apply {
            java.io.DataOutputStream(this).apply {
                writeShort(0);writeShort(0x8180);writeShort(1);writeShort(1);writeShort(0);writeShort(0)
                host.split('.').forEach { val label=it.toByteArray(Charsets.US_ASCII);writeByte(label.size);write(label) };writeByte(0)
                writeShort(65);writeShort(1)
                writeShort(0xc00c);writeShort(65);writeShort(1);writeInt(60);writeShort(record.size);write(record)
            }
        }.toByteArray()
        return JSONArray(packet.map{it.toInt() and 255})
    }
}
