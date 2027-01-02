"""Isolated synthetic inventory. No quote, reservation or money operations."""

import json
import sys
from datetime import timedelta
from pathlib import Path
from time import monotonic

from confluent_kafka import Consumer, Producer, TopicPartition
from router import now, uid
from transport import kafka_config

PP = "fixture-pp"
CP = "platform-14"
ROOM = {"platformId": PP, "entityId": "room-101"}
CITY = {"country": "VN", "cityCode": "vn-da-nang"}
MODE = sys.argv[1]
actor = CP if MODE == "probe" else PP
config = kafka_config("/run/secrets/client")
assert config["sasl.username"] == actor
consumer = Consumer(
    {
        **config,
        "group.id": actor + ".danang-check",
        "auto.offset.reset": "earliest",
        "enable.auto.commit": False,
    }
)
producer = Producer({**config, "message.timeout.ms": 5000, "enable.idempotence": True})


def publish(topic, stem, key, correlation, attempt, payload):
    message = {
        "type": "pms." + stem,
        "sourcePlatformId": actor,
        "messageId": uid(),
        "contractVersion": "1.0",
        "attempt": attempt,
        "correlationId": correlation,
        "timestamp": now().isoformat(),
        "payload": payload,
    }
    errors = []
    producer.produce(
        topic,
        key=key.encode(),
        value=json.dumps(message).encode(),
        on_delivery=lambda e, _: errors.append(e) if e else None,
    )
    if producer.flush(6) or errors:
        raise RuntimeError("Kafka delivery failed")


def serve():
    topic = f"rs.pms.out.{PP}.request"
    consumer.subscribe([topic])
    heartbeat = 0
    while True:
        msg = consumer.poll(1)
        if monotonic() >= heartbeat and consumer.assignment():
            consumer.list_topics(topic, timeout=4)
            Path("/tmp/ready").touch()
            heartbeat = monotonic() + 5
        if msg is None:
            continue
        if msg.error():
            raise RuntimeError("Consumption failed")
        req = json.loads(msg.value())
        body = req["payload"]
        if (
            req["sourcePlatformId"] == "pms"
            and req["type"] == "pms.inventory.check.request"
            and body["originPlatformId"] == CP
            and req["contractVersion"] == "1.0"
            and msg.key() == req["correlationId"].encode()
        ):
            items = (
                [
                    {
                        "room": ROOM,
                        "availableQuantity": 3,
                        "observedAt": now().isoformat(),
                    }
                ]
                if ROOM in body["rooms"]
                else []
            )
            publish(
                f"rs.pms.out.{PP}.response",
                "inventory.check.response",
                req["correlationId"],
                req["correlationId"],
                req["attempt"],
                {"data": {"items": items}},
            )
        consumer.commit(message=msg, asynchronous=False)


def request(stem, body):
    topic = f"rs.pms.in.{actor}.response"
    parts = []
    for n in consumer.list_topics(topic, timeout=10).topics[topic].partitions:
        tp = TopicPartition(topic, n)
        tp.offset = consumer.get_watermark_offsets(tp, timeout=5)[1]
        parts.append(tp)
    consumer.assign(parts)
    corr = uid()
    key = ROOM["entityId"] if actor == PP else corr
    start = monotonic()
    publish(f"rs.pms.in.{actor}.request", stem + ".request", key, corr, 1, body)
    while monotonic() - start < 8:
        response = consumer.poll(0.3)
        if response is None or response.key() != key.encode():
            continue
        data = json.loads(response.value())
        if data["correlationId"] != corr:
            continue
        assert (
            data["type"] == "pms." + stem + ".response"
            and data["sourcePlatformId"] == "pms"
        )
        if "error" in data["payload"]:
            raise RuntimeError(data["payload"]["error"]["code"])
        print("PASS", stem, corr, round((monotonic() - start) * 1000), "ms")
        return data["payload"]["data"]
    raise TimeoutError(stem)


def run():
    if MODE == "serve":
        serve()
    elif MODE == "publish":
        until = (now() + timedelta(days=7)).isoformat()
        room = dict(
            CITY,
            room=ROOM,
            provider={"platformId": PP, "entityId": "provider-1"},
            branch={"platformId": PP, "entityId": "branch-1"},
            roomName="[TEST ONLY] Da Nang Garden Double",
            providerName="[TEST ONLY] Da Nang Fixture Hotel",
            roomType="DOUBLE_BED",
            cityName="Da Nang",
            propertyTimeZone="Asia/Ho_Chi_Minh",
            capacity=2,
            amenities=["FREE_WIFI", "PRIVATE_BATHROOM"],
            images=[],
            priceHintPerNight={"amount": 6000, "currency": "USD"},
            description="Synthetic availability for search and room detail tests only. No bookings.",
            checkInTime="14:00",
            checkOutTime="12:00",
            publicationVersion=int(now().timestamp()),
            entitlementValidUntil=until,
            allowedOriginPlatformIds=[CP],
            updatedAt=now().isoformat(),
        )
        ack = request("catalog.publish", room)
        assert ack["state"] == "PUBLISHED"
        print("Expires UTC", until)
    elif MODE == "probe":
        stay = {
            "checkIn": (now().date() + timedelta(days=9)).isoformat(),
            "checkOut": (now().date() + timedelta(days=11)).isoformat(),
            "quantity": 1,
            "adults": 2,
            "children": 0,
        }
        page = request("rooms.search", dict(CITY, **stay))
        item = next(item for item in page["items"] if item["room"] == ROOM)
        assert item["availableQuantity"] == 3 and item["capacity"] == 2
        detail = request("rooms.get", dict(stay, room=ROOM))
        assert (
            detail["room"] == ROOM
            and detail["availableQuantity"] == 3
            and detail["priceHintPerNight"] == {"amount": 6000, "currency": "USD"}
        )
        assert all(
            x["room"] != ROOM
            for x in request("rooms.search", dict(CITY, **dict(stay, quantity=4)))[
                "items"
            ]
        )
        print("PASS", stay["checkIn"], stay["checkOut"], "stock and capacity")
    else:
        raise ValueError("Expected serve, publish or probe")


try:
    run()
finally:
    consumer.close()
