# NEXUS PEOPLE

Camada que conecta os sistemas de RH que a empresa já usa. Visão, módulos e fases estão no [documento mestre](docs/documento-mestre.md).

**Estado:**

- Fase 1, Fundação: autenticação, empresas isoladas, usuários e perfis, estrutura, fontes de dados, base do Data Hub (origem de cada dado, divergências, fonte oficial) e auditoria.
- Fase 2, Importação: planilhas CSV e XLSX com reconhecimento de colunas, tradução de valores, prévia linha a linha, detecção de duplicidades, mapeamento guardado por fonte e histórico.
- Fase 3, Dashboard e análises: painel com indicadores do quadro, filtros e período, painéis próprios e compartilhados, e relatórios com exportação em CSV, XLSX e PDF (pela impressão). Traz também vencimentos (experiência, férias, exames, retornos) e fechamento do mês, para comparar um com o outro. Absenteísmo e horas extras dependem de dados que as fontes ainda não enviam.
- Fase 4, Central operacional: tarefas com prazo, subtarefas, participantes, comentários e repetição; processos a partir de modelos, com aprovações, campos restritos e prazos em dia útil; pedidos ao RH; carga da equipe; calendário e avisos dentro da plataforma. Anexar documentos fica para a gestão documental.
- Fase 5, Conexões por API: endereço, credencial cifrada, páginas, teste, agendamento, novas tentativas, histórico e aviso de falha. Serve a qualquer API que devolva JSON; o que chega passa pela mesma conferência das planilhas. Sistemas da rede interna precisam estar em `NEXUS_INTERNAL_HOSTS`.
- Fase 6, Automações: quando algo acontece (cadastro, mudança, data do colaborador, tarefa atrasada, processo encerrado, importação, falha de API, dia útil do mês), se atender às condições, cria tarefa, inicia processo ou avisa. Com histórico, sem repetição e com trava para cargas grandes.
- Fase 6, Assistente: perguntas em português sobre quadro, turnover, tarefas, processos e integrações, respondidas com consultas feitas no acesso de quem pergunta. Propõe tarefas, que só existem se a pessoa confirmar. Vem desligado.
- Fase 7, Expansão: só o que não depende de decisão comercial, como backup e instalação na tela inicial do celular (pelo navegador, com conexão). Conectores de fornecedores específicos, planos e cobrança seguem em aberto.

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

Leve as cópias para fora do servidor, em local protegido: elas contêm dados pessoais. CPF e salário continuam cifrados e só abrem com a mesma `NEXUS_DATA_KEY`, que precisa ser guardada em outro lugar.

Para restaurar, **substituindo o banco atual**, com o mesmo `.env`:

```bash
docker compose up -d db && docker compose stop api
docker compose exec -T db dropdb -U postgres --if-exists --force nexus
docker compose exec -T db createdb -U postgres -O nexus_owner nexus
docker compose exec -T db pg_restore -U postgres -d nexus --exit-on-error < /caminho/copias/nexus-AAAAMMDD-HHMMSS.dump
docker compose up -d
```

Ensaie a restauração em outra máquina antes de precisar dela.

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

## Limites conhecidos

- Importação: até 10 MB e 10 mil linhas por arquivo. O formato `.xls` antigo precisa ser salvo como `.xlsx`. O arquivo fica cifrado enquanto é rascunho (até 24 h) e é apagado ao concluir; reprocessar é enviar de novo, o que não duplica ninguém.
- Uma pessoa com dois contratos ao mesmo tempo na mesma fonte ainda não é suportada: a importação aponta o caso em vez de adivinhar.
- Feriados: só os nacionais. Estaduais e municipais ainda não entram no cálculo de dia útil.
- Uma mudança de lotação é registrada a partir do dia em que passa a valer; não há agendamento para o futuro. Na importação, ela vale do dia do envio. O histórico de lotação anterior a esta versão não existe: vale a lotação que estava no cadastro.
- Juntar cadastros repetidos não pode ser desfeito.
- Não há envio de e-mail: quem convida copia o link e o repassa. Pelo mesmo motivo não há "esqueci minha senha".
- Retenção de dados e atendimento a titulares (LGPD) ainda não estão implementados: os prazos dependem do jurídico da empresa.
- Automações olham datas até três dias para trás se o servidor ficar parado.
- A chave de cifra não tem rotação automática; o formato gravado já é versionado para permitir isso.

## Assistente

Opcional. Só aparece com `NEXUS_ANTHROPIC_API_KEY` preenchida no `.env` **e** ligado por quem administra a empresa, em Administração → Empresa.

- **O que sai do servidor**: o texto das perguntas, totais, nomes de departamentos, unidades, cargos e fontes, títulos de tarefas e processos e o nome do responsável de cada tarefa. Nomes, CPF e salários de colaboradores não são enviados, a menos que alguém os escreva em um desses textos.
- **Retenção**: o modelo padrão exige que a Anthropic guarde o conteúdo por 30 dias. Confira isso com quem cuida da LGPD na empresa antes de ligar.
- **Aqui**: a conversa fica cifrada por um dia e depois é apagada. A auditoria registra quem perguntou e quais consultas foram feitas, nunca o texto.
- **Custo**: cobrado por uso na conta da chave. `NEXUS_ASSISTANT_DAILY_LIMIT` limita as perguntas por empresa em 24 horas; `NEXUS_ASSISTANT_MODEL` troca o modelo.
- Se o modelo recusar uma pergunta por engano, a própria Anthropic tenta outro modelo dela.
