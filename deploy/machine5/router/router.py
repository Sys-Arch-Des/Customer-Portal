"""Persistent routing decisions shared by the two stateless Kafka consumers."""

import hashlib
import json
import logging
from collections import defaultdict
from datetime import UTC, datetime
from uuid import uuid4
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

import wire
from psycopg.types.json import Jsonb

MUTATIONS = {
    "booking.create": "orderId",
    "booking.cancel": "cancellationId",
    "booking.quote": "quoteRequestId",
    "booking.release": "quoteRequestId",
    "payment.operation": "operationId",
}
CITIES = {"VN": "vn-da-nang", "TH": "th-bangkok"}


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), allow_nan=False)


def digest(value):
    return hashlib.sha256(canonical(value).encode()).hexdigest()


def uid():
    return str(uuid4())


def now():
    return datetime.now(UTC)


def trace(msg, actor, status):
    # Never interpolate an unchecked object, customer fields or payment references.
    data = msg.payload.get("data", msg.payload)
    if not isinstance(data, dict):
        data = {}

    def identifier(field):
        value = data.get(field)
        if isinstance(value, str) and len(value) <= 256 and value.isprintable():
            return value
        return None

    logging.getLogger(__name__).log(
        logging.INFO if status == "accepted" else logging.WARNING,
        "%s actor=%s source=%s origin=%s type=%s messageId=%s correlationId=%s orderId=%s operationId=%s",
        status, actor, msg.sourcePlatformId, identifier("originPlatformId"), msg.type,
        msg.messageId, msg.correlationId, identifier("orderId"), identifier("operationId"),
    )


def failure(code):
    return {
        "error": {
            "code": code,
            "message": code.replace("_", " ").capitalize(),
            "retryable": code == "UPSTREAM_UNAVAILABLE",
        }
    }


class Refused(Exception):
    pass


def require(ok, code="FORBIDDEN"):
    if not ok:
        raise Refused(code)


def parse(schema, body):
    return schema.model_validate(body).model_dump(exclude_unset=True)


def key_for(op, p, corr):
    if op.startswith("catalog."):
        return p["room"]["entityId"]
    if op in ("booking.outcome.changed", "booking.cancel"):
        return p["booking"]["entityId"]
    if op.startswith("payment."):
        return p["operationId"]
    if op == "booking.lookup":
        return p["orderId"]
    if op in MUTATIONS:
        return p[MUTATIONS[op]]
    return corr


class Router:
    def __init__(self, db):
        self.db = db

    def query(self, sql, *args):
        return self.db.execute(sql, args)

    def one(self, sql, *args):
        row = self.query(sql, *args).fetchone()
        return row[0] if row else None

    def registry(self):
        return {
            code: (role, squad)
            for code, role, squad in self.query(
                "SELECT code,role,squad FROM platform_registry WHERE active AND role <> 'PMS'"
            )
        }

    def granted(self, cp, target, op, role="PP"):
        if (
            self.active.get(cp, (None,))[0] != "CP"
            or self.active.get(target, (None,))[0] != role
        ):
            return False
        if role == "PP" and self.active[cp][1] == self.active[target][1]:
            return False
        return self.one(
            "SELECT true FROM partner_grant WHERE origin=%s AND source=%s AND operation=%s",
            cp,
            target,
            "pms." + op,
        )

    def cached(self, actor, op, key):
        return self.one(
            "SELECT result FROM dedup_record WHERE actor=%s AND operation=%s AND business_key=%s",
            actor,
            op,
            key,
        )

    def remember(self, actor, op, key, fingerprint, result=None):
        row = self.query(
            """
            INSERT INTO dedup_record(actor,operation,business_key,fingerprint,result)
            VALUES(%s,%s,%s,%s,%s) ON CONFLICT DO NOTHING RETURNING true
            """,
            actor,
            op,
            key,
            fingerprint,
            Jsonb(result) if result is not None else None,
        ).fetchone()
        if row:
            return True
        original = self.one(
            """SELECT fingerprint FROM dedup_record
            WHERE actor=%s AND operation=%s AND business_key=%s FOR UPDATE""",
            actor,
            op,
            key,
        )
        require(original == fingerprint, "IDEMPOTENCY_CONFLICT")
        return False

    def complete(self, actor, op, key, result):
        self.query(
            """UPDATE dedup_record SET result=%s WHERE actor=%s AND operation=%s
            AND business_key=%s""",
            Jsonb(result),
            actor,
            op,
            key,
        )

    def send(self, dest, op, kind, key, body, corr=None, attempt=None):
        topic = (
            f"rs.pms.in.{dest}.response"
            if kind == "response"
            else f"rs.pms.out.{dest}.{kind}"
        )
        msg = {
            "contractVersion": "1.0",
            "messageId": uid(),
            "sourcePlatformId": "pms",
            "timestamp": now().isoformat(),
            "payload": body,
            "type": "pms." + op + ("" if kind == "events" else "." + kind),
        }
        if corr is not None:
            msg.update(correlationId=corr, attempt=attempt)
        if kind == "response" and len(wire.encode(msg)) > wire.MAX_ENVELOPE_BYTES:
            # Also protect replays of oversized responses cached by older routers.
            msg["payload"] = failure("UPSTREAM_UNAVAILABLE")
        self.query(
            "INSERT INTO router_outbox(topic,message_key,envelope) VALUES(%s,%s,%s)",
            topic,
            key,
            Jsonb(msg),
        )

    def reply(self, ctx, body):
        self.send(
            ctx["actor"],
            ctx["op"],
            "response",
            ctx["key"],
            body,
            ctx["corr"],
            ctx["attempt"],
        )

    def finish(self, ctx, body):
        actor, corr, op = ctx["actor"], ctx["corr"], ctx["op"]
        data = body.get("data", {})
        pending = data.get("orderDecision") == "UNKNOWN" or (
            op == "payment.operation"
            and data.get("status") in ("PENDING", "UNKNOWN_REQUIRES_RECONCILIATION")
        )
        if not body.get("error", {}).get("retryable") and not pending:
            self.complete(actor, "correlation", corr, body)
            if op in MUTATIONS and "data" in body:
                self.complete(actor, op, ctx["business"], body)
            self.query(
                "DELETE FROM router_pending WHERE origin=%s AND correlation=%s",
                actor,
                corr,
            )
        else:
            self.query(
                "DELETE FROM router_pending WHERE origin=%s AND correlation=%s AND attempt=%s",
                actor,
                corr,
                ctx["attempt"],
            )
        self.reply(ctx, body)

    def process(self, topic, key, raw):
        _, _, direction, actor, kind = topic.split(".")
        self.active = self.registry()
        if actor not in self.active:
            return
        try:
            msg = wire.Envelope.model_validate_json(raw)
        except ValueError:
            logging.getLogger(__name__).warning(
                "Discarded malformed envelope on %s", topic
            )
            return
        request = (
            kind == "request"
            and direction == "in"
            and msg.correlationId
            and msg.attempt
        )
        op = msg.type.removeprefix("pms.").removesuffix("." + kind)
        ctx = {
            "actor": actor,
            "corr": msg.correlationId,
            "attempt": msg.attempt,
            "op": op,
            "key": key or msg.correlationId,
        }
        try:
            with self.db.transaction():
                require(actor == msg.sourcePlatformId)
                require(
                    msg.contractVersion == "1.0" and msg.type.startswith("pms."),
                    "VALIDATION_ERROR",
                )
                if not self.remember(
                    actor, "message", msg.messageId, digest(msg.model_dump())
                ):
                    return
                if request:
                    require(
                        op in wire.REQUESTS and msg.type == f"pms.{op}.request",
                        "VALIDATION_ERROR",
                    )
                    expected = (
                        "PP"
                        if op
                        in ("catalog.publish", "catalog.withdraw", "payment.operation")
                        else "CP"
                    )
                    require(self.active[actor][0] == expected)
                    p = parse(wire.REQUESTS[op], msg.payload)
                    ctx["key"] = key_for(op, p, msg.correlationId)
                    require(key == ctx["key"], "VALIDATION_ERROR")
                    self.request(ctx, p)
                elif (
                    direction == "out"
                    and kind == "response"
                    and msg.type == f"pms.{op}.response"
                ):
                    self.response(ctx, msg.payload)
                elif kind == "events" and op in wire.EVENTS and msg.type == "pms." + op:
                    require(not ({"attempt", "correlationId"} & msg.model_fields_set))
                    p = parse(wire.EVENTS[op], msg.payload)
                    require(key == key_for(op, p, None))
                    self.event(actor, op, p, key)
                else:
                    raise Refused("VALIDATION_ERROR")
        except (
            Refused,
            ValueError,
            KeyError,
            ZoneInfoNotFoundError,
            OverflowError,
        ) as e:
            code = str(e) if isinstance(e, Refused) else "VALIDATION_ERROR"
            trace(msg, actor, "rejected " + code)
            if request and op in wire.REQUESTS:
                self.reply(ctx, failure(code))
        else:
            trace(msg, actor, "accepted")

    def request(self, ctx, p):
        actor, op, corr = ctx["actor"], ctx["op"], ctx["corr"]
        if op.startswith("booking."):
            require(p["originPlatformId"] == actor)
        fp = digest([op, p])
        if not self.remember(actor, "correlation", corr, fp):
            prior = self.cached(actor, "correlation", corr)
            if prior:
                if op == "booking.create" and prior.get("data", {}).get("booking"):
                    prior["data"]["booking"] = (
                        self.cached(actor, "snapshot", p["orderId"])
                        or prior["data"]["booking"]
                    )
                return self.reply(ctx, prior)
        if self.one(
            "SELECT true FROM hop_correlation WHERE origin=%s AND inbound_id=%s AND attempt=%s",
            actor,
            corr,
            ctx["attempt"],
        ):
            return
        if op.startswith("catalog."):
            return self.finish(ctx, {"data": self.publish(actor, op, p)})
        if op.startswith("rooms."):
            return self.search(ctx, p)
        target = self.destination(actor, op, p)
        if op in MUTATIONS:
            business = ctx["business"] = p[MUTATIONS[op]]
            if not self.remember(actor, op, business, fp):
                prior = self.cached(actor, op, business)
                if prior:
                    if op == "booking.create" and prior["data"].get("booking"):
                        prior["data"]["booking"] = (
                            self.cached(actor, "snapshot", p["orderId"])
                            or prior["data"]["booking"]
                        )
                    return self.finish(ctx, prior)
        # Store the minimum bindings needed to check a reply, never the capture tokens.
        ctx["bind"] = {
            k: p[k]
            for k in (
                "customerId",
                "orderId",
                "originPlatformId",
                "booking",
                "room",
                "provider",
                "branch",
                "quote",
                "quoteRequestId",
                "operationId",
                "cancellationId",
                "reviewsPlatformId",
                "cpPaymentId",
                "totalAmount",
                "checkIn",
                "checkOut",
                "quantity",
                "adults",
                "children",
            )
            if k in p
        }
        self.forward(ctx, {target: p})

    def destination(self, actor, op, p):
        if op == "reviews.read":
            target = p["reviewsPlatformId"]
            require(self.granted(actor, target, op, "CP"))
            source = p["provider"]["platformId"]
            require(self.granted(actor, source, "rooms.search"))
            require(
                self.one(
                    """SELECT true FROM catalog_listing WHERE source=%s AND state='PUBLISHED'
                AND entitlement_valid_until>now() AND listing->'provider'=%s
                AND listing->'allowedOriginPlatformIds' ? %s AND listing->'reviewSourcePlatformIds' ? %s""",
                    source,
                    Jsonb(p["provider"]),
                    actor,
                    target,
                )
            )
            return target
        if op == "payment.operation":
            cp = p["originPlatformId"]
            require(self.granted(cp, actor, op))
            self.check_order(cp, actor, p)
            return cp
        if op == "booking.lookup":
            dest = p["sourcePlatformId"]
        else:
            field = {
                "booking.create": "quote",
                "booking.cancel": "booking",
                "booking.release": "quote",
                "booking.quote": "room",
            }[op]
            dest = p[field]["platformId"]
        if "orderId" in p:
            pin = self.one(
                "SELECT source FROM order_route WHERE origin=%s AND order_id=%s",
                actor,
                p["orderId"],
            )
            require(not pin or pin == dest, "IDEMPOTENCY_CONFLICT")
        require(self.granted(actor, dest, op))
        if op == "booking.create":
            require(
                all(p[k]["platformId"] == dest for k in ("room", "branch", "provider"))
            )
            require(p["totalAmount"] == p["baseAmount"], "VALIDATION_ERROR")
            self.query(
                "INSERT INTO order_route(origin,order_id,source) VALUES(%s,%s,%s) ON CONFLICT DO NOTHING",
                actor,
                p["orderId"],
                dest,
            )
            require(
                self.one(
                    "SELECT source FROM order_route WHERE origin=%s AND order_id=%s",
                    actor,
                    p["orderId"],
                )
                == dest,
                "IDEMPOTENCY_CONFLICT",
            )
            self.remember(
                actor,
                "owner",
                p["orderId"],
                digest(p["customerId"]),
                {
                    k: p[k]
                    for k in (
                        "customerId",
                        "cpPaymentId",
                        "room",
                        "provider",
                        "branch",
                        "totalAmount",
                    )
                },
            )
        if op == "booking.cancel":
            self.check_order(actor, dest, p)
        if op == "booking.quote":
            row = self.query(
                """SELECT listing, entitlement_valid_until > now() FROM catalog_listing
                WHERE source=%s AND room_id=%s AND state='PUBLISHED'""",
                dest,
                p["room"]["entityId"],
            ).fetchone()
            require(row, "ROOM_NOT_FOUND")
            listing, entitled = row
            require(actor in listing["allowedOriginPlatformIds"])
            require(entitled, "ENTITLEMENT_REQUIRED")
            self.valid_date(p, listing)
        return dest

    def check_order(self, cp, pp, p):
        require(p["booking"]["platformId"] == pp)
        require(
            self.one(
                "SELECT source FROM order_route WHERE origin=%s AND order_id=%s",
                cp,
                p["orderId"],
            )
            == pp
        )
        owner = self.cached(cp, "owner", p["orderId"])
        require(owner and all(p[k] == v for k, v in owner.items() if k in p))
        accepted = self.cached(cp, "snapshot", p["orderId"])
        if accepted:
            require(accepted["booking"] == p["booking"])
        if "amount" in p:
            require(
                accepted
                and p["amount"]["currency"] == owner["totalAmount"]["currency"]
                and 0 < p["amount"]["amount"] <= owner["totalAmount"]["amount"]
            )

    def event(self, actor, op, p, key):
        if op == "booking.outcome.changed":
            cp = p["originPlatformId"]
            require(self.granted(cp, actor, op))
            self.check_order(cp, actor, p)
            if not self.snapshot(cp, p, event=True):
                return
            target = cp
        else:
            target = p["booking"]["platformId"]
            require(self.granted(actor, target, op))
            self.check_order(actor, target, p)
            binding = self.cached(target, "refund-binding", p["operationId"])
            require(binding and all(p[k] == v for k, v in binding.items()))
        self.send(target, op, "events", key, p)

    def snapshot(self, cp, p, *, event=False):
        order = p["orderId"]
        if self.remember(cp, "snapshot", order, digest(p["booking"]), p):
            return True
        old = self.cached(cp, "snapshot", order)
        if old["reservationVersion"] == p["reservationVersion"]:
            # A reply may precede its event. Do not overwrite the snapshot.
            return event
        if old["reservationVersion"] > p["reservationVersion"]:
            return False
        self.complete(cp, "snapshot", order, p)
        return True

    def publish(self, actor, op, p):
        room = p["room"]
        require(room["platformId"] == actor)
        version = p["publicationVersion"]
        business = canonical([room["entityId"], version])
        self.query("SELECT pg_advisory_xact_lock(hashtext(%s))", canonical(room))
        prev = self.one(
            "SELECT publication_version FROM catalog_listing WHERE source=%s AND room_id=%s",
            actor,
            room["entityId"],
        )
        require(not prev or version >= prev, "STALE_VERSION")
        state = "PUBLISHED" if op == "catalog.publish" else "WITHDRAWN"
        ack = {"room": room, "publicationVersion": version, "state": state}
        if not self.remember(actor, "publication", business, digest([op, p]), ack):
            return ack
        until = listing = None
        if state == "PUBLISHED":
            require(len(wire.encode(p)) <= wire.MAX_PUBLICATION_BYTES, "VALIDATION_ERROR")
            require(all(p[k]["platformId"] == actor for k in ("provider", "branch")))
            require(CITIES.get(p["country"]) == p["cityCode"], "VALIDATION_ERROR")
            ZoneInfo(p["propertyTimeZone"])
            until = datetime.fromisoformat(p["entitlementValidUntil"])
            require(until > now(), "ENTITLEMENT_REQUIRED")
            allowed = []
            for cp in p["allowedOriginPlatformIds"]:
                require(
                    self.active.get(cp) != ("CP", self.active[actor][1]),
                    "VALIDATION_ERROR",
                )
                if self.granted(cp, actor, "rooms.search"):
                    allowed.append(cp)
            listing = Jsonb(
                dict(
                    p,
                    allowedOriginPlatformIds=allowed,
                    reviewSourcePlatformIds=sorted(
                        set(allowed)
                        | {
                            c
                            for c, r in self.active.items()
                            if r == ("CP", self.active[actor][1])
                        }
                    ),
                )
            )
        self.query(
            """INSERT INTO catalog_listing(source,room_id,publication_version,state,
            entitlement_valid_until,listing) VALUES (%s,%s,%s,%s,%s,%s)
            ON CONFLICT (source,room_id) DO UPDATE SET publication_version=excluded.publication_version,
            state=excluded.state, entitlement_valid_until=excluded.entitlement_valid_until,
            listing=excluded.listing""",
            actor,
            room["entityId"],
            version,
            state,
            until,
            listing,
        )
        return ack

    @staticmethod
    def valid_date(p, listing):
        today = (
            now().astimezone(ZoneInfo(listing["propertyTimeZone"])).date().isoformat()
        )
        require(p["checkIn"] >= today, "VALIDATION_ERROR")

    def search(self, ctx, p):
        actor, op = ctx["actor"], ctx["op"]
        grouped = defaultdict(list)
        if op == "rooms.search":
            require(CITIES.get(p["country"]) == p["cityCode"], "VALIDATION_ERROR")
            ctx["limit"] = p.get("limit", 10)
            ctx["query"] = digest({k: v for k, v in p.items() if k != "cursor"})
            ctx["after"] = []
            if p.get("cursor"):
                cursor = self.cached(actor, "cursor", p["cursor"])
                require(cursor and cursor["query"] == ctx["query"], "VALIDATION_ERROR")
                ctx["after"] = cursor["after"]
        stay = {k: p[k] for k in wire.Stay.model_fields}
        for source, rid, listing in self.query(
            """SELECT source,room_id,listing FROM catalog_listing
                WHERE state='PUBLISHED' AND entitlement_valid_until>now()
                AND listing->'allowedOriginPlatformIds' ? %s ORDER BY source,room_id""",
            actor,
        ):
            if not self.granted(actor, source, op):
                continue
            if op == "rooms.search":
                if [source, rid] <= ctx["after"] or any(
                    p[k] != listing[k] for k in ("cityCode", "country")
                ):
                    continue
            elif p["room"] != listing["room"]:
                continue
            self.valid_date(p, listing)
            if listing["capacity"] * p["quantity"] >= p["adults"] + p["children"]:
                grouped[source].append(listing["room"])
        ctx.update(stay=stay, inventory={})
        if not grouped:
            return self.matches(ctx, [])
        self.forward(
            ctx,
            {
                s: dict(stay, rooms=rooms, originPlatformId=actor)
                for s, rooms in grouped.items()
            },
        )

    def matches(self, ctx, missing):
        if not ctx["inventory"] and missing:
            return self.finish(ctx, failure("UPSTREAM_UNAVAILABLE"))
        items = []
        for source, rows in ctx["inventory"].items():
            if not self.granted(ctx["actor"], source, ctx["op"]):
                continue
            for stock in rows:
                ref = stock["room"]
                if stock["availableQuantity"] < ctx["stay"]["quantity"]:
                    continue
                listing = self.one(
                    """SELECT listing FROM catalog_listing WHERE source=%s AND room_id=%s
                    AND entitlement_valid_until>now() AND state='PUBLISHED'
                    AND listing->'allowedOriginPlatformIds' ? %s""",
                    source,
                    ref["entityId"],
                    ctx["actor"],
                )
                if (
                    listing
                    and digest([source, ref["entityId"], listing["publicationVersion"]])
                    in ctx["versions"]
                ):
                    for field in (
                        "entitlementValidUntil",
                        "publicationVersion",
                        "updatedAt",
                        "allowedOriginPlatformIds",
                    ):
                        listing.pop(field, None)
                    items.append(dict(listing, **stock))
        if ctx["op"] == "rooms.get":
            return self.finish(
                ctx, {"data": items[0]} if items else failure("ROOM_NOT_FOUND")
            )
        items.sort(key=lambda x: (x["room"]["platformId"], x["room"]["entityId"]))
        page = {"items": [], "nextCursor": uid(), "unavailableSourcePlatformIds": sorted(missing)}
        # Reserve the cursor up front. Count encoded bytes, including list separators.
        size = len(wire.encode({"data": page}))
        for item in items[:ctx["limit"]]:
            size += len(wire.encode(item)) + bool(page["items"])
            if size > wire.MAX_PAGE_BYTES:
                break
            page["items"].append(item)
        if len(page["items"]) < len(items):
            if not page["items"]:
                return self.finish(ctx, failure("UPSTREAM_UNAVAILABLE"))
            last = page["items"][-1]["room"]
            self.remember(
                ctx["actor"],
                "cursor",
                page["nextCursor"],
                ctx["query"],
                {
                    "query": ctx["query"],
                    "after": [last["platformId"], last["entityId"]],
                },
            )
        else:
            page["nextCursor"] = None
        self.finish(ctx, {"data": page})

    def forward(self, ctx, requests):
        actor, op, corr, attempt = (ctx[k] for k in ("actor", "op", "corr", "attempt"))
        inventory = "inventory" in ctx
        ctx.update(wait=list(requests), failed=[])
        if inventory:
            ctx["versions"] = []
            for source, request in requests.items():
                for room in request["rooms"]:
                    rid = room["entityId"]
                    version = self.one(
                        "SELECT publication_version FROM catalog_listing WHERE source=%s AND room_id=%s",
                        source,
                        rid,
                    )
                    ctx["versions"].append(digest([source, rid, version]))
        if op == "payment.operation":
            payload = next(iter(requests.values()))
            self.remember(
                actor,
                "refund-binding",
                payload["operationId"],
                digest(payload),
                {
                    k: payload[k]
                    for k in ("booking", "amount", "orderId", "cpPaymentId")
                },
            )
        count = self.query(
            """INSERT INTO router_pending(origin,correlation,attempt,context,deadline)
            VALUES(%s,%s,%s,%s,now()+%s*interval '1 second') ON CONFLICT DO NOTHING""",
            actor,
            corr,
            attempt,
            Jsonb(ctx),
            3 if inventory else 5,
        ).rowcount
        if not count:
            return
        for dest, body in requests.items():
            outbound = uid()
            self.query(
                """INSERT INTO hop_correlation(outbound_id,inbound_id,origin,destination,attempt)
                          VALUES(%s,%s,%s,%s,%s)""",
                outbound,
                corr,
                actor,
                dest,
                attempt,
            )
            stem = "inventory.check" if inventory else op
            self.send(
                dest,
                stem,
                "request",
                key_for(stem, body, outbound),
                body,
                outbound,
                attempt,
            )

    def response(self, reply, body):
        sender = reply["actor"]
        ctx = self.one(
            """SELECT p.context FROM router_pending p JOIN hop_correlation h
            ON (p.origin,p.correlation,p.attempt)=(h.origin,h.inbound_id,h.attempt)
            WHERE h.outbound_id=%s AND h.destination=%s AND h.attempt=%s AND p.deadline>now()
            FOR UPDATE OF p""",
            reply["corr"],
            sender,
            reply["attempt"],
        )
        require(ctx and sender in ctx["wait"])
        op = ctx["op"]
        inventory = "inventory" in ctx
        require(reply["op"] == ("inventory.check" if inventory else op))
        require(
            reply["key"]
            == (reply["corr"] if inventory or op == "reviews.read" else ctx["key"])
        )
        require(set(body) in ({"data"}, {"error"}))
        if "error" in body:
            clean = {"error": parse(wire.Error, body["error"])}
        else:
            clean = {"data": parse(wire.REPLIES[reply["op"]], body["data"])}
        if inventory:
            ctx["wait"].remove(sender)
            if "error" in clean:
                ctx["failed"].append(sender)
            else:
                rows = clean["data"]["items"]
                require(all(r["room"]["platformId"] == sender for r in rows))
                require(len({r["room"]["entityId"] for r in rows}) == len(rows))
                ctx["inventory"][sender] = rows
            if not ctx["wait"]:
                return self.matches(ctx, ctx["failed"])
            self.query(
                "UPDATE router_pending SET context=%s WHERE origin=%s AND correlation=%s AND attempt=%s",
                Jsonb(ctx),
                ctx["actor"],
                ctx["corr"],
                ctx["attempt"],
            )
            return
        if "data" in clean:
            data = clean["data"]
            bind = ctx["bind"]
            require(
                all(
                    data[k] == v
                    for k, v in bind.items()
                    if k in data and k != "booking"
                )
            )
            if op == "booking.quote":
                require(
                    all(
                        data[k]["platformId"] == sender
                        for k in ("provider", "branch", "quote")
                    )
                )
            if op == "booking.create":
                require(data["orderDecision"] != "UNKNOWN")
            if data.get("booking"):
                booking = data["booking"]
                require(booking["booking"]["platformId"] == sender)
                require(all(booking[k] == v for k, v in bind.items() if k in booking))
                if self.one(
                    "SELECT true FROM order_route WHERE origin=%s AND order_id=%s",
                    ctx["actor"],
                    booking["orderId"],
                ):
                    self.check_order(ctx["actor"], sender, booking)
                    if not self.snapshot(ctx["actor"], booking):
                        data["booking"] = self.cached(
                            ctx["actor"], "snapshot", booking["orderId"]
                        )
        self.finish(ctx, clean)

    def expire(self):
        self.active = self.registry()
        for (
            ctx,
        ) in self.query("""SELECT context FROM router_pending WHERE deadline<=now()
                                  ORDER BY deadline LIMIT 20 FOR UPDATE SKIP LOCKED"""):
            if "inventory" in ctx:
                self.matches(ctx, ctx["wait"] + ctx["failed"])
            else:
                self.finish(ctx, failure("UPSTREAM_UNAVAILABLE"))
