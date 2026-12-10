-- Where a view was last watched from (updated with the playback position).
-- One row per user + title, so this is the most recent location, not a history.
ALTER TABLE media_view ADD COLUMN IF NOT EXISTS client_ip  VARCHAR(64);
ALTER TABLE media_view ADD COLUMN IF NOT EXISTS user_agent VARCHAR(512);
ALTER TABLE media_view ADD COLUMN IF NOT EXISTS city       VARCHAR(255);
ALTER TABLE media_view ADD COLUMN IF NOT EXISTS region     VARCHAR(255);
ALTER TABLE media_view ADD COLUMN IF NOT EXISTS country    VARCHAR(255);
ALTER TABLE media_view ADD COLUMN IF NOT EXISTS latitude   float(53);
ALTER TABLE media_view ADD COLUMN IF NOT EXISTS longitude  float(53);
