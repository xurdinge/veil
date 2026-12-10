package app.veil.download.bt;

import bt.BtClientBuilder;
import bt.processor.ProcessingContext;
import bt.processor.listener.ListenerSource;
import bt.processor.listener.ProcessingEvent;

/** Stop the processor after metadata, before any data descriptor or peer transfer is created. */
public final class MetadataOnlyClientBuilder extends BtClientBuilder {
    public MetadataOnlyClientBuilder(bt.runtime.BtRuntime runtime) {
        super();
        runtime(runtime);
    }
    @Override
    protected <C extends ProcessingContext> void collectStageListeners(ListenerSource<C> source) {
        super.collectStageListeners(source);
        source.addListener(ProcessingEvent.TORRENT_FETCHED, (context, next) -> null);
    }
}
