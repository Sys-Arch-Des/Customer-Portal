CREATE TABLE regional_event (
    event_id        uuid            PRIMARY KEY,
    title           varchar(150)    NOT NULL CHECK (btrim(title) <> ''),
    description     varchar(2000)   NOT NULL CHECK (btrim(description) <> ''),
    -- PP's city identifier, for example hcmc. The search link and the suggestions use it.
    pp_city_code    varchar(20)     NOT NULL CHECK (btrim(pp_city_code) <> ''),
    city_name       varchar(100)    NOT NULL CHECK (btrim(city_name) <> ''),
    province        varchar(100),
    country_code    char(2)         NOT NULL CHECK (country_code IN ('VN', 'TH')),
    venue           varchar(200)    NOT NULL CHECK (btrim(venue) <> ''),
    -- Local dates in the event's country. Both days are included.
    start_date      date            NOT NULL,
    end_date        date            NOT NULL,
    -- CANCELLED: deleted by an admin. The row stays because favourites refer to it.
    status          varchar(10)     NOT NULL DEFAULT 'PUBLISHED' CHECK (status IN ('PUBLISHED', 'CANCELLED')),
    version         bigint          NOT NULL DEFAULT 1,
    -- Logical reference to Identity: the admin who created the event.
    created_by      uuid            NOT NULL,
    created_at      timestamptz     NOT NULL DEFAULT now(),
    updated_at      timestamptz     NOT NULL DEFAULT now(),
    CONSTRAINT regional_event_dates_ck CHECK (end_date >= start_date)
);

CREATE INDEX regional_event_published ON regional_event (start_date) WHERE status = 'PUBLISHED';

CREATE TABLE event_favorite (
    favorite_id     uuid            PRIMARY KEY,
    -- Logical reference to Identity.
    customer_id     uuid            NOT NULL,
    event_id        uuid            NOT NULL REFERENCES regional_event (event_id),
    favorited_at    timestamptz     NOT NULL DEFAULT now(),
    -- When CP asks PP for suggestions (M2-44). Fixed at save time, so a later event edit does not move it.
    notify_on       timestamptz     NOT NULL,
    notify_status   varchar(10)     NOT NULL DEFAULT 'SCHEDULED'
                    CHECK (notify_status IN ('SCHEDULED', 'REQUESTED', 'DELIVERED', 'FAILED')),
    notified_at     timestamptz,
    -- NULL while the favourite is active.
    removed_at      timestamptz
);

-- One active favourite per customer and event, also when requests race. A removed one can be saved again.
CREATE UNIQUE INDEX event_favorite_one_active ON event_favorite (customer_id, event_id) WHERE removed_at IS NULL;
CREATE INDEX event_favorite_active_by_event ON event_favorite (event_id) WHERE removed_at IS NULL;