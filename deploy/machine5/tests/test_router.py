"""Use a disposable PostgreSQL database with the Machine 5 roles and tables."""

import json
import logging
from datetime import timedelta
from unittest.mock import Mock

from confluent_kafka import KafkaError, KafkaException

import wire
from main import drain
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
    timestamp=None,
):
    corr = corr or uid()
    direction = "out" if kind == "response" else "in"
    msg = {
        "type": "pms." + op + ("." + kind if kind != "events" else ""),
        "contractVersion": "1.0",
        "sourcePlatformId": source or actor,
        "timestamp": timestamp or now().isoformat(),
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
    quote = dict(stay, originPlatformId=cp, customerId="c", room=room, quoteRequestId="q")
    error(route(cp, "booking.quote", dict(quote, room=ref("missing"))), "ROOM_NOT_FOUND")
    with db.transaction(force_rollback=True):
        db.execute("UPDATE catalog_listing SET entitlement_valid_until=now()-interval '1 day'")
        error(route(cp, "booking.quote", quote), "ENTITLEMENT_REQUIRED")
        db.execute("""UPDATE catalog_listing SET listing =
                   jsonb_set(listing, '{allowedOriginPlatformIds}', '[]'::jsonb)""")
        error(route(cp, "booking.quote", quote), "FORBIDDEN")
    print("PASS expired entitlement, unknown room and unauthorized origin")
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
        leadGuestName="Test Guest",
        email="never-forward",
    )
    msgid = uid()
    c = uid()
    logger = logging.getLogger("router")
    capture = Mock(spec=logging.Handler)
    capture.level = logging.INFO
    logger.addHandler(capture)
    logger.setLevel(logging.INFO)
    topic, req = route(cp, "booking.create", create, c, msgid=msgid)
    assert req["payload"]["leadGuestName"] == "Test Guest"
    assert wire.Create.model_validate(dict(create, leadGuestName=None)).leadGuestName is None
    line = capture.handle.call_args.args[0].getMessage()
    assert all(s in line for s in ["accepted", msgid, c, "orderId=o", cp, "pms.booking.create.request"])
    assert not any(s in line for s in ["Test Guest", "opaque", "never-forward", "customerId"])
    error(route(cp, "booking.create", create, source=pp), "FORBIDDEN")
    line = capture.handle.call_args.args[0].getMessage()
    assert "rejected FORBIDDEN" in line and "orderId=o" in line and "opaque" not in line
    logger.removeHandler(capture)
    logger.setLevel(logging.NOTSET)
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
    event_args = dict(kind="events", msgid=uid(), timestamp=now().isoformat())
    assert route(pp, "booking.outcome.changed", booking, **event_args)[0] == (
        "rs.pms.out.platform-14.events"
    )
    assert not route(pp, "booking.outcome.changed", booking, **event_args)[1]
    event = dict(booking, status="APPROVED", reservationVersion=2)
    assert (
        route(pp, "booking.outcome.changed", event, kind="events")[0]
        == "rs.pms.out.platform-14.events"
    )
    assert not route(pp, "booking.outcome.changed", booking, kind="events")[1]
    cancel = dict(originPlatformId=cp, customerId="c", booking=ref("b"),
                  orderId="o", cancellationId="cancel-1")
    _, hop = route(cp, "booking.cancel", cancel)
    cancelled = dict(event, status="CANCELLED_BY_CUSTOMER", reservationVersion=3)
    answer = {"data": {"cancellationId": "cancel-1", "booking": cancelled}}
    assert route(pp, "booking.cancel", answer, hop["correlationId"],
                 kind="response", key="b")[1]["payload"] == answer
    assert route(pp, "booking.outcome.changed", cancelled, kind="events")[0] == (
        "rs.pms.out.platform-14.events"
    )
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
    error(route(cp, "booking.quote", quote), "ROOM_NOT_FOUND")
    print("PASS stale publication and withdrawal")


with db.transaction(force_rollback=True):
    large = dict(publication, description="Đ" * 2000, images=["https://example.org/" + "x" * 3500] * 10)
    error(route(pp, "catalog.publish", dict(large, images=large["images"] * 30)), "VALIDATION_ERROR")
    rooms = [ref(f"large-{i:02}") for i in range(30)]
    for item in rooms:
        assert route(pp, "catalog.publish", dict(large, room=item))[1]["payload"]["data"]

    def page(cursor=None):
        criteria = dict(search, limit=50)
        if cursor:
            criteria["cursor"] = cursor
        hop = route(cp, "rooms.search", criteria)[1]
        stock = [
            dict(room=item, availableQuantity=1, observedAt=now().isoformat())
            for item in hop["payload"]["rooms"]
        ]
        reply = route(pp, "inventory.check", {"data": {"items": stock}},
                      hop["correlationId"], kind="response")[1]
        assert len(wire.encode(reply)) <= wire.MAX_ENVELOPE_BYTES
        return reply["payload"]["data"]

    first = page()
    assert first["nextCursor"] and 0 < len(first["items"]) < len(rooms)
    second = page(first["nextCursor"])
    assert second["nextCursor"] is None
    assert [i["room"] for i in first["items"] + second["items"]] == rooms
    print("PASS byte-bounded UTF-8 search and lossless cursor continuation")


with db.transaction(force_rollback=True):
    producer = Mock()
    producer.flush.return_value = 0
    delivered = []

    def produce(topic, raw, key, on_delivery):
        if key == b"sync":
            raise KafkaException(KafkaError(KafkaError.MSG_SIZE_TOO_LARGE))
        if key == b"async":
            on_delivery(KafkaError(KafkaError.MSG_SIZE_TOO_LARGE), None)
        elif key == b"transient" and failing:
            on_delivery(KafkaError(KafkaError._MSG_TIMED_OUT), None)
        else:
            delivered.append(key)
            on_delivery(None, None)

    producer.produce.side_effect = produce
    failing = True
    r.send(cp, "booking.outcome.changed", "events", "oversized", {"data": "x" * wire.MAX_ENVELOPE_BYTES})
    for key in ("sync", "async", "ok", "transient", "later"):
        r.send(cp, "booking.outcome.changed", "events", key, {})
    drain(db, producer)
    assert delivered == [b"ok"]
    assert dict(db.execute("SELECT message_key, reason FROM router_quarantine").fetchall()) == {
        key: "MSG_SIZE_TOO_LARGE" for key in ("oversized", "sync", "async")
    }
    assert db.execute("SELECT message_key FROM router_outbox ORDER BY seq").fetchall() == [
        ("transient",), ("later",)
    ]
    failing = False
    drain(db, producer)
    assert delivered == [b"ok", b"transient", b"later"]
    assert not pop()[1]
    print("PASS permanent row isolation, transient retry and later delivery")


for synchronous in (True, False):
    with db.transaction(force_rollback=True):
        producer = Mock()
        fatal = KafkaError(KafkaError._FATAL) if synchronous else KafkaError(KafkaError._FAIL, fatal=True)

        def fail_second(topic, raw, key, on_delivery):
            if key == b"fatal":
                if synchronous:
                    raise KafkaException(fatal)
                on_delivery(fatal, None)
            else:
                on_delivery(None, None)

        producer.produce.side_effect = fail_second
        for key in ("sent", "fatal", "later"):
            r.send(cp, "booking.outcome.changed", "events", key, {})
        try:
            drain(db, producer)
        except KafkaException as exc:
            assert exc.args[0] is fatal
        else:
            raise AssertionError("fatal producer error did not stop the router")
        assert producer.produce.call_count == 2
        assert db.execute("SELECT message_key FROM router_outbox ORDER BY seq").fetchall() == [
            ("fatal",), ("later",)
        ]
        replacement = Mock()
        replacement.produce.side_effect = lambda topic, raw, key, on_delivery: on_delivery(None, None)
        drain(db, replacement)
        assert [call.kwargs["key"] for call in replacement.produce.call_args_list] == [b"fatal", b"later"]
        assert not pop()[1]
print("PASS fatal producer restart preserves progress and delivery order")
