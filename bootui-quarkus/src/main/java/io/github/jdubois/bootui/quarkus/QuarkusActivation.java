package io.github.jdubois.bootui.quarkus;

import io.quarkus.runtime.ImageMode;
import io.quarkus.runtime.LaunchMode;

/**
 * Quarkus 3 activation seam: production ({@link LaunchMode#NORMAL}) remains unconditionally dark,
 * and build-time wiring omits capture hooks in normal mode, so {@link #isNativeInactive()} is
 * always {@code false}.
 */
public final class QuarkusActivation {

    private QuarkusActivation() {}

    public static boolean isActive(LaunchMode launchMode) {
        return launchMode != LaunchMode.NORMAL;
    }

    public static boolean isJvmDevelopment(LaunchMode mode) {
        return mode == LaunchMode.DEVELOPMENT && ImageMode.current() == ImageMode.JVM;
    }

    public static boolean isNativeInactive() {
        return false;
    }
}
