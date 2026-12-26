------------------------------------------------------------------ documentos
create table document_category (
  id              uuid primary key default gen_random_uuid(),
  tenant_id       uuid not null references tenant,
  name            text not null check (length(name) between 1 and 80),
  restricted      boolean not null default false, -- só quem tem permissão própria vê, como atestados
  required        boolean not null default false, -- todo colaborador no quadro precisa ter um válido
  retention_years int check (retention_years between 0 and 100), -- depois do desligamento; nulo segue o prazo da empresa
  active          boolean not null default true,
  unique (tenant_id, id)
);
create unique index on document_category (tenant_id, lower(name));

create table document (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant,
  category_id  uuid not null,
  employee_id  uuid,
  process_id   uuid,
  title        text not null default '' check (length(title) <= 200),
  expires_on   date,
  external_url text, -- quando o arquivo fica em outro sistema
  created_by   uuid not null references app_user,
  created_at   timestamptz not null default now(),
  updated_at   timestamptz not null default now(),
  unique (tenant_id, id),
  constraint document_owner check (employee_id is not null or process_id is not null),
  foreign key (tenant_id, category_id) references document_category (tenant_id, id),
  foreign key (tenant_id, employee_id) references employee (tenant_id, id),
  foreign key (tenant_id, process_id) references process (tenant_id, id)
);
create index on document (employee_id);
create index on document (process_id);
create index on document (tenant_id, expires_on) where expires_on is not null;

-- Cada arquivo enviado. O conteúdo é cifrado pela aplicação; o banco e o backup nunca o têm em claro.
create table document_version (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant,
  document_id  uuid not null,
  number       int not null,
  file_name    text not null,
  size         bigint not null,
  content      bytea not null,
  uploaded_by  uuid not null references app_user,
  uploaded_at  timestamptz not null default now(),
  unique (document_id, number),
  foreign key (tenant_id, document_id) references document (tenant_id, id) on delete cascade
);
alter table document_version alter column content set storage external; -- cifrado não comprime
create index on document_version (tenant_id);

do $$
declare t text;
begin
  foreach t in array array['document_category', 'document', 'document_version'] loop
    execute format('alter table %I enable row level security', t);
    execute format('create policy tenant_isolation on %I using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant())', t);
  end loop;
end $$;
grant select, insert, update on document_category to nexus_app;
grant select, insert, update, delete on document to nexus_app;
grant select, insert, delete on document_version to nexus_app;

create function seed_company() returns trigger language plpgsql security definer set search_path = public as $$
begin
  insert into document_category (tenant_id, name, restricted, retention_years)
  select new.id, * from (values ('Contrato de trabalho', false, null::int), ('Documento de identificação', false, null), ('Comprovante de residência', false, null),
    ('Atestado médico', true, null), ('Exame ocupacional (ASO)', true, 20), ('Certificado ou treinamento', false, null), ('Rescisão', false, null), ('Outros', false, null)) x;
  return null;
end $$;
create trigger company_seed after insert on tenant for each row execute function seed_company();
insert into document_category (tenant_id, name, restricted, retention_years)
select t.id, x.* from tenant t cross join (values ('Contrato de trabalho', false, null::int), ('Documento de identificação', false, null), ('Comprovante de residência', false, null),
  ('Atestado médico', true, null), ('Exame ocupacional (ASO)', true, 20), ('Certificado ou treinamento', false, null), ('Rescisão', false, null), ('Outros', false, null)) x;

------------------------------------------------------------------ processos que exigem documentos
alter table process_template add column required_documents uuid[] not null default '{}';
alter table process add column required_documents uuid[] not null default '{}';

-- Categorias exigidas que ainda não têm documento válido, no processo ou no cadastro da pessoa.
create function missing_documents(process uuid) returns table (category_id uuid, name text) language sql stable as $$
  select c.id, c.name from process p join document_category c on c.id = any(p.required_documents)
  where p.id = missing_documents.process and not exists (select 1 from document d where d.category_id = c.id
    and (d.process_id = p.id or d.employee_id = p.employee_id) and (d.expires_on is null or d.expires_on >= brazil_today()))
  order by lower(c.name)
$$;

create or replace function absorb_employee(gone uuid, keep uuid) returns void language plpgsql security definer set search_path = public as $$
begin
  if gone = keep or (select count(*) from employee where id in (gone, keep) and tenant_id = ctx_tenant()) <> 2 then
    raise exception 'cadastros inválidos';
  end if;
  update task set employee_id = keep where employee_id = gone;
  update process set employee_id = keep where employee_id = gone;
  update document set employee_id = keep where employee_id = gone;
  update employee_external_id set employee_id = keep where employee_id = gone;
  update employee_change set employee_id = keep where employee_id = gone and field not in ('CPF', 'SALARY', 'BIRTH_DATE', 'EMERGENCY_CONTACT');
  insert into import_person select tenant_id, import_id, keep from import_person where employee_id = gone on conflict do nothing;
  update automation_run set subject_id = keep where subject_id = gone;
  delete from employee where id = gone;
end $$;

------------------------------------------------------------------ automação: chega a validade de um documento
alter table automation drop constraint automation_trigger_check;
alter table automation add constraint automation_trigger_check check (trigger in
  ('EMPLOYEE_CREATED', 'EMPLOYEE_CHANGED', 'EMPLOYEE_DATE', 'DOCUMENT_DATE', 'IMPORT_DONE', 'CONNECTOR_FAILED', 'TASK_OVERDUE', 'PROCESS_FINISHED', 'MONTHLY'));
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
    select a.id, nth_business_day(today, (a.config ->> 'days')::int)
    where a.trigger = 'MONTHLY' and nth_business_day(today, (a.config ->> 'days')::int) between greatest(today - 3, (a.updated_at at time zone 'America/Sao_Paulo')::date) and today) x
  where a.active and a.trigger in ('EMPLOYEE_DATE', 'DOCUMENT_DATE', 'TASK_OVERDUE', 'MONTHLY')
    and not exists (select 1 from automation_run r where r.automation_id = a.id and r.dedupe = x.subject || ':' || x.day)
    and not exists (select 1 from automation_event v where v.automation_id = a.id and v.subject_id = x.subject and v.detail = x.day::text);
  delete from automation_event where processed_at < now() - interval '7 days';
  return query select tenant_id from automation_event where processed_at is null union select tenant_id from automation_run where status = 'PENDING';
end $$;

update role set permissions = permissions || '{DOCUMENTS_VIEW,DOCUMENTS_MANAGE,DOCUMENTS_RESTRICTED}'::text[]
where system and name in ('Administrador da empresa', 'RH', 'Departamento Pessoal');
