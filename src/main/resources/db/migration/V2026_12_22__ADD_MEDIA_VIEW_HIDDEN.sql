-- Set when a series is removed from "Continue watching". Its views are kept, so episodes still show their progress.
ALTER TABLE media_view ADD COLUMN hidden boolean NOT NULL DEFAULT false;
