-- setup_mode command (DEVICE_SYNC.md section 4): lets an Android phone add accounts and use USB debugging for a while.
-- The kind check was declared inline in 20261212200200_records_and_controls.sql, so Postgres named it
-- command_kind_check (<table>_<column>_check). Dropped without "if exists" so a different name fails loudly
-- instead of leaving the old check in place.
alter table public.command drop constraint command_kind_check;
alter table public.command add constraint command_kind_check
  check (kind in ('lock','unlock','apply_rules','bedtime','bonus','data','approve_install','status','setup_mode'));
