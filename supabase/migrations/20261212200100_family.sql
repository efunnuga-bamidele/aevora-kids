-- Aevora Kids: families, parents, children, devices, enrolment and the access helpers.
--
-- Who can see what:
--   * A parent (auth user listed in public.parent) sees and manages everything in their family.
--   * A child device (auth user listed in public.device) sees its own child's data and can add
--     records for that child; it cannot change rules. Devices change their own status only
--     through the security-definer functions at the end of this file.
--   * Nobody sees another family's data.

create table public.family (
  id          uuid primary key default gen_random_uuid(),
  name        text not null,
  created_at  timestamptz not null default now()
);

create table public.parent (
  id            uuid primary key default gen_random_uuid(),
  family_id     uuid not null references public.family(id) on delete cascade,
  auth_user_id  uuid not null unique references auth.users(id) on delete cascade,
  name          text not null,
  created_at    timestamptz not null default now()
);
create index parent_family_idx on public.parent(family_id);

create table public.child (
  id                  uuid primary key default gen_random_uuid(),
  family_id           uuid not null references public.family(id) on delete cascade,
  name                text not null,
  birth_year          smallint,
  profile_type        text not null check (profile_type in ('early','senior')),
  current_class_level text not null references public.class_level(code),
  curriculum_id       text not null default 'NERDC-2025' references public.curriculum_version(id),
  created_at          timestamptz not null default now()
);
create index child_family_idx on public.child(family_id);
create index child_class_level_idx on public.child(current_class_level);
create index child_curriculum_idx on public.child(curriculum_id);

create table public.device (
  id            uuid primary key default gen_random_uuid(),
  child_id      uuid not null references public.child(id) on delete cascade,
  auth_user_id  uuid unique references auth.users(id) on delete set null,  -- set when the device is enrolled
  platform      text not null check (platform in ('android','windows','ipad')),
  model         text,
  push_token    text,
  owner_status  text not null default 'pending' check (owner_status in ('pending','active','lost','retired')),
  last_seen     timestamptz,
  battery       smallint check (battery between 0 and 100),
  created_at    timestamptz not null default now()
);
create index device_child_idx on public.device(child_id);

-- One row per child per school session; archived rows keep all their records forever.
create table public.enrolment (
  id           uuid primary key default gen_random_uuid(),
  child_id     uuid not null references public.child(id) on delete cascade,
  class_level  text not null references public.class_level(code),
  session      text not null check (session ~ '^\d{4}/\d{4}$'),   -- '2026/2027'
  status       text not null default 'active' check (status in ('active','archived','repeated')),
  stream       text check (stream in ('science','arts','commercial')),
  created_at   timestamptz not null default now(),
  unique (child_id, session)
);
create index enrolment_class_level_idx on public.enrolment(class_level);
create unique index enrolment_one_active_idx on public.enrolment(child_id) where status = 'active';

-- Which subjects a child takes this session (the parent's choices: religion, language, trade, optional).
create table public.child_subject (
  enrolment_id uuid not null references public.enrolment(id) on delete cascade,
  subject_id   uuid not null references public.subject(id),
  hidden       boolean not null default false,
  primary key (enrolment_id, subject_id)
);
create index child_subject_subject_idx on public.child_subject(subject_id);

create table public.term_calendar (
  id             uuid primary key default gen_random_uuid(),
  child_id       uuid not null references public.child(id) on delete cascade,
  session        text not null check (session ~ '^\d{4}/\d{4}$'),
  term           smallint not null check (term between 1 and 3),
  resumption     date not null,
  midterm_start  date,
  midterm_end    date,
  exam_start     date,
  vacation       date,
  unique (child_id, session, term)
);

-- ---------- access helpers ----------
-- security definer so policies can look up membership without recursive RLS checks.

create function public.is_family_parent(fid uuid)
returns boolean language sql stable security definer set search_path = '' as $$
  select exists (
    select 1 from public.parent p
    where p.family_id = fid and p.auth_user_id = (select auth.uid())
  );
$$;

create function public.is_child_parent(cid uuid)
returns boolean language sql stable security definer set search_path = '' as $$
  select exists (
    select 1 from public.child c
    join public.parent p on p.family_id = c.family_id
    where c.id = cid and p.auth_user_id = (select auth.uid())
  );
$$;

create function public.is_child_device(cid uuid)
returns boolean language sql stable security definer set search_path = '' as $$
  select exists (
    select 1 from public.device d
    where d.child_id = cid and d.auth_user_id = (select auth.uid()) and d.owner_status = 'active'
  );
$$;

create function public.can_access_child(cid uuid)
returns boolean language sql stable security definer set search_path = '' as $$
  select public.is_child_parent(cid) or public.is_child_device(cid);
$$;

revoke execute on function public.is_family_parent(uuid), public.is_child_parent(uuid),
  public.is_child_device(uuid), public.can_access_child(uuid) from public, anon;
grant execute on function public.is_family_parent(uuid), public.is_child_parent(uuid),
  public.is_child_device(uuid), public.can_access_child(uuid) to authenticated;

-- ---------- row level security ----------

alter table public.family        enable row level security;
alter table public.parent        enable row level security;
alter table public.child         enable row level security;
alter table public.device        enable row level security;
alter table public.enrolment     enable row level security;
alter table public.child_subject enable row level security;
alter table public.term_calendar enable row level security;

create policy "parents read their family"   on public.family for select to authenticated using (public.is_family_parent(id));
create policy "parents update their family" on public.family for update to authenticated using (public.is_family_parent(id)) with check (public.is_family_parent(id));

create policy "parents read family parents" on public.parent for select to authenticated using (public.is_family_parent(family_id));
create policy "parents update own name"     on public.parent for update to authenticated
  using (auth_user_id = (select auth.uid())) with check (auth_user_id = (select auth.uid()) and public.is_family_parent(family_id));

create policy "parents manage children" on public.child for all to authenticated
  using (public.is_family_parent(family_id)) with check (public.is_family_parent(family_id));
create policy "devices read own child"  on public.child for select to authenticated using (public.is_child_device(id));

create policy "parents manage devices" on public.device for all to authenticated
  using (public.is_child_parent(child_id)) with check (public.is_child_parent(child_id));
create policy "devices read themselves" on public.device for select to authenticated using (auth_user_id = (select auth.uid()));

create policy "parents manage enrolment" on public.enrolment for all to authenticated
  using (public.is_child_parent(child_id)) with check (public.is_child_parent(child_id));
create policy "devices read enrolment"   on public.enrolment for select to authenticated using (public.is_child_device(child_id));

create policy "parents manage child subjects" on public.child_subject for all to authenticated
  using (exists (select 1 from public.enrolment e where e.id = enrolment_id and public.is_child_parent(e.child_id)))
  with check (exists (select 1 from public.enrolment e where e.id = enrolment_id and public.is_child_parent(e.child_id)));
create policy "devices read child subjects" on public.child_subject for select to authenticated
  using (exists (select 1 from public.enrolment e where e.id = enrolment_id and public.is_child_device(e.child_id)));

create policy "parents manage calendar" on public.term_calendar for all to authenticated
  using (public.is_child_parent(child_id)) with check (public.is_child_parent(child_id));
create policy "devices read calendar"   on public.term_calendar for select to authenticated using (public.is_child_device(child_id));

-- ---------- functions ----------

-- First sign-in: create a family and register the caller as its first parent.
create function public.create_family(family_name text, parent_name text)
returns uuid language plpgsql security definer set search_path = '' as $$
declare fid uuid;
begin
  if (select auth.uid()) is null then raise exception 'not signed in'; end if;
  if exists (select 1 from public.parent where auth_user_id = (select auth.uid())) then
    raise exception 'already a parent in a family';
  end if;
  insert into public.family(name) values (family_name) returning id into fid;
  insert into public.parent(family_id, auth_user_id, name) values (fid, (select auth.uid()), parent_name);
  return fid;
end;
$$;

-- A child device reports in: last seen time, battery, push token.
create function public.device_heartbeat(p_battery smallint, p_push_token text)
returns void language plpgsql security definer set search_path = '' as $$
begin
  update public.device
     set last_seen = now(), battery = p_battery, push_token = coalesce(p_push_token, push_token)
   where auth_user_id = (select auth.uid()) and owner_status = 'active';
  if not found then raise exception 'not an active device'; end if;
end;
$$;

revoke execute on function public.create_family(text, text), public.device_heartbeat(smallint, text) from public, anon;
grant execute on function public.create_family(text, text), public.device_heartbeat(smallint, text) to authenticated;
