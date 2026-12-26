-- Contexto da transação. Definido pela aplicação a cada transação (ver TenantTransactionManager).
-- Sem contexto, as funções retornam nulo/falso e nenhuma linha de empresa fica visível.
create function ctx_tenant() returns uuid language sql stable
  as $$ select nullif(current_setting('app.tenant_id', true), '')::uuid $$;
create function ctx_user() returns uuid language sql stable
  as $$ select nullif(current_setting('app.user_id', true), '')::uuid $$;
create function ctx_platform() returns boolean language sql stable
  as $$ select coalesce(current_setting('app.platform', true), '') = 'on' $$;

------------------------------------------------------------------ identidade (global)
create table app_user (
  id             uuid primary key default gen_random_uuid(),
  email          text not null unique check (email = lower(email)),
  password_hash  text,
  platform_admin boolean not null default false,
  created_at     timestamptz not null default now()
);

create table tenant (
  id         uuid primary key default gen_random_uuid(),
  name       text not null,
  tax_id     text unique,
  active     boolean not null default true,
  created_at timestamptz not null default now()
);

create table user_session (
  token_hash   bytea primary key,
  user_id      uuid not null references app_user on delete cascade,
  tenant_id    uuid references tenant,
  created_at   timestamptz not null default now(),
  last_seen_at timestamptz not null default now(),
  expires_at   timestamptz not null
);
create index on user_session (user_id);

create table login_failure (
  id       bigint generated always as identity primary key,
  email    bytea not null, -- hash, para não guardar o que foi digitado
  ip       text not null,
  at       timestamptz not null default now()
);
create index on login_failure (at);

------------------------------------------------------------------ acesso por empresa
create table role (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant,
  name        text not null,
  description text not null default '',
  system      boolean not null default false,
  permissions text[] not null default '{}',
  unique (tenant_id, id)
);
create unique index on role (tenant_id, lower(name));

create table membership (
  id             uuid primary key default gen_random_uuid(),
  tenant_id      uuid not null references tenant,
  user_id        uuid not null references app_user,
  role_id        uuid not null,
  display_name   text not null,
  status         text not null default 'INVITED' check (status in ('INVITED', 'ACTIVE', 'DISABLED')),
  -- Restrição por atributo: vazio = sem restrição.
  department_ids uuid[] not null default '{}',
  unit_ids       uuid[] not null default '{}',
  accepted_at    timestamptz, -- nulo enquanto a pessoa não aceitou o convite
  created_at     timestamptz not null default now(),
  unique (tenant_id, user_id),
  unique (tenant_id, id),
  foreign key (tenant_id, role_id) references role (tenant_id, id)
);
create index on membership (user_id);

-- Consultado antes de existir contexto de empresa, sempre pelo hash do token; por isso não tem RLS.
create table invitation (
  token_hash    bytea primary key,
  tenant_id     uuid not null,
  membership_id uuid not null,
  expires_at    timestamptz not null,
  foreign key (tenant_id, membership_id) references membership (tenant_id, id) on delete cascade
);

------------------------------------------------------------------ estrutura organizacional
do $$
declare t text;
begin
  foreach t in array array['unit', 'department', 'job_position', 'cost_center'] loop
    execute format($f$
      create table %1$I (
        id         uuid primary key default gen_random_uuid(),
        tenant_id  uuid not null references tenant,
        name       text not null,
        code       text,
        active     boolean not null default true,
        created_at timestamptz not null default now(),
        unique (tenant_id, id),
        unique (tenant_id, code)
      );
      create unique index on %1$I (tenant_id, lower(name));
    $f$, t);
  end loop;
end $$;

------------------------------------------------------------------ Data Hub
create table data_source (
  id               uuid primary key default gen_random_uuid(),
  tenant_id        uuid not null references tenant,
  name             text not null,
  vendor           text,
  category         text not null check (category in
    ('PAYROLL', 'TIME', 'BENEFITS', 'RECRUITING', 'OCCUPATIONAL_HEALTH', 'DOCUMENTS', 'HR', 'OTHER')),
  method           text not null check (method in ('API', 'WEBHOOK', 'FILE', 'DATABASE', 'MANUAL')),
  freshness_days   int check (freshness_days > 0), -- acima disso o dado é considerado desatualizado
  active           boolean not null default true,
  builtin          boolean not null default false,
  notes            text not null default '',
  last_received_at timestamptz,
  created_at       timestamptz not null default now(),
  unique (tenant_id, id)
);
create unique index on data_source (tenant_id, lower(name));

-- Qual fonte é a oficial para cada campo.
create table source_authority (
  tenant_id uuid not null references tenant,
  field     text not null,
  source_id uuid not null,
  primary key (tenant_id, field),
  foreign key (tenant_id, source_id) references data_source (tenant_id, id)
);

-- Visão consolidada. As colunas são derivadas das declarações selecionadas em employee_claim.
create table employee (
  id              uuid primary key default gen_random_uuid(),
  tenant_id       uuid not null references tenant,
  full_name       text not null,
  status          text not null default 'ACTIVE' check (status in ('ACTIVE', 'ON_LEAVE', 'TERMINATED')),
  hired_on        date,
  terminated_on   date,
  unit_id         uuid,
  department_id   uuid,
  job_position_id uuid,
  cost_center_id  uuid,
  cpf_index       bytea, -- HMAC, permite localizar duplicidade sem expor o CPF
  open_conflicts  text[] not null default '{}',
  created_at      timestamptz not null default now(),
  updated_at      timestamptz not null default now(),
  unique (tenant_id, id),
  unique (tenant_id, cpf_index),
  foreign key (tenant_id, unit_id) references unit (tenant_id, id),
  foreign key (tenant_id, department_id) references department (tenant_id, id),
  foreign key (tenant_id, job_position_id) references job_position (tenant_id, id),
  foreign key (tenant_id, cost_center_id) references cost_center (tenant_id, id)
);
create index on employee (tenant_id, lower(full_name));

-- O que cada fonte declara sobre cada campo. Nunca é sobrescrito por outra fonte.
create table employee_claim (
  tenant_id         uuid not null references tenant,
  employee_id       uuid not null,
  field             text not null,
  source_id         uuid not null,
  value             text not null,        -- cifrado quando o campo é sensível
  compare_key       text not null,        -- HMAC quando sensível
  method            text not null,
  selected          boolean not null default false,
  decided           boolean not null default false, -- escolhido por uma pessoa em caso de divergência
  transformation    text,
  source_updated_at timestamptz,
  received_at       timestamptz not null default now(),
  primary key (employee_id, field, source_id),
  foreign key (tenant_id, employee_id) references employee (tenant_id, id) on delete cascade,
  foreign key (tenant_id, source_id) references data_source (tenant_id, id)
);
create unique index on employee_claim (employee_id, field) where selected;
create index on employee_claim (tenant_id, source_id);

create table employee_external_id (
  tenant_id   uuid not null references tenant,
  source_id   uuid not null,
  external_id text not null,
  employee_id uuid not null,
  created_at  timestamptz not null default now(),
  primary key (tenant_id, source_id, external_id),
  foreign key (tenant_id, source_id) references data_source (tenant_id, id),
  foreign key (tenant_id, employee_id) references employee (tenant_id, id) on delete cascade
);
create index on employee_external_id (employee_id);

create table employee_change (
  id          bigint generated always as identity primary key,
  tenant_id   uuid not null references tenant,
  employee_id uuid not null,
  field       text not null,
  source_id   uuid not null,
  kind        text not null check (kind in ('REPORTED', 'REMOVED', 'RESOLVED')),
  value       text,
  applied     boolean not null,
  actor_id    uuid references app_user,
  at          timestamptz not null default now(),
  foreign key (tenant_id, employee_id) references employee (tenant_id, id) on delete cascade,
  foreign key (tenant_id, source_id) references data_source (tenant_id, id)
);
create index on employee_change (employee_id, id desc);

------------------------------------------------------------------ auditoria
create table audit_log (
  id          bigint generated always as identity primary key,
  tenant_id   uuid references tenant, -- nulo = evento da plataforma
  actor_id    uuid references app_user,
  actor_name  text,
  action      text not null,
  entity_type text,
  entity_id   uuid,
  detail      jsonb not null default '{}',
  ip          text,
  at          timestamptz not null default now()
);
create index on audit_log (tenant_id, id desc);

------------------------------------------------------------------ isolamento (RLS)
do $$
declare t text;
begin
  foreach t in array array['role', 'membership', 'unit', 'department', 'job_position', 'cost_center', 'data_source',
      'source_authority', 'employee', 'employee_claim', 'employee_external_id', 'employee_change'] loop
    execute format('alter table %I enable row level security', t);
    execute format('create policy tenant_isolation on %I using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant())', t);
  end loop;
end $$;

-- A pessoa enxerga os próprios vínculos para escolher em qual empresa entrar.
create policy own_memberships on membership for select using (user_id = ctx_user());

alter table tenant enable row level security;
create policy tenant_read on tenant for select using (
  id = ctx_tenant() or ctx_platform()
  or exists (select 1 from membership m where m.tenant_id = tenant.id and m.user_id = ctx_user()));
create policy tenant_platform on tenant using (ctx_platform()) with check (ctx_platform());
create policy tenant_own_update on tenant for update using (id = ctx_tenant()) with check (id = ctx_tenant());

alter table audit_log enable row level security;
create policy audit_write on audit_log for insert with check (tenant_id is null or tenant_id = ctx_tenant());
create policy audit_read on audit_log for select using (
  tenant_id = ctx_tenant() or (tenant_id is null and ctx_platform()));

------------------------------------------------------------------ privilégios da aplicação
grant usage on schema public to nexus_app;
grant select, insert, update on app_user, tenant, role, membership, unit, department, job_position, cost_center,
  data_source, source_authority, employee, employee_claim, user_session to nexus_app;
grant select, insert on login_failure, invitation, employee_external_id to nexus_app;
grant update on invitation to nexus_app; -- exigido pelo "for update" que garante o uso único
grant delete on user_session, login_failure, invitation, role, source_authority, employee_claim, employee_external_id to nexus_app;
-- Históricos são somente inserção: a aplicação não consegue alterá-los nem apagá-los.
grant select, insert on audit_log, employee_change to nexus_app;
