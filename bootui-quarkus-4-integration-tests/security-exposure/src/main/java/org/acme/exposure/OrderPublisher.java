package org.acme.exposure;

import io.quarkus.arc.Unremovable;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;

/** Wires the real smallrye-kafka "orders" channel; nothing is ever sent, so no broker is contacted. */
@ApplicationScoped
@Unremovable
public class OrderPublisher {

    @Inject
    @Channel("orders")
    Emitter<String> orders;

    public boolean wired() {
        return orders != null && !orders.isCancelled();
    }
}
