package io.github.jdubois.bootui.autoconfigure.transactions;

import io.github.jdubois.bootui.core.dto.TransactionRecordingRequest;
import io.github.jdubois.bootui.core.dto.TransactionReport;
import io.github.jdubois.bootui.engine.transactions.TransactionRecorder;
import java.util.function.BooleanSupplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationContext;
import org.springframework.util.ClassUtils;

/**
 * Shared read/clear/recording business logic for the BootUI Transactions panel, used by both the
 * servlet {@code TransactionsController} and the WebFlux {@code ReactiveTransactionsController}.
 * Both bindings expose the identical REST contract over the same framework-neutral
 * {@link TransactionRecorder}, and none of this logic touches a servlet, reactive, or
 * {@code spring-tx} type directly so {@code spring-tx} remains an optional dependency.
 */
public final class TransactionsControllerSupport {

    public static final String CONFIGURABLE_TRANSACTION_MANAGER =
            "org.springframework.transaction.ConfigurableTransactionManager";

    private static final String NOT_CONFIGURED = "Transaction capture is not configured";

    private TransactionsControllerSupport() {}

    public static boolean hasTransactionManager(ApplicationContext applicationContext) {
        if (applicationContext == null) {
            return false;
        }
        try {
            Class<?> type = ClassUtils.forName(CONFIGURABLE_TRANSACTION_MANAGER, applicationContext.getClassLoader());
            return applicationContext.getBeanNamesForType(type, true, false).length > 0;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    public static TransactionReport trace(
            ObjectProvider<TransactionRecorder> recorderProvider, BooleanSupplier transactionManagerPresent) {
        TransactionRecorder recorder = recorderProvider.getIfAvailable();
        if (recorder == null) {
            return TransactionReport.unavailable(NOT_CONFIGURED);
        }
        return report(recorder, transactionManagerPresent);
    }

    public static TransactionReport clear(
            ObjectProvider<TransactionRecorder> recorderProvider, BooleanSupplier transactionManagerPresent) {
        TransactionRecorder recorder = recorderProvider.getIfAvailable();
        if (recorder == null) {
            return TransactionReport.unavailable(NOT_CONFIGURED);
        }
        recorder.clear();
        return report(recorder, transactionManagerPresent);
    }

    public static TransactionReport recording(
            ObjectProvider<TransactionRecorder> recorderProvider,
            BooleanSupplier transactionManagerPresent,
            TransactionRecordingRequest request) {
        TransactionRecorder recorder = recorderProvider.getIfAvailable();
        if (recorder == null) {
            return TransactionReport.unavailable(NOT_CONFIGURED);
        }
        boolean enabled = (request == null || request.enabled() == null) ? !recorder.isRecording() : request.enabled();
        recorder.setRecording(enabled);
        return report(recorder, transactionManagerPresent);
    }

    private static TransactionReport report(TransactionRecorder recorder, BooleanSupplier transactionManagerPresent) {
        if (!recorder.isEnabled()) {
            return TransactionReport.unavailable(
                    "Transaction capture is disabled (set bootui.transactions.enabled=true in a trusted local"
                            + " profile).");
        }
        if (!transactionManagerPresent.getAsBoolean()) {
            return TransactionReport.unavailable("No configurable transaction manager bean is available");
        }
        return recorder.report();
    }
}
