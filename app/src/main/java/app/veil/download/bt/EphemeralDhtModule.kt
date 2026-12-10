package app.veil.download.bt

import bt.dht.*
import bt.module.ProtocolModule
import bt.module.ServiceModule
import bt.protocol.handler.PortMessageHandler
import com.google.inject.Binder
import com.google.inject.Module

/** Same BEP-5 protocol bindings as upstream, with a non-persistent service. */
internal class EphemeralDhtModule(private val config:DHTConfig):Module {
    override fun configure(binder:Binder){
        binder.bind(DHTConfig::class.java).toInstance(config)
        ServiceModule.extend(binder).addPeerSourceFactory(DHTPeerSourceFactory::class.java)
        ProtocolModule.extend(binder).addHandshakeHandler(DHTHandshakeHandler::class.java)
        ProtocolModule.extend(binder).addMessageHandler(PortMessageHandler.PORT_ID,PortMessageHandler::class.java)
        binder.bind(DHTService::class.java).to(EphemeralDhtService::class.java).asEagerSingleton()
    }
}
