
INSERT INTO notification_template (template_code, channel, subject_template, body_template) VALUES
    ('MEMBERSHIP_ACTIVATED_EMAIL', 'EMAIL',
     'Your RoomScanner Premium is active',
     E'Your Premium membership is active.\n\nStart: {{start}}\nPremium until: {{end}}\nPaid: {{paid}}\n\nPremium does not renew by itself.\n'),
    ('MEMBERSHIP_EXPIRED_EMAIL', 'EMAIL',
     'Your RoomScanner Premium has ended',
     E'Your Premium membership ended on {{end}}.\n\nYour account is now Standard. You can buy Premium again at any time on the Premium page.\n');