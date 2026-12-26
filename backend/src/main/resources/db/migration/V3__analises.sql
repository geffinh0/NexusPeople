-- Painéis e relatórios salvos. Guardam só a definição: os números são sempre calculados com as permissões de quem abre.
create table saved_view (
  id         uuid primary key default gen_random_uuid(),
  tenant_id  uuid not null references tenant,
  kind       text not null check (kind in ('DASHBOARD', 'REPORT')),
  name       text not null check (length(name) between 1 and 120),
  owner_id   uuid not null references app_user,
  shared     boolean not null default false,
  definition jsonb not null,
  updated_at timestamptz not null default now(),
  unique (tenant_id, id)
);
create index on saved_view (tenant_id, kind);
alter table saved_view enable row level security;
create policy tenant_isolation on saved_view using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant());
grant select, insert, update, delete on saved_view to nexus_app;

create index on employee (tenant_id, hired_on);
create index on employee (tenant_id, terminated_on) where terminated_on is not null;

update role set permissions = permissions || '{REPORTS_EXPORT,VIEWS_SHARE}'::text[]
where system and name in ('Administrador da empresa', 'RH', 'Departamento Pessoal');
