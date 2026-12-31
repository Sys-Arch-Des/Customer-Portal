-- Change the selectable residence and its route only. Existing profiles keep
-- their original residence and account_directory still routes them by shard ID.
UPDATE country
SET country_code = 'US', country_name = 'United States', dialing_code = '+1'
WHERE country_code = 'TH' AND account_shard_id = 2;
