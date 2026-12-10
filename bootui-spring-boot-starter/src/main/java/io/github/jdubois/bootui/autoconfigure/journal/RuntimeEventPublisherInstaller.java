package io.github.jdubois.bootui.autoconfigure.journal;

import io.github.jdubois.bootui.autoconfigure.BootUiProperties;
import io.github.jdubois.bootui.autoconfigure.web.BootUiHttpExchangeRepository;
import io.github.jdubois.bootui.autoconfigure.web.HttpExchangeTraceRegistry;
import io.github.jdubois.bootui.engine.journal.JournalAggregates;
import io.github.jdubois.bootui.engine.journal.JournalListener;
import io.github.jdubois.bootui.engine.journal.RuntimeEventPublisher;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.pentesting.PentestTargetCatalog;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;

/**
 * Binds aggregates before Spring exposes the journal to any recorder, then starts its GC and resource producers.
 * This also covers application-supplied journals and aggregates. Both web stacks install the journal on each recorder
 * as it is created, so its first event reaches the aggregates. A recorder created without a journal, as in a test
 * slice, keeps publishing nothing.
 */
public final class RuntimeEventPublisherInstaller implements BeanPostProcessor {

    private final ObjectProvider<RuntimeJournal> journal;
    private final ObjectProvider<JournalAggregates> aggregates;
    private final ObjectProvider<BootUiProperties> properties;
    private final Set<JournalListener> auxiliaryListeners = new CopyOnWriteArraySet<>();

    public RuntimeEventPublisherInstaller(
            ObjectProvider<RuntimeJournal> journal,
            ObjectProvider<JournalAggregates> aggregates,
            ObjectProvider<BootUiProperties> properties) {
        this.journal = journal;
        this.aggregates = aggregates;
        this.properties = properties;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof RuntimeJournal created) {
            try {
                JournalAggregates listener = aggregates.getObject();
                created.addListener(listener);
                for (JournalListener aux : auxiliaryListeners) {
                    if (created.isOpen()) {
                        created.addListener(aux);
                    }
                }
                created.startGcSource();
                created.startResourceSampler(
                        properties.getObject().getResources().toSettings(), listener.resourceTrack());
            } catch (RuntimeException | Error failure) {
                created.close();
                throw failure;
            }
        }
        if ((bean instanceof BootUiHttpExchangeRepository
                        || bean instanceof HttpExchangeTraceRegistry
                        || bean instanceof PentestTargetCatalog)
                && bean instanceof JournalListener listener
                && auxiliaryListeners.add(listener)) {
            RuntimeJournal available = journal.getIfAvailable();
            if (available != null && available.isOpen()) {
                available.addListener(listener);
            }
        }
        if (bean instanceof RuntimeEventPublisher publisher) {
            RuntimeJournal available = journal.getIfAvailable();
            if (available != null) {
                publisher.setRuntimeEventSink(available);
            }
        }
        return bean;
    }
}
