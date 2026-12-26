create table process_template (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant,
  name        text not null check (length(name) between 1 and 120),
  description text not null default '',
  active      boolean not null default true,
  -- [{title, description, days, assigneeId, approval}]
  steps       jsonb not null,
  -- [{label, required}]
  fields      jsonb not null default '[]',
  unique (tenant_id, id)
);
create unique index on process_template (tenant_id, lower(name));

create table process (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant,
  template_id uuid,
  name        text not null check (length(name) between 1 and 200),
  employee_id uuid,
  status      text not null default 'OPEN' check (status in ('OPEN', 'DONE', 'REJECTED', 'CANCELLED')),
  fields      jsonb not null default '{}',
  started_by  uuid not null references app_user,
  started_at  timestamptz not null default now(),
  finished_at timestamptz,
  unique (tenant_id, id),
  foreign key (tenant_id, template_id) references process_template (tenant_id, id),
  foreign key (tenant_id, employee_id) references employee (tenant_id, id)
);
create index on process (tenant_id, status, started_at desc);

create table task (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant,
  title        text not null check (length(title) between 1 and 200),
  description  text not null default '',
  status       text not null default 'TODO' check (status in ('TODO', 'DOING', 'WAITING', 'REVIEW', 'DONE', 'CANCELLED')),
  priority     text not null default 'NORMAL' check (priority in ('LOW', 'NORMAL', 'HIGH', 'URGENT')),
  due_on       date,
  recurrence   text not null default 'NONE' check (recurrence in ('NONE', 'WEEKLY', 'MONTHLY', 'YEARLY')),
  recurrence_day int, -- dia do mês original, para o dia 31 não virar 28 para sempre
  approval     boolean not null default false,
  decision     text check (decision in ('APPROVED', 'REJECTED')),
  assignee_id  uuid,
  participants uuid[] not null default '{}',
  items        jsonb not null default '[]', -- subtarefas: [{text, done}]
  employee_id  uuid,
  process_id   uuid,
  step         int,
  created_by   uuid not null references app_user,
  created_at   timestamptz not null default now(),
  updated_at   timestamptz not null default now(),
  finished_at  timestamptz,
  unique (tenant_id, id),
  check ((process_id is null) = (step is null)),
  foreign key (tenant_id, assignee_id) references membership (tenant_id, user_id),
  foreign key (tenant_id, employee_id) references employee (tenant_id, id),
  foreign key (tenant_id, process_id) references process (tenant_id, id)
);
create index on task (tenant_id, due_on) where status not in ('DONE', 'CANCELLED');
create index on task (tenant_id, assignee_id);
create index on task (process_id);
create index on task (employee_id);

-- Comentários e histórico, na ordem em que aconteceram.
create table task_event (
  id         bigint generated always as identity primary key,
  tenant_id  uuid not null references tenant,
  task_id    uuid not null,
  actor_id   uuid references app_user, -- nulo: o próprio sistema
  kind       text not null,
  body       text not null default '',
  created_at timestamptz not null default now(),
  foreign key (tenant_id, task_id) references task (tenant_id, id)
);
create index on task_event (task_id, id);

create table notification (
  id         bigint generated always as identity primary key,
  tenant_id  uuid not null references tenant,
  user_id    uuid not null references app_user,
  text       text not null,
  link       text not null,
  dedupe     text, -- o mesmo aviso não se repete
  created_at timestamptz not null default now(),
  read_at    timestamptz,
  unique (tenant_id, user_id, dedupe)
);
create index on notification (tenant_id, user_id, id desc);

do $$
declare t text;
begin
  foreach t in array array['process_template', 'process', 'task', 'task_event', 'notification'] loop
    execute format('alter table %I enable row level security', t);
    execute format('create policy tenant_isolation on %I using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant())', t);
  end loop;
end $$;
grant select, insert, update on process_template, process, task, notification to nexus_app;
grant select, insert on task_event to nexus_app;

-- Modelos do documento mestre, item 5.3. A empresa pode alterar ou desativar.
create function seed_process_templates(tenant uuid) returns void language sql set search_path = public as $$
  insert into process_template (tenant_id, name, description, steps)
  select tenant, t.name, t.description, (
    select jsonb_agg(jsonb_build_object('title', split_part(s, '|', 1), 'description', '', 'days', split_part(s, '|', 2)::int,
      'assigneeId', null, 'approval', split_part(s, '|', 3) = 'A') order by n)
    from unnest(t.steps) with ordinality as x (s, n))
  from (values
    ('Admissão', 'Da solicitação à confirmação da entrada.', array['Receber a solicitação|0', 'Coletar documentos|3', 'Conferir documentos|4', 'Exame admissional|6', 'Cadastrar no sistema de folha|7', 'Configurar benefícios|8', 'Liberar acessos|9', 'Confirmar conclusão|10']),
    ('Desligamento', 'Da solicitação ao encerramento.', array['Registrar a solicitação|0', 'Aprovar o desligamento|1|A', 'Conferir informações|2', 'Acompanhar documentos|4', 'Recolher equipamentos|5', 'Acompanhar as etapas rescisórias|8', 'Encerrar|10']),
    ('Férias', 'Da solicitação ao registro.', array['Registrar a solicitação|0', 'Conferir períodos|1', 'Aprovar as férias|2|A', 'Acompanhar prazos|10', 'Registrar a conclusão|30']),
    ('Fechamento de folha', 'Etapas de uma competência.', array['Conferir o calendário|0', 'Receber informações|2', 'Conferir dados|3', 'Registrar inconsistências|4', 'Aprovar internamente|5|A', 'Confirmar o fechamento|6']),
    ('Fechamento de ponto', 'Etapas de um período.', array['Identificar períodos pendentes|0', 'Acompanhar inconsistências|1', 'Solicitar correções|2', 'Aprovar com os responsáveis|4|A', 'Confirmar o fechamento|5']),
    ('Medicina ocupacional', 'Exame de um colaborador.', array['Verificar exames e vencimentos|0', 'Agendar o exame|3', 'Receber documentos pendentes|10', 'Registrar o resultado|12'])
  ) as t (name, description, steps);
$$;
revoke all on function seed_process_templates(uuid) from public;
grant execute on function seed_process_templates(uuid) to nexus_app;
select seed_process_templates(id) from tenant;

-- Avisos de prazo, para todas as empresas. Roda com os direitos do dono e não devolve dados.
create function notify_due_tasks() returns void language sql security definer set search_path = public as $$
  insert into notification (tenant_id, user_id, text, link, dedupe)
  select t.tenant_id, t.assignee_id,
    case when t.due_on < d.today then 'Atrasada: ' when t.due_on = d.today then 'Vence hoje: ' else 'Vence amanhã: ' end || t.title,
    '/tarefas/' || t.id,
    case when t.due_on < d.today then 'late:' else 'due:' end || t.id || ':' || t.due_on
  from task t join tenant c on c.id = t.tenant_id and c.active cross join (select (now() at time zone 'America/Sao_Paulo')::date as today) d
  where t.assignee_id is not null and t.status not in ('DONE', 'CANCELLED') and t.due_on <= d.today + 1
  on conflict do nothing;
$$;
revoke all on function notify_due_tasks() from public;
grant execute on function notify_due_tasks() to nexus_app;

update role set permissions = permissions || '{TASKS_USE,TASKS_MANAGE}'::text[]
where system and name in ('Administrador da empresa', 'RH', 'Departamento Pessoal');
update role set permissions = array_append(permissions, 'TASKS_USE') where system and name in ('Gestor', 'Analista');
