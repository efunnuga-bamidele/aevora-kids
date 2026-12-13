-- A device reports whether its protections are really on (Android: Device Owner with uninstall blocked).
-- null = not reported (an older app, or a platform that does not report it yet).
alter table public.device add column protected boolean;

-- Same call as before plus an optional p_protected, so devices on older apps keep working (PostgREST fills the default).
drop function public.device_heartbeat(smallint, text);
create function public.device_heartbeat(p_battery smallint, p_push_token text, p_protected boolean default null)
returns void language plpgsql security definer set search_path = '' as $$
begin
  update public.device
     set last_seen = now(), battery = p_battery, push_token = coalesce(p_push_token, push_token), protected = p_protected
   where auth_user_id = (select auth.uid()) and owner_status = 'active';
  if not found then raise exception 'not an active device'; end if;
end;
$$;

revoke execute on function public.device_heartbeat(smallint, text, boolean) from public, anon;
grant execute on function public.device_heartbeat(smallint, text, boolean) to authenticated;
