------------------------------------------------------------------ desde quando vale e por quê
-- Vazio: vale do dia em que foi registrado (ou da competência da folha importada).
alter table employee_change add column effective_on date, add column reason text;
alter table employee_change alter column effective_on set default nullif(current_setting('nexus.effective_on', true), '')::date,
                            alter column reason set default nullif(current_setting('nexus.change_reason', true), '');

------------------------------------------------------------------ afastamentos
create table employee_leave (
  id              uuid primary key default gen_random_uuid(),
  tenant_id       uuid not null references tenant,
  employee_id     uuid not null,
  kind            text not null, -- cifrado: o motivo pode revelar a saúde da pessoa
  effect          text not null check (effect in ('NONE', 'PAUSE', 'SICK')), -- o que faz com o período aquisitivo
  starts_on       date not null,
  expected_return date check (expected_return > starts_on),
  returned_on     date check (returned_on > starts_on),
  created_by      uuid references app_user,
  created_at      timestamptz not null default now(),
  unique (tenant_id, id),
  foreign key (tenant_id, employee_id) references employee (tenant_id, id) on delete cascade
);
create index on employee_leave (employee_id, starts_on);

------------------------------------------------------------------ férias
-- Tudo se refere a um vínculo (hired_on): quem volta à empresa começa a contar de novo.
create table vacation (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant,
  employee_id uuid not null,
  hired_on    date not null,
  number      int not null check (number between 1 and 60), -- 1 é o primeiro período aquisitivo
  starts_on   date not null,
  days        int not null check (days between 5 and 30),
  sold_days   int not null default 0 check (sold_days between 0 and 10),
  created_by  uuid references app_user,
  created_at  timestamptz not null default now(),
  foreign key (tenant_id, employee_id) references employee (tenant_id, id) on delete cascade
);
create index on vacation (employee_id, starts_on);
create index on vacation (tenant_id, starts_on);
-- O que foge do normal em um período: menos dias de direito, ou já quitado junto com os anteriores a ele.
create table vacation_period (
  tenant_id   uuid not null references tenant,
  employee_id uuid not null,
  hired_on    date not null,
  number      int not null check (number between 1 and 60),
  entitled    int not null default 30 check (entitled between 0 and 30),
  settled     boolean not null default false,
  primary key (employee_id, hired_on, number),
  foreign key (tenant_id, employee_id) references employee (tenant_id, id) on delete cascade
);

------------------------------------------------------------------ mudanças com data futura
create table scheduled_change (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant,
  employee_id  uuid not null,
  source_id    uuid not null,
  leave_id     uuid, -- início de um afastamento marcado
  effective_on date not null,
  content      text not null, -- campos e valores, cifrados
  status       text not null default 'PENDING' check (status in ('PENDING', 'APPLIED', 'FAILED', 'CANCELLED')),
  message      text,
  created_by   uuid not null references app_user,
  created_at   timestamptz not null default now(),
  finished_at  timestamptz,
  foreign key (tenant_id, employee_id) references employee (tenant_id, id) on delete cascade,
  foreign key (tenant_id, source_id) references data_source (tenant_id, id),
  foreign key (tenant_id, leave_id) references employee_leave (tenant_id, id) on delete cascade
);
create index on scheduled_change (employee_id);
create index on scheduled_change (effective_on) where status = 'PENDING';

do $$
declare t text;
begin
  foreach t in array array['employee_leave', 'vacation', 'vacation_period', 'scheduled_change'] loop
    execute format('alter table %I enable row level security', t);
    execute format('create policy tenant_isolation on %I using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant())', t);
    execute format('grant select, insert, update, delete on %I to nexus_app', t);
  end loop;
end $$;

create function scheduled_changes_due() returns table (tenant_id uuid, id uuid, run_as uuid) language sql stable security definer set search_path = public as $$
  select c.tenant_id, c.id, c.created_by from scheduled_change c join tenant t on t.id = c.tenant_id and t.active
  where c.status = 'PENDING' and c.effective_on <= brazil_today() order by c.effective_on, c.created_at limit 500
$$;
revoke all on function scheduled_changes_due() from public;
grant execute on function scheduled_changes_due() to nexus_app;

------------------------------------------------------------------ períodos aquisitivos
-- Doze meses para adquirir e doze para tirar. Licença sem remuneração e serviço militar param a contagem; mais de seis
-- meses de afastamento por doença ou acidente no mesmo período fazem perdê-lo, e outro começa na volta (CLT, art. 133).
-- limit_on é o último dia para começar o que falta tirar.
create function vacation_periods(person uuid) returns table (number int, starts_on date, ends_on date, limit_on date, entitled int, used int, lost boolean, settled boolean)
language plpgsql stable set search_path = public as $$
declare
  today date := brazil_today();
  hired date; leaving date; upto int; paused int; sick int; back date; open boolean;
begin
  select e.hired_on, effective_termination(e.hired_on, e.terminated_on) into hired, leaving from employee e where e.id = person;
  if hired is null then return; end if;
  select max(p.number) into upto from vacation_period p where p.employee_id = person and p.hired_on = hired and p.settled;
  number := 1;
  starts_on := hired;
  while starts_on <= least(today, coalesce(leaving, today)) and number <= 60 loop
    ends_on := (starts_on + interval '12 months')::date - 1;
    -- Duas passagens: a contagem que se estende pode alcançar outra licença.
    for i in 1..2 loop
      select coalesce(sum(greatest(least(coalesce(l.returned_on, greatest(l.expected_return, today)), ends_on + 1) - greatest(l.starts_on, vacation_periods.starts_on), 0)), 0) into paused
      from employee_leave l where l.employee_id = person and l.effect = 'PAUSE' and l.starts_on <= today;
      ends_on := (starts_on + interval '12 months')::date - 1 + paused;
    end loop;
    select coalesce(sum(greatest(least(coalesce(l.returned_on, today), ends_on + 1) - greatest(l.starts_on, vacation_periods.starts_on), 0)), 0),
           max(coalesce(l.returned_on, today)), bool_or(l.returned_on is null)
      into sick, back, open from employee_leave l
      where l.employee_id = person and l.effect = 'SICK' and l.starts_on between vacation_periods.starts_on - 3650 and ends_on and coalesce(l.returned_on, today) > vacation_periods.starts_on;
    lost := sick > 180;
    settled := number <= coalesce(upto, 0);
    entitled := coalesce((select p.entitled from vacation_period p where p.employee_id = person and p.hired_on = hired and p.number = vacation_periods.number), 30);
    used := coalesce((select sum(v.days + v.sold_days) from vacation v where v.employee_id = person and v.hired_on = hired and v.number = vacation_periods.number), 0);
    limit_on := case when not lost and not settled and entitled > used then (ends_on + 1 + interval '12 months')::date - (entitled - used) end;
    return next;
    if lost and open then return; end if;
    starts_on := case when lost then back else ends_on + 1 end;
    number := number + 1;
  end loop;
end $$;

-- Com férias registradas, o limite calculado é o do período mais antigo ainda em aberto. Sem nenhuma, só o primeiro ciclo é conhecido.
create or replace view employee_calculated with (security_invoker = true) as
select e.tenant_id, e.id as employee_id, x.field, x.value
from employee e join company_setting s on s.tenant_id = e.tenant_id and s.calculate_deadlines
cross join lateral (select exists (select 1 from vacation v where v.employee_id = e.id and v.hired_on = e.hired_on)
  or exists (select 1 from vacation_period p where p.employee_id = e.id and p.hired_on = e.hired_on)
  or e.hired_on > brazil_today() - interval '36 months' and exists (select 1 from employee_leave l where l.employee_id = e.id and l.effect <> 'NONE') as controlled) c
cross join lateral (values
  ('TRIAL_FIRST_ENDS_ON', case when s.trial_first_days > 0 and s.trial_first_days < s.trial_total_days then e.hired_on + s.trial_first_days - 1 end),
  ('TRIAL_ENDS_ON', case when s.trial_total_days > 0 then e.hired_on + s.trial_total_days - 1 end),
  ('VACATION_LIMIT', case when c.controlled and e.hired_on <= brazil_today() then (select min(p.limit_on) from vacation_periods(e.id) p) else (e.hired_on + interval '24 months')::date - 30 end)) x (field, value)
where (e.hired_on > brazil_today() - interval '36 months' or c.controlled and x.field = 'VACATION_LIMIT') and x.value is not null
  and employee_situation(e.status, e.hired_on, e.terminated_on, brazil_today()) in ('ACTIVE', 'ON_LEAVE', 'UPCOMING')
  and not exists (select 1 from employee_claim k where k.employee_id = e.id and (k.field = x.field
    or x.field = 'TRIAL_FIRST_ENDS_ON' and k.field = 'TRIAL_ENDS_ON'
    or x.field = 'VACATION_LIMIT' and not c.controlled and k.field = 'VACATION_STARTS_ON' and k.selected and k.value::date > e.hired_on));

------------------------------------------------------------------ documento que cada vínculo pede de novo
alter table document_category add column per_link boolean not null default false;
update document_category set per_link = true where name = 'Contrato de trabalho';
create function mark_contract_category() returns trigger language plpgsql as $$
begin
  if new.name = 'Contrato de trabalho' then new.per_link := true; end if;
  return new;
end $$;
create trigger contract_category before insert on document_category for each row execute function mark_contract_category();

------------------------------------------------------------------ anonimização e junção
create function on_employee_anonymized() returns trigger language plpgsql set search_path = public as $$
begin
  delete from scheduled_change where employee_id = new.id;
  delete from vacation where employee_id = new.id;
  delete from vacation_period where employee_id = new.id;
  delete from employee_leave where employee_id = new.id;
  update employee_change set reason = null where employee_id = new.id and reason is not null;
  return null;
end $$;
create trigger employee_anonymized after update on employee for each row when (old.anonymized_at is null and new.anonymized_at is not null) execute function on_employee_anonymized();

create or replace function absorb_employee(gone uuid, keep uuid) returns void language plpgsql security definer set search_path = public as $$
begin
  if gone = keep or (select count(*) from employee where id in (gone, keep) and tenant_id = ctx_tenant()) <> 2 then
    raise exception 'cadastros inválidos';
  end if;
  update task set employee_id = keep where employee_id = gone;
  update process set employee_id = keep where employee_id = gone;
  update document set employee_id = keep where employee_id = gone;
  update candidate set employee_id = keep where employee_id = gone;
  update employee_external_id set employee_id = keep where employee_id = gone;
  update employee_change set employee_id = keep where employee_id = gone and field not in ('CPF', 'SALARY', 'BIRTH_DATE', 'EMERGENCY_CONTACT');
  update employee_leave set employee_id = keep where employee_id = gone;
  update scheduled_change set employee_id = keep where employee_id = gone;
  update vacation set employee_id = keep where employee_id = gone;
  insert into vacation_period select tenant_id, keep, hired_on, number, entitled, settled from vacation_period where employee_id = gone on conflict do nothing;
  insert into import_person select tenant_id, import_id, keep from import_person where employee_id = gone on conflict do nothing;
  update automation_run set subject_id = keep where subject_id = gone;
  delete from employee where id = gone;
end $$;
