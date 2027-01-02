package io.github.jdubois.bootui.core.dto;

/** Snapshot of an explicit check. Never included in remote status. */
public record TailscaleCheck(
        long checkedAt,
        String source,
        String connection,
        String login,
        String displayName,
        String hostname,
        Boolean hostAllowed,
        boolean temporaryHost,
        Boolean magicDns,
        Boolean serve,
        Boolean funnel,
        Integer httpsPort,
        String checkId,
        String message) {}
