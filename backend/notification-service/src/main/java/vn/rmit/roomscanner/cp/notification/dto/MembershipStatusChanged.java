package vn.rmit.roomscanner.cp.notification.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.Map;
import java.util.UUID;


//Payload of {@code membership.status.changed}, limited to the fields Notification uses. */
public record MembershipStatusChanged(UUID subscriptionId, UUID customerId, String status, Instant periodStart,
                                      Instant periodEnd, Money amount) {
    //{@code amount} is in minor units.
    public record Money(Long amount, String currency) {
    }

    //Customers live in Vietnam or Thailand, which share this offset.
    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    public boolean isValid() {
        return subscriptionId != null && customerId != null && status != null && periodStart != null
                && periodEnd != null && amount != null && amount.amount() != null && amount.currency() != null;
    }

    //Values of the {@code {{...}}} placeholders in the membership templates.
    public Map<String, String> templateValues() {
        return Map.of("start", date(periodStart), "end", date(periodEnd), "paid", paid());
    }

    private static String date(Instant instant) {
        return instant.atZone(ZONE).toLocalDate().toString();
    }

    private String paid() {
        int decimals = Currency.getInstance(amount.currency()).getDefaultFractionDigits();
        return BigDecimal.valueOf(amount.amount(), decimals).toPlainString() + " " + amount.currency();
    }
}
