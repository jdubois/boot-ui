package io.github.jdubois.bootui.quarkus4.web;

import io.github.jdubois.bootui.engine.javaagent.AgentRequestValues;
import io.github.jdubois.bootui.quarkus4.correlation.QuarkusRequestCorrelation;
import io.github.jdubois.bootui.quarkus4.nativeconsole.BootUiNativeActivation;
import io.github.jdubois.bootui.spi.CorrelationContext;
import io.quarkus.runtime.ImageMode;
import jakarta.annotation.Priority;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.ext.Provider;
import jakarta.ws.rs.ext.ReaderInterceptor;
import jakarta.ws.rs.ext.ReaderInterceptorContext;
import java.io.IOException;

/**
 * Observes already-deserialized JAX-RS request entities ({@code String}, {@code Map}, {@code Record}) after
 * {@code context.proceed()} completes, feeding non-sensitive string fields to {@link AgentRequestValues} without ever
 * touching or consuming the underlying input stream.
 */
@Provider
@Priority(Priorities.USER + 100)
public class QuarkusRequestValuesBodyInterceptor implements ReaderInterceptor {

    @Override
    public Object aroundReadFrom(ReaderInterceptorContext context) throws IOException, WebApplicationException {
        Object entity = context.proceed();
        if (BootUiNativeActivation.isNativeInactive() || ImageMode.current() == ImageMode.NATIVE_RUN) {
            return entity;
        }
        try {
            if (entity != null && AgentRequestValues.active()) {
                CorrelationContext correlation = QuarkusRequestCorrelation.current();
                if (!correlation.bootUi() && correlation.sampled() && correlation.requestId() != null) {
                    AgentRequestValues.Values values = new AgentRequestValues.Values()
                            .assessment(context.getHeaders().getFirst(AgentRequestValues.ASSESSMENT_HEADER))
                            .addStructuredObject(null, entity);
                    if (!values.isEmpty()) {
                        String requestId = correlation.requestId();
                        var rr = org.jboss.resteasy.reactive.server.core.CurrentRequestManager.get();
                        io.vertx.ext.web.RoutingContext routing =
                                rr != null ? rr.serverRequest().unwrap(io.vertx.ext.web.RoutingContext.class) : null;
                        if (routing != null) {
                            routing.addEndHandler(ended -> AgentRequestValues.end(requestId));
                            AgentRequestValues.begin(requestId, values);
                            var response = routing.response();
                            if (response != null && (response.ended() || response.closed())) {
                                AgentRequestValues.end(requestId);
                            }
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Diagnostics only; return deserialized entity untouched.
        }
        return entity;
    }
}
