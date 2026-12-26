# NEXUS PEOPLE

Escopo e fases: `docs/documento-mestre.md`. Desenvolver uma fase por vez. Comandos: `README.md`. Interface e mensagens em pt-BR.

## Backend (monólito modular, Spring Boot, `JdbcClient`, sem JPA)
- Módulos: `access` (sessão, usuários, perfis), `company` (empresas, estrutura, auditoria), `datahub` (fontes, pessoas), `imports` (planilhas), `analytics` (indicadores, relatórios, painéis salvos), `operations` (tarefas, processos, avisos), `connectors` (APIs externas), `automation` (gatilhos e ações), `assistant` (perguntas ao modelo), `shared`.
- **Isolamento**: a aplicação usa o papel `nexus_app`, sujeito a RLS. `TenantTransactionManager` define a empresa a cada transação; código fora de `@Transactional` não enxerga dado algum. Tabela nova com `tenant_id` exige política RLS, `grant` e FKs compostas `(tenant_id, id)`.
- Todo endpoint declara `@PreAuthorize` (há teste que verifica). Consultas a `employee` usam `PeopleFilter` (ou ao menos `PeopleFilter.scope()`); todo indicador deve abrir a lista de pessoas com o mesmo recorte.
- Situação do colaborador vem das datas, não só do campo: use `PeopleFilter.SITUATION` e `PRESENT`, nunca `e.status = 'ACTIVE'`. Números de um período usam a visão `employee_slice` (vínculo e lotação de cada época). "Hoje" no banco é `brazil_today()`; dia útil, `to_business_day`.
- **Dado de colaborador entra só por `EmployeeHub.record`**, seja formulário, importação ou conector (em volume, `recordAll`; depois, `received`). Nunca atualizar `employee` diretamente: ela é derivada de `employee_claim`.
- Campo novo: `EmployeeField` (com `sensitive` se for o caso) e `FIELDS` em `frontend/src/pages/People.tsx`.
- Valor sensível não vai para log, auditoria nem respostas fora de `/sensitive` (de pessoa ou de importação), que registram a consulta. Total de salários exige `PAYROLL_TOTALS` e não aparece para grupos com menos de 3 pessoas.
- Operações que alteram algo registram `Audit` na mesma transação; ação nova ganha rótulo em `ACTIONS` (`Admin.tsx`).
- Importação: `Planner` decide o destino de cada linha e serve à prévia e à execução; não crie regra só em uma delas. Pessoa é identificada por matrícula na fonte ou CPF, nunca por nome.
- Nome de colaborador não vai em título de tarefa, nome de processo nem texto de aviso: grave o id (`employee_id`) e resolva na leitura, com o recorte de quem lê. Campos de processo passam por `ProcessController.Data`, que oculta os restritos.
- Tarefa: consultas usam `TaskService.visible()`; o nome do colaborador só aparece para quem pode vê-lo em Pessoas. Tabela lida por rotina agendada passa por função `security definer` que devolve no máximo identificadores; o trabalho roda por `ActAs`, com o acesso atual de quem configurou.
- Conector: toda saída de rede para endereço digitado usa `SafeHttp`, fora de transação; o resultado entra por `ImportService`, nunca direto no Hub. Credencial nunca volta em resposta, log ou auditoria.
- Automação: os fatos nascem de triggers do banco nas próprias tabelas (V6), nunca de chamadas espalhadas pelo código. Gatilho novo: trigger ou `companies_with_automation_work`, `Rule.Trigger` e `TRIGGER` em `Automations.tsx`.
- Assistente: consulta nova entra em `AssistantTools`, chamando o endpoint existente (assim valem `@PreAuthorize` e o recorte). Nunca altera dados; devolve só o necessário, sem nome, CPF ou salário de colaborador. Atalhos vêm da consulta, não do modelo. O histórico enviado é só acrescentado, nunca reescrito.
- Migração já publicada não se edita; crie `V2__...`.

## Frontend
- Componentes próprios em `src/ui.tsx`, estilos em `src/styles.css`. Leitura com `useApi`, escrita com `useSave`.
