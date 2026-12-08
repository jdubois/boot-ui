package io.github.jdubois.bootui.engine.startup;

/**
 * Framework facts an adapter knows about the application's start-up; each is {@code null} when unknown.
 *
 * @param lazyInitialization whether global lazy bean initialization is enabled
 * @param jspEngine whether a servlet application has the Jasper JSP engine on its classpath
 * @param tldSkipPatternsConfigured whether additional Tomcat TLD skip patterns are configured
 * @param startupDurationMs the time the application took to become ready, in milliseconds
 */
public record StartupCheckContext(
        Boolean lazyInitialization, Boolean jspEngine, Boolean tldSkipPatternsConfigured, Long startupDurationMs) {

    /** A context for a runtime that knows none of the framework facts. */
    public static StartupCheckContext unknown() {
        return new StartupCheckContext(null, null, null, null);
    }
}
