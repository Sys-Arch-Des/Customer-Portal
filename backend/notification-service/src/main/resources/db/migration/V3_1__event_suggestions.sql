-- M2-44: stay suggestions for a favourite event (CP-EVENT-M03). V4 is taken by M2-40, so this one is V3.1.
-- What the app shows besides the text: the event, up to two providers and the search link. NULL for other types.
ALTER TABLE notification ADD COLUMN details jsonb;

INSERT INTO notification_template (template_code, channel, subject_template, body_template) VALUES
    ('EVENT_SUGGESTIONS', 'IN_APP',
     'Places to stay for {{event}}',
     '{{event}} is at {{venue}}, {{city}}, from {{start}} to {{end}}.');