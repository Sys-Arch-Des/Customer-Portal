package vn.rmit.roomscanner.cp.payment.config;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import vn.rmit.roomscanner.cp.payment.domain.Capability;
import vn.rmit.roomscanner.cp.payment.domain.PaymentPurpose;

/**
 * Payment settings under {@code cp.payment}.
 *
 * @param frontendBaseUrl  where the PayPal return handler sends the browser ({@code /payments/{paymentId}})
 * @param callbackBaseUrl  public origin that reaches the Gateway; PayPal's return and cancel URLs start here
 * @param expirySweep      how often unapproved attempts past {@code payBy} are marked {@code EXPIRED}
 * @param captureMargin    a capture POST is sent only while at least this much of the hold is left, so PayPal
 *                         receives it before {@code payBy} despite network delay
 * @param captureLease     how long one worker owns the right to send a capture; longer than the OAuth and capture
 *                         timeouts together, so a lease only lapses after its holder crashed
 * @param providers        adapter registry entries by provider code ({@code PAYPAL})
 * @param paypal           PayPal REST credentials and timeouts; secrets come from the environment only
 * @param booking          where Payment reads a stored quote to price HTTP-28 for a booking
 * @param escrow           when a booking checkout authorizes and captures into escrow instead of paying now (M2-41)
 * @param premiumPrice     the yearly Premium price used to price HTTP-28 for a membership (CP-SUB-S01: USD 100).
 *                         Membership (M2-35) charges the same amount; keep both in one place when it lands
 */
@ConfigurationProperties("cp.payment")
public record PaymentProperties(
        @DefaultValue("http://localhost:5173") URI frontendBaseUrl,
        @DefaultValue("http://localhost:5173") URI callbackBaseUrl,
        @DefaultValue("30s") Duration expirySweep,
        @DefaultValue("2s") Duration captureMargin,
        @DefaultValue("30s") Duration captureLease,
        Map<String, Provider> providers,
        @DefaultValue PayPal paypal,
        @DefaultValue Booking booking,
        @DefaultValue Price premiumPrice,
        @DefaultValue Escrow escrow) {

    /**
     * Escrow capture (M2-41, ESCROW.md rules 1 and 6). Off by default: every checkout stays pay-now. When on, a booking
     * uses escrow only if the provider entry also lists {@code AUTHORIZE} and {@code CAPTURE}, the provider has an
     * {@code ACTIVE RELEASE_PAYEE} account, and check-in is at most {@code maxDaysToCheckIn} days away.
     *
     * @param enabled          {@code cp.payment.escrow.enabled}
     * @param maxDaysToCheckIn {@code cp.payment.escrow.max-days-to-check-in}: 150 keeps a cancellation refund inside
     *                         PayPal's 180-day refund window (ESCROW.md rule 4)
     */
    public record Escrow(@DefaultValue("false") boolean enabled, @DefaultValue("150") int maxDaysToCheckIn) {
    }

    /** An amount in minor units and its ISO 4217 currency. */
    public record Price(@DefaultValue("10000") long amount, @DefaultValue("USD") String currency) {
    }

    /**
     * @param baseUrl      Booking base URL; {@code http://booking-service} resolves through Eureka
     * @param loadBalanced resolve {@code baseUrl} through the discovery client (off in tests with a local stub)
     * @param timeout      connect and read timeout for one call
     */
    public record Booking(
            @DefaultValue("http://booking-service") URI baseUrl,
            @DefaultValue("true") boolean loadBalanced,
            @DefaultValue("2s") Duration timeout) {
    }

    public PaymentProperties {
        providers = providers == null ? Map.of() : Map.copyOf(providers);
    }

    /**
     * One registry entry. A combination is offered only when the entry is enabled and its adapter has credentials.
     *
     * @param minimumAmounts smallest chargeable total per currency, in minor units (D23: USD 1.00 = 100)
     */
    public record Provider(
            @DefaultValue("false") boolean enabled,
            Set<PaymentPurpose> purposes,
            Set<String> currencies,
            Set<String> countries,
            List<Capability> capabilities,
            Map<String, Long> minimumAmounts) {

        public Provider {
            purposes = purposes == null ? Set.of() : Set.copyOf(purposes);
            currencies = currencies == null ? Set.of() : Set.copyOf(currencies);
            countries = countries == null ? Set.of() : Set.copyOf(countries);
            capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
            minimumAmounts = minimumAmounts == null ? Map.of() : Map.copyOf(minimumAmounts);
        }
    }

    /**
     * @param baseUrl        {@code https://api-m.sandbox.paypal.com} for the sandbox
     * @param webhookId      ID of the webhook registered in the PayPal app; needed to verify deliveries
     * @param connectTimeout connect timeout for one PayPal call
     * @param readTimeout    read timeout for one PayPal call. Booking waits 5 s for checkout creation, so keep it short
     */
    public record PayPal(
            @DefaultValue("https://api-m.sandbox.paypal.com") URI baseUrl,
            @DefaultValue("") String clientId,
            @DefaultValue("") String clientSecret,
            @DefaultValue("") String webhookId,
            @DefaultValue("RoomScanner") String brandName,
            @DefaultValue("2s") Duration connectTimeout,
            @DefaultValue("3s") Duration readTimeout) {

        public boolean hasCredentials() {
            return !clientId.isBlank() && !clientSecret.isBlank();
        }

        @Override
        public String toString() {
            // Never log the secret.
            return "PayPal[baseUrl=" + baseUrl + ", clientId=" + (clientId.isBlank() ? "<unset>" : "<set>")
                    + ", webhookId=" + (webhookId.isBlank() ? "<unset>" : "<set>") + "]";
        }
    }
}
