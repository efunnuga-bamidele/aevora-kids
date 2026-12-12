-- Aevora Kids: curriculum structure and content.
-- Readable by any signed-in user (parents and child devices); written only by the service role
-- (seed scripts and the content-review tools), so there are no insert/update/delete policies.

create table public.curriculum_version (
  id            text primary key,                      -- e.g. 'NERDC-2025'
  name          text not null,
  note          text
);

create table public.class_level (
  code          text primary key,                      -- KG1, KG2, PRY1..PRY6, JSS1..JSS3, SS1..SS3
  name          text not null,
  stage         text not null check (stage in ('KG','PRIMARY','JSS','SS')),
  ord           smallint not null unique               -- position on the class ladder
);

create table public.subject (
  id            uuid primary key default gen_random_uuid(),
  curriculum_id text not null references public.curriculum_version(id),
  class_level   text not null references public.class_level(code),
  code          text not null,                         -- e.g. 'MTH'
  name          text not null,
  category      text not null check (category in ('core','religion','nigerian_language','trade','optional')),
  choose_group  text,                                  -- subjects sharing a group are alternatives (pick one)
  unique (curriculum_id, class_level, code)
);
create index subject_class_level_idx on public.subject(class_level);

-- Every week of every term, including non-teaching weeks.
create table public.curriculum_week (
  subject_id    uuid not null references public.subject(id) on delete cascade,
  term          smallint not null check (term between 1 and 3),
  week          smallint not null check (week between 1 and 13),
  kind          text not null check (kind in ('lesson','revision','midterm_break','exam')),
  primary key (subject_id, term, week)
);

create table public.topic (
  id            uuid primary key default gen_random_uuid(),
  subject_id    uuid not null references public.subject(id) on delete cascade,
  term          smallint not null check (term between 1 and 3),
  week          smallint not null check (week between 1 and 13),
  ord           smallint not null default 1,           -- order within the week
  title         text not null,
  subtopics     text[] not null default '{}',
  status        text not null default 'draft' check (status in ('draft','approved')),
  unique (subject_id, term, week, ord)
);

create table public.lesson (
  id            uuid primary key default gen_random_uuid(),
  topic_id      uuid not null references public.topic(id) on delete cascade,
  ord           smallint not null,
  title         text not null,
  body          text not null,                         -- markdown
  media         jsonb not null default '[]',
  status        text not null default 'draft' check (status in ('draft','approved','rejected')),
  unique (topic_id, ord)
);

create table public.question (
  id            uuid primary key default gen_random_uuid(),
  topic_id      uuid not null references public.topic(id) on delete cascade,
  kind          text not null check (kind in ('objective','theory')),
  body          text not null,
  options       jsonb,                                 -- objective: ["A ...","B ..."]
  answer        text not null,
  explanation   text,
  difficulty    smallint not null default 2 check (difficulty between 1 and 3),
  is_topic_test boolean not null default false,
  status        text not null default 'draft' check (status in ('draft','approved','rejected'))
);
create index question_topic_idx on public.question(topic_id);

-- Versioned offline content packs (files hosted on GitHub Releases).
create table public.content_pack (
  id            uuid primary key default gen_random_uuid(),
  curriculum_id text not null references public.curriculum_version(id),
  class_level   text not null references public.class_level(code),
  version       integer not null,
  url           text not null,
  size_bytes    bigint,
  created_at    timestamptz not null default now(),
  unique (curriculum_id, class_level, version)
);
create index content_pack_class_level_idx on public.content_pack(class_level);

alter table public.curriculum_version enable row level security;
alter table public.class_level        enable row level security;
alter table public.subject            enable row level security;
alter table public.curriculum_week    enable row level security;
alter table public.topic              enable row level security;
alter table public.lesson             enable row level security;
alter table public.question           enable row level security;
alter table public.content_pack       enable row level security;

create policy "signed-in users read" on public.curriculum_version for select to authenticated using (true);
create policy "signed-in users read" on public.class_level        for select to authenticated using (true);
create policy "signed-in users read" on public.subject            for select to authenticated using (true);
create policy "signed-in users read" on public.curriculum_week    for select to authenticated using (true);
create policy "signed-in users read" on public.topic              for select to authenticated using (true);
create policy "signed-in users read" on public.content_pack       for select to authenticated using (true);
-- Lessons and questions: only approved content reaches devices.
create policy "signed-in users read approved" on public.lesson   for select to authenticated using (status = 'approved');
create policy "signed-in users read approved" on public.question for select to authenticated using (status = 'approved');

insert into public.class_level (code, name, stage, ord) values
  ('KG1','Kindergarten 1','KG',1), ('KG2','Kindergarten 2','KG',2),
  ('PRY1','Primary 1','PRIMARY',3), ('PRY2','Primary 2','PRIMARY',4), ('PRY3','Primary 3','PRIMARY',5),
  ('PRY4','Primary 4','PRIMARY',6), ('PRY5','Primary 5','PRIMARY',7), ('PRY6','Primary 6','PRIMARY',8),
  ('JSS1','JSS 1','JSS',9), ('JSS2','JSS 2','JSS',10), ('JSS3','JSS 3','JSS',11),
  ('SS1','SS 1','SS',12), ('SS2','SS 2','SS',13), ('SS3','SS 3','SS',14);

insert into public.curriculum_version (id, name, note) values
  ('NERDC-2025', 'Revised national curriculum (NERDC, 2025)',
   'Takes effect at the start of each cycle: Primary 1, Primary 4, JSS1, SS1.');
