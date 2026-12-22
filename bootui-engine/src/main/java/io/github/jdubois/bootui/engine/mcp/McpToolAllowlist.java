package io.github.jdubois.bootui.engine.mcp;

import java.util.HashSet;
import java.util.Set;

/** Startup policy for the MCP transport, independent of the shared MCP/CLI registry. */
public final class McpToolAllowlist {
    public static final String PROPERTY = "bootui.mcp.allowlist";
    public static final McpToolAllowlist UNRESTRICTED = new McpToolAllowlist(Set.of());

    private final Set<String> names;

    private McpToolAllowlist(Set<String> names) {
        this.names = Set.copyOf(names);
    }

    /** Only an absent property is unrestricted. Never discard a malformed entry or echo its value. */
    public static McpToolAllowlist parse(String value) {
        if (value == null) {
            return UNRESTRICTED;
        }
        Set<String> names = new HashSet<>();
        String[] entries = value.split(",", -1);
        for (int i = 0; i < entries.length; i++) {
            String name = entries[i].strip();
            if (McpToolCatalog.byName(name).isEmpty()) {
                throw new IllegalArgumentException(PROPERTY + ": " + (name.isEmpty() ? "empty" : "unknown")
                        + " tool at position " + (i + 1) + ". Use comma-separated exact MCP tool names.");
            }
            names.add(name);
        }
        return new McpToolAllowlist(names);
    }

    public static IllegalArgumentException invalidShape() {
        return new IllegalArgumentException(
                PROPERTY + " must be one comma-separated string of exact MCP tool names, not a list or map.");
    }

    boolean restricted() {
        return this != UNRESTRICTED;
    }

    boolean permits(String name) {
        return !restricted() || names.contains(name);
    }
}
