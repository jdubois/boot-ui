package io.github.jdubois.bootui.engine.fake;

import java.util.function.LongSupplier;

/** A BootUI engine recorder outside the bridge, reporting a matched sink as the engine's checks do. */
public final class SinkRecorder {

    private SinkRecorder() {}

    public static long record(LongSupplier frames) {
        return frames.getAsLong();
    }
}
