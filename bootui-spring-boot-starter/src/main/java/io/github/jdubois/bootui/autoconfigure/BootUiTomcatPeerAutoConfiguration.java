package io.github.jdubois.bootui.autoconfigure;

import io.github.jdubois.bootui.autoconfigure.safety.ServletPeerAddress;
import io.github.jdubois.bootui.engine.safety.TailnetIdentity;
import jakarta.servlet.ServletException;
import java.io.IOException;
import org.apache.catalina.Engine;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.core.StandardService;
import org.apache.catalina.valves.ValveBase;
import org.springframework.boot.actuate.autoconfigure.web.ManagementContextConfiguration;
import org.springframework.boot.actuate.autoconfigure.web.ManagementContextType;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;

@AutoConfiguration
@ManagementContextConfiguration(value = ManagementContextType.ANY, proxyBeanMethods = false)
@ConditionalOnClass(name = "org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Conditional(BootUiActivationCondition.class)
public class BootUiTomcatPeerAutoConfiguration {

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> bootUiTomcatPeerCustomizer() {
        return factory -> factory.addConnectorCustomizers(connector -> {
            // Boot installs RemoteIpValve ahead of factory engine valves. Capture marker presence
            // when Tomcat attaches the engine, before that valve can consume X-Forwarded-For.
            var service = connector.getService();
            if (service.getContainer() != null) {
                service.getContainer().getPipeline().addValve(new PeerValve());
            } else if (service instanceof StandardService standard) {
                standard.addPropertyChangeListener(event -> {
                    if ("container".equals(event.getPropertyName()) && event.getNewValue() instanceof Engine engine) {
                        engine.getPipeline().addValve(new PeerValve());
                    }
                });
            }
        });
    }

    static final class PeerValve extends ValveBase {

        PeerValve() {
            super(true);
        }

        @Override
        public void invoke(Request request, Response response) throws IOException, ServletException {
            // Unlike getRemoteAddr(), getPeerAddr() is not rewritten by RemoteIpValve or PROXY protocol.
            request.setAttribute(ServletPeerAddress.ATTRIBUTE, request.getPeerAddr());
            boolean forwardedFor = request.getHeader("X-Forwarded-For") != null;
            boolean forwardedHost = request.getHeader("X-Forwarded-Host") != null;
            if (forwardedFor || forwardedHost || request.getHeader("Forwarded") != null) {
                request.setAttribute(
                        ServletPeerAddress.PROXY_MARKER,
                        forwardedFor && forwardedHost ? TailnetIdentity.FORWARDED_PAIR : TailnetIdentity.PROXY);
            }
            getNext().invoke(request, response);
        }
    }
}
