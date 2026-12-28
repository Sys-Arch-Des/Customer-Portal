"""Use a disposable PostgreSQL database with the Machine 5 roles and tables."""

import json
from datetime import timedelta

from router import Router, key_for, now, uid
from transport import database

db = database()
assert db.info.dbname == "router_test"
cp = "platform-14"
pp = "fixture-pp"
r = Router(db)
ref = lambda name: {"platformId": pp, "entityId": name}
room = ref("room")
stay = {
    "checkIn": (now().date() + timedelta(days=1)).isoformat(),
    "checkOut": (now().date() + timedelta(days=3)).isoformat(),
    "adults": 2,
    "children": 0,
    "quantity": 1,
}
money = {"amount": 5000, "currency": "USD"}
publication = {
    "room": room,
    "provider": ref("hotel"),
    "branch": ref("branch"),
    "roomName": "Test",
    "capacity": 2,
    "roomType": "Double",
    "providerName": "Test Hotel",
    "country": "VN",
    "cityCode": "vn-da-nang",
    "cityName": "Da Nang",
    "propertyTimeZone": "Asia/Ho_Chi_Minh",
    "images": [],
    "amenities": [],
    "priceHintPerNight": money,
    "publicationVersion": 1,
    "allowedOriginPlatformIds": [cp],
    "entitlementValidUntil": (now() + timedelta(days=2)).isoformat(),
    "updatedAt": now().isoformat(),
}
search = dict(stay, country="VN", cityCode="vn-da-nang")


def route(
    actor,
    op,
    payload,
    corr=None,
    attempt=1,
    kind="request",
    key=None,
    source=None,
    msgid=None,
):
    corr = corr or uid()
    direction = "out" if kind == "response" else "in"
    msg = {
        "type": "pms." + op + ("." + kind if kind != "events" else ""),
        "contractVersion": "1.0",
        "sourcePlatformId": source or actor,
        "timestamp": now().isoformat(),
        "payload": payload,
        "messageId": msgid or uid(),
    }
    if kind != "events":
        msg.update(correlationId=corr, attempt=attempt)
    with db.transaction():
        r.process(
            f"rs.pms.{direction}.{actor}.{kind}",
            key or key_for(op, payload, corr),
            json.dumps(msg).encode(),
        )
    return pop()


def pop():
    rows = db.execute("DELETE FROM router_outbox RETURNING topic,envelope").fetchall()
    assert len(rows) <= 1
    return rows[0] if rows else (None, None)


def error(result, code):
    assert result[1]["payload"]["error"]["code"] == code, result


with db.transaction(force_rollback=True):
    error(route(cp, "rooms.search", search, source=pp), "FORBIDDEN")
    error(route(cp, "catalog.publish", publication), "FORBIDDEN")
    error(
        route(
            pp,
            "catalog.publish",
            dict(publication, allowedOriginPlatformIds=["fixture-cp"]),
        ),
        "VALIDATION_ERROR",
    )
    assert (
        route(pp, "catalog.publish", publication)[1]["payload"]["data"]["state"]
        == "PUBLISHED"
    )
    error(
        route(pp, "catalog.publish", dict(publication, roomName="other")),
        "IDEMPOTENCY_CONFLICT",
    )
    corr = uid()
    topic, hop = route(cp, "rooms.search", search, corr)
    assert topic == "rs.pms.out.fixture-pp.request" and hop["correlationId"] != corr
    assert (
        hop["type"] == "pms.inventory.check.request"
        and hop["sourcePlatformId"] == "pms"
    )
    inv = {
        "data": {
            "items": [
                {"room": room, "availableQuantity": 1, "observedAt": now().isoformat()}
            ]
        }
    }
    assert not route(cp, "inventory.check", inv, hop["correlationId"], kind="response")[
        1
    ]
    topic, reply = route(
        pp, "inventory.check", inv, hop["correlationId"], kind="response"
    )
    assert reply["correlationId"] == corr and topic == "rs.pms.in.platform-14.response"
    items = reply["payload"]["data"]["items"]
    assert len(items) == 1 and "allowedOriginPlatformIds" not in items[0]
    assert not route(pp, "inventory.check", inv, hop["correlationId"], kind="response")[
        1
    ]
    print("PASS sender, roles, grants, publication, inventory and reply binding")
    corr = uid()
    route(cp, "rooms.search", search, corr)
    db.execute("UPDATE router_pending SET deadline=now()-interval '1 second'")
    r.expire()
    error(pop(), "UPSTREAM_UNAVAILABLE")
    assert not route(cp, "rooms.search", search, corr)[1]
    assert route(cp, "rooms.search", search, corr, 2)[1]["attempt"] == 2
    print("PASS timeout and explicit retry")
    create = dict(
        stay,
        room=room,
        quote=ref("q"),
        provider=ref("hotel"),
        branch=ref("branch"),
        originPlatformId=cp,
        customerId="c",
        quoteRequestId="qr",
        orderId="o",
        totalAmount=money,
        paymentProvider="PAYPAL",
        cpPaymentId="p",
        paymentStatus="SUCCEEDED",
        captureReference="opaque",
        merchantReference="merchant",
        baseAmount=money,
        gatewayAmount=money,
        fxQuoteId=None,
        fxRate=None,
        paidAt=now().isoformat(),
        email="never-forward",
    )
    msgid = uid()
    c = uid()
    topic, req = route(cp, "booking.create", create, c, msgid=msgid)
    assert topic == "rs.pms.out.fixture-pp.request" and "email" not in req["payload"]
    assert db.execute(
        "SELECT source FROM order_route WHERE order_id='o'"
    ).fetchone() == (pp,)
    assert not route(cp, "booking.create", create, c)[1]
    error(
        route(cp, "booking.create", dict(create, customerId="wrong")),
        "IDEMPOTENCY_CONFLICT",
    )
    error(
        route(
            cp,
            "booking.lookup",
            {
                "originPlatformId": cp,
                "customerId": "c",
                "orderId": "o",
                "sourcePlatformId": "other",
            },
        ),
        "IDEMPOTENCY_CONFLICT",
    )
    booking = {
        "originPlatformId": cp,
        "customerId": "c",
        "orderId": "o",
        "booking": ref("b"),
        "room": room,
        "provider": ref("hotel"),
        "branch": ref("branch"),
        "status": "PENDING",
        "reservationVersion": 1,
        "checkIn": stay["checkIn"],
        "checkOut": stay["checkOut"],
        "totalAmount": money,
        "cpPaymentId": "p",
        "returnStatus": "NOT_REQUIRED",
        "refundedAmount": None,
        "reviewEligibilityStatus": "NOT_ELIGIBLE",
        "reviewEligibleFrom": None,
        "propertyTimeZone": "Asia/Ho_Chi_Minh",
        "updatedAt": now().isoformat(),
    }
    accepted = {
        "data": {
            "orderId": "o",
            "orderDecision": "ACCEPTED",
            "booking": booking,
            "error": None,
        }
    }
    result = route(
        pp, "booking.create", accepted, req["correlationId"], kind="response", key="o"
    )
    assert result[1]["payload"] == accepted
    assert route(cp, "booking.create", create)[1]["payload"] == accepted
    event = dict(booking, status="APPROVED", reservationVersion=2)
    assert (
        route(pp, "booking.outcome.changed", event, kind="events")[0]
        == "rs.pms.out.platform-14.events"
    )
    assert not route(pp, "booking.outcome.changed", booking, kind="events")[1]
    print("PASS booking pin, idempotency, snapshot order and data minimization")
    refund = {
        "originPlatformId": cp,
        "customerId": "c",
        "operationId": "refund",
        "orderId": "o",
        "booking": ref("b"),
        "cpPaymentId": "p",
        "operation": "REFUND",
        "amount": money,
        "reasonCode": "PROVIDER_CANCELLED",
    }
    assert route(pp, "payment.operation", refund)[0] == "rs.pms.out.platform-14.request"
    result = {
        "operationId": "refund",
        "orderId": "o",
        "booking": ref("b"),
        "cpPaymentId": "p",
        "operation": "REFUND",
        "amount": money,
        "status": "SUCCEEDED",
        "failureCode": None,
        "providerOperationReference": None,
        "completedAt": now().isoformat(),
    }
    assert (
        route(cp, "payment.operation.result", result, kind="events")[0]
        == "rs.pms.out.fixture-pp.events"
    )
    print("PASS synthetic refund request and result relay")
    withdraw = {
        "room": room,
        "publicationVersion": 2,
        "reason": "UNPUBLISHED",
        "updatedAt": now().isoformat(),
    }
    assert (
        route(pp, "catalog.withdraw", withdraw)[1]["payload"]["data"]["state"]
        == "WITHDRAWN"
    )
    error(route(pp, "catalog.publish", publication), "STALE_VERSION")
    assert not route(cp, "rooms.search", search)[1]["payload"]["data"]["items"]
    print("PASS stale publication and withdrawal")
