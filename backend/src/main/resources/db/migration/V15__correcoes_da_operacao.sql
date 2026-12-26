------------------------------------------------------------------ permissões que estavam juntas
-- Decidir aprovações deixa de vir junto com o uso de tarefas. Perfis próprios da empresa continuam podendo o que já podiam.
update role set permissions = array_append(permissions, 'APPROVALS_DECIDE') where 'TASKS_USE' = any(permissions) and not (system and name = 'Analista');
-- Anexar não exige mais poder excluir; excluir candidato não vem mais junto com cuidar da vaga.
update role set permissions = array_append(permissions, 'DOCUMENTS_ATTACH') where 'DOCUMENTS_MANAGE' = any(permissions);
update role set permissions = array_append(permissions, 'RECRUITING_DELETE') where 'RECRUITING_MANAGE' = any(permissions);

------------------------------------------------------------------ envio repetido
-- A resposta se perdeu e a pessoa enviou de novo: a chave do primeiro envio impede gravar duas vezes.
create table request_key (
  user_id uuid not null references app_user on delete cascade,
  key     uuid not null,
  at      timestamptz not null default now(),
  primary key (user_id, key)
);
alter table request_key enable row level security;
create policy own_keys on request_key using (user_id = ctx_user()) with check (user_id = ctx_user());
grant select, insert, delete on request_key to nexus_app;

------------------------------------------------------------------ salário por competência
-- De qual mês é a folha importada. Sem isto, vale o mês em que o valor chegou.
alter table import_run add column reference_month date check (extract(day from reference_month) = 1);

------------------------------------------------------------------ prazos calculados
-- O limite de férias continua à vista depois de vencido: antes ele sumia no dia em que completava dois anos.
create or replace view employee_calculated with (security_invoker = true) as
select e.tenant_id, e.id as employee_id, x.field, x.value
from employee e join company_setting s on s.tenant_id = e.tenant_id and s.calculate_deadlines
cross join lateral (values
  ('TRIAL_FIRST_ENDS_ON', case when s.trial_first_days > 0 and s.trial_first_days < s.trial_total_days then e.hired_on + s.trial_first_days - 1 end),
  ('TRIAL_ENDS_ON', case when s.trial_total_days > 0 then e.hired_on + s.trial_total_days - 1 end),
  ('VACATION_LIMIT', (e.hired_on + interval '24 months')::date - 30)) x (field, value)
where e.hired_on > brazil_today() - interval '36 months' and x.value is not null
  and employee_situation(e.status, e.hired_on, e.terminated_on, brazil_today()) in ('ACTIVE', 'ON_LEAVE', 'UPCOMING')
  and not exists (select 1 from employee_claim c where c.employee_id = e.id and (c.field = x.field
    or x.field = 'TRIAL_FIRST_ENDS_ON' and c.field = 'TRIAL_ENDS_ON'
    or x.field = 'VACATION_LIMIT' and c.field = 'VACATION_STARTS_ON' and c.selected and c.value::date > e.hired_on));

------------------------------------------------------------------ prazo de etapa que acompanha a data da pessoa
alter table task add column due_anchor text check (due_anchor in ('HIRED_ON', 'TERMINATED_ON')); -- nulo: prazo fixo ou alterado à mão
alter table task add column due_days int;
alter table task add column due_strict boolean not null default false;

-- Prazo legal ou anterior à data cai no dia útil anterior; os demais, no seguinte. Nunca antes do início.
create function step_due(anchor date, days int, strict boolean, start date, tenant uuid, unit uuid) returns date language sql stable as $$
  select greatest(to_business_day(anchor + days, case when strict or days < 0 then -1 else 1 end, tenant, unit), start)
$$;

create function reschedule_tasks(person uuid) returns void language sql set search_path = public as $$
  with moved as (
    update task t set due_on = n.due, updated_at = now()
    from (select k.id, step_due(case k.due_anchor when 'HIRED_ON' then e.hired_on else effective_termination(e.hired_on, e.terminated_on) end, k.due_days, k.due_strict,
                 (p.started_at at time zone 'America/Sao_Paulo')::date, k.tenant_id, e.unit_id) as due
          from task k join process p on p.id = k.process_id join employee e on e.id = k.employee_id
          where k.employee_id = person and k.due_anchor is not null and k.status not in ('DONE', 'CANCELLED')) n
    where t.id = n.id and n.due is not null and n.due is distinct from t.due_on
    returning t.tenant_id, t.id, t.due_on)
  insert into task_event (tenant_id, task_id, kind, body) select tenant_id, id, 'DUE', due_on::text from moved
$$;
create function on_employee_dates() returns trigger language plpgsql set search_path = public as $$
begin
  perform reschedule_tasks(new.id);
  return null;
end $$;
create trigger employee_dates after update on employee for each row
  when (new.hired_on is distinct from old.hired_on or new.terminated_on is distinct from old.terminated_on) execute function on_employee_dates();

------------------------------------------------------------------ conversa do processo
-- Quem fez o pedido não abre as etapas; é aqui que ele e o RH se falam.
create table process_comment (
  id         bigint generated always as identity primary key,
  tenant_id  uuid not null references tenant,
  process_id uuid not null,
  actor_id   uuid references app_user,
  body       text not null check (length(body) between 1 and 5000),
  created_at timestamptz not null default now(),
  foreign key (tenant_id, process_id) references process (tenant_id, id) on delete cascade
);
create index on process_comment (process_id, id);
alter table process_comment enable row level security;
create policy tenant_isolation on process_comment using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant());
grant select, insert on process_comment to nexus_app;

------------------------------------------------------------------ documentos
update document_category set restricted = true where name = 'Rescisão'; -- traz verbas e motivo da saída
create or replace function seed_company() returns trigger language plpgsql security definer set search_path = public as $$
begin
  insert into document_category (tenant_id, name, restricted, retention_years)
  select new.id, * from (values ('Contrato de trabalho', false, null::int), ('Documento de identificação', false, null), ('Comprovante de residência', false, null),
    ('Atestado médico', true, null), ('Exame ocupacional (ASO)', true, 20), ('Certificado ou treinamento', false, null), ('Rescisão', true, null), ('Currículo', false, null), ('Outros', false, null)) x;
  insert into company_setting (tenant_id) values (new.id);
  return null;
end $$;

-- Já há outro do mesmo tipo e título, mais novo e dentro da validade: o vencido virou histórico.
create function document_renewed(d document) returns boolean language sql stable as $$
  select exists (select 1 from document n where n.employee_id = d.employee_id and n.category_id = d.category_id and n.id <> d.id and n.created_at >= d.created_at
    and search_key(n.title) = search_key(d.title) and (n.expires_on is null or n.expires_on >= brazil_today() and n.expires_on > d.expires_on))
$$;

------------------------------------------------------------------ automações
create or replace function companies_with_automation_work() returns setof uuid language plpgsql security definer set search_path = public as $$
declare today date := brazil_today();
begin
  insert into automation_event (tenant_id, kind, subject_id, detail, automation_id, batch)
  select a.tenant_id, a.trigger, x.subject, x.day::text, a.id, 'day:' || today
  from automation a join tenant t on t.id = a.tenant_id and t.active
  cross join lateral (select greatest(today - 3, (a.updated_at at time zone 'America/Sao_Paulo')::date) as since) w
  cross join lateral (
    select e.id as subject, d.day from employee e
    cross join lateral (select employee_date(e.id, a.config ->> 'field') + (a.config ->> 'days')::int as day) d
    where a.trigger = 'EMPLOYEE_DATE' and e.tenant_id = a.tenant_id and d.day between w.since and today
    union all
    -- Documento registrado já dentro do período de aviso, e ainda válido, avisa ao ser registrado.
    select d.id, d.expires_on + (a.config ->> 'days')::int from document d left join employee e on e.id = d.employee_id
    where a.trigger = 'DOCUMENT_DATE' and d.tenant_id = a.tenant_id and (a.config ->> 'category' is null or d.category_id = (a.config ->> 'category')::uuid)
      and (e.id is null or employee_situation(e.status, e.hired_on, e.terminated_on, today) in ('ACTIVE', 'ON_LEAVE', 'UPCOMING'))
      and d.expires_on + (a.config ->> 'days')::int <= today
      and (d.expires_on + (a.config ->> 'days')::int >= w.since or d.expires_on >= today and (d.updated_at at time zone 'America/Sao_Paulo')::date >= w.since)
      and not document_renewed(d)
    union all
    select k.id, k.due_on from task k
    where a.trigger = 'TASK_OVERDUE' and k.tenant_id = a.tenant_id and k.status not in ('DONE', 'CANCELLED') and k.due_on + 1 between w.since and today
    union all
    select a.id, m.day from (select nth_business_day(today, (a.config ->> 'days')::int, a.tenant_id) as day where a.trigger = 'MONTHLY') m
    where m.day between w.since and today) x
  where a.active and a.trigger in ('EMPLOYEE_DATE', 'DOCUMENT_DATE', 'TASK_OVERDUE', 'MONTHLY')
    and not exists (select 1 from automation_run r where r.automation_id = a.id and r.dedupe = x.subject || ':' || x.day)
    and not exists (select 1 from automation_event v where v.automation_id = a.id and v.subject_id = x.subject and v.detail = x.day::text);
  delete from automation_event where processed_at < now() - interval '7 days';
  return query select tenant_id from automation_event where processed_at is null union select tenant_id from automation_run where status = 'PENDING';
end $$;

------------------------------------------------------------------ anonimização
-- Além do que é da pessoa, tira o nome, o CPF e os contatos dela dos textos livres da empresa inteira.
-- pattern é uma expressão regular com esses dados; nulo quando não há o que procurar.
drop function anonymize_employee(uuid);
create function anonymize_employees(people uuid[], pattern text) returns void language plpgsql security definer set search_path = public as $$
declare
  kept text[] := array['STATUS', 'HIRED_ON', 'TERMINATED_ON', 'UNIT', 'DEPARTMENT', 'POSITION', 'COST_CENTER'];
  me uuid := ctx_tenant();
begin
  perform 1 from employee where id = any(people) for update;
  if coalesce(cardinality(people), 0) = 0 or (select count(*) from employee_retention r join employee e on e.id = r.employee_id
      where r.employee_id = any(people) and r.tenant_id = me and r.expires_on <= brazil_today()) <> cardinality(people) then
    raise exception 'prazo de guarda em curso';
  end if;

  delete from employee_claim where employee_id = any(people) and (field = 'FULL_NAME' and not selected or field <> 'FULL_NAME' and field <> all (kept));
  update employee_claim set value = 'Pessoa anonimizada', compare_key = 'pessoa anonimizada', transformation = null where employee_id = any(people) and field = 'FULL_NAME';
  delete from employee_change where employee_id = any(people) and field <> all (kept);
  delete from employee_external_id where employee_id = any(people);
  delete from source_absence where employee_id = any(people);
  delete from document where employee_id = any(people);
  delete from notification where employee_id = any(people);
  delete from candidate_event where candidate_id in (select id from candidate where employee_id = any(people));
  update candidate set name = 'Pessoa anonimizada', email = null, phone = null where employee_id = any(people);

  delete from process_comment where process_id in (select id from process where employee_id = any(people));
  update process p set fields = '{}', name = coalesce((select t.name from process_template t where t.id = p.template_id), 'Processo') where p.employee_id = any(people);
  update audit_log set detail = detail - 'name' where tenant_id = me and entity_type = 'PROCESS' and entity_id in (select id from process where employee_id = any(people));
  update audit_log set detail = detail - 'title' where tenant_id = me and entity_type = 'TASK' and entity_id in (select id from task where employee_id = any(people) and process_id is null);
  delete from task_event where kind = 'COMMENT' and task_id in (select id from task where employee_id = any(people));
  update task_event set body = '' where kind in ('APPROVED', 'REJECTED') and task_id in (select id from task where employee_id = any(people));
  update task set description = '', items = '[]', title = case when process_id is null then 'Tarefa de pessoa anonimizada' else title end where employee_id = any(people);
  update audit_log set detail = detail - 'merged' - 'externalId' where tenant_id = me and entity_id = any(people);
  update employee set full_name = 'Pessoa anonimizada', cpf_index = null, open_conflicts = array(select c from unnest(open_conflicts) c where c = any (kept)), anonymized_at = now(), updated_at = now() where id = any(people);

  if pattern is null then return; end if;
  update task set title = regexp_replace(title, pattern, '•••', 'gi'), description = regexp_replace(description, pattern, '•••', 'gi'), items = regexp_replace(items::text, pattern, '•••', 'gi')::jsonb
    where tenant_id = me and title || ' ' || description || ' ' || items::text ~* pattern;
  update task_event set body = regexp_replace(body, pattern, '•••', 'gi') where tenant_id = me and body ~* pattern;
  update process set name = regexp_replace(name, pattern, '•••', 'gi'), fields = regexp_replace(fields::text, pattern, '•••', 'gi')::json where tenant_id = me and name || ' ' || fields::text ~* pattern;
  update process_comment set body = regexp_replace(body, pattern, '•••', 'gi') where tenant_id = me and body ~* pattern;
  update notification set text = regexp_replace(text, pattern, '•••', 'gi') where tenant_id = me and text ~* pattern;
  update document set title = regexp_replace(title, pattern, '•••', 'gi') where tenant_id = me and title ~* pattern;
  update document_version set file_name = regexp_replace(file_name, pattern, '•••', 'gi') where tenant_id = me and file_name ~* pattern;
  update candidate_event set body = regexp_replace(body, pattern, '•••', 'gi') where tenant_id = me and body ~* pattern;
  update import_run set file_name = regexp_replace(file_name, pattern, '•••', 'gi') where tenant_id = me and file_name ~* pattern;
  update import_issue set name = null, external_id = null, messages = array(select regexp_replace(m, pattern, '•••', 'gi') from unnest(messages) m)
    where tenant_id = me and coalesce(name, '') || ' ' || array_to_string(messages, ' ') ~* pattern;
  update employee_claim set value = regexp_replace(value, pattern, '•••', 'gi'), compare_key = search_key(regexp_replace(value, pattern, '•••', 'gi')), transformation = null
    where tenant_id = me and field in ('MANAGER', 'TERMINATION_REASON') and value ~* pattern;
  update employee_change set value = regexp_replace(value, pattern, '•••', 'gi') where tenant_id = me and field in ('MANAGER', 'TERMINATION_REASON') and value ~* pattern;
  update privacy_request set requester = regexp_replace(requester, pattern, '•••', 'gi'), description = regexp_replace(description, pattern, '•••', 'gi'), answer = regexp_replace(answer, pattern, '•••', 'gi')
    where tenant_id = me and requester || ' ' || description || ' ' || answer ~* pattern;
  update audit_log set detail = regexp_replace(detail::text, pattern, '•••', 'gi')::jsonb where tenant_id = me and detail::text ~* pattern;
end $$;
revoke all on function anonymize_employees(uuid[], text) from public;
grant execute on function anonymize_employees(uuid[], text) to nexus_app;

------------------------------------------------------------------ vagas
-- Quem foi contratado e não chegou a entrar não ocupa a posição.
create function joined(person uuid) returns boolean language sql stable as
$$ select not exists (select 1 from employee e where e.id = person and e.status = 'WITHDRAWN') $$;
