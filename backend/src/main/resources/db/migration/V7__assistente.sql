-- Desligado até a empresa decidir: as perguntas e os números consultados vão a um provedor externo.
alter table tenant add column assistant_enabled boolean not null default false;

create table assistant_conversation (
  id         uuid primary key default gen_random_uuid(),
  tenant_id  uuid not null references tenant,
  user_id    uuid not null references app_user,
  access     text not null, -- permissões e recorte com que a conversa começou; se mudarem, começa outra
  messages   text not null, -- cifrado
  updated_at timestamptz not null default now(),
  unique (tenant_id, id)
);
create index on assistant_conversation (updated_at);
alter table assistant_conversation enable row level security;
create policy own_conversation on assistant_conversation using (tenant_id = ctx_tenant() and user_id = ctx_user())
  with check (tenant_id = ctx_tenant() and user_id = ctx_user());
grant select, insert, update on assistant_conversation to nexus_app;

-- Consumo, sem nada do que foi perguntado.
create table assistant_use (
  id            bigint generated always as identity primary key,
  tenant_id     uuid not null references tenant,
  user_id       uuid not null references app_user,
  at            timestamptz not null default now(),
  model         text not null,
  input_tokens  bigint not null default 0,
  output_tokens bigint not null default 0
);
create index on assistant_use (tenant_id, at);
alter table assistant_use enable row level security;
create policy tenant_isolation on assistant_use using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant());
grant select, insert, update on assistant_use to nexus_app;

create function forget_old_conversations() returns void language sql security definer set search_path = public as
$$ delete from assistant_conversation where updated_at < now() - interval '1 day' $$;
revoke all on function forget_old_conversations() from public;
grant execute on function forget_old_conversations() to nexus_app;

update role set permissions = array_append(permissions, 'ASSISTANT_USE')
where system and name in ('Administrador da empresa', 'RH', 'Departamento Pessoal', 'Gestor');
