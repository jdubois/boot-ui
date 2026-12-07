package io.github.jdubois.bootui.quarkus.web;

import io.github.jdubois.bootui.engine.javaagent.AgentRequestValues;
import io.github.jdubois.bootui.quarkus.correlation.QuarkusRequestCorrelation;
import io.github.jdubois.bootui.spi.CorrelationContext;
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
        try {
            if (entity != null && AgentRequestValues.active()) {
                CorrelationContext correlation = QuarkusRequestCorrelation.current();
                if (!correlation.bootUi() && correlation.requestId() != null) {
                    AgentRequestValues.Values values =
                            new AgentRequestValues.Values().addStructuredObject(null, entity);
                    if (!values.isEmpty()) {
                        AgentRequestValues.begin(correlation.requestId(), values);
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Diagnostics only; return deserialized entity untouched.
        }
        return entity;
    }
}
