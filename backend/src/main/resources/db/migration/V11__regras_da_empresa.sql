------------------------------------------------------------------ regras que cada empresa ajusta
create table company_setting (
  tenant_id                  uuid primary key references tenant,
  -- Prazos sugeridos a partir da admissão, quando nenhuma fonte informou a data. Zero não calcula.
  calculate_deadlines        boolean not null default true,
  trial_first_days           int not null default 45 check (trial_first_days between 0 and 90),
  trial_total_days           int not null default 90 check (trial_total_days between 0 and 90),
  -- Quem pediu não aprova o próprio pedido.
  block_self_approval        boolean not null default true,
  -- Depois disto a plataforma sugere anonimizar; nada é apagado sozinho.
  retention_employee_years   int not null default 5 check (retention_employee_years between 1 and 100),
  retention_candidate_months int not null default 12 check (retention_candidate_months between 1 and 120),
  check (trial_first_days <= trial_total_days)
);
insert into company_setting (tenant_id) select id from tenant;

create table holiday (
  id        uuid primary key default gen_random_uuid(),
  tenant_id uuid not null references tenant,
  day       date not null,
  name      text not null check (length(name) between 1 and 100),
  unit_id   uuid, -- nulo: toda a empresa
  yearly    boolean not null default false, -- todo ano no mesmo dia e mês
  unique nulls not distinct (tenant_id, day, unit_id),
  foreign key (tenant_id, unit_id) references unit (tenant_id, id)
);

do $$
declare t text;
begin
  foreach t in array array['company_setting', 'holiday'] loop
    execute format('alter table %I enable row level security', t);
    execute format('create policy tenant_isolation on %I using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant())', t);
  end loop;
end $$;
grant select, update on company_setting to nexus_app;
grant select, insert, update, delete on holiday to nexus_app;

create or replace function seed_company() returns trigger language plpgsql security definer set search_path = public as $$
begin
  insert into document_category (tenant_id, name, restricted, retention_years)
  select new.id, * from (values ('Contrato de trabalho', false, null::int), ('Documento de identificação', false, null), ('Comprovante de residência', false, null),
    ('Atestado médico', true, null), ('Exame ocupacional (ASO)', true, 20), ('Certificado ou treinamento', false, null), ('Rescisão', false, null), ('Outros', false, null)) x;
  insert into company_setting (tenant_id) values (new.id);
  return null;
end $$;

------------------------------------------------------------------ dias úteis com os feriados da empresa e da unidade
create function business_day(day date, tenant uuid, unit uuid) returns boolean language sql stable as $$
  select business_day(day) and not exists (select 1 from holiday h where h.tenant_id = tenant and (h.unit_id is null or h.unit_id = unit)
    and (h.day = business_day.day or h.yearly and to_char(h.day, 'MM-DD') = to_char(business_day.day, 'MM-DD')))
$$;
create function to_business_day(day date, direction int, tenant uuid, unit uuid) returns date language sql stable as $$
  select coalesce((select day + n * direction from generate_series(0, 60) n where business_day(day + n * direction, tenant, unit) order by n limit 1), day)
$$;
create function nth_business_day(month date, n int, tenant uuid) returns date language sql stable as $$
  select d::date from generate_series(date_trunc('month', month), date_trunc('month', month) + interval '1 month - 1 day', interval '1 day') d
  where business_day(d::date, tenant, null) order by d offset greatest(n, 1) - 1 limit 1
$$;

------------------------------------------------------------------ prazos calculados
-- Sugestões para quem não tem a data em nenhuma fonte. Não viram declaração: se uma fonte informar, vale o que ela disser.
--   experiência: conta o dia da admissão; 45 dias a partir do dia 1º terminam no dia 15 do mês seguinte (mês de 30 dias).
--   férias: só o primeiro ciclo, do qual se sabe o início. São 12 meses para adquirir e 12 para tirar, com 30 dias de descanso dentro.
create view employee_calculated with (security_invoker = true) as
select e.tenant_id, e.id as employee_id, x.field, x.value
from employee e join company_setting s on s.tenant_id = e.tenant_id and s.calculate_deadlines
cross join lateral (values
  ('TRIAL_FIRST_ENDS_ON', case when s.trial_first_days > 0 and s.trial_first_days < s.trial_total_days then e.hired_on + s.trial_first_days - 1 end),
  ('TRIAL_ENDS_ON', case when s.trial_total_days > 0 then e.hired_on + s.trial_total_days - 1 end),
  ('VACATION_LIMIT', (e.hired_on + interval '24 months')::date - 30)) x (field, value)
where e.hired_on > brazil_today() - interval '24 months' and x.value is not null
  and employee_situation(e.status, e.hired_on, e.terminated_on, brazil_today()) in ('ACTIVE', 'ON_LEAVE', 'UPCOMING')
  and not exists (select 1 from employee_claim c where c.employee_id = e.id and (c.field = x.field
    or x.field = 'TRIAL_FIRST_ENDS_ON' and c.field = 'TRIAL_ENDS_ON'
    or x.field = 'VACATION_LIMIT' and c.field = 'VACATION_STARTS_ON' and c.selected and c.value::date > e.hired_on));
grant select on employee_calculated to nexus_app;

create or replace function employee_date(employee uuid, field text) returns date language sql stable as $$
  select case when field = 'HIRED_ON' then e.hired_on when field = 'TERMINATED_ON' then effective_termination(e.hired_on, e.terminated_on)
    else coalesce((select c.value::date from employee_claim c where c.employee_id = e.id and c.field = employee_date.field and c.selected),
                  (select k.value from employee_calculated k where k.employee_id = e.id and k.field = employee_date.field)) end
  from employee e where e.id = employee and e.status <> 'WITHDRAWN' and (field = 'TERMINATED_ON' or e.status <> 'TERMINATED')
$$;

------------------------------------------------------------------ quem pediu não aprova
-- Iniciado por uma automação: quem a configurou não é quem pediu.
alter table process add column automatic boolean not null default false;
alter table task add column automatic boolean not null default false;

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
    select d.id, d.expires_on + (a.config ->> 'days')::int from document d left join employee e on e.id = d.employee_id
    where a.trigger = 'DOCUMENT_DATE' and d.tenant_id = a.tenant_id and (a.config ->> 'category' is null or d.category_id = (a.config ->> 'category')::uuid)
      and (e.id is null or employee_situation(e.status, e.hired_on, e.terminated_on, today) in ('ACTIVE', 'ON_LEAVE', 'UPCOMING'))
      and d.expires_on + (a.config ->> 'days')::int between greatest(today - 3, (a.updated_at at time zone 'America/Sao_Paulo')::date) and today
    union all
    select k.id, k.due_on from task k
    where a.trigger = 'TASK_OVERDUE' and k.tenant_id = a.tenant_id and k.status not in ('DONE', 'CANCELLED')
      and k.due_on + 1 between greatest(today - 3, (a.updated_at at time zone 'America/Sao_Paulo')::date) and today
    union all
    select a.id, m.day from (select nth_business_day(today, (a.config ->> 'days')::int, a.tenant_id) as day where a.trigger = 'MONTHLY') m
    where m.day between greatest(today - 3, (a.updated_at at time zone 'America/Sao_Paulo')::date) and today) x
  where a.active and a.trigger in ('EMPLOYEE_DATE', 'DOCUMENT_DATE', 'TASK_OVERDUE', 'MONTHLY')
    and not exists (select 1 from automation_run r where r.automation_id = a.id and r.dedupe = x.subject || ':' || x.day)
    and not exists (select 1 from automation_event v where v.automation_id = a.id and v.subject_id = x.subject and v.detail = x.day::text);
  delete from automation_event where processed_at < now() - interval '7 days';
  return query select tenant_id from automation_event where processed_at is null union select tenant_id from automation_run where status = 'PENDING';
end $$;
