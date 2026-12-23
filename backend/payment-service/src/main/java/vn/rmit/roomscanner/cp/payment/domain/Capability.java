package vn.rmit.roomscanner.cp.payment.domain;

/** What an adapter can do for a purpose and currency (HTTP-28 {@code capabilities}). */
public enum Capability {
    PAY_NOW, AUTHORIZE, CAPTURE, VOID, REFUND, RETURN_PAYOUT, PAYOUT
}
