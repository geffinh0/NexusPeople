------------------------------------------------------------------ pedidos de titulares (LGPD, art. 18)
create table privacy_request (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant,
  kind        text not null check (kind in ('CONFIRMATION', 'ACCESS', 'CORRECTION', 'DELETION', 'PORTABILITY', 'SHARING', 'OBJECTION')),
  employee_id uuid,
  requester   text not null default '', -- quando não é alguém do cadastro, como um candidato
  description text not null default '',
  received_on date not null default brazil_today(),
  due_on      date not null,
  status      text not null default 'OPEN' check (status in ('OPEN', 'DONE', 'REFUSED')),
  answer      text not null default '',
  answered_at timestamptz,
  created_by  uuid not null references app_user,
  created_at  timestamptz not null default now(),
  unique (tenant_id, id),
  foreign key (tenant_id, employee_id) references employee (tenant_id, id),
  check (employee_id is not null or requester <> ''),
  check ((status = 'OPEN') = (answered_at is null))
);
create index on privacy_request (tenant_id, status, due_on);
alter table privacy_request enable row level security;
create policy tenant_isolation on privacy_request using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant());
grant select, insert, update on privacy_request to nexus_app;

------------------------------------------------------------------ fim do prazo de guarda
alter table employee add column anonymized_at timestamptz;

-- Quem já pode ser anonimizado e desde quando. Vale o prazo mais longo entre o da empresa e o de cada documento que a pessoa tem.
-- Quem desistiu antes de entrar segue o prazo dos candidatos.
create view employee_retention with (security_invoker = true) as
select e.tenant_id, e.id as employee_id, ended.day as ended_on,
  case when e.status = 'WITHDRAWN' then ended.day + make_interval(months => s.retention_candidate_months)
       else ended.day + make_interval(years => greatest(s.retention_employee_years, (select max(c.retention_years) from document d join document_category c on c.id = d.category_id where d.employee_id = e.id))) end::date as expires_on
from employee e join company_setting s on s.tenant_id = e.tenant_id
cross join lateral (select case when e.status = 'WITHDRAWN' then (e.updated_at at time zone 'America/Sao_Paulo')::date else effective_termination(e.hired_on, e.terminated_on) end as day) ended
where e.anonymized_at is null and ended.day is not null and employee_situation(e.status, e.hired_on, e.terminated_on, brazil_today()) in ('TERMINATED', 'WITHDRAWN');
grant select on employee_retention to nexus_app;

-- Apaga o que identifica a pessoa e mantém o que os números precisam: situação, datas e lotação. Não tem volta.
create function anonymize_employee(person uuid) returns void language plpgsql security definer set search_path = public as $$
declare
  kept text[] := array['STATUS', 'HIRED_ON', 'TERMINATED_ON', 'UNIT', 'DEPARTMENT', 'POSITION', 'COST_CENTER'];
  old_name text;
begin
  select e.full_name into old_name from employee e where e.id = person and e.tenant_id = ctx_tenant() and e.anonymized_at is null for update;
  if not found or not exists (select 1 from employee_retention r where r.employee_id = person and r.tenant_id = ctx_tenant() and r.expires_on <= brazil_today()) then
    raise exception 'prazo de guarda em curso';
  end if;
  delete from employee_claim where employee_id = person and (field = 'FULL_NAME' and not selected or field <> 'FULL_NAME' and field <> all (kept));
  update employee_claim set value = 'Pessoa anonimizada', compare_key = 'pessoa anonimizada', transformation = null where employee_id = person and field = 'FULL_NAME';
  delete from employee_change where employee_id = person and field <> all (kept);
  delete from employee_external_id where employee_id = person;
  delete from source_absence where employee_id = person;
  delete from document where employee_id = person;
  delete from candidate_event where candidate_id in (select id from candidate where employee_id = person);
  update candidate set name = 'Pessoa anonimizada', email = null, phone = null where employee_id = person;
  update process set fields = '{}' where employee_id = person;
  delete from task_event where kind = 'COMMENT' and task_id in (select id from task where employee_id = person);
  update task set description = '' where employee_id = person;
  update import_issue set name = null, external_id = null where tenant_id = ctx_tenant() and search_key(name) = search_key(old_name);
  update audit_log set detail = detail - 'merged' - 'externalId' where tenant_id = ctx_tenant() and entity_id = person;
  update employee set full_name = 'Pessoa anonimizada', cpf_index = null, open_conflicts = array(select c from unnest(open_conflicts) c where c = any (kept)), anonymized_at = now(), updated_at = now() where id = person;
end $$;
revoke all on function anonymize_employee(uuid) from public;
grant execute on function anonymize_employee(uuid) to nexus_app;

-- Apaga o candidato e os arquivos que são só dele. O que passou para o cadastro de Pessoas segue as regras de lá.
create function erase_candidate(person uuid) returns void language plpgsql set search_path = public as $$
begin
  delete from document where candidate_id = person and employee_id is null;
  update document set candidate_id = null where candidate_id = person;
  delete from candidate where id = person;
end $$;

-- O nome do cadastro repetido não fica mais na auditoria.
update audit_log set detail = detail - 'merged' where action = 'PERSON_MERGED';
update role set permissions = array_append(permissions, 'PRIVACY_MANAGE') where system and name = 'Administrador da empresa';
