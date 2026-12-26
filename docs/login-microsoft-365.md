# Login com Microsoft 365

**Situação:** a base está pronta e testada; o login em si não está ligado. Hoje todos entram com e-mail e senha. Este roteiro diz o que falta e quais regras não podem ser afrouxadas.

## O que já existe

- Tabela `user_identity`: liga um usuário a uma conta externa pelo par diretório (`tid`) + pessoa (`oid`).
- `IdentityService`: `open` abre sessão para uma conta já ligada; `link` liga a conta de quem está na sessão; `unlink` desfaz e encerra as sessões abertas por ela.
- `InvitationService.accept(token, External)`: aceita convite sem criar senha, para quem ainda não tem uma.
- `user_session.method`: registra por qual caminho a sessão foi aberta. `LOGIN_LINKED` e `LOGIN_UNLINKED` já vão para a auditoria.

A sessão, as permissões e o isolamento entre empresas são os mesmos do login por senha.

## O que a empresa providencia

No Microsoft Entra, um **registro de aplicativo** de locatário único, com:

- URI de redirecionamento (tipo Web): `https://<endereço da plataforma>/api/login/microsoft/retorno`;
- uma credencial do aplicativo, de preferência certificado; se for segredo, anotar o vencimento;
- só as permissões `openid` e `profile`. Não é preciso ler e-mail, arquivos nem diretório.

Segundo fator, bloqueio por local e senha passam a ser regra do Entra (Acesso Condicional).

## O que falta programar

1. Dependência `spring-boot-starter-oauth2-client` ou equivalente da versão em uso, e as variáveis `NEXUS_MICROSOFT_TENANT_ID`, `NEXUS_MICROSOFT_CLIENT_ID` e `NEXUS_MICROSOFT_CLIENT_SECRET`. Sem elas, o botão não aparece.
2. `GET /api/login/microsoft`: inicia o fluxo *authorization code* com PKCE, `state` e `nonce`. A aplicação não guarda sessão HTTP, então esses valores vão em um cookie próprio, cifrado, `HttpOnly`, `Secure`, `SameSite=Lax` e válido por poucos minutos.
3. `GET /api/login/microsoft/retorno`: confere o `state`, troca o código, valida o token e chama `open`, `link` ou `accept`, conforme a intenção gravada no cookie. Apaga o cookie e redireciona para um caminho fixo da plataforma, nunca para um endereço recebido na requisição.
4. Telas: "Entrar com Microsoft" no login e no convite; "Ligar conta Microsoft" e "Desligar" em Minha conta.
5. Os dois endereços ficam públicos em `SecurityConfig` e com o mesmo limite de tentativas do login por senha.

## Regras de segurança

- Validar assinatura, emissor, destinatário (`aud`), validade e `nonce` antes de montar um `External`. O `tid` tem de ser o do diretório configurado.
- **Nunca reconhecer alguém pelo e-mail.** Ele pode ser alterado no diretório, e isso daria acesso à conta de outra pessoa. A ligação só é feita por quem já entrou com a senha ou tem o convite em mãos.
- Conta não ligada recebe uma mensagem única, sem dizer se o e-mail existe.
- Para ligar uma conta, a intenção no cookie precisa estar presa à sessão que a iniciou.
- Token da Microsoft não é guardado nem vai para log. A credencial fica só no `.env`.
- O administrador geral continua entrando só com senha: é a porta de emergência se o Entra parar.
- Quando a Microsoft virar a entrada oficial da empresa, a senha precisa poder ser desligada para quem não é administrador geral. Enquanto as duas valerem, a senha contorna o segundo fator e o bloqueio feitos no Entra.
- Desativar alguém no Entra impede novos logins, mas não encerra sessões abertas aqui. Quem sai da empresa deve ser desativado também na plataforma, ou a duração da sessão aberta pela Microsoft deve ser reduzida.

## Testes que precisam existir

Token com emissor, destinatário, `nonce` ou assinatura errados; `state` trocado ou repetido; outro diretório; conta não ligada com e-mail igual ao de um usuário; usuário desativado; administrador geral; ligar uma conta que já é de outra pessoa. Usuário desativado e conta de outra pessoa já são cobertos na base, em `IdentityTest`; repetir pelo endpoint.
