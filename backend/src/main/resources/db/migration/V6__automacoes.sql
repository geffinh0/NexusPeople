create table automation (
  id         uuid primary key default gen_random_uuid(),
  tenant_id  uuid not null references tenant,
  name       text not null,
  active     boolean not null default true,
  trigger    text not null check (trigger in ('EMPLOYEE_CREATED', 'EMPLOYEE_CHANGED', 'EMPLOYEE_DATE', 'IMPORT_DONE', 'CONNECTOR_FAILED', 'TASK_OVERDUE', 'PROCESS_FINISHED')),
  config     jsonb not null, -- detalhes do gatilho e condições
  actions    jsonb not null,
  run_as     uuid not null references app_user, -- age com o acesso atual desta pessoa
  updated_at timestamptz not null default now(),
  unique (tenant_id, id)
);
create index on automation (tenant_id, trigger) where active;

-- Fatos que interessam a alguma automação ativa. Gravados na mesma transação que os causou.
create table automation_event (
  id            bigint generated always as identity primary key,
  tenant_id     uuid not null references tenant,
  kind          text not null,
  subject_id    uuid not null, -- colaborador, importação, fonte, tarefa ou processo
  detail        text,          -- campo alterado, situação do processo ou data
  automation_id uuid,          -- só nos gatilhos de data, que já nascem para uma automação
  batch         text not null default pg_current_xact_id()::text,
  created_at    timestamptz not null default now(),
  processed_at  timestamptz,
  foreign key (tenant_id, automation_id) references automation (tenant_id, id) on delete cascade
);
create index on automation_event (tenant_id, id) where processed_at is null;

create table automation_run (
  id            uuid primary key default gen_random_uuid(),
  tenant_id     uuid not null references tenant,
  automation_id uuid not null,
  dedupe        text not null, -- o mesmo fato nunca executa duas vezes
  subject_id    uuid,
  status        text not null default 'PENDING' check (status in ('PENDING', 'DONE', 'FAILED', 'SKIPPED')),
  message       text,
  created_at    timestamptz not null default now(),
  finished_at   timestamptz,
  unique (automation_id, dedupe),
  foreign key (tenant_id, automation_id) references automation (tenant_id, id) on delete cascade
);
create index on automation_run (tenant_id, automation_id, created_at desc);
create index on automation_run (tenant_id) where status = 'PENDING';

do $$
declare t text;
begin
  foreach t in array array['automation', 'automation_event', 'automation_run'] loop
    execute format('alter table %I enable row level security', t);
    execute format('create policy tenant_isolation on %I using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant())', t);
  end loop;
end $$;
grant select, insert, update, delete on automation to nexus_app;
grant select, insert, update on automation_event, automation_run to nexus_app;

-- Os fatos vêm das próprias tabelas: assim valem igual para formulário, planilha e API, e nenhum caminho os esquece.
create function on_employee_created() returns trigger language plpgsql set search_path = public as $$
begin
  if exists (select 1 from automation where active and trigger = 'EMPLOYEE_CREATED') then
    insert into automation_event (tenant_id, kind, subject_id) select tenant_id, 'EMPLOYEE_CREATED', id from added;
  end if;
  return null;
end $$;
create trigger employee_created after insert on employee referencing new table as added for each statement execute function on_employee_created();

create function on_employee_changed() returns trigger language plpgsql set search_path = public as $$
begin
  if exists (select 1 from automation where active and trigger = 'EMPLOYEE_CHANGED') then
    insert into automation_event (tenant_id, kind, subject_id, detail)
    select n.tenant_id, 'EMPLOYEE_CHANGED', n.id, f.field
    from after n join before o on o.id = n.id cross join lateral (values
      ('STATUS', o.status is distinct from n.status), ('DEPARTMENT', o.department_id is distinct from n.department_id),
      ('UNIT', o.unit_id is distinct from n.unit_id), ('POSITION', o.job_position_id is distinct from n.job_position_id)) as f (field, changed)
    where f.changed and n.created_at < now(); -- o preenchimento inicial de um cadastro novo não é mudança
  end if;
  return null;
end $$;
create trigger employee_changed after update on employee referencing old table as before new table as after for each statement execute function on_employee_changed();

create function on_status_fact() returns trigger language plpgsql set search_path = public as $$
declare k text; s uuid; d text;
begin
  if tg_table_name = 'import_run' then
    k := 'IMPORT_DONE'; s := new.id; d := case when new.failed + new.pending > 0 then 'PROBLEMS' end;
  elsif tg_table_name = 'process' then
    k := 'PROCESS_FINISHED'; s := new.id; d := new.status;
  else
    k := 'CONNECTOR_FAILED'; select source_id into s from connector where id = new.connector_id;
  end if;
  insert into automation_event (tenant_id, kind, subject_id, detail)
  select new.tenant_id, k, s, d where exists (select 1 from automation where active and trigger = k);
  return null;
end $$;
create trigger import_done after update on import_run for each row when (old.status <> 'DONE' and new.status = 'DONE') execute function on_status_fact();
create trigger process_finished after update on process for each row when (old.status <> new.status and new.status in ('DONE', 'REJECTED')) execute function on_status_fact();
create trigger connector_failed after update on connector_run for each row when (old.status <> 'FAILED' and new.status = 'FAILED') execute function on_status_fact();

-- Para todas as empresas: cria os fatos que dependem do calendário e devolve só quais empresas têm o que executar.
-- Olha até três dias para trás, para não perder datas se o servidor ficar parado, mas nunca antes de a automação existir.
create function companies_with_automation_work() returns setof uuid language plpgsql security definer set search_path = public as $$
declare today date := (now() at time zone 'America/Sao_Paulo')::date;
begin
  insert into automation_event (tenant_id, kind, subject_id, detail, automation_id, batch)
  select a.tenant_id, a.trigger, x.subject, x.day::text, a.id, 'day:' || today
  from automation a join tenant t on t.id = a.tenant_id and t.active cross join lateral (
    select e.id as subject, d.day from employee e
    cross join lateral (select case a.config ->> 'field' when 'HIRED_ON' then e.hired_on else e.terminated_on end + (a.config ->> 'days')::int as day) d
    where a.trigger = 'EMPLOYEE_DATE' and e.tenant_id = a.tenant_id and (a.config ->> 'field' <> 'HIRED_ON' or e.status <> 'TERMINATED')
      and d.day between greatest(today - 3, (a.updated_at at time zone 'America/Sao_Paulo')::date) and today
    union all
    select k.id, k.due_on from task k
    where a.trigger = 'TASK_OVERDUE' and k.tenant_id = a.tenant_id and k.status not in ('DONE', 'CANCELLED')
      and k.due_on + 1 between greatest(today - 3, (a.updated_at at time zone 'America/Sao_Paulo')::date) and today) x
  where a.active and a.trigger in ('EMPLOYEE_DATE', 'TASK_OVERDUE')
    and not exists (select 1 from automation_run r where r.automation_id = a.id and r.dedupe = x.subject || ':' || x.day)
    and not exists (select 1 from automation_event v where v.automation_id = a.id and v.subject_id = x.subject and v.detail = x.day::text);
  delete from automation_event where processed_at < now() - interval '7 days';
  return query select tenant_id from automation_event where processed_at is null union select tenant_id from automation_run where status = 'PENDING';
end $$;
revoke all on function companies_with_automation_work() from public;
grant execute on function companies_with_automation_work() to nexus_app;

update role set permissions = array_append(permissions, 'AUTOMATIONS_MANAGE')
where system and name in ('Administrador da empresa', 'RH', 'Departamento Pessoal');
