------------------------------------------------------------------ perfis da privacidade
-- Quem já cuidava da privacidade continua podendo ver e confirmar; o auditor passa a acompanhar.
update role set permissions = permissions || array['PRIVACY_VIEW', 'PRIVACY_ERASE'] where 'PRIVACY_MANAGE' = any(permissions);
update role set permissions = array_append(permissions, 'PRIVACY_VIEW') where system and name = 'Auditor';
insert into role (tenant_id, name, description, system, permissions)
select id, 'Encarregado de dados', 'Pedidos de titulares, prazos de guarda e auditoria (LGPD).', true,
  array['AUDIT_VIEW', 'PEOPLE_SENSITIVE', 'PEOPLE_VIEW', 'PRIVACY_ERASE', 'PRIVACY_MANAGE', 'PRIVACY_VIEW', 'TASKS_USE'] from tenant
on conflict do nothing;

------------------------------------------------------------------ eliminação confirmada por outra pessoa
alter table company_setting add column confirm_erasure boolean not null default true;

create table erasure_request (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant,
  kind         text not null check (kind in ('PEOPLE', 'CANDIDATES')),
  subjects     uuid[] not null check (cardinality(subjects) > 0),
  status       text not null default 'OPEN' check (status in ('OPEN', 'DONE', 'REFUSED')),
  note         text not null default '',
  requested_by uuid not null references app_user,
  requested_at timestamptz not null default now(),
  decided_by   uuid references app_user,
  decided_at   timestamptz,
  check ((status = 'OPEN') = (decided_at is null))
);
create index on erasure_request (tenant_id, status);
alter table erasure_request enable row level security;
create policy tenant_isolation on erasure_request using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant());
grant select, insert, update on erasure_request to nexus_app;
