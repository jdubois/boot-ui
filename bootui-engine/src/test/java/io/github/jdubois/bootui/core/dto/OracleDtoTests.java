package io.github.jdubois.bootui.core.dto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class OracleDtoTests {

    @Test
    void reportOwnsItsCollectionsAndKeepsUnknownTimestamps() {
        List<String> limitations = new ArrayList<>(List.of("partial"));
        OracleInsightReport report = new OracleInsightReport(
                true, "bounded", "NOT_READ", null, null, null, 0, null, null, limitations, false);
        limitations.clear();
        assertThat(report.limitations()).containsExactly("partial");
        assertThat(report.dataSources()).isEmpty();
        assertThat(report.diagnostics()).isEmpty();
        assertThat(report.readAt()).isNull();
        assertThatThrownBy(() -> report.limitations().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void allDatasourceListsAreImmutableDefensiveCopies() throws Exception {
        var constructor = OracleDataSourceDto.class.getDeclaredConstructors()[0];
        Object[] arguments = new Object[constructor.getParameterCount()];
        List<Object> mutable = new ArrayList<>();
        for (int index = 0; index < arguments.length; index++) {
            Class<?> type = constructor.getParameterTypes()[index];
            arguments[index] = type == boolean.class ? false : type == List.class ? mutable : null;
        }
        OracleDataSourceDto source = (OracleDataSourceDto) constructor.newInstance(arguments);
        mutable.add("must not leak");
        for (var component : OracleDataSourceDto.class.getRecordComponents()) {
            if (component.getType() == List.class) {
                @SuppressWarnings("unchecked")
                List<Object> list = (List<Object>) component.getAccessor().invoke(source);
                assertThat(list).isEmpty();
                assertThatThrownBy(() -> list.add("mutation")).isInstanceOf(UnsupportedOperationException.class);
            }
        }
    }

    @Test
    void exactUnsignedSignaturesAndUnknownTimingsRemainDistinctFromObservedZero() {
        OracleStatementDto statement = new OracleStatementDto(
                "8p4x9m2k1a0bc",
                "3948571029",
                "18446744073709551615",
                3,
                1,
                "APP",
                "SELECTED_SCHEMA",
                "SELECT ? FROM DUAL",
                "100",
                "5",
                "10",
                "100",
                10.0,
                12.5,
                0.125,
                null,
                0.0,
                null,
                null,
                "500",
                "0",
                null);
        assertThat(statement.forceMatchingSignature()).isEqualTo("18446744073709551615");
        assertThat(statement.cpuTimeMs()).isNull();
        assertThat(statement.userIoWaitMs()).isZero();
        assertThat(statement.diskReads()).isEqualTo("0");
        assertThat(statement.sorts()).isNull();
    }
}
