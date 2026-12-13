-- App and device controls the parent sets per child (installs, USB file transfer, camera, safe browsing,
-- apps turned off / banned / protected), the apps each device reports so the parent can pick from them,
-- and Locate.
--
-- rule_set.device_controls (absent key = default):
--   installs            "none" (default) | "store" (Play Store only, no files) | "all"
--   usb_file_transfer   false (default, blocked) | true
--   camera              true (default, allowed) | false
--   safe_browsing       false (default) | true   (family filter through Private DNS)
--   apps                {"<package>": "off" | "banned"}   off = paused, banned = hidden, also if installed later
--   protected_apps      ["<package>", ...]                  cannot be uninstalled
alter table public.rule_set add column device_controls jsonb not null default '{}';

-- Apps installed on a device, reported by that device. Parents only read.
create table public.device_app (
  device_id  uuid not null references public.device(id) on delete cascade,
  package    text not null check (length(package) between 1 and 255),
  label      text not null default '' check (length(label) <= 200),
  system     boolean not null default false,
  updated_at timestamptz not null default now(),
  primary key (device_id, package)
);

-- Where a device was the last time the parent tapped Locate. One row per device, replaced each time.
create table public.device_location (
  device_id  uuid primary key references public.device(id) on delete cascade,
  lat        double precision not null check (lat between -90 and 90),
  lng        double precision not null check (lng between -180 and 180),
  accuracy_m real check (accuracy_m >= 0),
  at         timestamptz not null
);

do $$
declare t text;
begin
  foreach t in array array['device_app','device_location'] loop
    execute format('alter table public.%I enable row level security', t);
    execute format('create policy "parents read" on public.%I for select to authenticated
      using (exists (select 1 from public.device d where d.id = device_id and private.is_child_parent(d.child_id)))', t);
    execute format('create policy "device reads own" on public.%I for select to authenticated
      using (exists (select 1 from public.device d where d.id = device_id and d.auth_user_id = (select auth.uid())))', t);
    execute format('create policy "device adds own" on public.%I for insert to authenticated
      with check (exists (select 1 from public.device d where d.id = device_id and d.auth_user_id = (select auth.uid())))', t);
    execute format('create policy "device updates own" on public.%I for update to authenticated
      using (exists (select 1 from public.device d where d.id = device_id and d.auth_user_id = (select auth.uid())))
      with check (exists (select 1 from public.device d where d.id = device_id and d.auth_user_id = (select auth.uid())))', t);
    execute format('create policy "device deletes own" on public.%I for delete to authenticated
      using (exists (select 1 from public.device d where d.id = device_id and d.auth_user_id = (select auth.uid())))', t);
  end loop;
end $$;

-- Locate: the device reports its position into device_location.
alter table public.command drop constraint command_kind_check;
alter table public.command add constraint command_kind_check
  check (kind in ('lock','unlock','apply_rules','bedtime','bonus','data','approve_install','status','setup_mode','release','locate'));
