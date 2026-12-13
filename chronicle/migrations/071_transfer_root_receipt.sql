-- A lost migration marker must not erase a root decision or replace the archive singleton.
ALTER TABLE ch_transfer_control ADD COLUMN IF NOT EXISTS root_receipt jsonb;
