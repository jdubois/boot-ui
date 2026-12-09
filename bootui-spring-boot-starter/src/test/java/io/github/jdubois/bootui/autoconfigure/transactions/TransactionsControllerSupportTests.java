package io.github.jdubois.bootui.autoconfigure.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.jdubois.bootui.core.dto.TransactionRecordingRequest;
import io.github.jdubois.bootui.core.dto.TransactionReport;
import io.github.jdubois.bootui.engine.transactions.TransactionRecorder;
import io.github.jdubois.bootui.engine.transactions.TransactionRecorder.Status;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class TransactionsControllerSupportTests {

    @Test
    void traceReportsUnavailableWhenRecorderIsAbsent() {
        TransactionReport report = TransactionsControllerSupport.trace(provider(null), () -> true);

        assertThat(report.available()).isFalse();
        assertThat(report.unavailableReason()).isEqualTo("Transaction capture is not configured");
    }

    @Test
    void traceReportsUnavailableWhenRecorderIsDisabled() {
        TransactionRecorder recorder = new TransactionRecorder(false, true, 10, 100, 100, null);
        TransactionReport report = TransactionsControllerSupport.trace(provider(recorder), () -> true);

        assertThat(report.available()).isFalse();
        assertThat(report.unavailableReason()).contains("disabled");
    }

    @Test
    void traceReportsUnavailableWhenNoTransactionManagerBeanExists() {
        TransactionRecorder recorder = new TransactionRecorder(true, true, 10, 100, 100, null);
        TransactionReport report = TransactionsControllerSupport.trace(provider(recorder), () -> false);

        assertThat(report.available()).isFalse();
        assertThat(report.unavailableReason()).isEqualTo("No configurable transaction manager bean is available");
    }

    @Test
    void traceReturnsTheRecorderReportWhenAvailable() {
        TransactionRecorder recorder = new TransactionRecorder(true, true, 10, 100, 100, null);
        long id = recorder.beginTransaction("Service.method", false, "READ_COMMITTED", "main", null);
        recorder.completeTransaction(id, Status.COMMITTED, null);

        TransactionReport report = TransactionsControllerSupport.trace(provider(recorder), () -> true);

        assertThat(report.available()).isTrue();
        assertThat(report.entries()).hasSize(1);
    }

    @Test
    void clearEmptiesTheBuffer() {
        TransactionRecorder recorder = new TransactionRecorder(true, true, 10, 100, 100, null);
        long id = recorder.beginTransaction("Service.method", false, "READ_COMMITTED", "main", null);
        recorder.completeTransaction(id, Status.COMMITTED, null);

        TransactionReport report = TransactionsControllerSupport.clear(provider(recorder), () -> true);

        assertThat(report.available()).isTrue();
        assertThat(report.entries()).isEmpty();
    }

    @Test
    void clearReportsUnavailableWhenRecorderIsAbsent() {
        TransactionReport report = TransactionsControllerSupport.clear(provider(null), () -> true);

        assertThat(report.available()).isFalse();
    }

    @Test
    void recordingTogglesWhenNoExplicitValueIsGiven() {
        TransactionRecorder recorder = new TransactionRecorder(true, true, 10, 100, 100, null);

        TransactionsControllerSupport.recording(provider(recorder), () -> true, new TransactionRecordingRequest(null));
        assertThat(recorder.isRecording()).isFalse();

        TransactionsControllerSupport.recording(provider(recorder), () -> true, new TransactionRecordingRequest(null));
        assertThat(recorder.isRecording()).isTrue();
    }

    @Test
    void recordingSetsExplicitValueWhenGiven() {
        TransactionRecorder recorder = new TransactionRecorder(true, true, 10, 100, 100, null);

        TransactionsControllerSupport.recording(provider(recorder), () -> true, new TransactionRecordingRequest(false));
        assertThat(recorder.isRecording()).isFalse();
    }

    @Test
    void recordingReportsUnavailableWhenRecorderIsAbsent() {
        TransactionReport report = TransactionsControllerSupport.recording(
                provider(null), () -> true, new TransactionRecordingRequest(true));

        assertThat(report.available()).isFalse();
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        when(provider.stream())
                .thenAnswer(
                        ignored -> value == null ? java.util.stream.Stream.empty() : java.util.stream.Stream.of(value));
        return provider;
    }
}
