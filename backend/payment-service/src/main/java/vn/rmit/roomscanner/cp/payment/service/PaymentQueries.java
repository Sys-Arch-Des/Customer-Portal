package vn.rmit.roomscanner.cp.payment.service;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.payment.domain.PaymentException;
import vn.rmit.roomscanner.cp.payment.domain.PaymentPurpose;
import vn.rmit.roomscanner.cp.payment.domain.PaymentStatus;
import vn.rmit.roomscanner.cp.payment.dto.Payments.Money;
import vn.rmit.roomscanner.cp.payment.dto.Payments.PaymentView;
import vn.rmit.roomscanner.cp.payment.psp.AdapterRegistry;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository.PaymentRecord;

/** HTTP-28 and HTTP-29. Reads only; neither call ever talks to PayPal. */
@Service
public class PaymentQueries {

    private final AdapterRegistry registry;
    private final PaymentRepository payments;

    public PaymentQueries(AdapterRegistry registry, PaymentRepository payments) {
        this.registry = registry;
        this.payments = payments;
    }

    public List<AdapterRegistry.Option> providers(String purpose, String currency, String country, Long amount) {
        PaymentPurpose parsed;
        try {
            parsed = PaymentPurpose.valueOf(purpose == null ? "" : purpose.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw PaymentException.invalid("purpose", "Use BOOKING or MEMBERSHIP.");
        }
        if (currency == null || !currency.matches("[A-Za-z]{3}")) {
            throw PaymentException.invalid("currency", "An ISO 4217 code such as USD is required.");
        }
        if (country != null && !country.matches("[A-Za-z]{2}")) {
            throw PaymentException.invalid("country", "A two-letter country code such as VN.");
        }
        if (amount != null && amount <= 0) {
            throw PaymentException.invalid("amount", "A positive amount in minor units.");
        }
        return registry.available(parsed, currency.toUpperCase(Locale.ROOT),
                country == null ? null : country.toUpperCase(Locale.ROOT), amount);
    }

    /** The attempt, only for its own customer: another customer's ID answers 404 like an unknown one. */
    public PaymentView view(UUID customerId, UUID paymentId) {
        PaymentRecord payment = payments.find(paymentId)
                .filter(found -> found.customerId().equals(customerId))
                .orElseThrow(PaymentException::notFound);
        return view(payment);
    }

    static PaymentView view(PaymentRecord payment) {
        Money base = new Money(payment.amountMinor(), payment.currency());
        Money gateway = payment.gatewayAmountMinor() == null ? base
                : new Money(payment.gatewayAmountMinor(), payment.gatewayCurrency());
        boolean waiting = payment.status() == PaymentStatus.PAYER_ACTION_REQUIRED
                && payment.captureRequestedAt() == null;
        return new PaymentView(payment.paymentId(), payment.purpose().name(), payment.purposeRefId(),
                payment.gateway(), payment.status().name(), base, gateway, null, payment.capturedAt(),
                payment.failureCode(), payment.failureMessage(), waiting ? payment.checkoutUrl() : null,
                payment.payBy());
    }
}
