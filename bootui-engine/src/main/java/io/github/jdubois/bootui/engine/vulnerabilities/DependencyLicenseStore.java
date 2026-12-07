package io.github.jdubois.bootui.engine.vulnerabilities;

import io.github.jdubois.bootui.core.dto.DependencyLicenseDto;
import io.github.jdubois.bootui.core.dto.DependencyLicensesDto;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Bounded build-time licence evidence for runtimes that cannot enumerate their JARs. */
public final class DependencyLicenseStore {

    public static final String RESOURCE_NAME = "META-INF/bootui/dependency-licenses.bin";
    public static final int MAX_DEPENDENCIES = 10_000;
    public static final int MAX_RESOURCE_BYTES = 4 * 1024 * 1024;
    private static final int MAGIC = 0x42554c49;
    private static final int VERSION = 1;
    private static final int MAX_KEY_LENGTH = 512;
    private static final System.Logger LOGGER = System.getLogger(DependencyLicenseStore.class.getName());
    private static final Set<String> SOURCES =
            Set.of(LocalLicenseEvidence.POM, LocalLicenseEvidence.ADJACENT_POM, LocalLicenseEvidence.MANIFEST);
    private static final Set<String> CATEGORIES = Set.of(
            LocalLicenseEvidence.PERMISSIVE,
            LocalLicenseEvidence.WEAK_COPYLEFT,
            LocalLicenseEvidence.STRONG_COPYLEFT,
            LocalLicenseEvidence.NETWORK_COPYLEFT,
            LocalLicenseEvidence.OTHER_UNKNOWN);

    private DependencyLicenseStore() {}

    public record Capture(Map<String, DependencyLicensesDto> entries, boolean incomplete) {
        public Capture {
            entries = Collections.unmodifiableMap(new LinkedHashMap<>(entries));
        }
    }

    public static byte[] encode(Map<String, DependencyLicensesDto> evidence) throws IOException {
        return encode(new Capture(evidence, false));
    }

    public static byte[] encode(Capture capture) throws IOException {
        ByteArrayOutputStream records = new ByteArrayOutputStream();
        int count = 0;
        int omitted = 0;
        for (Map.Entry<String, DependencyLicensesDto> item : capture.entries().entrySet()) {
            DependencyLicensesDto licenses = item.getValue();
            if (licenses.entries().isEmpty() && !licenses.incomplete()) {
                continue;
            }
            if (!valid(item.getKey(), MAX_KEY_LENGTH)) {
                omitted++;
                continue;
            }
            ByteArrayOutputStream record = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(record)) {
                writeRecord(output, item.getKey(), licenses);
            }
            if (count >= MAX_DEPENDENCIES || records.size() + record.size() + 13 > MAX_RESOURCE_BYTES) {
                omitted++;
                continue;
            }
            record.writeTo(records);
            count++;
        }
        if (omitted > 0) {
            LOGGER.log(
                    System.Logger.Level.WARNING,
                    "Licence capture reached its resource limit; {0} dependencies retain unknown evidence",
                    omitted);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(records.size() + 13);
        try (DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeInt(MAGIC);
            output.writeInt(VERSION);
            output.writeInt(count);
            output.writeBoolean(capture.incomplete() || omitted > 0);
            records.writeTo(output);
        }
        return bytes.toByteArray();
    }

    public static Capture read(InputStream source) throws IOException {
        byte[] bytes = source.readNBytes(MAX_RESOURCE_BYTES + 1);
        if (bytes.length > MAX_RESOURCE_BYTES) {
            throw new IOException("Licence resource exceeds its size limit");
        }
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (input.readInt() != MAGIC || input.readInt() != VERSION) {
                throw new IOException("Invalid licence resource header");
            }
            int count = input.readInt();
            if (count < 0 || count > MAX_DEPENDENCIES) {
                throw new IOException("Invalid licence resource count");
            }
            boolean captureIncomplete = input.readBoolean();
            Map<String, DependencyLicensesDto> result = new LinkedHashMap<>();
            for (int i = 0; i < count; i++) {
                String key = input.readUTF();
                boolean incomplete = input.readBoolean();
                int entryCount = input.readInt();
                if (!valid(key, MAX_KEY_LENGTH) || entryCount < 0 || entryCount > LocalLicenseEvidence.MAX_ENTRIES) {
                    throw new IOException("Invalid licence resource entry");
                }
                List<DependencyLicenseDto> entries = new ArrayList<>();
                for (int j = 0; j < entryCount; j++) {
                    String value = input.readUTF();
                    String id = input.readBoolean() ? input.readUTF() : null;
                    String category = input.readUTF();
                    String origin = input.readUTF();
                    validateEntry(value, id, category, origin);
                    entries.add(new DependencyLicenseDto(value, id, category, origin));
                }
                if (result.putIfAbsent(key, new DependencyLicensesDto(entries, incomplete)) != null) {
                    throw new IOException("Duplicate licence resource coordinate");
                }
            }
            if (input.read() != -1) {
                throw new IOException("Unexpected trailing licence resource data");
            }
            return new Capture(result, captureIncomplete);
        }
    }

    private static void writeRecord(DataOutputStream output, String key, DependencyLicensesDto evidence)
            throws IOException {
        if (!valid(key, MAX_KEY_LENGTH) || evidence.entries().size() > LocalLicenseEvidence.MAX_ENTRIES) {
            throw new IOException("Invalid licence capture");
        }
        output.writeUTF(key);
        output.writeBoolean(evidence.incomplete());
        output.writeInt(evidence.entries().size());
        for (DependencyLicenseDto entry : evidence.entries()) {
            validateEntry(entry.value(), entry.spdxId(), entry.category(), entry.source());
            output.writeUTF(entry.value());
            output.writeBoolean(entry.spdxId() != null);
            if (entry.spdxId() != null) {
                output.writeUTF(entry.spdxId());
            }
            output.writeUTF(entry.category());
            output.writeUTF(entry.source());
        }
    }

    private static void validateEntry(String value, String id, String category, String source) throws IOException {
        if (!valid(value, LocalLicenseEvidence.MAX_VALUE_LENGTH)
                || id != null && !valid(id, 80)
                || !CATEGORIES.contains(category)
                || !SOURCES.contains(source)) {
            throw new IOException("Invalid licence evidence");
        }
    }

    private static boolean valid(String value, int maxLength) {
        return value != null
                && !value.isBlank()
                && value.length() <= maxLength
                && value.codePoints().noneMatch(Character::isISOControl);
    }
}
