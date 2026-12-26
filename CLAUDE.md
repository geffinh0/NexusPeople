# NEXUS PEOPLE

Escopo e fases: `docs/documento-mestre.md`. Desenvolver uma fase por vez. Comandos: `README.md`. Interface e mensagens em pt-BR.

## Backend (monólito modular, Spring Boot, `JdbcClient`, sem JPA)
- Módulos: `access` (sessão, usuários, perfis), `company` (empresas, estrutura, auditoria), `datahub` (fontes, pessoas), `imports` (planilhas), `analytics` (indicadores, relatórios, painéis salvos), `operations` (tarefas, processos, avisos), `connectors` (APIs externas), `automation` (gatilhos e ações), `assistant` (perguntas ao modelo), `documents` (arquivos e categorias), `recruiting` (vagas e candidatos), `privacy` (LGPD), `shared`.
- **Isolamento**: a aplicação usa o papel `nexus_app`, sujeito a RLS. `TenantTransactionManager` define a empresa a cada transação; código fora de `@Transactional` não enxerga dado algum. Tabela nova com `tenant_id` exige política RLS, `grant` e FKs compostas `(tenant_id, id)`.
- Todo endpoint declara `@PreAuthorize` (há teste que verifica). Consultas a `employee` usam `PeopleFilter` (ou ao menos `PeopleFilter.scope()`); todo indicador deve abrir a lista de pessoas com o mesmo recorte.
- Situação do colaborador vem das datas, não só do campo: use `PeopleFilter.SITUATION` e `PRESENT`, nunca `e.status = 'ACTIVE'`. Números de um período usam a visão `employee_slice` (vínculo e lotação de cada época). "Hoje" no banco é `brazil_today()`; dia útil, `to_business_day` com empresa e unidade, para valer o feriado local. Data que a empresa calcula vem de `employee_calculated` e é sempre mostrada como calculada; nunca é gravada como dado de uma fonte.
- **Dado de colaborador entra só por `EmployeeHub.record`**, seja formulário, importação ou conector (em volume, `recordAll`; depois, `received`). Nunca atualizar `employee` diretamente: ela é derivada de `employee_claim`.
- Férias e afastamentos: `AbsenceController`; a conta dos períodos é a função `vacation_periods` do banco, a única. O motivo do afastamento é dado sensível: cifrado e só em `/sensitive`. Mudança com data futura passa por `ScheduledChanges`, nunca por data adiante em `employee_claim`. Data e motivo de uma mudança vão por `EmployeeHub.effectiveOn` e `because`.
- Campo novo: `EmployeeField` (com `sensitive` se for o caso) e `FIELDS` em `frontend/src/pages/People.tsx`.
- Valor sensível não vai para log, auditoria nem respostas fora de `/sensitive` (de pessoa ou de importação), que registram a consulta. Total de salários exige `PAYROLL_TOTALS` e não aparece para grupos com menos de 3 pessoas.
- Operações que alteram algo registram `Audit` na mesma transação; ação nova ganha rótulo em `ACTIONS` (`Admin.tsx`).
- Importação: `Planner` decide o destino de cada linha e serve à prévia e à execução; não crie regra só em uma delas. Pessoa é identificada por matrícula na fonte ou CPF, nunca por nome.
- Nome de colaborador não vai em título de tarefa, nome de processo nem texto de aviso: grave o id (`employee_id`) e resolva na leitura, com o recorte de quem lê. Campos de processo passam por `ProcessController.Data`, que oculta os restritos.
- Tarefa: consultas usam `TaskService.visible()`; o nome do colaborador só aparece para quem pode vê-lo em Pessoas. Tabela lida por rotina agendada passa por função `security definer` que devolve no máximo identificadores; o trabalho roda por `ActAs`, com o acesso atual de quem configurou.
- Conector: toda saída de rede para endereço digitado usa `SafeHttp`, fora de transação; o resultado entra por `ImportService`, nunca direto no Hub. Credencial nunca volta em resposta, log ou auditoria.
- Automação: os fatos nascem de triggers do banco nas próprias tabelas (V6), nunca de chamadas espalhadas pelo código. Gatilho novo: trigger ou `companies_with_automation_work`, `Rule.Trigger` e `TRIGGER` em `Automations.tsx`.
- Assistente: consulta nova entra em `AssistantTools`, chamando o endpoint existente (assim valem `@PreAuthorize` e o recorte). Nunca altera dados; devolve só o necessário, sem nome, CPF ou salário de colaborador. Atalhos vêm da consulta, não do modelo. O histórico enviado é só acrescentado, nunca reescrito.
- Documento: conteúdo sempre pelo `Vault`; categoria restrita exige `DOCUMENTS_RESTRICTED`; acesso segue o de quem é dono (pessoa, processo ou candidato). Todo download é auditado.
- Vagas: `RecruitingController.scope()` decide quem vê. Quem só participa (`RECRUITING_TAKE_PART`) não recebe contato nem comentário do candidato (`masked`). Mensagem a candidato sai por `CandidateMailer`, depois de gravada.
- Folha de competência antiga só grava histórico (`EmployeeHub.recordPastSalaries`), e arquivo que desfaz um desligamento sem admissão nova fica pendente: as duas regras moram no `Planner`.
- Automação só vê fatos posteriores a `active_since`; a mesma falha de conector não abre segunda tarefa enquanto a primeira está aberta (`automation_key`).
- Pessoa anonimizada (`anonymized_at`) não recebe dado novo. Tabela nova com dado pessoal entra na anonimização e na exportação de `PrivacyController`. Eliminação passa por `erasure_request`: quem pede não confirma.
- Quem fez o pedido não o aprova (`block_self_approval`), nem o que a própria automação iniciou; vale para qualquer aprovação nova. Decidir exige `APPROVALS_DECIDE` (`TaskService.assertApprover`).
- Prazo de etapa contado da admissão ou do desligamento (`due_anchor`) é refeito por trigger quando a data muda; alterado à mão, deixa de acompanhar.
- Quem pede não abre as etapas: conversa e decisão chegam a essa pessoa pelo processo (`process_comment`, `decisions`).
- Salário de um mês passado é o da competência (`import_run.reference_month`), nunca o de hoje. Custo só por departamento, protegido por `AnalyticsController.sum`.
- E-mail sai por `Mailer`, fora de transação, sem nome nem dado de colaborador.
- Nova senha só por `PasswordResetService`: link de uso único que nunca aparece para quem administra se a pessoa participa de outra empresa. Dentro de uma empresa, ninguém enxerga o próprio vínculo com outra.
- Aprovação com substituto: use `TaskService.RESPONSIBLE`/`COVERED`, nunca `assignee_id = ctx_user()` sozinho.
- Login externo só por `IdentityService`, nunca por e-mail igual. Regras em `docs/login-microsoft-365.md`.
- `api.ts` envia `Idempotency-Key`; `TenantTransactionManager` recusa a repetição. Não contorne com reenvio automático.
- Migração já publicada não se edita; crie `V2__...`.

## Frontend
- Componentes próprios em `src/ui.tsx`, estilos em `src/styles.css`. Identidade em `docs/identidade-visual.md`: cor só por variável (há tema claro e escuro), nunca valor fixo na página.
- Páginas e abas nascem de `src/nav.tsx`, que alimenta a barra lateral, as abas do celular e a busca (Ctrl K).
- Movimento usa `src/motion.tsx` e respeita `calm()`. Nada de 3D ao vivo no navegador: imagem de planta é render pronto (`public/imagens`, cenas em `tools/imagens`); dado é sempre desenho nítido, com número e link.
- Ação em lote usa `src/bulk.tsx`: um pedido por item nos endpoints que já existem, nunca um endpoint de lote que repita regra. Rascunho usa `useDraft`, nunca com dado pessoal ou restrito.
- Leitura com `useApi`, escrita com `useSave`, filtro no endereço com `useAddress` (nunca `useSearchParams` para gravar).
