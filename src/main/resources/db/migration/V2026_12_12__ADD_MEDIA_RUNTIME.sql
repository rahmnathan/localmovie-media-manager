-- Runtime in minutes from OMDb. NULL = not looked up yet (RuntimeBackfillService fills these in), 0 = OMDb has none.
ALTER TABLE media ADD COLUMN IF NOT EXISTS runtime_minutes INTEGER;
