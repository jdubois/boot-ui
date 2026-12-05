package io.github.jdubois.bootui.autoconfigure.restapi;

import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.config.SingletonBeanRegistry;

/** Finds a unique already-held singleton without invoking bean or factory type callbacks. */
public final class ExposureSingletons {
    private static final int MAX_SINGLETONS = 5000;

    private ExposureSingletons() {}

    public static <T> T unique(SingletonBeanRegistry singletons, Class<T> type) {
        if (singletons == null || singletons.getSingletonCount() > MAX_SINGLETONS) return null;
        String[] names = singletons.getSingletonNames();
        if (names.length > MAX_SINGLETONS) return null;
        T candidate = null;
        for (String name : names) {
            Object value = singletons.containsSingleton(name) ? singletons.getSingleton(name) : null;
            if (value instanceof FactoryBean<?> || !type.isInstance(value)) continue;
            if (candidate != null) return null;
            candidate = type.cast(value);
        }
        return candidate;
    }
}
