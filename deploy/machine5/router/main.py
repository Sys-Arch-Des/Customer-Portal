"""At-least-once delivery. Commit input only after the routing transaction."""

import json
import logging
import os
import signal
import time
import traceback
from pathlib import Path

from confluent_kafka import Consumer, Producer
from router import Router
from transport import database, kafka_config

ready = Path("/tmp/ready")
running = True


def stop(*_):
    global running
    running = False


def drain(db, producer):
    with db.transaction():
        # Serialize publication so a later event cannot overtake a pending delivery.
        if not db.execute("SELECT pg_try_advisory_xact_lock(501401)").fetchone()[0]:
            return
        rows = db.execute(
            "SELECT seq,topic,message_key,envelope FROM router_outbox ORDER BY seq LIMIT 50"
        )
        ids, errors = [], []
        for seq, topic, key, body in rows:
            producer.produce(
                topic,
                json.dumps(body).encode(),
                key=key.encode(),
                on_delivery=lambda e, _: errors.append(e) if e else None,
            )
            ids.append(seq)
        if ids:
            if producer.flush(8) or errors:
                raise RuntimeError("publish failed")
            db.execute("DELETE FROM router_outbox WHERE seq=ANY(%s)", (ids,))


def run():
    conf = kafka_config()
    if conf["sasl.username"] != "pms" or conf["bootstrap.servers"] != "machine5:9094":
        raise RuntimeError("Invalid router identity or broker")
    producer = Producer(
        {**conf, "enable.idempotence": True, "message.timeout.ms": 7000, "linger.ms": 2}
    )
    group = os.environ["PMS_KAFKA_GROUP"]
    if group != "pms.router":
        raise RuntimeError("Wrong PMS consumer group")
    consumer = Consumer(
        {
            **conf,
            "group.id": group,
            "enable.auto.commit": False,
            "partition.assignment.strategy": "roundrobin",
            "auto.offset.reset": "earliest",
            "session.timeout.ms": 10000,
            "heartbeat.interval.ms": 2500,
        }
    )
    with database() as db:
        router = Router(db)
        actors = router.registry()
        topics = [
            f"rs.pms.{pattern.format(code)}"
            for code in actors
            for pattern in ("in.{}.request", "out.{}.response", "in.{}.events")
        ]
        consumer.subscribe(topics)
        tick = heartbeat = 0
        try:
            while running:
                record = consumer.poll(0.1)
                if record is not None:
                    if record.error():
                        raise RuntimeError("broker unavailable")
                    raw = record.value() or b""
                    key = (record.key() or b"").decode("utf8", errors="replace")
                    if len(key) <= 256 and b"\\u0000" not in raw and "\x00" not in key:
                        with db.transaction():
                            router.process(record.topic(), key, raw)
                    consumer.commit(message=record, asynchronous=False)
                if record is not None or time.monotonic() >= tick:
                    with db.transaction():
                        router.expire()
                    drain(db, producer)
                    tick = time.monotonic() + 0.2
                if time.monotonic() >= heartbeat and consumer.assignment():
                    consumer.list_topics(timeout=4)
                    ready.touch()
                    heartbeat = time.monotonic() + 5
        finally:
            ready.unlink(missing_ok=True)
            consumer.close()


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, stop)
    signal.signal(signal.SIGINT, stop)
    try:
        run()
    except Exception as e:  # noqa: BLE001 - sanitize all driver errors at the process boundary
        # Driver error strings can contain credentials or customer payloads.
        logging.getLogger(__name__).error(
            "Router stopped: %s at %s",
            type(e).__name__,
            [
                (frame.name, frame.lineno)
                for frame in traceback.extract_tb(e.__traceback__)
            ],
        )
        raise SystemExit(1)
