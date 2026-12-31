package vn.rmit.roomscanner.cp.payment.psp;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.payment.config.PaymentProperties;
import vn.rmit.roomscanner.cp.payment.domain.Capability;
import vn.rmit.roomscanner.cp.payment.domain.PaymentException;
import vn.rmit.roomscanner.cp.payment.domain.PaymentPurpose;

/**
 * Chooses the server-side adapter by provider, purpose, currency and capability (contract "Payment provider
 * selection rules"). A combination exists only when {@code cp.payment.providers.<code>} enables it and the
 * adapter has its credentials, so HTTP-28 never advertises something HTTP-19 would refuse.
 */
@Component
public class AdapterRegistry {

    /** One HTTP-28 item. */
    public record Option(String provider, boolean available, Set<String> supportedCurrencies,
                         List<Capability> capabilities) {
    }

    private final Map<String, PspAdapter> adapters;
    private final Map<String, PaymentProperties.Provider> entries;

    public AdapterRegistry(List<PspAdapter> adapters, PaymentProperties properties) {
        this.adapters = adapters.stream().collect(Collectors.toMap(PspAdapter::provider, Function.identity()));
        this.entries = properties.providers().entrySet().stream()
                .collect(Collectors.toMap(e -> e.getKey().toUpperCase(Locale.ROOT), Map.Entry::getValue));
    }

    /**
     * HTTP-28. {@code country} and {@code amountMinor} are optional filters; a total below the provider's
     * minimum hides the provider (D23).
     */
    public List<Option> available(PaymentPurpose purpose, String currency, String country, Long amountMinor) {
        List<Option> options = new ArrayList<>();
        new TreeSet<>(entries.keySet()).forEach(code -> {
            PaymentProperties.Provider entry = entries.get(code);
            if (offers(code, entry, purpose, currency) && (country == null || entry.countries().isEmpty()
                    || entry.countries().contains(country)) && (amountMinor == null
                    || amountMinor >= entry.minimumAmounts().getOrDefault(currency, 1L))) {
                options.add(new Option(code, true, new TreeSet<>(entry.currencies()), entry.capabilities()));
            }
        });
        return options;
    }

    /**
     * Why {@link #available} is empty, checked in this order: no configured provider for the purpose (null),
     * none for the customer's country ({@code COUNTRY_NOT_SUPPORTED}), none of those takes the currency
     * ({@code CURRENCY_NOT_SUPPORTED}), otherwise the amount is below every minimum ({@code AMOUNT_BELOW_MINIMUM}).
     */
    public String unavailableReason(PaymentPurpose purpose, String currency, String country) {
        List<PaymentProperties.Provider> forPurpose = entries.entrySet().stream()
                .filter(entry -> {
                    PspAdapter adapter = adapters.get(entry.getKey());
                    return entry.getValue().enabled() && adapter != null && adapter.configured()
                            && entry.getValue().purposes().contains(purpose);
                })
                .map(Map.Entry::getValue).toList();
        if (forPurpose.isEmpty()) {
            return null;
        }
        List<PaymentProperties.Provider> forCountry = forPurpose.stream()
                .filter(entry -> country == null || entry.countries().isEmpty() || entry.countries().contains(country))
                .toList();
        if (forCountry.isEmpty()) {
            return "COUNTRY_NOT_SUPPORTED";
        }
        if (forCountry.stream().noneMatch(entry -> entry.currencies().contains(currency))) {
            return "CURRENCY_NOT_SUPPORTED";
        }
        return "AMOUNT_BELOW_MINIMUM";
    }

    /**
     * The adapter for a checkout, or the reason there is none. A disabled or unknown combination is a
     * definitive {@code 422}; a configured provider without credentials is a retryable {@code 503}.
     */
    public PspAdapter select(String provider, PaymentPurpose purpose, String currency, long amountMinor,
                             Capability capability) {
        PaymentProperties.Provider entry = provider == null ? null : entries.get(provider);
        if (entry == null || !entry.enabled() || !adapters.containsKey(provider)
                || !entry.purposes().contains(purpose) || !entry.capabilities().contains(capability)) {
            throw new PaymentException(HttpStatus.UNPROCESSABLE_ENTITY, "PAYMENT_PROVIDER_NOT_SUPPORTED",
                    "This payment method isn't available for this purchase.");
        }
        if (!entry.currencies().contains(currency)) {
            throw new PaymentException(HttpStatus.UNPROCESSABLE_ENTITY, "CURRENCY_NOT_SUPPORTED",
                    "This payment method doesn't support " + currency + ".");
        }
        if (amountMinor < entry.minimumAmounts().getOrDefault(currency, 1L)) {
            throw new PaymentException(HttpStatus.UNPROCESSABLE_ENTITY, "AMOUNT_BELOW_MINIMUM",
                    "The total is below the smallest amount this payment method can charge.");
        }
        PspAdapter adapter = adapters.get(provider);
        if (!adapter.configured()) {
            throw PaymentException.unavailable("PAYMENT_PROVIDER_UNAVAILABLE",
                    "Payments are temporarily unavailable. Try again in a moment.");
        }
        return adapter;
    }

    /**
     * Whether {@code provider} is enabled with {@code capability} and its adapter has credentials (PP-09 operations,
     * M2-40). A capability is listed only once the code that runs it exists.
     */
    public boolean supports(String provider, Capability capability) {
        PaymentProperties.Provider entry = provider == null ? null : entries.get(provider);
        PspAdapter adapter = provider == null ? null : adapters.get(provider);
        return entry != null && entry.enabled() && adapter != null && adapter.configured()
                && entry.capabilities().contains(capability);
    }

    /** The adapter that owns stored attempts of {@code provider}. */
    public PspAdapter adapter(String provider) {
        PspAdapter adapter = adapters.get(provider);
        if (adapter == null) {
            throw new IllegalStateException("No adapter for " + provider);
        }
        return adapter;
    }

    private boolean offers(String code, PaymentProperties.Provider entry, PaymentPurpose purpose, String currency) {
        PspAdapter adapter = adapters.get(code);
        return entry.enabled() && adapter != null && adapter.configured() && entry.purposes().contains(purpose)
                && entry.currencies().contains(currency) && !entry.capabilities().isEmpty();
    }
}
