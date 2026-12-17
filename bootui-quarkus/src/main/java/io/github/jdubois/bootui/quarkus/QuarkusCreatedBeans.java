package io.github.jdubois.bootui.quarkus;

import io.quarkus.arc.Arc;
import io.quarkus.arc.ArcContainer;
import io.quarkus.arc.InjectableContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Singleton;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** Reads already-created contextual instances without resolving lazy CDI beans. */
final class QuarkusCreatedBeans {

    private static final List<Class<? extends Annotation>> SCOPES = List.of(Singleton.class, ApplicationScoped.class);

    private QuarkusCreatedBeans() {}

    static List<Object> matching(Predicate<Object> wanted) {
        ArcContainer container = Arc.container();
        if (container == null) {
            return List.of();
        }
        List<Object> matches = new ArrayList<>();
        for (Class<? extends Annotation> scope : SCOPES) {
            InjectableContext context = container.getActiveContext(scope);
            if (context == null) {
                continue;
            }
            for (Object instance : context.getState().getContextualInstances().values()) {
                if (wanted.test(instance)) {
                    matches.add(instance);
                }
            }
        }
        return matches;
    }
}
