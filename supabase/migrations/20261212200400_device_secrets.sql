-- Per-device secrets for SMS command codes (HOTP) and offline unlock codes (TOTP).
-- See docs/specs/SHARED_RULES.md section 1. Parents can read them to show codes; devices receive
-- them once at enrolment (enrolment function comes in Phase 1) and keep them locally.

create table public.device_secret (
  device_id     uuid primary key references public.device(id) on delete cascade,
  hotp_secret   bytea not null default extensions.gen_random_bytes(20),
  hotp_counter  integer not null default 0 check (hotp_counter >= 0),   -- last counter the parent app issued
  totp_secret   bytea not null default extensions.gen_random_bytes(20),
  created_at    timestamptz not null default now()
);

alter table public.device_secret enable row level security;

create policy "parents manage device secrets" on public.device_secret for all to authenticated
  using (exists (select 1 from public.device d where d.id = device_id and private.is_child_parent(d.child_id)))
  with check (exists (select 1 from public.device d where d.id = device_id and private.is_child_parent(d.child_id)));

-- Every new device gets its secrets automatically.
create function private.create_device_secret()
returns trigger language plpgsql security definer set search_path = '' as $$
begin
  insert into public.device_secret(device_id) values (new.id);
  return new;
end;
$$;

create trigger device_secret_on_insert after insert on public.device
  for each row execute function private.create_device_secret();
