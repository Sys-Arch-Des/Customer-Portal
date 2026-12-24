package vn.rmit.roomscanner.cp.payment.domain;

/**
 * How an attempt takes the money ({@code payment_transaction.capture_mode}). {@code PAY_NOW} captures the PayPal
 * order at once ({@code intent=CAPTURE}, status {@code SUCCEEDED}). {@code ESCROW} authorizes first and captures the
 * authorization before PP-04, so the funds are {@code CAPTURED_HELD} in the platform account until the provider
 * confirms (M2-41, ESCROW.md rules 1, 5 and 6).
 */
public enum CaptureMode {
    PAY_NOW, ESCROW
}
