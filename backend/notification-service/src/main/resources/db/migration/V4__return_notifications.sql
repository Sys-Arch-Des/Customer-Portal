-- M2-40: the outcome of the customer's return payment after a cancellation (CP-MONEY-M02, PP-MONEY-M03, contract
-- §8.13 "show the cancellation and financial outcome separately"). One in-app notification per booking and outcome,
-- from booking.status.changed with returnStatus SUCCEEDED, FAILED or UNSUPPORTED (§8.16). The success wording follows
-- the Figma frames "Your return payment is complete" (128:1181, 2038:21534). No amount: PP decides what is returned.
INSERT INTO notification_template (template_code, channel, subject_template, body_template) VALUES
    ('BOOKING_RETURN_SUCCEEDED', 'IN_APP',
     'Your return payment is complete',
     'The payment provider confirmed the return for your cancelled booking{{atProperty}} from {{checkIn}} to {{checkOut}}.'),
    ('BOOKING_RETURN_FAILED', 'IN_APP',
     'We couldn''t complete your return payment',
     'The return for your cancelled booking{{atProperty}} from {{checkIn}} to {{checkOut}} did not go through. We''re following up with the property.'),
    ('BOOKING_RETURN_UNSUPPORTED', 'IN_APP',
     'Your return payment isn''t available yet',
     'The property''s return method isn''t available yet for your cancelled booking{{atProperty}} from {{checkIn}} to {{checkOut}}. We''re following up.');
