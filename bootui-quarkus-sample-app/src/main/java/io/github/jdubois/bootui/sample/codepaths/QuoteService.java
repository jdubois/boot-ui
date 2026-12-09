package io.github.jdubois.bootui.sample.codepaths;

import jakarta.enterprise.context.ApplicationScoped;

/** The bean layer between the quote route and its slow pricing ({@code docs/PLAN-v2.md} §5.14). */
@ApplicationScoped
public class QuoteService {

    private final SlowPricingService pricing;

    public QuoteService(SlowPricingService pricing) {
        this.pricing = pricing;
    }

    /** A quote for {@code sku}, in cents. */
    public Quote quote(String sku) {
        int cents = pricing.quote(sku);
        if (sku != null && sku.startsWith("audit-")) {
            cents += pricing.audit(sku);
        } else if (sku != null && sku.startsWith("discount-")) {
            cents = Math.max(1, cents - pricing.applyDiscount(sku));
        }
        return new Quote(sku, cents);
    }

    /** A price quote. */
    public record Quote(String sku, int cents) {}
}
