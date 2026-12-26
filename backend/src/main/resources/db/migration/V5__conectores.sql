-- Conexão com a API de uma fonte. O que chega passa pela mesma importação dos arquivos.
create table connector (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant,
  source_id   uuid not null,
  config      jsonb not null,
  secret      text, -- cifrado; nunca volta para a tela
  every_hours int check (every_hours in (1, 6, 12, 24, 168)), -- nulo: só quando alguém pede
  run_hour    int not null default 5 check (run_hour between 0 and 23), -- vale para 24 e 168 horas
  next_run_at timestamptz,
  failures    int not null default 0, -- seguidas
  run_as      uuid not null references app_user, -- a busca automática age com o acesso atual desta pessoa
  updated_at  timestamptz not null default now(),
  unique (tenant_id, id),
  unique (tenant_id, source_id),
  foreign key (tenant_id, source_id) references data_source (tenant_id, id)
);
create index on connector (next_run_at) where next_run_at is not null;

create table connector_run (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant,
  connector_id uuid not null,
  automatic    boolean not null,
  status       text not null default 'RUNNING' check (status in ('RUNNING', 'DONE', 'REVIEW', 'FAILED')),
  started_at   timestamptz not null default now(),
  finished_at  timestamptz,
  records      int,
  error        text,
  import_id    uuid,
  foreign key (tenant_id, connector_id) references connector (tenant_id, id) on delete cascade,
  foreign key (tenant_id, import_id) references import_run (tenant_id, id)
);
create index on connector_run (tenant_id, connector_id, started_at desc);
create unique index one_run_at_a_time on connector_run (connector_id) where status = 'RUNNING';

alter table import_run add column origin text not null default 'FILE' check (origin in ('FILE', 'API'));

do $$
declare t text;
begin
  foreach t in array array['connector', 'connector_run'] loop
    execute format('alter table %I enable row level security', t);
    execute format('create policy tenant_isolation on %I using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant())', t);
  end loop;
end $$;
grant select, insert, update, delete on connector, connector_run to nexus_app;

-- Reserva as buscas vencidas de todas as empresas. Devolve só identificadores; o trabalho roda depois, dentro de cada empresa.
create function claim_due_connectors() returns table (tenant_id uuid, connector_id uuid, user_id uuid)
language sql security definer set search_path = public as $$
  update connector c set next_run_at = now() + interval '1 hour' -- o fim da execução define o próximo horário
  where c.id in (
    select x.id from connector x join data_source s on s.id = x.source_id join tenant t on t.id = x.tenant_id
    where x.next_run_at <= now() and s.active and t.active order by x.next_run_at limit 5 for update of x skip locked)
  returning c.tenant_id, c.id, c.run_as;
$$;
revoke all on function claim_due_connectors() from public;
grant execute on function claim_due_connectors() to nexus_app;
