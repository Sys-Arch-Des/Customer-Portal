package vn.rmit.roomscanner.cp.payment.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.payment.config.PaymentProperties;
import vn.rmit.roomscanner.cp.payment.domain.Capability;
import vn.rmit.roomscanner.cp.payment.domain.CaptureMode;
import vn.rmit.roomscanner.cp.payment.domain.PaymentPurpose;
import vn.rmit.roomscanner.cp.payment.psp.AdapterRegistry;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository;
import vn.rmit.roomscanner.cp.payment.repository.ProviderAccountRepository;
import vn.rmit.roomscanner.cp.payment.repository.ProviderAccountRepository.Key;
import vn.rmit.roomscanner.cp.payment.repository.ProviderAccountRepository.Purpose;

/**
 * Chooses pay-now or escrow for a booking attempt (M2-41, ESCROW.md rules 1 and 6). Pay-now is the default. Escrow
 * is chosen for an order's first attempt only when all of these hold:
 *
 * <ol>
 *   <li>{@code cp.payment.escrow.enabled} is on;</li>
 *   <li>the provider entry lists {@code AUTHORIZE} and {@code CAPTURE} and its adapter has credentials;</li>
 *   <li>Booking sent the PP {@code platformCode}, {@code providerId} and {@code checkIn}, and the provider has an
 *       {@code ACTIVE RELEASE_PAYEE} account for {@code (platformCode, providerId, gateway)};</li>
 *   <li>check-in is at most {@code cp.payment.escrow.max-days-to-check-in} (150) days after today (UTC).</li>
 * </ol>
 *
 * Later attempts of the same order (HTTP-30) keep the first attempt's mode, so one order never mixes a pay-now and
 * an escrow capture. They fall back to pay-now only when escrow itself was switched off (flag or capability), never
 * because the payee or the date check would now answer differently.
 */
@Component
public class CaptureModePolicy {

    private final PaymentProperties.Escrow settings;
    private final AdapterRegistry registry;
    private final ProviderAccountRepository accounts;
    private final PaymentRepository payments;
    private final Clock clock;

    public CaptureModePolicy(PaymentProperties properties, AdapterRegistry registry,
                             ProviderAccountRepository accounts, PaymentRepository payments, Clock clock) {
        this.settings = properties.escrow();
        this.registry = registry;
        this.accounts = accounts;
        this.payments = payments;
        this.clock = clock;
    }

    /** The order's booking facts Booking sends with the checkout; any of them may be null (an older Booking). */
    public record Stay(String platformCode, String providerId, LocalDate checkIn) {
    }

    /** The mode of a new attempt for this order. Call under the order lock so the first attempt is decided once. */
    public CaptureMode forNewAttempt(PaymentPurpose purpose, UUID orderId, String gateway, Stay stay) {
        if (purpose != PaymentPurpose.BOOKING || !escrowRunnable(gateway)) {
            return CaptureMode.PAY_NOW;
        }
        Optional<CaptureMode> first = payments.firstMode(purpose, orderId);
        if (first.isPresent()) {
            return first.get();
        }
        return stay != null && payeeRegistered(gateway, stay)
                && withinCheckInLimit(stay.checkIn(), clock.instant(), settings.maxDaysToCheckIn())
                ? CaptureMode.ESCROW : CaptureMode.PAY_NOW;
    }

    /** Conditions 1 and 2: escrow is switched on and the provider entry can authorize and capture. */
    boolean escrowRunnable(String gateway) {
        return settings.enabled() && registry.supports(gateway, Capability.AUTHORIZE)
                && registry.supports(gateway, Capability.CAPTURE);
    }

    private boolean payeeRegistered(String gateway, Stay stay) {
        // Shared PMS D-07 only permits pay-now, even for a locally registered payee.
        if ("platform-sq1-pp".equals(stay.platformCode()) || "platform-sq5-pp".equals(stay.platformCode())) {
            return false;
        }
        if (blank(stay.platformCode()) || blank(stay.providerId())) {
            return false;
        }
        return accounts.active(new Key(stay.platformCode(), stay.providerId(), gateway, Purpose.RELEASE_PAYEE));
    }

    /** Condition 4: check-in no later than {@code maxDays} days after today (UTC). A missing date is pay-now. */
    static boolean withinCheckInLimit(LocalDate checkIn, Instant now, int maxDays) {
        return checkIn != null && !checkIn.isAfter(LocalDate.ofInstant(now, ZoneOffset.UTC).plusDays(maxDays));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
