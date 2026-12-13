-- Device enrolment by one-time code, per-device command signing key, and the parent's SMS-code counter.
-- See docs/specs/DEVICE_SYNC.md.

-- Command signing key (HMAC-SHA256), 32 bytes, per device. Existing devices get one too.
alter table public.device_secret
  add column command_key bytea not null default extensions.gen_random_bytes(32);

-- One-time enrolment codes. Only the SHA-256 hash is stored. One live code per device.
create table public.device_enrolment (
  device_id   uuid primary key references public.device(id) on delete cascade,
  code_hash   bytea not null unique,
  platform    text not null check (platform in ('android','windows')),
  expires_at  timestamptz not null,
  used_at     timestamptz,
  created_at  timestamptz not null default now()
);
alter table public.device_enrolment enable row level security;
-- Parents may see whether a code is pending/used; nobody reads hashes through the API except the edge function
-- (service role, which bypasses RLS).
create policy "parents read enrolment" on public.device_enrolment for select to authenticated
  using (exists (select 1 from public.device d where d.id = device_id and private.is_child_parent(d.child_id)));

-- Failed enrolment attempts, for throttling (written only by the edge function).
create table public.enrol_attempt (
  id    bigint generated always as identity primary key,
  at    timestamptz not null default now()
);
create index enrol_attempt_at_idx on public.enrol_attempt(at);
alter table public.enrol_attempt enable row level security;   -- no policies: service role only

-- 8 uniformly random digits from a CSPRNG (rejection sampling: 4.2e9 is a multiple of 1e8, so no modulo bias).
create function private.random_8_digits()
returns text language plpgsql volatile set search_path = '' as $$
declare v bigint;
begin
  loop
    v := ('x' || encode(extensions.gen_random_bytes(4), 'hex'))::bit(32)::bigint;   -- 0 .. 4294967295
    exit when v < 4200000000;
  end loop;
  return lpad((v % 100000000)::text, 8, '0');
end;
$$;
revoke all on function private.random_8_digits() from public;
grant execute on function private.random_8_digits() to authenticated;

-- Parent: create a device for a child and a fresh one-time code (8 digits, 30 minutes, single use).
-- security invoker: the device insert and the code upsert go through RLS as the calling parent.
create function public.create_enrolment_code(p_child_id uuid, p_platform text)
returns table (device_id uuid, code text, expires_at timestamptz)
language plpgsql security invoker set search_path = '' as $$
declare
  did uuid;
  c   text;
  exp timestamptz := now() + interval '30 minutes';
begin
  if p_platform not in ('android','windows') then raise exception 'platform must be android or windows'; end if;
  if not private.is_child_parent(p_child_id) then raise exception 'not your child'; end if;

  insert into public.device (child_id, platform) values (p_child_id, p_platform) returning id into did;

  c := private.random_8_digits();

  insert into public.device_enrolment (device_id, code_hash, platform, expires_at)
  values (did, extensions.digest(c, 'sha256'), p_platform, exp);

  return query select did, c, exp;
end;
$$;
revoke execute on function public.create_enrolment_code(uuid, text) from public, anon;
grant execute on function public.create_enrolment_code(uuid, text) to authenticated;

-- Parents insert enrolment rows through the function above (RLS still applies to the insert).
create policy "parents add enrolment" on public.device_enrolment for insert to authenticated
  with check (exists (select 1 from public.device d where d.id = device_id and private.is_child_parent(d.child_id)));

-- Parent: a new code for an existing, not yet enrolled device (replaces any previous code).
create function public.renew_enrolment_code(p_device_id uuid)
returns table (code text, expires_at timestamptz)
language plpgsql security invoker set search_path = '' as $$
declare
  c   text;
  exp timestamptz := now() + interval '30 minutes';
  plat text;
begin
  select d.platform into plat from public.device d
   where d.id = p_device_id and d.owner_status = 'pending' and private.is_child_parent(d.child_id);
  if plat is null then raise exception 'device not found or already enrolled'; end if;
  c := private.random_8_digits();
  delete from public.device_enrolment de where de.device_id = p_device_id;
  insert into public.device_enrolment (device_id, code_hash, platform, expires_at)
  values (p_device_id, extensions.digest(c, 'sha256'), plat, exp);
  return query select c, exp;
end;
$$;
revoke execute on function public.renew_enrolment_code(uuid) from public, anon;
grant execute on function public.renew_enrolment_code(uuid) to authenticated;

create policy "parents replace enrolment" on public.device_enrolment for delete to authenticated
  using (exists (select 1 from public.device d where d.id = device_id and private.is_child_parent(d.child_id)));

-- Parent: take the next HOTP counter for an SMS code, atomically (two parents can't get the same code).
create function public.next_sms_counter(p_device_id uuid)
returns integer
language plpgsql security invoker set search_path = '' as $$
declare n integer;
begin
  update public.device_secret s set hotp_counter = s.hotp_counter + 1
   where s.device_id = p_device_id
  returning s.hotp_counter into n;
  if n is null then raise exception 'device not found'; end if;
  return n;
end;
$$;
revoke execute on function public.next_sms_counter(uuid) from public, anon;
grant execute on function public.next_sms_counter(uuid) to authenticated;

-- Devices skip re-reading rules when rule_set.updated_at is unchanged (DEVICE_SYNC.md section 3), so every
-- change must move it.
create function private.touch_updated_at()
returns trigger language plpgsql set search_path = '' as $$
begin
  new.updated_at := now();
  return new;
end;
$$;
create trigger rule_set_touch before update on public.rule_set
  for each row execute function private.touch_updated_at();
