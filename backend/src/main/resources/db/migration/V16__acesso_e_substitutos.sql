------------------------------------------------------------------ nova senha por link
-- Consultado antes de existir sessão, sempre pelo hash do token; por isso não tem RLS, como o convite.
create table password_reset (
  token_hash bytea primary key,
  user_id    uuid not null unique references app_user on delete cascade, -- um link novo invalida o anterior
  created_at timestamptz not null default now(),
  expires_at timestamptz not null
);
grant select, insert, update, delete on password_reset to nexus_app;

------------------------------------------------------------------ substituto para aprovações
-- Enquanto durar, o substituto decide no lugar da pessoa. Não vale em cadeia: substituto de substituto não decide.
create table approval_substitute (
  tenant_id     uuid not null references tenant,
  user_id       uuid not null,
  substitute_id uuid not null,
  starts_on     date not null,
  ends_on       date not null,
  created_by    uuid references app_user,
  created_at    timestamptz not null default now(),
  primary key (tenant_id, user_id),
  check (user_id <> substitute_id),
  check (ends_on >= starts_on),
  foreign key (tenant_id, user_id) references membership (tenant_id, user_id) on delete cascade,
  foreign key (tenant_id, substitute_id) references membership (tenant_id, user_id) on delete cascade
);
create index on approval_substitute (tenant_id, substitute_id);
alter table approval_substitute enable row level security;
create policy tenant_isolation on approval_substitute using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant());
grant select, insert, update, delete on approval_substitute to nexus_app;

alter table task add column decided_by uuid references app_user;
update task t set decided_by = e.actor_id from task_event e where t.decision is not null and e.task_id = t.id and e.kind = t.decision;

create function covered_by(person uuid) returns uuid[] language sql stable as $$
  select coalesce(array_agg(user_id), '{}') from approval_substitute
  where tenant_id = ctx_tenant() and substitute_id = person and brazil_today() between starts_on and ends_on
$$;

create or replace function notify_due_tasks() returns void language sql security definer set search_path = public as $$
  insert into notification (tenant_id, user_id, text, link, dedupe, employee_id)
  select t.tenant_id, w.user_id,
    case when t.due_on < d.today then 'Atrasada: ' when t.due_on = d.today then 'Vence hoje: ' else 'Vence amanhã: ' end || t.title,
    '/tarefas/' || t.id,
    case when t.due_on < d.today then 'late:' else 'due:' end || t.id || ':' || t.due_on, t.employee_id
  from task t join tenant c on c.id = t.tenant_id and c.active cross join (select brazil_today() as today) d
  cross join lateral (select t.assignee_id as user_id union
    select s.substitute_id from approval_substitute s where t.approval and s.tenant_id = t.tenant_id and s.user_id = t.assignee_id and d.today between s.starts_on and s.ends_on) w
  where t.assignee_id is not null and t.status not in ('DONE', 'CANCELLED') and t.due_on <= d.today + 1
  on conflict do nothing;
$$;

------------------------------------------------------------------ pedido de acesso
create table access_request (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant,
  user_id     uuid not null,
  permission  text not null,
  reason      text not null check (length(reason) between 1 and 1000),
  status      text not null default 'OPEN' check (status in ('OPEN', 'GRANTED', 'REFUSED')),
  answer      text not null default '',
  created_at  timestamptz not null default now(),
  answered_by uuid references app_user,
  answered_at timestamptz,
  foreign key (tenant_id, user_id) references membership (tenant_id, user_id) on delete cascade
);
create unique index on access_request (tenant_id, user_id, permission) where status = 'OPEN';
alter table access_request enable row level security;
create policy tenant_isolation on access_request using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant());
grant select, insert, update on access_request to nexus_app;

------------------------------------------------------------------ quem participa de mais de uma empresa
-- Dentro de uma empresa, o vínculo da própria pessoa com as outras não pode aparecer: duplicava linhas em toda consulta que traz o nome dela.
drop policy own_memberships on membership;
create policy own_memberships on membership for select using (user_id = ctx_user() and ctx_tenant() is null);
