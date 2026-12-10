package app.veil.download;

import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import app.veil.download.bt.AndroidTrackerModule;
import app.veil.download.bt.EncryptedTorrentUnit;
import app.veil.download.bt.EphemeralDhtModule;
import app.veil.download.bt.MetadataOnlyClientBuilder;
import bt.data.Storage;
import bt.data.StorageUnit;
import bt.data.file.FileSystemStorage;
import bt.Bt;
import bt.peer.IPeerRegistry;
import bt.net.InetPeer;
import bt.dht.DHTConfig;
import bt.metainfo.MetadataService;
import bt.metainfo.Torrent;
import bt.metainfo.TorrentFile;
import bt.runtime.BtClient;
import bt.runtime.BtRuntime;
import bt.runtime.Config;
import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

/** Runs against both debug and R8 release APKs, without depending on obfuscated app state. */
public class TorrentReleaseRuntimeTest {
    private int port() throws Exception { try (ServerSocket socket = new ServerSocket(0)) { return socket.getLocalPort(); } }
    @Test public void minifiedRuntimeKeepsInjectableServicesAndEncryptedStorage() throws Exception {
        assertTrue(android.os.Build.MODEL.toLowerCase().contains("sdk"));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Config config = new Config();
        config.setAcceptorAddress(InetAddress.getByName("127.0.0.1"));
        config.setAcceptorPort(port());
        DHTConfig dht = new DHTConfig(); dht.setListeningPort(port()); dht.setShouldUseRouterBootstrap(false);
        BtRuntime runtime = BtRuntime.builder().config(config).disableLocalServiceDiscovery()
                .module(new AndroidTrackerModule()).module(new EphemeralDhtModule(dht)).build();
        byte[] content = "release-fixture".getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream metadata = new ByteArrayOutputStream();
        metadata.write(("d4:infod6:lengthi" + content.length + "e4:name11:fixture.bin12:piece lengthi16384e6:pieces20:").getBytes(StandardCharsets.US_ASCII));
        metadata.write(MessageDigest.getInstance("SHA-1").digest(content)); metadata.write("ee".getBytes(StandardCharsets.US_ASCII));
        Torrent torrent = new MetadataService().fromByteArray(metadata.toByteArray());
        Storage storage = new Storage() {
            @Override public StorageUnit getUnit(Torrent t, TorrentFile f) { throw new AssertionError("Metadata-only parsing touched file storage"); }
            @Override public void flush() { }
        };
        AtomicBoolean fetched = new AtomicBoolean();
        BtClient client = new MetadataOnlyClientBuilder(runtime).torrent(() -> torrent).storage(storage)
                .afterTorrentFetched(t -> fetched.set(true)).build();
        File file = File.createTempFile("bt-release-", ".btpart", context.getCacheDir());
        byte[] key = new byte[32]; new java.security.SecureRandom().nextBytes(key);
        try {
            client.startAsync(state -> { }, 100).get(15, TimeUnit.SECONDS);
            assertTrue(fetched.get());
            try (EncryptedTorrentUnit unit = new EncryptedTorrentUnit(file, key, 0, content.length, count -> kotlin.Unit.INSTANCE)) {
                unit.writeBlock(ByteBuffer.wrap(content), 0);
                ByteBuffer decoded = ByteBuffer.allocate(content.length);
                unit.readBlock(decoded, 0); assertArrayEquals(content, decoded.array());
            }
        } finally {
            client.stop(); runtime.shutdown(); java.util.Arrays.fill(key, (byte)0); file.delete();
        }
    }
    @Test public void minifiedPeerTransferVerifiesAndDecryptsEveryByte() throws Exception {
        assertTrue(android.os.Build.MODEL.toLowerCase().contains("sdk"));
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        File root=new File(context.getCacheDir(),"bt-release-"+java.util.UUID.randomUUID());
        assertTrue(root.mkdirs());
        byte[] content=new byte[128*1024];
        for(int i=0;i<content.length;i++)content[i]=(byte)(i*17%251);
        File plain=new File(root,"fixture.bin");
        try(java.io.FileOutputStream output=new java.io.FileOutputStream(plain)){output.write(content);}
        ByteArrayOutputStream pieces=new ByteArrayOutputStream();
        for(int at=0;at<content.length;at+=16384)pieces.write(MessageDigest.getInstance("SHA-1").digest(java.util.Arrays.copyOfRange(content,at,at+16384)));
        ByteArrayOutputStream metadata=new ByteArrayOutputStream();
        metadata.write(("d4:infod6:lengthi"+content.length+"e4:name11:fixture.bin12:piece lengthi16384e6:pieces"+pieces.size()+":").getBytes(StandardCharsets.US_ASCII));
        metadata.write(pieces.toByteArray());metadata.write("ee".getBytes(StandardCharsets.US_ASCII));
        Torrent torrent=new MetadataService().fromByteArray(metadata.toByteArray());
        Config seedConfig=new Config();seedConfig.setAcceptorAddress(InetAddress.getByName("127.0.0.1"));seedConfig.setAcceptorPort(port());
        Config downloadConfig=new Config();downloadConfig.setAcceptorAddress(InetAddress.getByName("127.0.0.1"));downloadConfig.setAcceptorPort(port());
        BtRuntime seedRuntime=BtRuntime.builder().config(seedConfig).disableLocalServiceDiscovery().build();
        BtRuntime downloadRuntime=BtRuntime.builder().config(downloadConfig).disableLocalServiceDiscovery().build();
        byte[] key=new byte[32];new java.security.SecureRandom().nextBytes(key);
        File encrypted=new File(root,"encrypted.btpart");
        EncryptedTorrentUnit unit=new EncryptedTorrentUnit(encrypted,key,0,content.length,count->kotlin.Unit.INSTANCE);
        Storage storage=new Storage(){
            @Override public StorageUnit getUnit(Torrent t,TorrentFile f){return unit;}
            @Override public void flush(){unit.flush();}
        };
        BtClient seed=Bt.client(seedRuntime).torrent(()->torrent).storage(new FileSystemStorage(root.toPath())).build();
        downloadRuntime.service(bt.event.EventSource.class).onTorrentStarted(torrent.getTorrentId(),event->{
            downloadRuntime.service(IPeerRegistry.class).addPeer(torrent.getTorrentId(),InetPeer.build(seedConfig.getAcceptorAddress(),seedConfig.getAcceptorPort()));
        });
        BtClient download=Bt.client(downloadRuntime).torrent(()->torrent).storage(storage).stopWhenDownloaded().build();
        java.util.concurrent.CompletableFuture<Void> ready=new java.util.concurrent.CompletableFuture<>();
        try{
            seed.startAsync(state->{if(state.startedAsSeed())ready.complete(null);},100);
            ready.get(30,TimeUnit.SECONDS);
            download.startAsync(state->{},100).get(30,TimeUnit.SECONDS);
            try(EncryptedTorrentUnit reopened=new EncryptedTorrentUnit(encrypted,key,0,content.length,count->kotlin.Unit.INSTANCE)){
                ByteBuffer decoded=ByteBuffer.allocate(content.length);reopened.readBlock(decoded,0);assertArrayEquals(content,decoded.array());
            }
            assertTrue(encrypted.length()>content.length);
        }finally{
            download.stop();seed.stop();downloadRuntime.shutdown();seedRuntime.shutdown();unit.close();java.util.Arrays.fill(key,(byte)0);
            plain.delete();encrypted.delete();root.delete();
        }
    }
}
