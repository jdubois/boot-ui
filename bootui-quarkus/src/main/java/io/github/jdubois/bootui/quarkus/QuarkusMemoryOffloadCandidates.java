package io.github.jdubois.bootui.quarkus;

import io.github.jdubois.bootui.spi.IdleReclaimable;
import io.github.jdubois.bootui.spi.LowFootprintSuspendable;
import io.github.jdubois.bootui.spi.MemoryOffloadable;
import java.util.List;

/**
 * The {@link MemoryOffloadable} beans ArC has already created, for <b>Free BootUI memory</b>.
 *
 * <p>It reads the instances held by the singleton and application contexts instead of resolving beans by type, so it
 * never creates a capture store nor links an optional integration whose capability is absent. BootUI's stores are
 * {@code @Singleton} producers; the application scope is read too so a store declared that way is not missed.</p>
 */
public final class QuarkusMemoryOffloadCandidates {

    private QuarkusMemoryOffloadCandidates() {}

    static List<Object> created() {
        return QuarkusCreatedBeans.matching(instance -> instance instanceof MemoryOffloadable);
    }

    /**
     * The created components low-footprint mode can pause: {@link LowFootprintSuspendable} ones and {@link
     * IdleReclaimable} ones the engine wraps. Read the same way, so it never creates a lazy store.
     */
    static List<Object> createdLowFootprint() {
        return QuarkusCreatedBeans.matching(
                instance -> instance instanceof LowFootprintSuspendable || instance instanceof IdleReclaimable);
    }

    /** Returns an already-created singleton/application-scoped instance of {@code type}, or {@code null} without instantiating it. */
    public static <T> T findCreated(Class<T> type) {
        if (type == null) {
            return null;
        }
        List<Object> created = QuarkusCreatedBeans.matching(type::isInstance);
        return created.isEmpty() ? null : type.cast(created.get(0));
    }
}
