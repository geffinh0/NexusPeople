# NEXUS PEOPLE

Camada que conecta os sistemas de RH que a empresa já usa. Visão, módulos e fases estão no [documento mestre](docs/documento-mestre.md).

**Estado:**

- Fase 1, Fundação: autenticação, empresas isoladas, usuários e perfis, estrutura, fontes de dados, base do Data Hub (origem de cada dado, divergências, fonte oficial) e auditoria.
- Fase 2, Importação: planilhas CSV e XLSX com reconhecimento de colunas, tradução de valores, prévia linha a linha, detecção de duplicidades, mapeamento guardado por fonte e histórico.
- Fase 3, Dashboard e análises: painel com indicadores do quadro, filtros e período, painéis próprios e compartilhados, e relatórios com exportação em CSV, XLSX e PDF (pela impressão). Traz também vencimentos (experiência, férias, exames, retornos) e fechamento do mês, com os salários que valiam em cada competência. Absenteísmo e horas extras dependem de dados que as fontes ainda não enviam.
- Fase 4, Central operacional: tarefas com prazo, subtarefas, participantes, comentários e repetição; processos a partir de modelos, com aprovações, campos restritos e prazos em dia útil; pedidos ao RH, com conversa e desistência; carga da equipe; calendário e avisos dentro da plataforma.
- Fase 5, Conexões por API: endereço, credencial cifrada, páginas, teste, agendamento, novas tentativas, histórico e aviso de falha. Serve a qualquer API que devolva JSON; o que chega passa pela mesma conferência das planilhas. Sistemas da rede interna precisam estar em `NEXUS_INTERNAL_HOSTS`.
- Fase 6, Automações: quando algo acontece (cadastro, mudança, data do colaborador, tarefa atrasada, processo encerrado, importação, falha de API, dia útil do mês), se atender às condições, cria tarefa, inicia processo ou avisa. Com histórico, sem repetição e com trava para cargas grandes.
- Fase 6, Assistente: perguntas em português sobre quadro, turnover, tarefas, processos e integrações, respondidas com consultas feitas no acesso de quem pergunta. Propõe tarefas, que só existem se a pessoa confirmar. Vem desligado.
- Fase 7, Expansão: só o que não depende de decisão comercial, como backup e instalação na tela inicial do celular (pelo navegador, com conexão). Conectores de fornecedores específicos, planos e cobrança seguem em aberto.
- Documentos: arquivos cifrados, com versões, validade e categorias restritas ou obrigatórias, em pessoas, processos e candidatos.
- Férias por período aquisitivo, afastamentos, histórico de salário e benefícios e mudanças marcadas para uma data futura.
- Vagas e candidatos: etapas, currículo, mensagens por e-mail com textos prontos e contratação que cria o cadastro e inicia a admissão. O gestor incluído em uma vaga vê os candidatos dela, sem os contatos, e dá o parecer.
- Regras da empresa: prazos calculados pela admissão, feriados locais, quem pede não aprova e prazos de guarda.
- Privacidade (LGPD): pedidos de titulares, exportação dos dados de uma pessoa e anonimização depois do prazo.
- E-mail: convites, nova senha e avisos, quando há um servidor SMTP configurado.

A [Fase 0](docs/fase-0-levantamento.md) precisa ser preenchida com quem opera o RH.

## Rodar com Docker

```bash
cp .env.example .env   # preencha os valores
docker compose up --build
```

Abra http://localhost:8000, entre com o administrador geral definido no `.env`, crie uma empresa e use o link de convite para entrar nela. Em produção, coloque no mesmo servidor um proxy com HTTPS na frente da porta 8000, enviando `X-Forwarded-For` e `X-Forwarded-Proto`. Sem isso, a auditoria registra o mesmo IP para todos e o limite de tentativas de login passa a ser compartilhado.

## Backup

```bash
sh infra/backup.sh /caminho/copias 30   # guarda 30 dias; agende no cron
```

As cópias incluem os documentos anexados, então crescem com eles. Leve-as para fora do servidor, em local protegido: elas contêm dados pessoais. Documentos, CPF e salário continuam cifrados e só abrem com a mesma `NEXUS_DATA_KEY`, que precisa ser guardada em outro lugar.

Para restaurar, **substituindo o banco atual**, com o mesmo `.env`:

```bash
docker compose up -d db && docker compose stop api
docker compose exec -T db dropdb -U postgres --if-exists --force nexus
docker compose exec -T db createdb -U postgres -O nexus_owner nexus
docker compose exec -T db pg_restore -U postgres -d nexus --exit-on-error < /caminho/copias/nexus-AAAAMMDD-HHMMSS.dump
docker compose up -d
```

Ensaie a restauração em outra máquina antes de precisar dela.

## E-mail

Opcional. Sem `NEXUS_SMTP_HOST`, nada é enviado e quem convida repassa o link. Com ele, preencha também `NEXUS_PUBLIC_URL`, o endereço que as pessoas usam para abrir a plataforma. Cada pessoa escolhe em Minha conta se recebe um resumo por dia (padrão), cada aviso ou nada. As mensagens não trazem nome nem dado de colaborador.

## Documentos

Ficam cifrados no banco. `NEXUS_DOCUMENTS_QUOTA_MB` limita o espaço por empresa. Todo download vai para a auditoria.

## Desenvolver

Requisitos: Java 21, Maven, Node 22 e PostgreSQL 16.

```bash
# uma vez: papéis e bancos
sudo -u postgres env NEXUS_DB_OWNER_PASSWORD=dev-owner NEXUS_DB_APP_PASSWORD=dev-app sh < infra/init-db.sh
sudo -u postgres createdb -O nexus_owner nexus_test
```

```bash
cd backend
export NEXUS_DB_OWNER_PASSWORD=dev-owner NEXUS_DB_APP_PASSWORD=dev-app NEXUS_DATA_KEY=$(openssl rand -base64 32)
export NEXUS_BOOTSTRAP_EMAIL=voce@exemplo.com NEXUS_BOOTSTRAP_PASSWORD=troque-esta-senha
mvn test              # apaga e recria o banco nexus_test
mvn spring-boot:run
```

Guarde o valor de `NEXUS_DATA_KEY`: com outra chave, os dados sensíveis já gravados não abrem.

```bash
cd frontend && npm install && npm run dev   # http://localhost:5173
```

## Aparência

Tema escuro ou claro e menos movimento ficam no rodapé do menu, por navegador. Regras e créditos em [identidade visual](docs/identidade-visual.md).

## Limites conhecidos

- Importação: até 10 MB e 10 mil linhas por arquivo. O formato `.xls` antigo precisa ser salvo como `.xlsx`. O arquivo fica cifrado enquanto é rascunho (até 24 h) e é apagado ao concluir; reprocessar é enviar de novo, o que não duplica ninguém.
- Uma pessoa com dois contratos ao mesmo tempo na mesma fonte ainda não é suportada: a importação aponta o caso em vez de adivinhar.
- Feriados estaduais e municipais são cadastrados à mão, em Administração → Estrutura. Prazos já calculados não mudam quando um feriado é incluído; os contados da admissão ou do desligamento acompanham a mudança dessas datas.
- Prazos calculados são um ponto de partida e não consideram convenção coletiva. O de férias segue os períodos aquisitivos e as férias registradas; para quem tem mais de três anos de casa, marque no cadastro até qual período já foi quitado. Os afastamentos mudam a conta das férias, não a da experiência.
- Faltas não são lidas do ponto: os dias de direito de um período (30, 24, 18 ou 12) são ajustados à mão. Os motivos de afastamento ficam cifrados e só aparecem para quem vê dados sensíveis.
- Lotação, salário, benefícios, jornada e gestor aceitam data futura, uma pessoa por vez ou em lote; a mudança entra sozinha no dia, com o acesso de quem marcou, e avisa se não puder. Na importação, tudo vale do dia do envio. O histórico de lotação anterior a esta versão não existe: vale a lotação que estava no cadastro.
- Juntar cadastros repetidos não pode ser desfeito.
- Nova senha é por link de uso único: por e-mail, quando há servidor, ou gerado por quem administra. Não há segundo fator nem login corporativo. A base para o Microsoft 365 está pronta: veja o [roteiro](docs/login-microsoft-365.md).
- Documentos: PDF, JPG, PNG, DOCX e XLSX de até 10 MB, sem antivírus. O conteúdo não é pesquisável.
- Nada é apagado sozinho: ao fim do prazo de guarda, alguém pede em Privacidade e outra pessoa confirma (a exigência pode ser desligada em Administração → Empresa). Os prazos iniciais (5 anos para desligados, 12 meses para candidatos) precisam do aval do jurídico.
- Anonimizar também retira de tarefas, conversas e outros textos o nome completo, o CPF e os contatos. Apelidos, nomes incompletos e nomes iguais ao de outra pessoa do cadastro ficam.
- Uma pessoa anonimizada volta como cadastro novo se uma fonte continuar a enviá-la, e segue nas cópias de segurança antigas até elas vencerem.
- Ações em lote são feitas pelo navegador, uma pessoa por vez: a página precisa ficar aberta até o fim, e o que não puder ser feito é listado com o motivo. Vão até 500 pessoas por vez e 50 documentos.
- Folha de um mês mais antigo que o último já enviado pela mesma fonte só alimenta o histórico de salários. Quem uma fonte já desligou não volta a ativo por um arquivo sem admissão nova: alguém confirma.
- A lista de presença usa a jornada do cadastro, férias e afastamentos. A escala de folgas de cada pessoa não é conhecida.
- Rascunhos de tarefas, mensagens e pedidos ficam só no navegador, por até sete dias, e somem ao sair da conta. Campos restritos e o cadastro de colaborador não são guardados, para não deixar dado pessoal no computador.
- Automações olham datas até três dias para trás se o servidor ficar parado.
- A chave de cifra não tem rotação automática; o formato gravado já é versionado para permitir isso.

## Assistente

Opcional. Só aparece com `NEXUS_ANTHROPIC_API_KEY` preenchida no `.env` **e** ligado por quem administra a empresa, em Administração → Empresa.

- **O que sai do servidor**: o texto das perguntas, totais, nomes de departamentos, unidades, cargos e fontes, títulos de tarefas e processos e o nome do responsável de cada tarefa. Nomes, CPF e salários de colaboradores não são enviados, a menos que alguém os escreva em um desses textos.
- **Retenção**: o modelo padrão exige que a Anthropic guarde o conteúdo por 30 dias. Confira isso com quem cuida da LGPD na empresa antes de ligar.
- **Aqui**: a conversa fica cifrada por um dia e depois é apagada. A auditoria registra quem perguntou e quais consultas foram feitas, nunca o texto.
- **Custo**: cobrado por uso na conta da chave. `NEXUS_ASSISTANT_DAILY_LIMIT` limita as perguntas por empresa em 24 horas; `NEXUS_ASSISTANT_MODEL` troca o modelo.
- Se o modelo recusar uma pergunta por engano, a própria Anthropic tenta outro modelo dela.
