package io.github.jdubois.bootui.core.dto;

import java.util.List;

/** Local licence evidence; an empty list means no licence was established. */
public record DependencyLicensesDto(List<DependencyLicenseDto> entries, boolean incomplete) {

    public DependencyLicensesDto {
        entries = DtoCollections.immutableCopy(entries);
    }

    public static DependencyLicensesDto unknown() {
        return new DependencyLicensesDto(List.of(), false);
    }
}
