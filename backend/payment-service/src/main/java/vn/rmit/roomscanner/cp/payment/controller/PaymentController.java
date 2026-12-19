package vn.rmit.roomscanner.cp.payment.controller;

import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import vn.rmit.roomscanner.cp.payment.domain.PaymentException;
import vn.rmit.roomscanner.cp.payment.dto.Payments.Envelope;
import vn.rmit.roomscanner.cp.payment.dto.Payments.PaymentView;
import vn.rmit.roomscanner.cp.payment.dto.Payments.ProviderList;
import vn.rmit.roomscanner.cp.payment.service.PaymentQueries;

/** HTTP-28 and HTTP-29. Requests arrive through the Gateway, which injects the verified customer. */
@RestController
@RequestMapping("/api/v1/payments")
public class PaymentController {

    private final PaymentQueries queries;

    public PaymentController(PaymentQueries queries) {
        this.queries = queries;
    }

    /** HTTP-28: providers offered for this purpose and currency. {@code amount} (minor units) applies D23. */
    @GetMapping("/providers")
    public Envelope<ProviderList> providers(@RequestHeader HttpHeaders headers,
                                            @RequestParam(required = false) String purpose,
                                            @RequestParam(required = false) String currency,
                                            @RequestParam(required = false) String country,
                                            @RequestParam(required = false) Long amount) {
        customer(headers);
        return new Envelope<>(new ProviderList(queries.providers(purpose, currency, country, amount)));
    }

    /** HTTP-29: the customer's own payment attempt. */
    @GetMapping("/{paymentId}")
    public Envelope<PaymentView> payment(@RequestHeader HttpHeaders headers, @PathVariable String paymentId) {
        UUID customer = customer(headers);
        UUID id;
        try {
            id = UUID.fromString(paymentId);
        } catch (IllegalArgumentException unknown) {
            throw PaymentException.notFound();
        }
        return new Envelope<>(queries.view(customer, id));
    }

    /** The Gateway strips client identity headers and injects the verified JWE claims (M2-18). */
    static UUID customer(HttpHeaders headers) {
        String id = headers.getFirst("X-User-Id");
        if (id == null || id.isBlank()) {
            throw new PaymentException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Sign in to continue.");
        }
        if (!"CUSTOMER".equals(headers.getFirst("X-User-Role"))) {
            throw new PaymentException(HttpStatus.FORBIDDEN, "FORBIDDEN", "A customer account is required.");
        }
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException invalid) {
            throw new PaymentException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Sign in to continue.");
        }
    }
}
