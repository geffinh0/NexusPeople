-- Uma automação só vale para o que acontece depois de ela existir (ou de ser religada).
alter table automation add column active_since timestamptz not null default now();
update automation set active_since = updated_at;
create function automation_restarted() returns trigger language plpgsql set search_path = public as $$
begin
  if new.active and not old.active or new.trigger <> old.trigger then new.active_since := now(); end if;
  return new;
end $$;
create trigger automation_restarted before update on automation for each row execute function automation_restarted();

-- O que originou uma tarefa automática, para uma falha que se repete não abrir outra igual enquanto a primeira está aberta.
alter table task add column automation_key text;
create index on task (tenant_id, automation_key) where automation_key is not null;

-- Até qual recebimento já se avisou que a fonte ficou sem novidades.
alter table data_source add column stale_told_for timestamptz;
create function sources_gone_stale() returns table (tenant_id uuid, source_id uuid) language sql stable security definer set search_path = public as $$
  select s.tenant_id, s.id from data_source s join tenant t on t.id = s.tenant_id and t.active
  where s.active and s.freshness_days is not null and s.last_received_at < now() - make_interval(days => s.freshness_days)
    and s.stale_told_for is distinct from s.last_received_at limit 500
$$;
revoke all on function sources_gone_stale() from public;
grant execute on function sources_gone_stale() to nexus_app;
