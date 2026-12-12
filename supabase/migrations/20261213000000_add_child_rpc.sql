-- Add a child, their active enrolment and their subjects in one transaction.
-- security invoker: row-level security still applies, so only a parent can do this, in their own family.

create function public.add_child(
  p_name        text,
  p_birth_year  smallint,
  p_profile     text,
  p_class_level text,
  p_session     text,
  p_subject_ids uuid[]
) returns uuid
language plpgsql security invoker set search_path = '' as $$
declare
  fid uuid;
  cid uuid;
  eid uuid;
begin
  select p.family_id into fid from public.parent p where p.auth_user_id = (select auth.uid());
  if fid is null then raise exception 'not a parent'; end if;

  if exists (
    select 1 from unnest(coalesce(p_subject_ids, '{}')) as x(id)
    left join public.subject s on s.id = x.id
    where s.id is null or s.class_level <> p_class_level
  ) then
    raise exception 'subjects must belong to class %', p_class_level;
  end if;

  insert into public.child (family_id, name, birth_year, profile_type, current_class_level)
  values (fid, p_name, p_birth_year, p_profile, p_class_level)
  returning id into cid;

  insert into public.enrolment (child_id, class_level, session)
  values (cid, p_class_level, p_session)
  returning id into eid;

  insert into public.child_subject (enrolment_id, subject_id)
  select eid, x.id from unnest(coalesce(p_subject_ids, '{}')) as x(id);

  return cid;
end;
$$;

revoke execute on function public.add_child(text, smallint, text, text, text, uuid[]) from public, anon;
grant execute on function public.add_child(text, smallint, text, text, text, uuid[]) to authenticated;
