------------------------------------------------------------------ vagas e candidatos
create table vacancy (
  id              uuid primary key default gen_random_uuid(),
  tenant_id       uuid not null references tenant,
  title           text not null check (length(title) between 1 and 150),
  description     text not null default '',
  department_id   uuid,
  unit_id         uuid,
  job_position_id uuid,
  openings        int not null default 1 check (openings between 1 and 500),
  owner_id        uuid, -- quem conduz
  status          text not null default 'OPEN' check (status in ('OPEN', 'PAUSED', 'FILLED', 'CANCELLED')),
  opened_on       date not null default brazil_today(),
  target_on       date,
  closed_on       date,
  created_by      uuid not null references app_user,
  created_at      timestamptz not null default now(),
  unique (tenant_id, id),
  foreign key (tenant_id, department_id) references department (tenant_id, id),
  foreign key (tenant_id, unit_id) references unit (tenant_id, id),
  foreign key (tenant_id, job_position_id) references job_position (tenant_id, id),
  foreign key (tenant_id, owner_id) references membership (tenant_id, user_id)
);
create index on vacancy (tenant_id, status);

create table candidate (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant,
  vacancy_id  uuid not null,
  name        text not null check (length(name) between 1 and 200),
  email       text,
  phone       text,
  origin      text not null default '', -- indicação, site, agência
  stage       text not null default 'NEW' check (stage in ('NEW', 'SCREENING', 'INTERVIEW', 'OFFER', 'HIRED', 'REJECTED', 'WITHDRAWN')),
  employee_id uuid, -- preenchido na contratação
  created_by  uuid not null references app_user,
  created_at  timestamptz not null default now(),
  stage_at    timestamptz not null default now(),
  unique (tenant_id, id),
  foreign key (tenant_id, vacancy_id) references vacancy (tenant_id, id),
  foreign key (tenant_id, employee_id) references employee (tenant_id, id)
);
create index on candidate (vacancy_id, stage);
create index on candidate (employee_id);
create unique index on candidate (vacancy_id, lower(email));

create table candidate_event (
  id           bigint generated always as identity primary key,
  tenant_id    uuid not null references tenant,
  candidate_id uuid not null,
  actor_id     uuid references app_user,
  kind         text not null check (kind in ('CREATED', 'STAGE', 'COMMENT')),
  body         text not null default '',
  created_at   timestamptz not null default now(),
  foreign key (tenant_id, candidate_id) references candidate (tenant_id, id) on delete cascade
);
create index on candidate_event (candidate_id, id);

do $$
declare t text;
begin
  foreach t in array array['vacancy', 'candidate', 'candidate_event'] loop
    execute format('alter table %I enable row level security', t);
    execute format('create policy tenant_isolation on %I using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant())', t);
  end loop;
end $$;
grant select, insert, update on vacancy to nexus_app;
grant select, insert, update, delete on candidate to nexus_app;
grant select, insert on candidate_event to nexus_app;

-- O currículo é um documento do candidato e passa a ser também da pessoa quando ela é contratada.
alter table document add column candidate_id uuid;
alter table document add foreign key (tenant_id, candidate_id) references candidate (tenant_id, id);
alter table document drop constraint document_owner;
alter table document add constraint document_owner check (employee_id is not null or process_id is not null or candidate_id is not null);
create index on document (candidate_id);
insert into document_category (tenant_id, name) select id, 'Currículo' from tenant on conflict do nothing;

create or replace function seed_company() returns trigger language plpgsql security definer set search_path = public as $$
begin
  insert into document_category (tenant_id, name, restricted, retention_years)
  select new.id, * from (values ('Contrato de trabalho', false, null::int), ('Documento de identificação', false, null), ('Comprovante de residência', false, null),
    ('Atestado médico', true, null), ('Exame ocupacional (ASO)', true, 20), ('Certificado ou treinamento', false, null), ('Rescisão', false, null), ('Currículo', false, null), ('Outros', false, null)) x;
  insert into company_setting (tenant_id) values (new.id);
  return null;
end $$;

create or replace function absorb_employee(gone uuid, keep uuid) returns void language plpgsql security definer set search_path = public as $$
begin
  if gone = keep or (select count(*) from employee where id in (gone, keep) and tenant_id = ctx_tenant()) <> 2 then
    raise exception 'cadastros inválidos';
  end if;
  update task set employee_id = keep where employee_id = gone;
  update process set employee_id = keep where employee_id = gone;
  update document set employee_id = keep where employee_id = gone;
  update candidate set employee_id = keep where employee_id = gone;
  update employee_external_id set employee_id = keep where employee_id = gone;
  update employee_change set employee_id = keep where employee_id = gone and field not in ('CPF', 'SALARY', 'BIRTH_DATE', 'EMERGENCY_CONTACT');
  insert into import_person select tenant_id, import_id, keep from import_person where employee_id = gone on conflict do nothing;
  update automation_run set subject_id = keep where subject_id = gone;
  delete from employee where id = gone;
end $$;

update role set permissions = array_append(permissions, 'RECRUITING_MANAGE') where system and name in ('Administrador da empresa', 'RH');
