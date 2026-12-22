package io.github.jdubois.bootui.quarkus4;

import io.github.jdubois.bootui.quarkus4.nativeconsole.BootUiNativeActivation;
import io.quarkus.runtime.ImageMode;
import io.quarkus.runtime.LaunchMode;

/**
 * Quarkus 4 activation seam: delegates to {@link BootUiNativeActivation} so shared runtime filters
 * and handlers stay dormant in normal JVM mode and in native images unless explicitly activated at
 * runtime in a local non-production profile.
 */
public final class QuarkusActivation {

    private QuarkusActivation() {}

    public static boolean isActive(LaunchMode launchMode) {
        return BootUiNativeActivation.isActive(launchMode);
    }

    public static boolean isJvmDevelopment(LaunchMode mode) {
        return mode == LaunchMode.DEVELOPMENT && ImageMode.current() == ImageMode.JVM;
    }

    public static boolean isNativeInactive() {
        return BootUiNativeActivation.isNativeInactive();
    }
}
