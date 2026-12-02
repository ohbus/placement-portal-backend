create or replace function result_versions_append_only_guard() returns trigger
language plpgsql as $$
begin
    raise exception 'published result versions are immutable';
end;
$$;

drop trigger if exists result_versions_append_only on result_versions;
create trigger result_versions_append_only
before update or delete on result_versions
for each row execute function result_versions_append_only_guard();
