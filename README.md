# NEXUS PEOPLE

Camada que conecta os sistemas de RH que a empresa já usa. Visão, módulos e fases estão no [documento mestre](docs/documento-mestre.md).

**Estado: Fase 1 (Fundação).** Autenticação, empresas isoladas, usuários e perfis, estrutura organizacional, fontes de dados, base do Data Hub (origem de cada dado, divergências, fonte oficial) e auditoria. Importação de planilhas é a Fase 2. A [Fase 0](docs/fase-0-levantamento.md) precisa ser preenchida com quem opera o RH.

## Rodar com Docker

```bash
cp .env.example .env   # preencha os valores
docker compose up --build
```

Abra http://localhost:8000, entre com o administrador geral definido no `.env`, crie uma empresa e use o link de convite para entrar nela. Em produção, coloque no mesmo servidor um proxy com HTTPS na frente da porta 8000, enviando `X-Forwarded-For` e `X-Forwarded-Proto`. Sem isso, a auditoria registra o mesmo IP para todos e o limite de tentativas de login passa a ser compartilhado.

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

- Não há envio de e-mail: quem convida copia o link e o repassa. Pelo mesmo motivo não há "esqueci minha senha".
- Backup, retenção de dados e atendimento a titulares (LGPD) ainda não estão implementados.
- A chave de cifra não tem rotação automática; o formato gravado já é versionado para permitir isso.
