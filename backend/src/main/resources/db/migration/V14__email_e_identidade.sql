------------------------------------------------------------------ avisos por e-mail (só com um servidor de e-mail configurado)
alter table membership add column email_notices text not null default 'DAILY' check (email_notices in ('OFF', 'DAILY', 'NOW'));
alter table membership add column emailed_on date; -- último resumo diário
alter table notification add column emailed_at timestamptz;
update notification set emailed_at = now(); -- o que já existia não vira e-mail
create index on notification (tenant_id, user_id) where emailed_at is null and read_at is null;

-- Quem tem avisos por enviar, em todas as empresas. Devolve só identificadores.
create function people_to_email() returns table (tenant_id uuid, user_id uuid) language sql security definer set search_path = public as $$
  select m.tenant_id, m.user_id from membership m join tenant t on t.id = m.tenant_id and t.active
  where m.status = 'ACTIVE' and exists (select 1 from notification n where n.tenant_id = m.tenant_id and n.user_id = m.user_id
      and n.emailed_at is null and n.read_at is null and n.created_at > now() - interval '3 days'
      and (m.email_notices = 'DAILY' or n.created_at < now() - interval '2 minutes'))
    and (m.email_notices = 'NOW' or m.email_notices = 'DAILY' and extract(hour from now() at time zone 'America/Sao_Paulo') between 8 and 20
      and m.emailed_on is distinct from brazil_today())
$$;
revoke all on function people_to_email() from public;
grant execute on function people_to_email() to nexus_app;

------------------------------------------------------------------ ponto de encaixe para login corporativo
-- Uma conta externa (por exemplo, do Microsoft 365) já ligada a um usuário. Nenhuma tela usa isto ainda: docs/login-microsoft-365.md.
-- A identidade é o par diretório + objeto, que não muda nem é reaproveitado; o e-mail nunca serve para reconhecer alguém.
-- Sem RLS, como app_user: é consultada antes de existir empresa no contexto.
create table user_identity (
  provider   text not null check (provider in ('MICROSOFT')),
  directory  text not null check (directory <> ''), -- tid
  subject    text not null check (subject <> ''),   -- oid
  user_id    uuid not null references app_user on delete cascade,
  created_at timestamptz not null default now(),
  primary key (provider, directory, subject),
  unique (provider, user_id)
);
grant select, insert, delete on user_identity to nexus_app;
alter table user_session add column method text not null default 'PASSWORD' check (method in ('PASSWORD', 'MICROSOFT'));
