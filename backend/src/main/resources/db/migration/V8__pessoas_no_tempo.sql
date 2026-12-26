-- Quem vê custo não precisa ver o salário de cada um.
update role set permissions = array_append(permissions, 'PAYROLL_TOTALS') where 'PEOPLE_SENSITIVE' = any(permissions) and 'PEOPLE_VIEW' = any(permissions);
insert into role (tenant_id, name, description, system, permissions)
select id, 'Diretoria', 'Números, relatórios e custo total, sem CPF nem salário de ninguém.', true,
  '{ASSISTANT_USE,PAYROLL_TOTALS,PEOPLE_VIEW,REPORTS_EXPORT,TASKS_USE}'::text[] from tenant on conflict do nothing;

------------------------------------------------------------------ situação pelas datas
-- "Não admitido": a pessoa foi cadastrada, mas a admissão não aconteceu. Não entra em quadro, admissão nem desligamento.
alter table employee drop constraint employee_status_check;
alter table employee add constraint employee_status_check check (status in ('ACTIVE', 'ON_LEAVE', 'TERMINATED', 'WITHDRAWN'));

create function brazil_today() returns date language sql stable as $$ select (now() at time zone 'America/Sao_Paulo')::date $$;

-- Desligamento anterior à admissão é do vínculo passado, de quem foi readmitido.
create function effective_termination(hired date, terminated date) returns date language sql immutable parallel safe as
$$ select case when hired is null or terminated >= hired then terminated end $$;

-- Um critério só para "quem está no quadro", usado no painel, na lista, nos relatórios e na folha. As datas mandam: quem
-- tem desligamento marcado para a frente ainda está; quem ainda vai entrar, não.
create function employee_situation(status text, hired date, terminated date, day date) returns text language sql immutable parallel safe as $$
  select case
    when status = 'WITHDRAWN' then 'WITHDRAWN'
    when hired > day then case when status = 'TERMINATED' then 'TERMINATED' else 'UPCOMING' end
    when effective_termination(hired, terminated) <= day then 'TERMINATED'
    when effective_termination(hired, terminated) > day and status = 'TERMINATED' then 'ACTIVE'
    else status end
$$;

------------------------------------------------------------------ vínculos anteriores
create table employee_period (
  tenant_id     uuid not null references tenant,
  employee_id   uuid not null,
  hired_on      date not null,
  terminated_on date not null check (terminated_on >= hired_on),
  primary key (employee_id, hired_on),
  foreign key (tenant_id, employee_id) references employee (tenant_id, id) on delete cascade
);

------------------------------------------------------------------ lotação ao longo do tempo
-- Onde a pessoa estava em cada época. Sem isto, uma transferência hoje mudaria os números dos meses passados.
create table employee_placement (
  tenant_id       uuid not null references tenant,
  employee_id     uuid not null,
  starts_on       date not null, -- '-infinity' na primeira
  unit_id         uuid,
  department_id   uuid,
  job_position_id uuid,
  cost_center_id  uuid,
  primary key (employee_id, starts_on),
  foreign key (tenant_id, employee_id) references employee (tenant_id, id) on delete cascade,
  foreign key (tenant_id, unit_id) references unit (tenant_id, id),
  foreign key (tenant_id, department_id) references department (tenant_id, id),
  foreign key (tenant_id, job_position_id) references job_position (tenant_id, id),
  foreign key (tenant_id, cost_center_id) references cost_center (tenant_id, id)
);
insert into employee_placement select tenant_id, id, '-infinity', unit_id, department_id, job_position_id, cost_center_id from employee;

do $$
declare t text;
begin
  foreach t in array array['employee_period', 'employee_placement'] loop
    execute format('alter table %I enable row level security', t);
    execute format('create policy tenant_isolation on %I using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant())', t);
  end loop;
end $$;
grant select, insert, update, delete on employee_period, employee_placement to nexus_app;

create function on_employee_timeline() returns trigger language plpgsql set search_path = public as $$
declare
  -- Quem registra a mudança pode dizer desde quando ela vale.
  chosen date := nullif(current_setting('nexus.effective_on', true), '')::date;
  day date := coalesce(chosen, brazil_today());
begin
  if tg_op = 'INSERT' then
    insert into employee_placement values (new.tenant_id, new.id, '-infinity', new.unit_id, new.department_id, new.job_position_id, new.cost_center_id);
    return null;
  end if;

  if new.hired_on is distinct from old.hired_on then
    delete from employee_period where employee_id = new.id and hired_on >= new.hired_on; -- a data voltou atrás
    if old.terminated_on >= old.hired_on and new.hired_on > old.terminated_on then
      insert into employee_period values (new.tenant_id, new.id, old.hired_on, old.terminated_on) on conflict do nothing;
    end if;
  end if;

  if (new.unit_id, new.department_id, new.job_position_id, new.cost_center_id) is not distinct from
     (old.unit_id, old.department_id, old.job_position_id, old.cost_center_id) then return null; end if;
  -- O que faltava e foi preenchido vale desde sempre: não é uma transferência.
  update employee_placement p set unit_id = coalesce(p.unit_id, new.unit_id), department_id = coalesce(p.department_id, new.department_id),
      job_position_id = coalesce(p.job_position_id, new.job_position_id), cost_center_id = coalesce(p.cost_center_id, new.cost_center_id)
  where p.employee_id = new.id and (old.unit_id is null or old.department_id is null or old.job_position_id is null or old.cost_center_id is null)
    and (p.unit_id is null and old.unit_id is null or p.department_id is null and old.department_id is null
      or p.job_position_id is null and old.job_position_id is null or p.cost_center_id is null and old.cost_center_id is null);
  -- No dia do cadastro, uma troca é correção.
  if chosen is null and (new.created_at at time zone 'America/Sao_Paulo')::date = day then day := '-infinity'; end if;
  insert into employee_placement
    select p.tenant_id, p.employee_id, day, p.unit_id, p.department_id, p.job_position_id, p.cost_center_id
    from employee_placement p where p.employee_id = new.id and p.starts_on <= day order by p.starts_on desc limit 1
    on conflict do nothing;
  update employee_placement p set
      unit_id = case when new.unit_id is distinct from old.unit_id then new.unit_id else p.unit_id end,
      department_id = case when new.department_id is distinct from old.department_id then new.department_id else p.department_id end,
      job_position_id = case when new.job_position_id is distinct from old.job_position_id then new.job_position_id else p.job_position_id end,
      cost_center_id = case when new.cost_center_id is distinct from old.cost_center_id then new.cost_center_id else p.cost_center_id end
  where p.employee_id = new.id and p.starts_on >= day;
  return null;
end $$;
create trigger employee_timeline after insert or update on employee for each row execute function on_employee_timeline();

-- Cada trecho da vida da pessoa na empresa: um vínculo em uma lotação. Quem não tem as datas fica de fora.
create view employee_slice with (security_invoker = true) as
select s.tenant_id, s.employee_id, s.hired_on, s.terminated_on, p.starts_on, p.until, p.unit_id, p.department_id, p.job_position_id, p.cost_center_id
from (
  select tenant_id, id as employee_id, hired_on, effective_termination(hired_on, terminated_on) as terminated_on from employee
  where hired_on is not null and status <> 'WITHDRAWN' and (status <> 'TERMINATED' or effective_termination(hired_on, terminated_on) is not null)
  union all select tenant_id, employee_id, hired_on, terminated_on from employee_period
) s join (
  select *, coalesce(lead(starts_on) over (partition by employee_id order by starts_on), 'infinity') as until from employee_placement
) p on p.employee_id = s.employee_id;
grant select on employee_slice to nexus_app;

------------------------------------------------------------------ busca
create function search_key(raw text) returns text language sql immutable parallel safe as
$$ select translate(lower(raw), 'áàâãäéèêëíìîïóòôõöúùûüçñ', 'aaaaaeeeeiiiiooooouuuucn') $$;

-- Nomes que só diferem em maiúsculas ou acentos não são divergência.
update employee_claim set compare_key = search_key(value) where field = 'FULL_NAME';
update employee e set open_conflicts = array_remove(open_conflicts, 'FULL_NAME')
where 'FULL_NAME' = any(open_conflicts) and (select count(distinct search_key(c.value)) from employee_claim c where c.employee_id = e.id and c.field = 'FULL_NAME') = 1;

------------------------------------------------------------------ importação
-- Quem cada importação tocou, mesmo que outra venha depois.
create table import_person (
  tenant_id   uuid not null references tenant,
  import_id   uuid not null,
  employee_id uuid not null,
  primary key (import_id, employee_id),
  foreign key (tenant_id, import_id) references import_run (tenant_id, id),
  foreign key (tenant_id, employee_id) references employee (tenant_id, id) on delete cascade
);
insert into import_person select distinct tenant_id, import_id, employee_id from employee_claim where import_id is not null
  union select tenant_id, import_id, employee_id from employee_change where import_id is not null;
-- Quem não veio no último arquivo completo da fonte.
create table source_absence (
  tenant_id   uuid not null references tenant,
  source_id   uuid not null,
  employee_id uuid not null,
  since       timestamptz not null default now(),
  primary key (source_id, employee_id),
  foreign key (tenant_id, source_id) references data_source (tenant_id, id),
  foreign key (tenant_id, employee_id) references employee (tenant_id, id) on delete cascade
);
do $$
declare t text;
begin
  foreach t in array array['import_person', 'source_absence'] loop
    execute format('alter table %I enable row level security', t);
    execute format('create policy tenant_isolation on %I using (tenant_id = ctx_tenant()) with check (tenant_id = ctx_tenant())', t);
  end loop;
end $$;
grant select, insert, delete on import_person, source_absence to nexus_app;

------------------------------------------------------------------ juntar cadastros repetidos
-- Passa tarefas, processos, matrículas e histórico de um cadastro para outro e apaga o primeiro. Declarações e valores
-- sensíveis não vêm por aqui: a cifra é presa ao cadastro, então a aplicação os registra de novo no que fica.
create function absorb_employee(gone uuid, keep uuid) returns void language plpgsql security definer set search_path = public as $$
begin
  if gone = keep or (select count(*) from employee where id in (gone, keep) and tenant_id = ctx_tenant()) <> 2 then
    raise exception 'cadastros inválidos';
  end if;
  update task set employee_id = keep where employee_id = gone;
  update process set employee_id = keep where employee_id = gone;
  update employee_external_id set employee_id = keep where employee_id = gone;
  update employee_change set employee_id = keep where employee_id = gone and field not in ('CPF', 'SALARY', 'BIRTH_DATE', 'EMERGENCY_CONTACT');
  insert into import_person select tenant_id, import_id, keep from import_person where employee_id = gone on conflict do nothing;
  update automation_run set subject_id = keep where subject_id = gone;
  delete from employee where id = gone;
end $$;
revoke all on function absorb_employee(uuid, uuid) from public;
grant execute on function absorb_employee(uuid, uuid) to nexus_app;

create index on audit_log (tenant_id, entity_id) where entity_id is not null;
