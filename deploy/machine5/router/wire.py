"""Team 14 v1.0 wire allowlists. Unknown extensions never cross the broker."""

import json

from datetime import date, datetime
from typing import Annotated, Literal

from pydantic import AfterValidator, BaseModel, ConfigDict, Field, model_validator

# Leave room for the Kafka key and framing below the producer's 1 MB limit.
MAX_ENVELOPE_BYTES = 980_000
MAX_PAGE_BYTES = 950_000
MAX_PUBLICATION_BYTES = 900_000


def encode(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode()


def day(s):
    if date.fromisoformat(s).isoformat() != s:
        raise ValueError("date")
    return s


def instant(s):
    if not s.endswith(("Z", "+00:00")) or "T" not in s:
        raise ValueError("UTC required")
    datetime.fromisoformat(s)
    return s


Id = Annotated[str, Field(min_length=1, max_length=256, pattern=r"^[^\s\x00-\x1f]+$")]
Day = Annotated[str, AfterValidator(day)]
Utc = Annotated[str, AfterValidator(instant)]
Positive = Annotated[int, Field(gt=0, le=2147483647)]
Count = Annotated[int, Field(ge=0, le=2147483647)]


class Model(BaseModel):
    model_config = ConfigDict(strict=True, extra="ignore", str_max_length=4096)


class Ref(Model):
    platformId: Id
    entityId: Id


class Money(Model):
    amount: Annotated[int, Field(ge=0)]
    currency: Annotated[str, Field(pattern="^[A-Z]{3}$")]


class Stay(Model):
    checkIn: Day
    checkOut: Day
    adults: Positive
    children: Count
    quantity: Positive

    @model_validator(mode="after")
    def dates(self):
        if self.checkIn >= self.checkOut:
            raise ValueError("stay")
        return self


class Page(Model):
    cursor: Id | None = None
    limit: Annotated[int, Field(ge=1, le=50)] = 10


class Search(Stay, Page):
    country: Id
    cityCode: Id


class Get(Stay):
    room: Ref


class Address(Model):
    line: str
    district: str | None


class Rules(Model):
    minNights: Positive | None
    maxNights: Positive | None
    minLeadTimeHours: Count | None
    maxLeadTimeDays: Count | None
    maxQuantity: Positive | None


class Publication(Model):
    room: Ref
    publicationVersion: Positive
    updatedAt: Utc


class Publish(Publication):
    provider: Ref
    branch: Ref
    roomName: str
    providerName: str
    roomType: str
    country: Id
    cityCode: Id
    cityName: str
    propertyTimeZone: Id
    capacity: Positive
    amenities: list[str]
    images: list[str]
    priceHintPerNight: Money | None
    description: Annotated[str, Field(max_length=2000)] | None = None
    sizeSqm: float | None = None
    address: Address | None = None
    checkInTime: str | None = None
    checkOutTime: str | None = None
    bookingRules: Rules | None = None
    entitlementValidUntil: Utc
    allowedOriginPlatformIds: list[Id]


class Withdraw(Publication):
    reason: Literal["ENTITLEMENT_EXPIRED", "UNPUBLISHED", "ACCESS_REVOKED"]


class Availability(Model):
    room: Ref
    availableQuantity: Count
    observedAt: Utc


class Inventory(Model):
    items: list[Availability]


class Scope(Model):
    originPlatformId: Id
    customerId: Id


class QuoteRequest(Stay, Scope):
    quoteRequestId: Id
    room: Ref


class Hold(Model):
    quote: Ref
    inventoryHoldStatus: Literal["HELD", "RELEASED", "EXPIRED", "CONVERTED"]


class Quote(QuoteRequest, Hold):
    provider: Ref
    branch: Ref
    totalAmount: Money
    propertyTimeZone: str
    expiresAt: Utc


class Release(Scope):
    quote: Ref
    quoteRequestId: Id
    reasonCode: Literal["CUSTOMER_ABANDONED", "ORDER_CLOSED_NO_PAYMENT"]


class Create(QuoteRequest):
    orderId: Id
    leadGuestName: str | None = None
    quote: Ref
    provider: Ref
    branch: Ref
    totalAmount: Money
    paymentProvider: Id
    cpPaymentId: Id
    paymentStatus: Literal["SUCCEEDED"]
    captureReference: Id
    merchantReference: Id
    baseAmount: Money
    gatewayAmount: Money
    fxQuoteId: Id | None
    fxRate: str | None
    paidAt: Utc


class Lookup(Scope):
    orderId: Id
    sourcePlatformId: Id


class Cancel(Scope):
    booking: Ref
    orderId: Id
    cancellationId: Id
    reasonCode: Id | None = None


class Outcome(Scope):
    orderId: Id
    booking: Ref
    room: Ref
    provider: Ref
    branch: Ref
    status: Literal[
        "PENDING",
        "APPROVED",
        "CANCELLED_BY_CUSTOMER",
        "CANCELLED_BY_PROVIDER",
        "COMPLETED",
    ]
    reservationVersion: Positive
    checkIn: Day
    checkOut: Day
    totalAmount: Money
    cpPaymentId: Id
    returnStatus: Literal[
        "NOT_REQUIRED",
        "PENDING",
        "SUCCEEDED",
        "FAILED",
        "UNSUPPORTED",
        "UNKNOWN_REQUIRES_RECONCILIATION",
    ]
    refundedAmount: Money | None
    reviewEligibilityStatus: Literal["ELIGIBLE", "NOT_ELIGIBLE"]
    reviewEligibleFrom: Utc | None
    propertyTimeZone: str
    updatedAt: Utc


class Error(Model):
    code: Id
    message: str
    retryable: bool
    ruleCode: Id | None = None


class Decision(Model):
    orderId: Id
    orderDecision: Literal["UNKNOWN", "REJECTED", "ACCEPTED"]
    booking: Outcome | None
    error: Error | None

    @model_validator(mode="after")
    def consistent(self):
        if (self.orderDecision == "ACCEPTED") != bool(self.booking) or (
            self.orderDecision == "REJECTED"
        ) != bool(self.error):
            raise ValueError("decision")
        return self


class Cancelled(Model):
    cancellationId: Id
    booking: Outcome


class Refund(Scope):
    operationId: Id
    orderId: Id
    booking: Ref
    cpPaymentId: Id
    operation: Literal["REFUND"]
    amount: Money
    reasonCode: Literal["CUSTOMER_CANCELLED", "PROVIDER_CANCELLED"]


class Ack(Model):
    operationId: Id
    status: Literal[
        "PENDING",
        "SUCCEEDED",
        "FAILED",
        "UNSUPPORTED",
        "UNKNOWN_REQUIRES_RECONCILIATION",
    ]
    failureCode: str | None


class Result(Ack):
    orderId: Id
    booking: Ref
    cpPaymentId: Id
    operation: Literal["REFUND"]
    amount: Money
    providerOperationReference: Id | None
    completedAt: Utc


class Reviews(Page):
    provider: Ref
    reviewsPlatformId: Id


class Rating(Model):
    average: Annotated[float, Field(ge=1, le=5)] | None
    count: Count


Score = Annotated[int, Field(ge=1, le=5)]


class Review(Model):
    reviewId: Id
    displayName: str
    overall: Score
    service: Score | None
    friendliness: Score | None
    room: Score | None
    comment: str | None
    stayMonth: str | None
    createdAt: Utc


class ReviewPage(Model):
    provider: Ref
    reviewsPlatformId: Id
    overall: Rating
    service: Rating
    friendliness: Rating
    room: Rating
    items: list[Review]
    nextCursor: Id | None


class Envelope(Model):
    contractVersion: str
    messageId: Id
    sourcePlatformId: Id
    type: Id
    timestamp: Utc
    correlationId: Id | None = None
    attempt: Annotated[int, Field(ge=1, le=3)] | None = None
    payload: dict


REQUESTS = {
    "catalog.publish": Publish,
    "catalog.withdraw": Withdraw,
    "rooms.search": Search,
    "rooms.get": Get,
    "booking.quote": QuoteRequest,
    "booking.create": Create,
    "booking.lookup": Lookup,
    "booking.cancel": Cancel,
    "booking.release": Release,
    "payment.operation": Refund,
    "reviews.read": Reviews,
}
EVENTS = {"booking.outcome.changed": Outcome, "payment.operation.result": Result}
REPLIES = {
    "booking.quote": Quote,
    "booking.release": Hold,
    "booking.create": Decision,
    "booking.lookup": Decision,
    "booking.cancel": Cancelled,
    "payment.operation": Ack,
    "reviews.read": ReviewPage,
    "inventory.check": Inventory,
}
