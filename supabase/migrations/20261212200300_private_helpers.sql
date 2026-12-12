-- Move the RLS helper functions out of the API-exposed public schema, so they cannot be called
-- as /rest/v1/rpc/... endpoints. Policies keep working: they reference functions by OID.
-- can_access_child was unused by any policy and is dropped.

create schema if not exists private;
revoke all on schema private from public, anon;
grant usage on schema private to authenticated;

drop function public.can_access_child(uuid);

alter function public.is_family_parent(uuid) set schema private;
alter function public.is_child_parent(uuid)  set schema private;
alter function public.is_child_device(uuid)  set schema private;
