"""Read-only business checks for the initial, empty Team 14 registry."""

import json
from datetime import timedelta
from time import monotonic

from confluent_kafka import Consumer, Producer, TopicPartition
from router import now, uid
from transport import kafka_config

conf = kafka_config("/run/secrets/cp_client")
assert conf["sasl.username"] == "platform-14"
consumer = Consumer(
    {**conf, "group.id": "platform-14.router-smoke", "enable.auto.commit": False}
)
producer = Producer({**conf, "message.timeout.ms": 6000})
topic = "rs.pms.in.platform-14.response"
partitions = []
for n in consumer.list_topics(topic, timeout=10).topics[topic].partitions:
    tp = TopicPartition(topic, n)
    tp.offset = consumer.get_watermark_offsets(tp, timeout=5)[1]
    partitions.append(tp)
consumer.assign(partitions)
stay = {
    "checkIn": (now().date() + timedelta(days=8)).isoformat(),
    "checkOut": (now().date() + timedelta(days=9)).isoformat(),
    "adults": 2,
    "children": 0,
    "quantity": 1,
    "country": "VN",
    "cityCode": "vn-da-nang",
}


def check(payload, version, code=None):
    corr = "m5-probe-" + uid()
    msg = {
        "type": "pms.rooms.search.request",
        "contractVersion": version,
        "sourcePlatformId": "platform-14",
        "attempt": 1,
        "messageId": uid(),
        "correlationId": corr,
        "timestamp": now().isoformat(),
        "payload": payload,
    }
    errors = []
    producer.produce(
        "rs.pms.in.platform-14.request",
        key=corr.encode(),
        value=json.dumps(msg).encode(),
        on_delivery=lambda e, _: errors.append(e) if e else None,
    )
    assert producer.flush(8) == 0 and not errors, "publication failed"
    end = monotonic() + 6
    while monotonic() < end:
        r = consumer.poll(0.25)
        if r is None or r.key() != corr.encode():
            continue
        data = json.loads(r.value())
        assert (
            data["sourcePlatformId"] == "pms"
            and data["correlationId"] == corr
            and data["attempt"] == 1
        )
        assert data["type"] == "pms.rooms.search.response"
        body = data["payload"]
        if code:
            assert body["error"]["code"] == code and not body["error"]["retryable"]
        else:
            assert body["data"] == {
                "items": [],
                "nextCursor": None,
                "unavailableSourcePlatformIds": [],
            }
        print("PASS", code or "empty permitted search", corr)
        return
    raise TimeoutError("No matching reply")


try:
    check(stay, "1.0")
    check(dict(stay, quantity=0), "1.0", "VALIDATION_ERROR")
    check(stay, "2.0", "VALIDATION_ERROR")
finally:
    consumer.close()
