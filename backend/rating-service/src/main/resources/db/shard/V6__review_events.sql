-- A stay is pinned to its provider's shard. The unique active-stay index serializes
-- a delete and a subsequent re-create, even when they have different review IDs.
LOCK TABLE review_record IN SHARE ROW EXCLUSIVE MODE;
CREATE SEQUENCE review_event_version;

CREATE FUNCTION queue_review_change(stay review_record, kind text) RETURNS void
LANGUAGE plpgsql AS $$
DECLARE
    mid text := gen_random_uuid()::text;
    occurred timestamptz := clock_timestamp();
BEGIN
    INSERT INTO outbox_event (message_id, topic, message_key, message_type, envelope)
    VALUES (mid, 'rs.cp.rating.events', stay.source_booking_id, kind,
            jsonb_build_object('messageId', mid, 'correlationId', stay.review_id,
                'timestamp', occurred, 'type', kind,
                'payload', jsonb_build_object('platformId', stay.platform_id,
                    'reviewId', stay.review_id, 'occurredAt', occurred,
                    'bookingId', stay.source_booking_id, 'customerId', stay.customer_id,
                    'version', nextval('review_event_version'))));
END;
$$;

CREATE FUNCTION emit_review_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        PERFORM queue_review_change(NEW, 'review.created');
    ELSE
        PERFORM queue_review_change(OLD, 'review.archived');
    END IF;
    RETURN NULL;
END;
$$;

CREATE TRIGGER review_active_change AFTER INSERT OR DELETE ON review_record
    FOR EACH ROW EXECUTE FUNCTION emit_review_change();

-- Only active rows remain in review_record after V2. Hold the lock until this
-- snapshot and the triggers commit so concurrent writes cannot fall through.
DO $$
BEGIN
    PERFORM queue_review_change(r, 'review.created') FROM review_record r;
END;
$$;
