-- Uma linha por arquivo enviado. Enquanto é rascunho, só quem enviou vê o conteúdo.
create table import_run (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant,
  source_id   uuid not null,
  file_name   text not null,
  file_hash   bytea not null, -- HMAC, para avisar quando o mesmo arquivo é enviado de novo
  status      text not null default 'DRAFT' check (status in ('DRAFT', 'DONE', 'DISCARDED', 'EXPIRED')),
  created_by  uuid not null references app_user,
  created_at  timestamptz not null default now(),
  finished_at timestamptz,
  created     int not null default 0,
  updated     int not null default 0,
  unchanged   int not null default 0,
  skipped     int not null default 0,
  pending     int not null default 0,
  failed      int not null default 0,
  unique (tenant_id, id),
  foreign key (tenant_id, source_id) references data_source (tenant_id, id)
);
create index on import_run (tenant_id, created_at desc);

-- O arquivo, cifrado, existe só até a importação terminar, ser descartada ou expirar.
create table import_file (
  import_id  uuid primary key,
  tenant_id  uuid not null references tenant,
  content    bytea not null,
  expires_at timestamptz not null default now() + interval '24 hours',
  foreign key (tenant_id, import_id) references import_run (tenant_id, id)
);

-- Linhas que não entraram e por quê. Sem valores sensíveis.
create table import_issue (
  tenant_id   uuid not null references tenant,
  import_id   uuid not null,
  line        int not null,
  kind        text not null check (kind in ('FAILED', 'PENDING')),
  external_id text,
  name        text,
  messages    text[] not null,
  primary key (import_id, line),
  foreign key (tenant_id, import_id) references import_run (tenant_id, id)
);

-- Mapeamento reaproveitado quando a mesma fonte envia um arquivo com as mesmas colunas.
create table import_template (
  tenant_id  uuid not null references tenant,
  source_id  uuid not null,
  signature  text not null, -- cabeçalhos do arquivo
  options    jsonb not null,
  updated_at timestamptz not null default now(),
  primary key (tenant_id, source_id, signature),
  foreign key (tenant_id, source_id) references data_source (tenant_id, id)
);

alter table employee_claim add column import_id uuid,
  add foreign key (tenant_id, import_id) references import_run (tenant_id, id);
alter table employee_change add column import_id uuid,
  add foreign key (tenant_id, import_id) references import_run (tenant_id, id);

do $$
declare t text;
begin
  foreach t in array array['import_run', 'import_file', 'import_issue', 'import_template'] loop
    execute format('alter table %I enable row level security', t);
    execute format('create policy tenant_isolation on %I using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant())', t);
  end loop;
end $$;

grant select, insert, update on import_run, import_template to nexus_app;
grant select, insert, delete on import_file to nexus_app;
grant select, insert on import_issue to nexus_app;

-- Limpeza periódica, que não pertence a empresa alguma. Roda com os direitos do dono e não devolve dados.
create function purge_expired_imports() returns void language sql security definer set search_path = public
as $$
  with gone as (delete from import_file where expires_at < now() returning import_id)
  update import_run set status = 'EXPIRED', finished_at = now() where status = 'DRAFT' and id in (select import_id from gone);
$$;
revoke all on function purge_expired_imports() from public;
grant execute on function purge_expired_imports() to nexus_app;

-- A nova permissão entra nos perfis padrão das empresas que já existem.
update role set permissions = array_append(permissions, 'IMPORTS_RUN')
where system and name in ('Administrador da empresa', 'RH', 'Departamento Pessoal');

-- Cobre a busca inteira de uma declaração. Com o índice antigo, uma empresa recém-criada (sem estatísticas) fazia o
-- banco varrer todas as declarações da fonte a cada linha importada.
drop index employee_claim_tenant_id_source_id_idx;
create index on employee_claim (tenant_id, source_id, employee_id, field);

-- Na primeira carga de uma instalação o banco ainda não tem estatísticas e escolhe planos ruins para milhares de linhas,
-- inclusive nas checagens de chave estrangeira. Depois disso o autovacuum cuida.
create function prepare_first_load() returns void language plpgsql security definer set search_path = public, pg_temp as $$
begin
  if (select reltuples from pg_class where oid = 'employee'::regclass) < 400 then
    analyze employee, employee_claim;
  end if;
end $$;
revoke all on function prepare_first_load() from public;
grant execute on function prepare_first_load() to nexus_app;
