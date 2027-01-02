package vn.rmit.roomscanner.cp.payment.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.KafkaOperations;
import vn.rmit.roomscanner.cp.messaging.ReplyError;
import vn.rmit.roomscanner.cp.messaging.ReplyPayload;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxWriter;
import vn.rmit.roomscanner.cp.payment.booking.BookingBindings;
import vn.rmit.roomscanner.cp.payment.booking.BookingBindings.Binding;
import vn.rmit.roomscanner.cp.payment.config.ProviderAccountProperties;
import vn.rmit.roomscanner.cp.payment.config.ReconciliationProperties;
import vn.rmit.roomscanner.cp.payment.domain.Capability;
import vn.rmit.roomscanner.cp.payment.domain.PaymentPurpose;
import vn.rmit.roomscanner.cp.payment.domain.PaymentStatus;
import vn.rmit.roomscanner.cp.payment.messaging.PaymentOperationMessages.Acknowledgement;
import vn.rmit.roomscanner.cp.payment.messaging.PaymentOperationMessages.Result;
import vn.rmit.roomscanner.cp.payment.psp.AdapterRegistry;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.PayoutResult;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.PspUnavailable;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.RefundResult;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.SourceCredentials;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.SourceUnavailable;
import vn.rmit.roomscanner.cp.payment.repository.OperationRepository;
import vn.rmit.roomscanner.cp.payment.repository.OperationRepository.NewOperation;
import vn.rmit.roomscanner.cp.payment.repository.OperationRepository.OperationRecord;
import vn.rmit.roomscanner.cp.payment.repository.OperationRepository.Status;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository.PaymentRecord;
import vn.rmit.roomscanner.cp.payment.repository.ProviderAccountRepository;
import vn.rmit.roomscanner.cp.payment.repository.ProviderAccountRepository.Account;
import vn.rmit.roomscanner.cp.payment.repository.ProviderAccountRepository.Key;
import vn.rmit.roomscanner.cp.payment.repository.ProviderAccountRepository.Purpose;
import vn.rmit.roomscanner.cp.payment.repository.RefundRepository;

/**
 * PP-09 and CP-05 (M2-40, contract §8.8, D9): PP decides, CP Payment executes the PSP operation once per
 * {@code operationId} and reports one final result.
 *
 * <ol>
 *   <li>{@link #accept} runs in the inbox transaction of the PP-09 message: it validates the command, stores it
 *       with the SHA-256 of its payload (the same payload replays, another is {@code IDEMPOTENCY_CONFLICT}) and
 *       writes the {@code payment.operation.acknowledged} reply to the outbox.</li>
 *   <li>{@link #process} then checks the command against Booking's accepted-booking binding and the winning payment
 *       (R4), before any PSP call, and runs {@code REFUND} or {@code RETURN_PAYOUT}. A missing binding or an open
 *       PSP answer keeps the operation open for {@link ReconciliationSweep}.</li>
 *   <li>Every final status ({@code SUCCEEDED}, {@code FAILED}, {@code UNSUPPORTED}) is written together with its
 *       CP-05 {@code payment.operation.result} in one transaction, exactly once.</li>
 * </ol>
 *
 * PSP request IDs are {@code cp-<operationId>} (PayPal-Request-Id of the refund; {@code sender_batch_id} and
 * PayPal-Request-Id of the payout), so a retry after a timeout or crash never moves money twice.
 */
@Service
public class PaymentOperationService {

    public static final String CONSUMER = "payment-service.pp-09";

    // Failure codes decided by CP without a PSP answer.
    public static final String BINDING_MISMATCH = "BINDING_MISMATCH";
    public static final String AMOUNT_EXCEEDS_CAPTURE = "AMOUNT_EXCEEDS_CAPTURE";
    public static final String CURRENCY_MISMATCH = "CURRENCY_MISMATCH";
    public static final String ALREADY_RETURNED = "ALREADY_RETURNED";
    public static final String PROVIDER_ACCOUNT_NOT_REGISTERED = "PROVIDER_ACCOUNT_NOT_REGISTERED";
    public static final String CAPABILITY_NOT_ENABLED = "CAPABILITY_NOT_ENABLED";
    public static final String PAYER_NOT_FOUND = "PAYER_NOT_FOUND";
    public static final String NO_AUTHORIZATION = "NO_AUTHORIZATION";
    public static final String ESCROW_NOT_ENABLED = "ESCROW_NOT_ENABLED";
    public static final String QUERY_NOT_SUPPORTED = "QUERY_NOT_SUPPORTED";
    /** M2-41: a RETURN_PAYOUT for an escrow capture; PP sends REFUND of the capture instead. */
    public static final String ESCROW_REFUND_ONLY = "ESCROW_REFUND_ONLY";

    private static final Logger log = LoggerFactory.getLogger(PaymentOperationService.class);
    private static final Pattern OPERATION_ID = Pattern.compile("[A-Za-z0-9._:-]{1,120}");
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._:-]{1,160}");
    private static final Pattern REFERENCE = Pattern.compile("[A-Za-z0-9._:-]{1,100}");
    private static final Pattern CODE = Pattern.compile("[A-Z0-9_]{1,40}");
    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");
    private static final Set<String> OPERATIONS = Set.of("VOID", "REFUND", "RETURN_PAYOUT", "RELEASE", "PAYOUT",
            "QUERY");

    private final OperationRepository operations;
    private final PaymentRepository payments;
    private final RefundRepository refunds;
    private final ProviderAccountRepository accounts;
    private final ProviderSecrets secrets;
    private final BookingBindings bindings;
    private final AdapterRegistry registry;
    private final OutboxWriter outbox;
    private final TransactionTemplate transaction;
    private final ReconciliationProperties reconciliation;
    private final ProviderAccountProperties accountProperties;
    private final Clock clock;

    public PaymentOperationService(OperationRepository operations, PaymentRepository payments,
                                   RefundRepository refunds, ProviderAccountRepository accounts,
                                   ProviderSecrets secrets, BookingBindings bindings, AdapterRegistry registry,
                                   OutboxWriter outbox, TransactionTemplate transaction,
                                   ReconciliationProperties reconciliation,
                                   ProviderAccountProperties accountProperties, Clock clock) {
        this.operations = operations;
        this.payments = payments;
        this.refunds = refunds;
        this.accounts = accounts;
        this.secrets = secrets;
        this.bindings = bindings;
        this.registry = registry;
        this.outbox = outbox;
        this.transaction = transaction;
        this.reconciliation = reconciliation;
        this.accountProperties = accountProperties;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ PP-09 intake

    private record Command(String operationId, String idempotencyKey, UUID orderId, String bookingId,
                           UUID cpPaymentId, String paymentProvider, String operation, String sourceAccountOwner,
                           String providerId, String originalCaptureReference, long amountMinor, String currency,
                           String reasonCode) {

        String hash() {
            return RequestHash.of("PP-09", "operationId", operationId, "idempotencyKey", idempotencyKey,
                    "orderId", orderId, "bookingId", bookingId, "cpPaymentId", cpPaymentId,
                    "paymentProvider", paymentProvider, "operation", operation,
                    "sourceAccountOwner", sourceAccountOwner, "providerId", providerId,
                    "originalCaptureReference", originalCaptureReference, "amount", amountMinor,
                    "currency", currency, "reasonCode", reasonCode);
        }
    }

    private static final class Invalid extends RuntimeException {
        Invalid(String message) {
            super(message);
        }
    }

    /**
     * Stores one PP-09 command and queues its acknowledgement. Runs inside the inbox transaction of the message.
     *
     * @return the operationId to {@link #process} after commit, or {@code null} when nothing is left to do
     */
    public String accept(KafkaEnvelope<JsonNode> envelope) {
        JsonNode payload = envelope.payload();
        String key = payload.path("operationId").isTextual() ? payload.path("operationId").asText()
                : envelope.correlationId();
        if (!KafkaOperations.PP_09_PAYMENT_OPERATION.requestType().equals(envelope.type())) {
            replyError(envelope, key, "UNSUPPORTED_MESSAGE_TYPE", "Expected payment.operation.request.");
            return null;
        }
        Command command;
        try {
            command = parse(payload);
        } catch (Invalid invalid) {
            log.warn("PP-09 {} refused: {}", envelope.messageId(), invalid.getMessage());
            replyError(envelope, key, "VALIDATION_ERROR", invalid.getMessage());
            return null;
        }
        String hash = command.hash();
        boolean inserted = operations.insertIfAbsent(new NewOperation(command.operationId(),
                command.idempotencyKey(), hash, envelope.correlationId(), command.operation(), command.orderId(),
                command.bookingId(), command.cpPaymentId(), command.paymentProvider(), command.sourceAccountOwner(),
                command.providerId(), command.originalCaptureReference(), command.amountMinor(), command.currency(),
                command.reasonCode()));
        Optional<OperationRecord> stored = operations.lock(command.operationId());
        if (stored.isEmpty() || !stored.get().requestHash().equals(hash)) {
            log.warn("PP-09 {} refused: operation {} or key {} is stored with another payload", envelope.messageId(),
                    command.operationId(), command.idempotencyKey());
            replyError(envelope, command.operationId(), "IDEMPOTENCY_CONFLICT",
                    "This operationId or idempotencyKey was used with another payload.");
            return null;
        }
        OperationRecord operation = stored.get();
        if (inserted) {
            String unsupported = "RELEASE".equals(operation.operation())
                    && !payments.find(operation.cpPaymentId()).map(PaymentRecord::escrow).orElse(false)
                    ? ESCROW_NOT_ENABLED : unsupportedWithoutPsp(operation.operation());
            if (unsupported != null) {
                finish(operation, Status.UNSUPPORTED, null, unsupported);
                operation = operations.find(operation.operationId()).orElseThrow();
            }
            log.info("PP-09 {} {} for order {} accepted: {}", operation.operation(), operation.operationId(),
                    operation.orderId(), operation.status());
        }
        acknowledge(envelope, operation);
        return operation.status().terminal() ? null : operation.operationId();
    }

    /** Runs {@link #process} for a stored operation that is still open; a no-op for unknown or final ones. */
    public void processIfOpen(String operationId) {
        if (operationId == null || !OPERATION_ID.matcher(operationId).matches()) {
            return;
        }
        Optional<OperationRecord> found = operations.find(operationId);
        if (found.isPresent() && !found.get().status().terminal()) {
            process(operationId);
        }
    }

    private static String unsupportedWithoutPsp(String operation) {
        return switch (operation) {
            case "VOID" -> NO_AUTHORIZATION;                // pay-now captures at once; nothing is authorized
            case "PAYOUT" -> ESCROW_NOT_ENABLED;  // D17: no withdrawal to a bank
            case "QUERY" -> QUERY_NOT_SUPPORTED;            // PP resends PP-09 with the same operationId instead
            default -> null;
        };
    }

    private Command parse(JsonNode p) {
        String operationId = required(p, "operationId", OPERATION_ID);
        String idempotencyKey = required(p, "idempotencyKey", IDEMPOTENCY_KEY);
        UUID orderId = uuid(p, "orderId");
        String bookingId = required(p, "bookingId", REFERENCE);
        UUID cpPaymentId = uuid(p, "cpPaymentId");
        String paymentProvider = required(p, "paymentProvider", CODE);
        String operation = required(p, "operation", CODE);
        if (!OPERATIONS.contains(operation)) {
            throw new Invalid("operation must be one of " + OPERATIONS);
        }
        String sourceAccountOwner = optional(p, "sourceAccountOwner", CODE);
        String providerId = required(p, "providerId", REFERENCE);
        String capture = optional(p, "originalCaptureReference", REFERENCE);
        if ("REFUND".equals(operation) && capture == null) {
            throw new Invalid("originalCaptureReference is required for REFUND");
        }
        JsonNode amount = p.path("amount");
        JsonNode minor = amount.path("amount");
        if (!amount.isObject() || !minor.isIntegralNumber() || !minor.canConvertToLong() || minor.asLong() < 0) {
            throw new Invalid("amount.amount must be a non-negative integer in minor units");
        }
        String currency = required(amount, "currency", CURRENCY);
        String reasonCode = optional(p, "reasonCode", CODE);
        return new Command(operationId, idempotencyKey, orderId, bookingId, cpPaymentId, paymentProvider, operation,
                sourceAccountOwner, providerId, capture, minor.asLong(), currency, reasonCode);
    }

    private static String required(JsonNode node, String field, Pattern pattern) {
        String value = optional(node, field, pattern);
        if (value == null) {
            throw new Invalid(field + " is required");
        }
        return value;
    }

    private static String optional(JsonNode node, String field, Pattern pattern) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        if (!value.isTextual() || !pattern.matcher(value.asText()).matches()) {
            throw new Invalid(field + " is not valid");
        }
        return value.asText();
    }

    private static UUID uuid(JsonNode node, String field) {
        String value = required(node, field, Pattern.compile("[0-9a-fA-F-]{36}"));
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException wrong) {
            throw new Invalid(field + " must be a UUID");
        }
    }

    private void acknowledge(KafkaEnvelope<JsonNode> request, OperationRecord operation) {
        Acknowledgement ack = new Acknowledgement(operation.operationId(), operation.idempotencyKey(),
                operation.status().name(), operation.providerOperationReference(), operation.failureCode());
        outbox.enqueue(KafkaOperations.PP_09_PAYMENT_OPERATION.replyTopic(), operation.operationId(),
                request.reply(KafkaOperations.PP_09_PAYMENT_OPERATION.replyType(), ReplyPayload.ok(ack)));
    }

    private void replyError(KafkaEnvelope<JsonNode> request, String key, String code, String message) {
        outbox.enqueue(KafkaOperations.PP_09_PAYMENT_OPERATION.replyTopic(), key,
                request.reply(KafkaOperations.PP_09_PAYMENT_OPERATION.replyType(),
                        ReplyPayload.failed(new ReplyError(code, message, false))));
    }

    // ------------------------------------------------------------------ execution

    /** What one run decided: a final status, or stay open (with the PSP batch to keep, if any). */
    private record Outcome(boolean done, Status status, String reference, String failureCode, String batch) {
        static Outcome finish(Status status, String reference, String failureCode) {
            return new Outcome(true, status, reference, failureCode, null);
        }

        static Outcome open(Status status) {
            return new Outcome(false, status, null, null, null);
        }

        Outcome withBatch(String batchReference) {
            return new Outcome(done, status, reference, failureCode, batchReference);
        }
    }

    /** The checked winning payment, or the outcome that ends the run before the PSP. */
    private record Check(Outcome stop, PaymentRecord payment, SourceCredentials source) {
        static Check stop(Outcome outcome) {
            return new Check(outcome, null, null);
        }
    }

    /**
     * Moves one operation as far as Booking and the PSP allow. Safe to call any number of times and from several
     * instances: only the holder of the operation's lease calls Booking or the PSP.
     *
     * @return the status after this run
     */
    public Status process(String operationId) {
        UUID lease = UUID.randomUUID();
        OperationRecord operation = transaction.execute(status ->
                operations.takeLease(operationId, lease, accountProperties.operationLease())
                        ? operations.find(operationId).orElse(null) : null);
        if (operation == null) {
            return operations.find(operationId).map(OperationRecord::status).orElse(null);
        }
        Outcome outcome;
        try {
            outcome = run(operation);
        } catch (RuntimeException failure) {
            transaction.executeWithoutResult(status -> operations.releaseLease(operationId, lease));
            throw failure;
        }
        transaction.executeWithoutResult(status -> apply(operationId, outcome, lease));
        return operations.find(operationId).map(OperationRecord::status).orElse(null);
    }

    /** Retries open operations that are due (called by {@link ReconciliationSweep}). Returns how many ended. */
    public int reconcileDue() {
        int ended = 0;
        Instant quietSince = clock.instant().minus(reconciliation.backoff());
        for (String operationId : operations.due(quietSince, reconciliation.batch())) {
            try {
                Status status = process(operationId);
                if (status != null && status.terminal()) {
                    ended++;
                }
            } catch (RuntimeException failure) {
                log.warn("Payment operation {} retry failed: {}", operationId, failure.getMessage());
            }
        }
        return ended;
    }

    private Outcome run(OperationRecord operation) {
        String platformId = operation.platformId();
        if (operation.bindingCheckedAt() == null) {
            BookingBindings.Answer answer = bindings.find(operation.orderId(), operation.bookingId());
            if (answer.kind() != BookingBindings.Answer.Kind.FOUND) {
                // R4: no binding yet (or Booking unavailable): stay PENDING, never call the PSP.
                log.info("Operation {}: Booking binding of order {} {}; kept pending", operation.operationId(),
                        operation.orderId(), answer.kind());
                return Outcome.open(Status.PENDING);
            }
            String mismatch = mismatch(operation, answer.binding());
            if (mismatch != null) {
                log.warn("Operation {} does not match Booking's binding ({}); refused before the PSP",
                        operation.operationId(), mismatch);
                return Outcome.finish(Status.FAILED, null, BINDING_MISMATCH);
            }
            if ("RELEASE".equals(operation.operation())) {
                if (operations.guarded(operation.cpPaymentId())) {
                    return Outcome.finish(Status.FAILED, null, "RELEASE_SUPERSEDED_BY_REFUND");
                }
                var binding = answer.binding();
                if ("PENDING".equals(binding.reservationStatus())) return Outcome.open(Status.PENDING);
                if (!"PROVIDER_APPROVED".equals(operation.reasonCode())
                        || !"APPROVED".equals(binding.reservationStatus())
                        || !matchesQuotedTotal(binding)) {
                    return Outcome.finish(Status.FAILED, null, BINDING_MISMATCH);
                }
            }
            platformId = answer.binding().platformId();
            String bound = platformId;
            transaction.executeWithoutResult(status -> operations.recordBinding(operation.operationId(), bound));
        }
        return switch (operation.operation()) {
            case "RELEASE" -> release(operation, platformId);
            case "REFUND" -> refund(operation);
            case "RETURN_PAYOUT" -> returnPayout(operation, platformId);
            default -> Outcome.finish(Status.UNSUPPORTED, null, unsupportedWithoutPsp(operation.operation()));
        };
    }

    // Booking retains the room price. PP-09 uses the capture, checked under the order lock in release().
    private boolean matchesQuotedTotal(Binding binding) {
        var total = binding.totalAmount();
        return total != null && total.amount() != null && payments.find(binding.cpPaymentId())
                .filter(p -> p.currency().equals(total.currency()) && p.amountMinor() == total.amount())
                .isPresent();
    }

    private Outcome release(OperationRecord op, String platform) {
        if (!(registry.adapter(op.paymentProvider()) instanceof PspAdapter.MerchantPayouts merchant)) {
            return Outcome.finish(Status.UNSUPPORTED, null, CAPABILITY_NOT_ENABLED);
        }
        String id = op.operationId();
        if (op.pspRequestedAt() == null) {
            Outcome stop = transaction.execute(tx -> {
                Check check = check(op, Capability.PAYOUT);
                if (check.stop() != null && !ALREADY_RETURNED.equals(check.stop().failureCode())) return check.stop();
                PaymentRecord paid = payments.find(op.cpPaymentId()).orElseThrow();
                if (operations.guarded(paid.paymentId())) {
                    return Outcome.finish(Status.FAILED, null, "RELEASE_SUPERSEDED_BY_REFUND");
                }
                if (check.stop() != null) return check.stop();
                if (!paid.escrow() || paid.status() != PaymentStatus.CAPTURED_HELD
                        || captured(paid) != op.amountMinor() || operations.hasRelease(paid.paymentId(), true)) {
                    return Outcome.finish(Status.FAILED, null, "RELEASE_NOT_ALLOWED");
                }
                if (operations.refundQueued(op)) return Outcome.open(Status.PENDING);
                var key = new Key(platform, op.providerId(), op.paymentProvider(), Purpose.RELEASE_PAYEE);
                var payee = accounts.find(key).filter(a -> a.status() == ProviderAccountRepository.Status.ACTIVE);
                if (payee.isEmpty()) return Outcome.finish(Status.UNSUPPORTED, null, PROVIDER_ACCOUNT_NOT_REGISTERED);
                operations.freezeRelease(id, paid.paymentId(), merchant.releaseBody(id, payee.get().receiverType(),
                        payee.get().receiver(), op.amountMinor(), op.currency()));
                return null;
            });
            if (stop != null) return stop;
        }
        boolean repeat = op.pspRequestedAt() != null && op.pspBatchReference() == null;
        if (repeat && !clock.instant().isBefore(op.pspRequestedAt().plus(java.time.Duration.ofDays(30)))) {
            log.error("Manual reconciliation required for release {}", id);
            return Outcome.open(Status.UNKNOWN_REQUIRES_RECONCILIATION);
        }
        try {
            return payoutOutcome(op, repeat, merchant.release(id, operations.releasePayload(id),
                    op.pspBatchReference(), operations.guarded(op.cpPaymentId())));
        } catch (PspUnavailable unavailable) {
            return Outcome.open(Status.UNKNOWN_REQUIRES_RECONCILIATION);
        }
    }

    private static String mismatch(OperationRecord operation, Binding binding) {
        if (!operation.orderId().equals(binding.orderId())) {
            return "orderId";
        }
        if (!operation.bookingId().equals(binding.bookingId())) {
            return "bookingId";
        }
        if (!operation.cpPaymentId().equals(binding.cpPaymentId())) {
            return "cpPaymentId";
        }
        if (!operation.providerId().equals(binding.providerId())) {
            return "providerId";
        }
        if (!operation.paymentProvider().equals(binding.paymentProvider())) {
            return "paymentProvider";
        }
        return null;
    }

    /**
     * The winning payment of the bound order, checked under the order lock. Before the first PSP request it also
     * checks the capability, amount and that nothing was returned yet; after it, the same request is only repeated.
     */
    private Check check(OperationRecord operation, Capability capability) {
        boolean releasing = "RELEASE".equals(operation.operation());
        payments.lockOrder(PaymentPurpose.BOOKING, operation.orderId());
        PaymentRecord payment = payments.lock(operation.cpPaymentId()).orElse(null);
        if (payment == null || payment.purpose() != PaymentPurpose.BOOKING
                || !operation.orderId().equals(payment.purposeRefId()) || !payment.winner()
                || payment.pspCaptureReference() == null || !payment.gateway().equals(operation.paymentProvider())
                || (operation.originalCaptureReference() != null
                    && !operation.originalCaptureReference().equals(payment.pspCaptureReference()))) {
            log.warn("Operation {}: payment {} is not the winning capture of order {}", operation.operationId(),
                    operation.cpPaymentId(), operation.orderId());
            return Check.stop(Outcome.finish(Status.FAILED, null, BINDING_MISMATCH));
        }
        if (operation.pspRequestedAt() != null) {
            return new Check(null, payment, null);
        }
        if (!releasing && !registry.supports(operation.paymentProvider(), capability)) {
            return Check.stop(Outcome.finish(Status.UNSUPPORTED, null, CAPABILITY_NOT_ENABLED));
        }
        // Never substitute the room price for missing capture evidence when paying the provider.
        if (releasing && (payment.gatewayAmountMinor() == null || payment.gatewayCurrency() == null)) {
            return Check.stop(Outcome.finish(Status.FAILED, null, BINDING_MISMATCH));
        }
        long captured = captured(payment);
        String currency = payment.gatewayCurrency() == null ? payment.currency() : payment.gatewayCurrency();
        if (!currency.equals(operation.currency())) {
            return Check.stop(Outcome.finish(Status.FAILED, null, CURRENCY_MISMATCH));
        }
        if (operation.amountMinor() <= 0 || operation.amountMinor() > captured) {
            return Check.stop(Outcome.finish(Status.FAILED, null, AMOUNT_EXCEEDS_CAPTURE));
        }
        if (payment.escrow() && capability == Capability.RETURN_PAYOUT) {
            // Escrow funds stay in the platform account until released: they go back by REFUND of the capture,
            // never by a payout from the provider's account (ESCROW.md rule 4, M2-41). This also holds after a
            // refused refund (REFUND_FAILED), because the funds are still held.
            return Check.stop(Outcome.finish(Status.UNSUPPORTED, null, ESCROW_REFUND_ONLY));
        }
        // REFUND_FAILED: an earlier full refund (M2-30 or PP-09) was refused by PayPal, so no money went back and
        // PP may still return it under a new operationId. A FAILED payment_refund row likewise returned nothing.
        boolean returnable = payment.status() == PaymentStatus.SUCCEEDED
                || payment.status() == PaymentStatus.CAPTURED_HELD
                || payment.status() == PaymentStatus.REFUND_FAILED;
        boolean rejectionRefund = refunds.lockByPayment(payment.paymentId())
                .filter(refund -> refund.status() != RefundRepository.Status.FAILED).isPresent();
        if (!returnable || rejectionRefund || operations.otherReturn(payment.paymentId(), operation.operationId())) {
            // An M2-30 rejection refund, a full refund, or another REFUND/RETURN_PAYOUT returned the money or may
            // still return it.
            return Check.stop(Outcome.finish(Status.FAILED, null, ALREADY_RETURNED));
        }
        return new Check(null, payment, null);
    }

    private static long captured(PaymentRecord payment) {
        return payment.gatewayAmountMinor() == null ? payment.amountMinor() : payment.gatewayAmountMinor();
    }

    /**
     * REFUND of the winning capture, in full or in part. A full refund moves the payment
     * {@code SUCCEEDED | CAPTURED_HELD → REFUND_PENDING → REFUNDED | REFUND_FAILED}; a partial one leaves the payment
     * {@code SUCCEEDED} or {@code CAPTURED_HELD} and is tracked on the operation only.
     */
    private Outcome refund(OperationRecord operation) {
        Check check = transaction.execute(status -> {
            Check checked = check(operation, Capability.REFUND);
            if (checked.stop() == null && operation.pspRequestedAt() == null) {
                PaymentRecord paid = checked.payment();
                if (paid.escrow()) {
                    if (operation.amountMinor() != captured(paid)) {
                        return Check.stop(Outcome.finish(Status.FAILED, null, "FULL_REFUND_REQUIRED"));
                    }
                    operations.guardRefund(paid.paymentId());
                    Instant deadline = paid.capturedAt().plus(java.time.Duration.ofDays(180));
                    if (!clock.instant().isBefore(deadline)) {
                        return Check.stop(Outcome.finish(Status.FAILED, null, "REFUND_WINDOW_EXPIRED"));
                    }
                    if (operations.hasRelease(paid.paymentId(), false)) {
                        if (!clock.instant().isBefore(deadline.minus(java.time.Duration.ofDays(14)))) {
                            log.error("Escrow refund {} blocked by release near deadline {}", operation.operationId(), deadline);
                        }
                        return Check.stop(Outcome.open(Status.PENDING));
                    }
                }
                operations.markRequested(operation.operationId(), checked.payment().paymentId());
                if (operation.amountMinor() == captured(checked.payment())) {
                    refunds.markRefundPending(checked.payment().paymentId());
                }
            }
            return checked;
        });
        if (check.stop() != null) {
            return check.stop();
        }
        PaymentRecord payment = check.payment();
        RefundResult result;
        try {
            result = registry.adapter(payment.gateway()).refund(payment.pspCaptureReference(),
                    "cp-" + operation.operationId(), operation.amountMinor(), operation.currency());
        } catch (PspUnavailable unavailable) {
            log.warn("Refund {} of payment {} not confirmed by PayPal: {}", operation.operationId(),
                    payment.paymentId(), unavailable.getMessage());
            return Outcome.open(Status.UNKNOWN_REQUIRES_RECONCILIATION);
        }
        return switch (result.kind()) {
            case COMPLETED -> Outcome.finish(Status.SUCCEEDED, result.refundReference(), null);
            case FAILED -> Outcome.finish(Status.FAILED, result.refundReference(),
                    result.failureCode() == null ? "REFUND_FAILED" : result.failureCode());
            case PENDING -> Outcome.open(Status.PENDING);
        };
    }

    /**
     * RETURN_PAYOUT (PP-MONEY-M02): a PayPal payout from the provider's registered {@code RETURN_SOURCE} app to the
     * payer of the winning capture. It is a separate transfer, never a refund of the capture, so the payment keeps
     * its status.
     */
    private Outcome returnPayout(OperationRecord operation, String platformId) {
        PspAdapter adapter = registry.adapter(operation.paymentProvider());
        if (operation.pspRequestedAt() == null) {
            // A payment captured before M2-40 has no stored payer: read it from the PayPal order once.
            PaymentRecord known = payments.find(operation.cpPaymentId()).orElse(null);
            if (known != null && known.winner() && known.payerReference() == null
                    && known.pspOrderReference() != null && known.gateway().equals(operation.paymentProvider())) {
                try {
                    String payer = adapter.payerOf(known.pspOrderReference());
                    if (payer != null) {
                        transaction.executeWithoutResult(status -> payments.recordPayer(known.paymentId(), payer));
                    }
                } catch (PspUnavailable unavailable) {
                    log.warn("Operation {}: payer of payment {} not readable: {}", operation.operationId(),
                            known.paymentId(), unavailable.getMessage());
                    return Outcome.open(Status.PENDING);
                }
            }
        }
        Key key = new Key(platformId, operation.providerId(), operation.paymentProvider(), Purpose.RETURN_SOURCE);
        Check check = transaction.execute(status -> {
            Check checked = check(operation, Capability.RETURN_PAYOUT);
            if (checked.stop() != null) {
                return checked;
            }
            Optional<Account> account = accounts.find(key);
            if (operation.pspRequestedAt() == null) {
                if (account.isEmpty() || account.get().status() != ProviderAccountRepository.Status.ACTIVE) {
                    log.info("Operation {}: no ACTIVE RETURN_SOURCE account for {}", operation.operationId(), key);
                    return Check.stop(Outcome.finish(Status.UNSUPPORTED, null, PROVIDER_ACCOUNT_NOT_REGISTERED));
                }
                if (checked.payment().payerReference() == null) {
                    return Check.stop(Outcome.finish(Status.FAILED, null, PAYER_NOT_FOUND));
                }
            }
            Optional<SourceCredentials> source = account.flatMap(found -> secrets.read(found.secretRef()));
            if (source.isEmpty()) {
                // The registry row exists but its secret file does not: an operator problem, retried later.
                log.error("Operation {}: secret of {} is missing from the secret store", operation.operationId(),
                        key);
                return Check.stop(Outcome.open(operation.status()));
            }
            return new Check(null, checked.payment(), source.get());
        });
        if (check.stop() != null) {
            return check.stop();
        }
        if (operation.pspRequestedAt() == null) {
            // Get the provider app's token before recording that a POST may follow: a token failure sends nothing,
            // so it must not make the next POST count as a repeat (review of #138, P3).
            try {
                adapter.prepareSource(check.source());
            } catch (SourceUnavailable refused) {
                log.warn("Operation {}: no PayPal token for {}: {}", operation.operationId(), key,
                        refused.getMessage());
                return Outcome.open(operation.status());
            }
            transaction.executeWithoutResult(status -> operations.markRequested(operation.operationId(),
                    check.payment().paymentId()));
        }
        // psp_requested_at was set before an earlier run, so a POST of this operation may have reached PayPal: a
        // timeout, or a worker that stopped before recording the answer. Its batch may exist, so a 4xx on this
        // repeated POST without a batch link is not definitive (D19).
        boolean repeated = operation.pspBatchReference() == null && operation.pspRequestedAt() != null;
        PayoutResult result;
        try {
            result = operation.pspBatchReference() != null
                    ? adapter.queryPayout(check.source(), operation.pspBatchReference())
                    : adapter.payout(check.source(), "cp-" + operation.operationId(),
                            check.payment().payerReference(), operation.amountMinor(), operation.currency(),
                            "Return for RoomScanner booking " + operation.bookingId());
        } catch (SourceUnavailable refused) {
            // No token for the provider's app: this call sent nothing.
            log.warn("Operation {}: no PayPal token for {}: {}", operation.operationId(), key, refused.getMessage());
            return Outcome.open(operation.status());
        } catch (PspUnavailable unavailable) {
            log.warn("Return payout {} not confirmed by PayPal: {}", operation.operationId(),
                    unavailable.getMessage());
            return Outcome.open(Status.UNKNOWN_REQUIRES_RECONCILIATION);
        }
        return payoutOutcome(operation, repeated, result);
    }

    private Outcome payoutOutcome(OperationRecord operation, boolean repeated, PayoutResult result) {
        if (repeated && result.batchReference() == null
                && (result.kind() == PayoutResult.Kind.FAILED || result.kind() == PayoutResult.Kind.NOT_PERMITTED)) {
            // D19: the first POST may have created a paid batch that this refusal does not show. Stay open: the sweep
            // repeats the same sender_batch_id, PayPal's duplicate refusal links the first batch (Payouts v1 has no
            // lookup by sender_batch_id), and that batch is read with GET /v1/payments/payouts/{batchId}.
            log.warn("Return payout {}: repeated POST refused ({}) without a batch link; kept for reconciliation",
                    operation.operationId(), result.failureCode());
            return Outcome.open(Status.UNKNOWN_REQUIRES_RECONCILIATION);
        }
        return switch (result.kind()) {
            // §8.8: the provider's PayPal app may not send payouts. This first POST created nothing.
            case NOT_PERMITTED -> {
                log.warn("Return payout {}: PayPal refused the provider app ({}); unsupported",
                        operation.operationId(), result.failureCode());
                yield Outcome.finish(Status.UNSUPPORTED, null, CAPABILITY_NOT_ENABLED);
            }
            case SUCCEEDED -> Outcome.finish(Status.SUCCEEDED,
                    result.itemReference() != null ? result.itemReference() : result.batchReference(), null)
                    .withBatch(result.batchReference());
            case FAILED -> Outcome.finish(Status.FAILED, result.itemReference(), result.failureCode())
                    .withBatch(result.batchReference());
            case PENDING -> Outcome.open(Status.PENDING).withBatch(result.batchReference());
        };
    }

    /** Records the run's outcome if this worker still holds the lease. A final status writes CP-05. */
    private void apply(String operationId, Outcome outcome, UUID lease) {
        OperationRecord current = operations.lock(operationId).orElseThrow();
        if (current.status().terminal() || !lease.equals(current.leaseId())) {
            log.warn("Operation {}: lease lost, outcome {} dropped", operationId, outcome.status());
            return;
        }
        if (outcome.batch() != null) {
            operations.recordBatch(operationId, outcome.batch());
        }
        if (!outcome.done()) {
            operations.stayOpen(operationId, outcome.status(), reconciliation.backoff(), reconciliation.maxBackoff());
            operations.releaseLease(operationId, lease);
            return;
        }
        if (finish(current, outcome.status(), outcome.reference(), outcome.failureCode())
                && "REFUND".equals(current.operation()) && current.paymentId() != null) {
            // Only a full refund moved the payment to REFUND_PENDING; a partial one leaves it SUCCEEDED.
            payments.finishRefund(current.paymentId(), outcome.status() == Status.SUCCEEDED);
        }
    }

    /** Sets the final status and queues its one CP-05 in the caller's transaction. */
    private boolean finish(OperationRecord operation, Status status, String reference, String failureCode) {
        Instant completedAt = clock.instant();
        String finalReference = reference != null ? reference : operation.providerOperationReference();
        Result result = new Result(operation.operationId(), operation.idempotencyKey(),
                operation.orderId().toString(), operation.bookingId(), operation.cpPaymentId().toString(),
                operation.paymentProvider(), operation.operation(), operation.sourceAccountOwner(),
                operation.providerId(), finalReference, operation.amountMinor(), operation.currency(), status.name(),
                failureCode, completedAt);
        KafkaEnvelope<Result> event = KafkaEnvelope.event(KafkaOperations.CP_05_PAYMENT_OPERATION_RESULT.type(),
                operation.correlationId(), result);
        if (!operations.finish(operation.operationId(), status, reference, failureCode, event.messageId(),
                completedAt)) {
            return false;
        }
        outbox.enqueue(KafkaOperations.CP_05_PAYMENT_OPERATION_RESULT.topic(), operation.operationId(), event);
        log.info("Operation {} {} ended {} ({}), CP-05 queued", operation.operation(), operation.operationId(),
                status, Objects.toString(failureCode, "-"));
        return true;
    }
}
