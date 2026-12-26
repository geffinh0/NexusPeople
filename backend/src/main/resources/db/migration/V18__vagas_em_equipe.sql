------------------------------------------------------------------ quem participa da escolha
-- Além de quem gerencia as vagas: vê os candidatos das vagas em que foi incluído e dá o parecer.
alter table vacancy add column participants uuid[] not null default '{}';
create index on vacancy using gin (participants);
update role set permissions = array_append(permissions, 'RECRUITING_TAKE_PART') where system and name in ('Gestor', 'Diretoria', 'Administrador da empresa');

------------------------------------------------------------------ parecer e mensagem ao candidato
-- Ficam na mesma linha do tempo do candidato: seguem a exportação, a exclusão e a anonimização que já valem para ela.
alter table candidate_event drop constraint candidate_event_kind_check;
alter table candidate_event add constraint candidate_event_kind_check check (kind in ('CREATED', 'STAGE', 'COMMENT', 'OPINION', 'MESSAGE'));
alter table candidate_event add column verdict text check (verdict in ('YES', 'MAYBE', 'NO'));
alter table candidate_event add column subject text; -- da mensagem
alter table candidate_event add column delivery text check (delivery in ('PENDING', 'SENT', 'FAILED', 'REFUSED'));
alter table candidate_event add check ((kind = 'OPINION') = (verdict is not null)), add check ((kind = 'MESSAGE') = (delivery is not null and subject is not null));
grant update (delivery) on candidate_event to nexus_app;

------------------------------------------------------------------ textos prontos
create table candidate_template (
  id         uuid primary key default gen_random_uuid(),
  tenant_id  uuid not null references tenant,
  name       text not null check (length(name) between 1 and 80),
  subject    text not null check (length(subject) between 1 and 200),
  body       text not null check (length(body) between 1 and 5000)
);
create unique index on candidate_template (tenant_id, lower(name));
alter table candidate_template enable row level security;
create policy tenant_isolation on candidate_template using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant());
grant select, insert, update, delete on candidate_template to nexus_app;

create function seed_candidate_templates(company uuid) returns void language sql set search_path = public as $$
  insert into candidate_template (tenant_id, name, subject, body) values
    (company, 'Recebemos o seu currículo', 'Sua candidatura para {vaga}', E'Olá, {nome}.\n\nRecebemos o seu currículo para a vaga de {vaga}. Vamos analisar com atenção e voltamos a falar com você.\n\nObrigado pelo interesse em trabalhar conosco.'),
    (company, 'Convite para entrevista', 'Entrevista para {vaga}', E'Olá, {nome}.\n\nGostamos do seu perfil e queremos conversar com você sobre a vaga de {vaga}.\n\nData e hora:\nLocal ou link:\n\nPodemos confirmar? Se preferir outro horário, é só responder.'),
    (company, 'Não seguimos desta vez', 'Sobre a vaga de {vaga}', E'Olá, {nome}.\n\nObrigado por participar da seleção para {vaga}. Desta vez, seguimos com outra pessoa.\n\nFoi bom conhecer você, e desejamos sucesso nos próximos passos.')
$$;
select seed_candidate_templates(id) from tenant;
create function on_new_company_templates() returns trigger language plpgsql security definer set search_path = public as $$
begin
  perform seed_candidate_templates(new.id);
  return null;
end $$;
create trigger company_seed_templates after insert on tenant for each row execute function on_new_company_templates();
