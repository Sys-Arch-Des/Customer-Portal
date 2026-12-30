"""At-least-once delivery. Commit input only after the routing transaction."""

import logging
import os
import signal
import time
import traceback
from pathlib import Path

from confluent_kafka import Consumer, KafkaError, KafkaException, Producer

import wire
from router import Router
from transport import database, kafka_config

ready = Path("/tmp/ready")
running = True
PERMANENT_RECORD_ERRORS = {
    KafkaError.MSG_SIZE_TOO_LARGE,
    KafkaError.INVALID_MSG_SIZE,
    KafkaError.RECORD_LIST_TOO_LARGE,
    KafkaError.INVALID_RECORD,
}


def stop(*_):
    global running
    running = False


def publish(producer, topic, key, body, timeout):
    raw = wire.encode(body)
    if len(raw) > wire.MAX_ENVELOPE_BYTES:
        return KafkaError(KafkaError.MSG_SIZE_TOO_LARGE)
    delivery = []
    try:
        producer.produce(
            topic,
            raw,
            key=key.encode(),
            on_delivery=lambda error, _: delivery.append(error),
        )
        producer.flush(timeout)
    except KafkaException as exc:
        return exc.args[0]
    except BufferError:
        return KafkaError(KafkaError._QUEUE_FULL)
    # Only the callback for this row can acknowledge it.
    return delivery[0] if delivery else KafkaError(KafkaError._MSG_TIMED_OUT)


def drain(db, producer):
    fatal_error = None
    with db.transaction():
        # Serialize publication so a later event cannot overtake a pending delivery.
        if not db.execute("SELECT pg_try_advisory_xact_lock(501401)").fetchone()[0]:
            return
        rows = db.execute(
            "SELECT seq,topic,message_key,envelope FROM router_outbox ORDER BY seq LIMIT 50"
        )
        deadline = time.monotonic() + 8
        for seq, topic, key, body in rows:
            # Wait for this row before advancing. A transient failure leaves it
            # and all later rows queued, without undoing earlier progress.
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                break
            error = publish(producer, topic, key, body, remaining)
            if error is not None:
                if error.fatal() or error.code() == KafkaError._FATAL:
                    fatal_error = error
                    break
                if error.code() not in PERMANENT_RECORD_ERRORS:
                    logging.getLogger(__name__).warning(
                        "Delivery deferred seq=%s topic=%s reason=%s", seq, topic, error.name()
                    )
                    break
                db.execute(
                    """INSERT INTO router_quarantine(seq,topic,message_key,envelope,reason)
                       SELECT seq,topic,message_key,envelope,%s FROM router_outbox WHERE seq=%s""",
                    (error.name(), seq),
                )
                logging.getLogger(__name__).error(
                    "Quarantined seq=%s topic=%s messageId=%s correlationId=%s reason=%s",
                    seq, topic, body.get("messageId"), body.get("correlationId"), error.name(),
                )
            db.execute("DELETE FROM router_outbox WHERE seq=%s", (seq,))
    # Commit earlier deliveries before exiting so Compose replaces the unusable producer.
    if fatal_error is not None:
        raise KafkaException(fatal_error)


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
    logging.basicConfig(level=logging.INFO)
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
