-- Edit a child, their active enrolment and their subjects in one transaction.
-- security invoker: row-level security still applies (only the child's parents can do this).
-- Subjects already chosen keep their row (and its `hidden` flag); removed ones are deleted; new ones added.
-- If the child has no active enrolment, one is created for p_session.

create function public.update_child(
  p_child_id    uuid,
  p_name        text,
  p_birth_year  smallint,
  p_profile     text,
  p_class_level text,
  p_session     text,
  p_subject_ids uuid[]
) returns void
language plpgsql security invoker set search_path = '' as $$
declare
  eid uuid;
  ids uuid[] := coalesce(p_subject_ids, '{}');
begin
  if exists (
    select 1 from unnest(ids) as x(id)
    left join public.subject s on s.id = x.id
    where s.id is null or s.class_level <> p_class_level
  ) then
    raise exception 'subjects must belong to class %', p_class_level;
  end if;

  update public.child
     set name = p_name, birth_year = p_birth_year, profile_type = p_profile, current_class_level = p_class_level
   where id = p_child_id;
  if not found then raise exception 'child not found'; end if;

  select e.id into eid from public.enrolment e where e.child_id = p_child_id and e.status = 'active';
  if eid is null then
    insert into public.enrolment (child_id, class_level, session)
    values (p_child_id, p_class_level, p_session)
    returning id into eid;
  else
    update public.enrolment set class_level = p_class_level where id = eid;
  end if;

  delete from public.child_subject cs where cs.enrolment_id = eid and not (cs.subject_id = any (ids));
  insert into public.child_subject (enrolment_id, subject_id)
  select eid, x.id from unnest(ids) as x(id)
  on conflict (enrolment_id, subject_id) do nothing;
end;
$$;

revoke execute on function public.update_child(uuid, text, smallint, text, text, text, uuid[]) from public, anon;
grant execute on function public.update_child(uuid, text, smallint, text, text, text, uuid[]) to authenticated;
