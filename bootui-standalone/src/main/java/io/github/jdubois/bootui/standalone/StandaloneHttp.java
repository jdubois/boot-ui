package io.github.jdubois.bootui.standalone;

import static io.github.jdubois.bootui.engine.web.HttpExchangesService.BootUiSelfPath.EXCLUDED_AT_CAPTURE;

import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.core.dto.HttpExchangesReport;
import io.github.jdubois.bootui.core.dto.HttpRoutesReport;
import io.github.jdubois.bootui.engine.retention.TieredCaptureBuffer;
import io.github.jdubois.bootui.engine.sqltrace.RouteTemplateResolver;
import io.github.jdubois.bootui.engine.web.HttpExchangeBuffer;
import io.github.jdubois.bootui.engine.web.HttpExchangesService;
import io.github.jdubois.bootui.engine.web.HttpRouteSummaryService;
import io.github.jdubois.bootui.engine.web.RequestSlowThreshold;
import java.util.List;

/** The application filter never sees requests to the independent console listener. */
record StandaloneHttp(HttpExchangeBuffer buffer, ValueExposure exposure) {
    static StandaloneHttp create(StandaloneSettings settings) {
        var source = settings.source();
        int capacity = source.positive("bootui.http-exchanges.max-exchanges", 200);
        int reserved = source.integer(
                "bootui.http-exchanges.reserved-share-percent", TieredCaptureBuffer.DEFAULT_RESERVED_SHARE_PERCENT);
        long slow = source.longValue("bootui.activity.request-slow-threshold-ms", RequestSlowThreshold.DEFAULT_MILLIS);
        return new StandaloneHttp(new HttpExchangeBuffer(capacity, reserved, slow), settings.valueExposure());
    }

    HttpExchangesReport exchanges(
            String query, String method, String status, String route, Integer offset, Integer limit) {
        var snapshot = buffer.retainedSnapshot();
        return new HttpExchangesService()
                .report(
                        snapshot.newestFirst(),
                        EXCLUDED_AT_CAPTURE,
                        true,
                        exposure,
                        RouteTemplateResolver.empty(),
                        query,
                        method,
                        status,
                        route,
                        offset,
                        limit,
                        snapshot.retention(buffer.slowThresholdMillis()));
    }

    HttpRoutesReport routes(Integer limit, String route) {
        var snapshot = buffer.retainedSnapshot();
        return new HttpRouteSummaryService()
                .summarize(
                        snapshot.newestFirst(),
                        EXCLUDED_AT_CAPTURE,
                        RouteTemplateResolver.empty(),
                        new HttpRouteSummaryService.ExchangeSource(
                                snapshot.capacity(),
                                snapshot.evicted(),
                                List.of(
                                        "Only declared servlet mappings are recorded here. Catch-all mappings group "
                                                + "multiple application routes. Extension mappings are ranked with a leading slash.")),
                        limit,
                        route);
    }
}
