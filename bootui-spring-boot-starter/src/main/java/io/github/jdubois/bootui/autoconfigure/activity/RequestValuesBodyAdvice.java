package io.github.jdubois.bootui.autoconfigure.activity;

import io.github.jdubois.bootui.engine.correlation.BootUiCorrelation;
import io.github.jdubois.bootui.engine.javaagent.AgentRequestValues;
import io.github.jdubois.bootui.spi.CorrelationContext;
import java.lang.reflect.Type;
import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

/**
 * Hands already-bound {@code @RequestBody} string/JSON/map/record values to the BootUI agent's request value holder
 * after Spring MVC has finished reading the input stream, so no raw body stream is ever consumed or buffered by
 * BootUI. Sensitive field names are filtered by {@link AgentRequestValues.Values}.
 */
@ControllerAdvice
public final class RequestValuesBodyAdvice extends RequestBodyAdviceAdapter implements Ordered {

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public boolean supports(
            MethodParameter methodParameter, Type targetType, Class<? extends HttpMessageConverter<?>> converterType) {
        return AgentRequestValues.enabled();
    }

    @Override
    public Object afterBodyRead(
            Object body,
            HttpInputMessage inputMessage,
            MethodParameter parameter,
            Type targetType,
            Class<? extends HttpMessageConverter<?>> converterType) {
        try {
            if (AgentRequestValues.active() && body != null) {
                CorrelationContext correlation = BootUiCorrelation.current();
                if (!correlation.bootUi() && correlation.sampled() && correlation.requestId() != null) {
                    AgentRequestValues.Values values = new AgentRequestValues.Values()
                            .assessment(inputMessage.getHeaders().getFirst(AgentRequestValues.ASSESSMENT_HEADER))
                            .addStructuredObject(null, body);
                    if (!values.isEmpty() && AgentRequestValues.begin(correlation.requestId(), values)) {
                        var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
                        if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes sra) {
                            sra.getRequest()
                                    .setAttribute(RequestCorrelationFilter.REQUEST_VALUES_ATTRIBUTE, Boolean.TRUE);
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Diagnostics only; return the bound body untouched.
        }
        return body;
    }
}
