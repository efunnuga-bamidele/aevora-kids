-- release command (DEVICE_SYNC.md section 4): an Android phone lifts all of Novrin's restrictions and stops being
-- Device Owner, so it goes back to normal. Same constraint as 20261213140000_command_setup_mode.sql, plus 'release'.
-- Dropped without "if exists" so a different name fails loudly instead of leaving the old check in place.
alter table public.command drop constraint command_kind_check;
alter table public.command add constraint command_kind_check
  check (kind in ('lock','unlock','apply_rules','bedtime','bonus','data','approve_install','status','setup_mode','release'));
