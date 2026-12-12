-- Aevora Kids: learning records, rewards, controls, messages and data usage.
--
-- Two kinds of child-scoped tables:
--   records  - written by the child's devices (and parents): device may read, insert and update, never delete.
--   rules    - written by parents only: device may read.

-- ---------- learning records ----------

create table public.topic_progress (
  id            uuid primary key default gen_random_uuid(),
  child_id      uuid not null references public.child(id) on delete cascade,
  enrolment_id  uuid not null references public.enrolment(id) on delete cascade,
  topic_id      uuid not null references public.topic(id),
  minutes       integer not null default 0 check (minutes >= 0),
  best_score    smallint check (best_score between 0 and 100),
  mastered_at   timestamptz,
  updated_at    timestamptz not null default now(),
  unique (enrolment_id, topic_id)
);
create index topic_progress_child_idx on public.topic_progress(child_id);
create index topic_progress_topic_idx on public.topic_progress(topic_id);

create table public.attempt (
  id            uuid primary key default gen_random_uuid(),
  child_id      uuid not null references public.child(id) on delete cascade,
  enrolment_id  uuid not null references public.enrolment(id) on delete cascade,
  question_id   uuid not null references public.question(id),
  correct       boolean not null,
  time_taken_s  integer check (time_taken_s >= 0),
  answered_at   timestamptz not null,
  device_id     uuid references public.device(id) on delete set null
);
create index attempt_child_idx on public.attempt(child_id, answered_at);
create index attempt_enrolment_idx on public.attempt(enrolment_id);
create index attempt_question_idx on public.attempt(question_id);
create index attempt_device_idx on public.attempt(device_id);

-- Spaced repetition (Leitner boxes 1-5 = 1, 3, 7, 14, 30 days).
create table public.review_card (
  child_id      uuid not null references public.child(id) on delete cascade,
  question_id   uuid not null references public.question(id),
  box           smallint not null default 1 check (box between 1 and 5),
  due_date      date not null,
  primary key (child_id, question_id)
);
create index review_card_question_idx on public.review_card(question_id);

create table public.study_session (
  id              uuid primary key default gen_random_uuid(),
  child_id        uuid not null references public.child(id) on delete cascade,
  subject_id      uuid references public.subject(id),
  device_id       uuid references public.device(id) on delete set null,
  started_at      timestamptz not null,
  ended_at        timestamptz,
  active_minutes  integer not null default 0 check (active_minutes >= 0),
  quiz_score      smallint check (quiz_score between 0 and 100),
  earned_minutes  integer not null default 0 check (earned_minutes >= 0)
);
create index study_session_child_idx on public.study_session(child_id, started_at);
create index study_session_subject_idx on public.study_session(subject_id);
create index study_session_device_idx on public.study_session(device_id);

create table public.plan_item (
  id          uuid primary key default gen_random_uuid(),
  child_id    uuid not null references public.child(id) on delete cascade,
  day         date not null,
  subject_id  uuid not null references public.subject(id),
  topic_id    uuid references public.topic(id),
  kind        text not null check (kind in ('lesson','review','revise_first','test')),
  minutes     smallint not null check (minutes > 0),
  done        boolean not null default false
);
create index plan_item_child_day_idx on public.plan_item(child_id, day);
create index plan_item_subject_idx on public.plan_item(subject_id);
create index plan_item_topic_idx on public.plan_item(topic_id);

create table public.report_card (
  id            uuid primary key default gen_random_uuid(),
  enrolment_id  uuid not null references public.enrolment(id) on delete cascade,
  term          smallint not null check (term between 1 and 3),
  data          jsonb not null,
  pdf_url       text,
  created_at    timestamptz not null default now(),
  unique (enrolment_id, term)
);

-- ---------- rewards ----------

create table public.reward_ledger (
  id          uuid primary key default gen_random_uuid(),
  child_id    uuid not null references public.child(id) on delete cascade,
  kind        text not null check (kind in ('earn','spend','bonus','stars','data_mb')),
  amount      integer not null,
  reason      text not null,
  at          timestamptz not null default now(),
  device_id   uuid references public.device(id) on delete set null
);
create index reward_ledger_child_idx on public.reward_ledger(child_id, at);
create index reward_ledger_device_idx on public.reward_ledger(device_id);

create table public.reward_item (
  id          uuid primary key default gen_random_uuid(),
  family_id   uuid not null references public.family(id) on delete cascade,
  name        text not null,
  star_cost   integer not null check (star_cost > 0)
);
create index reward_item_family_idx on public.reward_item(family_id);

-- ---------- controls ----------

create table public.rule_set (
  child_id        uuid primary key references public.child(id) on delete cascade,
  modes           jsonb not null default '{}',     -- schedule modes and allowed apps per mode
  app_categories  jsonb not null default '{}',     -- package/program -> always | study | fun | blocked
  earn_rate       numeric(4,2) not null default 0.5,
  daily_caps      jsonb not null default '{}',
  updated_at      timestamptz not null default now()
);

create table public.command (
  id          uuid primary key default gen_random_uuid(),
  device_id   uuid not null references public.device(id) on delete cascade,
  kind        text not null check (kind in ('lock','unlock','apply_rules','bedtime','bonus','data','approve_install','status')),
  payload     jsonb not null default '{}',
  signature   text not null,
  status      text not null default 'queued' check (status in ('queued','delivered','done','failed')),
  created_at  timestamptz not null default now(),
  done_at     timestamptz
);
create index command_device_idx on public.command(device_id, status);

create table public.request (
  id          uuid primary key default gen_random_uuid(),
  child_id    uuid not null references public.child(id) on delete cascade,
  kind        text not null check (kind in ('more_time','install_app','skip_topic','more_data','reply_whatsapp')),
  detail      jsonb not null default '{}',
  status      text not null default 'pending' check (status in ('pending','approved','denied')),
  decided_by  uuid references public.parent(id) on delete set null,
  created_at  timestamptz not null default now(),
  decided_at  timestamptz
);
create index request_child_idx on public.request(child_id, status);
create index request_decided_by_idx on public.request(decided_by);

-- ---------- messages, SMS and data ----------

create table public.approved_contact (
  id              uuid primary key default gen_random_uuid(),
  child_id        uuid not null references public.child(id) on delete cascade,
  name            text not null,
  phone           text not null,
  allow_messages  boolean not null default true,
  allow_calls     boolean not null default false
);
create index approved_contact_child_idx on public.approved_contact(child_id);

create table public.message (
  id           uuid primary key default gen_random_uuid(),
  child_id     uuid not null references public.child(id) on delete cascade,
  device_id    uuid references public.device(id) on delete set null,
  source       text not null default 'whatsapp' check (source in ('whatsapp')),
  sender       text not null,
  approved     boolean not null,
  body         text,
  media_kind   text check (media_kind in ('photo','voice','video','document','other')),
  received_at  timestamptz not null
);
create index message_child_idx on public.message(child_id, received_at);
create index message_device_idx on public.message(device_id);

create table public.parent_number (
  id                     uuid primary key default gen_random_uuid(),
  family_id              uuid not null references public.family(id) on delete cascade,
  phone                  text not null,
  can_send_sms_commands  boolean not null default true,
  unique (family_id, phone)
);

create table public.sms_command (
  id           uuid primary key default gen_random_uuid(),
  device_id    uuid not null references public.device(id) on delete cascade,
  from_number  text not null,
  command      text not null,
  code_ok      boolean not null,
  result       text,
  received_at  timestamptz not null
);
create index sms_command_device_idx on public.sms_command(device_id, received_at);

create table public.data_rule (
  id         uuid primary key default gen_random_uuid(),
  child_id   uuid not null references public.child(id) on delete cascade,
  kind       text not null check (kind in ('daily','date','weekday','weekly','monthly','per_app','window','strict_allow')),
  network    text not null default 'mobile' check (network in ('mobile','wifi')),
  app        text,                     -- package/program name for per_app and strict_allow
  on_date    date,                     -- kind = 'date'
  weekday    smallint check (weekday between 1 and 7),   -- kind = 'weekday' (1 = Monday)
  limit_mb   integer check (limit_mb >= 0),
  time_window jsonb                    -- kind = 'window': {"from":"16:00","to":"19:00"}
);
create index data_rule_child_idx on public.data_rule(child_id);

create table public.data_usage (
  id         uuid primary key default gen_random_uuid(),
  child_id   uuid not null references public.child(id) on delete cascade,
  device_id  uuid not null references public.device(id) on delete cascade,
  day        date not null,
  app        text not null,
  network    text not null check (network in ('mobile','wifi')),
  bytes      bigint not null check (bytes >= 0),
  unique (device_id, day, app, network)
);
create index data_usage_child_day_idx on public.data_usage(child_id, day);

-- ---------- row level security ----------

alter table public.topic_progress   enable row level security;
alter table public.attempt          enable row level security;
alter table public.review_card      enable row level security;
alter table public.study_session    enable row level security;
alter table public.plan_item        enable row level security;
alter table public.report_card      enable row level security;
alter table public.reward_ledger    enable row level security;
alter table public.reward_item      enable row level security;
alter table public.rule_set         enable row level security;
alter table public.command          enable row level security;
alter table public.request          enable row level security;
alter table public.approved_contact enable row level security;
alter table public.message          enable row level security;
alter table public.parent_number    enable row level security;
alter table public.sms_command      enable row level security;
alter table public.data_rule        enable row level security;
alter table public.data_usage       enable row level security;

-- Records keyed by child_id: parents do everything; the child's devices read, add and update.
do $$
declare t text;
begin
  foreach t in array array['topic_progress','attempt','review_card','study_session','plan_item',
                           'reward_ledger','request','message','data_usage'] loop
    execute format('create policy "parents manage" on public.%I for all to authenticated
                      using (public.is_child_parent(child_id)) with check (public.is_child_parent(child_id))', t);
    execute format('create policy "devices read" on public.%I for select to authenticated
                      using (public.is_child_device(child_id))', t);
    execute format('create policy "devices add" on public.%I for insert to authenticated
                      with check (public.is_child_device(child_id))', t);
    execute format('create policy "devices update" on public.%I for update to authenticated
                      using (public.is_child_device(child_id)) with check (public.is_child_device(child_id))', t);
  end loop;
end $$;

-- Requests: a device may create a request but never approve it.
drop policy "devices update" on public.request;
drop policy "devices add" on public.request;
create policy "devices add pending" on public.request for insert to authenticated
  with check (public.is_child_device(child_id) and status = 'pending' and decided_by is null);

-- Rules keyed by child_id: parents do everything; the child's devices only read.
do $$
declare t text;
begin
  foreach t in array array['rule_set','approved_contact','data_rule'] loop
    execute format('create policy "parents manage" on public.%I for all to authenticated
                      using (public.is_child_parent(child_id)) with check (public.is_child_parent(child_id))', t);
    execute format('create policy "devices read" on public.%I for select to authenticated
                      using (public.is_child_device(child_id))', t);
  end loop;
end $$;

-- Family-level tables.
create policy "parents manage" on public.reward_item for all to authenticated
  using (public.is_family_parent(family_id)) with check (public.is_family_parent(family_id));
create policy "devices read" on public.reward_item for select to authenticated
  using (exists (select 1 from public.child c where c.family_id = reward_item.family_id and public.is_child_device(c.id)));

create policy "parents manage" on public.parent_number for all to authenticated
  using (public.is_family_parent(family_id)) with check (public.is_family_parent(family_id));
create policy "devices read" on public.parent_number for select to authenticated
  using (exists (select 1 from public.child c where c.family_id = parent_number.family_id and public.is_child_device(c.id)));

-- Report cards hang off an enrolment.
create policy "parents manage" on public.report_card for all to authenticated
  using (exists (select 1 from public.enrolment e where e.id = enrolment_id and public.is_child_parent(e.child_id)))
  with check (exists (select 1 from public.enrolment e where e.id = enrolment_id and public.is_child_parent(e.child_id)));
create policy "devices read" on public.report_card for select to authenticated
  using (exists (select 1 from public.enrolment e where e.id = enrolment_id and public.is_child_device(e.child_id)));

-- Device-keyed tables.
create policy "parents manage" on public.command for all to authenticated
  using (exists (select 1 from public.device d where d.id = device_id and public.is_child_parent(d.child_id)))
  with check (exists (select 1 from public.device d where d.id = device_id and public.is_child_parent(d.child_id)));
create policy "device reads own commands" on public.command for select to authenticated
  using (exists (select 1 from public.device d where d.id = device_id and d.auth_user_id = (select auth.uid())));

create policy "parents manage" on public.sms_command for all to authenticated
  using (exists (select 1 from public.device d where d.id = device_id and public.is_child_parent(d.child_id)))
  with check (exists (select 1 from public.device d where d.id = device_id and public.is_child_parent(d.child_id)));
create policy "device logs own sms" on public.sms_command for insert to authenticated
  with check (exists (select 1 from public.device d where d.id = device_id and d.auth_user_id = (select auth.uid())));

-- A device marks one of its own commands delivered/done/failed.
create function public.device_ack_command(p_command_id uuid, p_status text)
returns void language plpgsql security definer set search_path = '' as $$
begin
  if p_status not in ('delivered','done','failed') then raise exception 'bad status'; end if;
  update public.command c
     set status = p_status, done_at = case when p_status in ('done','failed') then now() else c.done_at end
    from public.device d
   where c.id = p_command_id and d.id = c.device_id
     and d.auth_user_id = (select auth.uid()) and d.owner_status = 'active';
  if not found then raise exception 'command not found for this device'; end if;
end;
$$;
revoke execute on function public.device_ack_command(uuid, text) from public, anon;
grant execute on function public.device_ack_command(uuid, text) to authenticated;
