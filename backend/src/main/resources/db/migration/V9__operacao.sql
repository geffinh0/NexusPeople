------------------------------------------------------------------ dias úteis
create function easter(y int) returns date language plpgsql immutable strict parallel safe as $$
declare a int := y % 19; b int := y / 100; c int := y % 100; h int; l int; m int;
begin
  h := (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30;
  l := (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7;
  m := (a + 11 * h + 22 * l) / 451;
  return make_date(y, (h + l - 7 * m + 114) / 31, (h + l - 7 * m + 114) % 31 + 1);
end $$;

-- Só feriados nacionais. Os estaduais e municipais variam por unidade e não são considerados.
create function business_day(day date) returns boolean language sql immutable strict parallel safe as $$
  select extract(isodow from day) < 6 and to_char(day, 'MM-DD') not in ('01-01', '04-21', '05-01', '09-07', '10-12', '11-02', '11-15', '11-20', '12-25')
    and day <> easter(extract(year from day)::int) - 2
$$;
-- O próprio dia, se for útil; senão, o útil mais próximo na direção pedida (1 ou -1).
create function to_business_day(day date, direction int) returns date language sql immutable strict parallel safe as
$$ select day + n * direction from generate_series(0, 10) n where business_day(day + n * direction) order by n limit 1 $$;
create function nth_business_day(month date, n int) returns date language sql immutable strict parallel safe as $$
  select d::date from generate_series(date_trunc('month', month), date_trunc('month', month) + interval '1 month - 1 day', interval '1 day') d
  where business_day(d::date) order by d offset greatest(n, 1) - 1 limit 1
$$;

------------------------------------------------------------------ processos
-- json, e não jsonb, mantém os campos na ordem do modelo.
alter table process alter column fields drop default;
alter table process alter column fields type json using fields::json;
alter table process alter column fields set default '{}';
alter table process add column restricted text[] not null default '{}'; -- campos que só gestão, quem pediu e quem aprova veem
-- Aberto a pedidos: qualquer pessoa com acesso a tarefas pode iniciar, e quem recebe cuida das etapas sem responsável.
alter table process_template add column request_assignee_id uuid;
alter table process_template add foreign key (tenant_id, request_assignee_id) references membership (tenant_id, user_id);

------------------------------------------------------------------ avisos
-- O nome da pessoa é resolvido na leitura, para respeitar o que cada um pode ver.
alter table notification add column employee_id uuid;
alter table notification add foreign key (tenant_id, employee_id) references employee (tenant_id, id) on delete set null (employee_id);

create or replace function notify_due_tasks() returns void language sql security definer set search_path = public as $$
  insert into notification (tenant_id, user_id, text, link, dedupe, employee_id)
  select t.tenant_id, t.assignee_id,
    case when t.due_on < d.today then 'Atrasada: ' when t.due_on = d.today then 'Vence hoje: ' else 'Vence amanhã: ' end || t.title,
    '/tarefas/' || t.id,
    case when t.due_on < d.today then 'late:' else 'due:' end || t.id || ':' || t.due_on, t.employee_id
  from task t join tenant c on c.id = t.tenant_id and c.active cross join (select brazil_today() as today) d
  where t.assignee_id is not null and t.status not in ('DONE', 'CANCELLED') and t.due_on <= d.today + 1
  on conflict do nothing;
$$;

------------------------------------------------------------------ automações
alter table automation drop constraint automation_trigger_check;
alter table automation add constraint automation_trigger_check check (trigger in
  ('EMPLOYEE_CREATED', 'EMPLOYEE_CHANGED', 'EMPLOYEE_DATE', 'IMPORT_DONE', 'CONNECTOR_FAILED', 'TASK_OVERDUE', 'PROCESS_FINISHED', 'MONTHLY'));

-- Data de uma pessoa: admissão, desligamento ou um dos campos com prazo.
create function employee_date(employee uuid, field text) returns date language sql stable as $$
  select case when field = 'HIRED_ON' then e.hired_on when field = 'TERMINATED_ON' then effective_termination(e.hired_on, e.terminated_on)
    else (select c.value::date from employee_claim c where c.employee_id = e.id and c.field = employee_date.field and c.selected) end
  from employee e where e.id = employee and e.status <> 'WITHDRAWN' and (field = 'TERMINATED_ON' or e.status <> 'TERMINATED')
$$;

create or replace function companies_with_automation_work() returns setof uuid language plpgsql security definer set search_path = public as $$
declare today date := brazil_today();
begin
  insert into automation_event (tenant_id, kind, subject_id, detail, automation_id, batch)
  select a.tenant_id, a.trigger, x.subject, x.day::text, a.id, 'day:' || today
  from automation a join tenant t on t.id = a.tenant_id and t.active cross join lateral (
    select e.id as subject, d.day from employee e
    cross join lateral (select employee_date(e.id, a.config ->> 'field') + (a.config ->> 'days')::int as day) d
    where a.trigger = 'EMPLOYEE_DATE' and e.tenant_id = a.tenant_id
      and d.day between greatest(today - 3, (a.updated_at at time zone 'America/Sao_Paulo')::date) and today
    union all
    select k.id, k.due_on from task k
    where a.trigger = 'TASK_OVERDUE' and k.tenant_id = a.tenant_id and k.status not in ('DONE', 'CANCELLED')
      and k.due_on + 1 between greatest(today - 3, (a.updated_at at time zone 'America/Sao_Paulo')::date) and today
    union all
    select a.id, nth_business_day(today, (a.config ->> 'days')::int)
    where a.trigger = 'MONTHLY' and nth_business_day(today, (a.config ->> 'days')::int) between greatest(today - 3, (a.updated_at at time zone 'America/Sao_Paulo')::date) and today) x
  where a.active and a.trigger in ('EMPLOYEE_DATE', 'TASK_OVERDUE', 'MONTHLY')
    and not exists (select 1 from automation_run r where r.automation_id = a.id and r.dedupe = x.subject || ':' || x.day)
    and not exists (select 1 from automation_event v where v.automation_id = a.id and v.subject_id = x.subject and v.detail = x.day::text);
  delete from automation_event where processed_at < now() - interval '7 days';
  return query select tenant_id from automation_event where processed_at is null union select tenant_id from automation_run where status = 'PENDING';
end $$;

------------------------------------------------------------------ fechamento do mês
-- Retrato dos números no fechamento, para comparar um mês com o outro mesmo que os cadastros mudem depois.
create table month_closing (
  tenant_id    uuid not null references tenant,
  month        date not null check (extract(day from month) = 1),
  headcount    int not null,
  hires        int not null,
  terminations int not null,
  payroll      bytea, -- cifrado: total, quantas pessoas e departamentos com grupo suficiente
  closed_by    uuid not null references app_user,
  closed_at    timestamptz not null default now(),
  primary key (tenant_id, month)
);
alter table month_closing enable row level security;
create policy tenant_isolation on month_closing using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant());
grant select, insert, update on month_closing to nexus_app;
