package io.github.jdubois.bootui.core.dto;

/** Fixed allow-listed operational parameter or NLS session-versus-database comparison entry. */
public record OracleSettingDto(
        String name, String value, String databaseValue, String scope, String source, boolean modified) {}
