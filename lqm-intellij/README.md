# lqm-intellij — plugin do LiquiManager para IntelliJ

As políticas do LiquiManager **no editor**, enquanto o changelog é escrito. Os checks rodam dentro do IDE com a mesma
biblioteca que a esteira usa no `lqm checks run` (`lqm-policy-engine`): o que aparece sublinhado aqui é o que o merge
request vai apontar, antes de existir um merge request.

Sem servidor, funciona sozinho, sem banco, sem rede e **sem token**. Com o projeto ligado a um LiquiManager e o login pelo
SSO, passa a usar o pacote de políticas do projeto e a mostrar **em que ambiente cada changeset já rodou**.

## O que faz

- Reconhece changelogs do Liquibase em **XML, YAML, JSON e SQL formatado** pelo conteúdo, não só pela extensão
  (`pom.xml` e `application.yml` ficam de fora).
- Avalia o arquivo **como está no editor**, inclusive o que ainda não foi salvo. Os `include`s são lidos do disco, a
  partir das pastas de código e de recursos do módulo, como o Liquibase faria pelo classpath.
- Gera o SQL de cada changeset para um banco **offline** do dialeto escolhido (o mesmo caminho do dry-run da API) e
  passa tudo pelo motor de políticas.
- Mostra cada finding **no changeset que o causou** e na aba *Problems*, com a gravidade da esteira:

  | No editor | Quando |
  |-----------|--------|
  | Erro | A gravidade alcança o limite de bloqueio do pacote: a esteira barra o deploy |
  | Aviso | MAJOR ou acima, abaixo do limite: a esteira avisa |
  | Aviso fraco | MINOR e INFO, e o que uma exceção vigente isenta |

  O IntelliJ esconde avisos cobertos por um erro na mesma linha; por isso o tooltip do erro lista também os outros
  findings daquele changeset.
- Se o Liquibase não consegue ler o arquivo (por exemplo, um XML sem `xsi:schemaLocation`), o editor diz por quê: a
  esteira falharia do mesmo jeito.

## Ligado ao LiquiManager

Um arquivo `.lqm/project.json` na raiz do repositório liga o projeto a um servidor. Ele entra no Git: todo desenvolvedor do
projeto fica ligado do mesmo jeito. Tem endereços e nomes, nunca credencial (*Tools → LiquiManager → Ligar este projeto…*
cria um para preencher).

```json
{
  "server": "https://lqm.empresa.com",
  "project": "clientes",
  "sso": "https://sso.empresa.com/realms/liquimanager",
  "web": "https://lqm.empresa.com"
}
```

`project` é o slug com que a esteira reporta (`LQM_PROJECT`). `web` só é preciso quando a interface não está no mesmo
endereço da API; `clientId` (padrão `lqm-intellij`) e `workspace` (padrão, o workspace padrão) são opcionais.

**Login.** *Tools → LiquiManager → Entrar*, ou o link no aviso que aparece acima do changelog. O plugin abre o navegador
no SSO da empresa (Authorization Code + PKCE, como app nativo: RFC 8252) e recebe a resposta numa porta que abre em
`127.0.0.1` só durante o login. Nenhuma senha é digitada no IDE e não há token para copiar. O refresh token fica no
*Password Safe* do IDE (o cofre do sistema operacional); o access token, só em memória. *Sair* apaga o refresh token e
encerra a sessão no SSO. No Keycloak, o client é público, com PKCE S256 e redirect `http://127.0.0.1/*`
([deploy/keycloak](../deploy/keycloak/README.md)).

Conectado, o editor:

- avalia com o **pacote do projeto** no ambiente escolhido (o mesmo de `/policies/effective`, guardado por 2 minutos; com o
  servidor fora do ar, segue com o último que recebeu);
- põe na margem de cada changeset onde ele está: ✓ em produção, ✓ vazado em parte dos ambientes, ✗ se falhou em algum,
  e ⓘ se ainda não rodou em nenhum. O tooltip diz ambiente por ambiente quando rodou, em qual conexão, e o resumo
  (`DEV ✓ · HML ✓ · PRD —`);
- mostra **erro** num changeset que já rodou em algum ambiente e cujo texto no editor não é mais o que rodou: o checksum
  mudou, e o próximo `update` naquele ambiente falha na validação. O plugin calcula o checksum com o próprio Liquibase,
  do texto como está no editor, e o servidor compara com o que a execução registrou.

O servidor só responde o que as permissões do desenvolvedor deixam ver: os endpoints são `GET /projects/{id}/ide/policies`
e `POST /projects/{id}/ide/changesets`, na cadeia de usuário (RBAC `assignment:view`, com escopo de projeto).

## Qual pacote de políticas

1. Conectado ao LiquiManager: o do projeto, no ambiente das configurações.
2. Senão, `.lqm/policies.json` na raiz do projeto, se existir: a resposta de `GET /policies/effective` salva como veio.
3. Senão, o **pacote `default`** que o servidor cria no seed (`seed/003-checks.sql` e `seed/006-phase2-checks.sql`),
   embarcado no plugin. O limite segue o servidor: BLOCKER fora de produção, CRITICAL em produção.
   `DefaultPoliciesTest` lê o seed do `lqm-api` e falha se os dois divergirem.

## Banco local

Para experimentar um changeset antes do merge request, como a esteira vai rodá-lo: *Tools → LiquiManager*, o menu de
contexto do editor ou a aba **Banco local** da janela LiquiManager.

| Ação | O quê |
|------|-------|
| Ver o que falta aplicar | `status`: os changesets que ainda não rodaram no seu banco |
| Ver o SQL que seria aplicado | `update-sql`: abre o SQL num editor, sem tocar no banco |
| Aplicar no banco local | `update`, depois de confirmar |
| Desfazer o último changeset | `rollback-count 1`, depois de confirmar |

O Liquibase roda dentro do IDE (a mesma versão, 5.0.4), com os drivers de **PostgreSQL** e **SQL Server** embarcados. O
plugin **recusa** qualquer banco que não esteja neste computador (o host da URL tem de ser `localhost` ou `127.x`) e,
conectado, qualquer um que o LiquiManager conheça como conexão de um ambiente. DEV, HML e PRD recebem mudanças pela
esteira, nunca pelo IDE. A URL, o usuário, o changelog e os contextos ficam no workspace do projeto (fora do Git); a
senha, no Password Safe. Sem changelog configurado, o plugin procura `db/changelog/db.changelog-master.*` nas pastas de
código e recursos.

## Janela LiquiManager

Na barra de baixo do IDE:

- **Changesets**: os do projeto, com o status em cada ambiente; duplo clique abre o arquivo no changeset.
- **Operações**: as últimas do projeto (comando, ambiente, status, quem); duplo clique abre a operação na interface web.
- **Pendências**: o que espera a sua decisão (promoções, rollbacks, exceções).
- **Banco local**: as ações acima e o console delas.

## Configuração

*Settings → Tools → LiquiManager*:

- **Dialeto**: `mssql` (padrão), `postgresql`, `oracle` ou `mysql`. Decide o SQL gerado para os checks que leem SQL.
- **Ambiente**: o código informado aos checks e o pacote pedido ao servidor. O padrão é `DEV`.
- **Produção**: liga as regras mais rígidas e o limite CRITICAL do pacote padrão.
- **Servidor**: o estado da ligação e do login, com *Entrar*, *Sair* e *Ligar este projeto…*.
- **Banco local**: URL JDBC, usuário, senha, changelog e contextos.

Dialeto, ambiente e produção ficam em `.idea/liquimanager.xml` (o time pode versionar); o banco local, no workspace.
Para desligar a avaliação: *Settings → Editor → Inspections → LiquiManager → Políticas do LiquiManager*. A mesma inspeção
roda no projeto inteiro por *Code → Inspect Code*.

Compatível com IntelliJ IDEA 2024.2 ou mais novo (Community e Ultimate). O suporte a YAML depende do plugin YAML
(embarcado no IDE), o a JSON do módulo JSON (2024.3+), e o a SQL no Ultimate depende do plugin Database. Na Community,
um `.sql` aberto como texto também é avaliado.

**Instale o zip, não o jar.** O `.jar` de `build/libs` não traz o Liquibase, o Jackson, o motor nem os drivers; instalado
sozinho, o plugin avisa no editor e nas configurações que a instalação está incompleta.

## Construir e testar

O plugin é um projeto **Gradle** (o IntelliJ Platform Gradle Plugin só existe para Gradle), fora do reator Maven. Ele
consome o motor e o cliente do repositório Maven local, então instale-os antes:

```bash
# na raiz do repositório
mvn -pl lqm-core-client -am install -DskipTests

cd lqm-intellij
./gradlew test          # testes unitários, testes num IntelliJ headless e a comparação com o seed
./gradlew buildPlugin   # gera build/distributions/lqm-intellij-<versão>.zip
./gradlew runIde        # abre um IntelliJ de teste com o plugin instalado
```

`LiveSsoTest` (login no Keycloak local, refresh e chamada à API com o token do desenvolvedor) e o teste de banco real de
`LocalDatabaseTest` (PostgreSQL em `localhost:5432`, o do `deploy/docker-compose.yml`) rodam quando esses serviços
estão no ar e são pulados quando não estão.

O Gradle roda em qualquer JDK 17 ou mais novo (testado no 21 e no 27). O código é compilado e testado num **JDK 21**, a
JVM do IDE; sem um na máquina, o Gradle baixa um Temurin 21 sozinho (em `~/.gradle/jdks`). Na primeira execução ele
baixa também o IntelliJ IDEA Community 2024.2.6 (cerca de 700 MB) para compilar e testar contra ele. Para usar um IDE já instalado: `-PplatformLocalPath="C:/Program Files/JetBrains/..."`.

Para instalar sem marketplace: *Settings → Plugins → ⚙ → Install Plugin from Disk…* e escolha o zip. Para distribuir
na empresa, publique o zip num repositório de plugins privado (um `updatePlugins.xml` servido por HTTP) e cadastre a URL
em *Settings → Plugins → ⚙ → Manage Plugin Repositories*.

## Como está organizado

| Pacote | O quê |
|--------|-------|
| `intellij.core` | Java puro, sem API do IntelliJ, testado como biblioteca: detecção do formato (`ChangelogFormat`), leitura do buffer do editor no lugar do arquivo (`OverlayResourceAccessor`), avaliação (`ChangelogEvaluator`), posição do changeset no texto (`ChangesetLocator`), escolha do pacote (`PolicySource`), a ligação (`ProjectLink`), o login OIDC (`OidcLogin`), a API (`LqmApi`), o texto dos estados (`StateText`) e o banco local (`LocalDatabase`) |
| `intellij` | A ligação com o IntelliJ: o `ExternalAnnotator` (coleta sob read action, avalia em background, aplica as anotações), a inspeção que serve de interruptor, a sessão (`LqmAuth`, Password Safe), o servidor do projeto (`LqmRemote`), o aviso no editor, a janela, as ações e as configurações |

## O que ficou de fora

- Quick fixes (por exemplo, gerar o bloco `<rollback>`): um rollback vazio satisfaria o check sem desfazer nada, e gerar
  um rollback correto pede cuidado por tipo de mudança.
- Banco local em Oracle e MySQL: os drivers não estão embarcados (o Oracle sozinho tem mais de 7 MB).
- Decidir pendências pelo IDE: aprovar uma promoção ou um rollback continua na interface web, onde ficam a segregação
  de funções e a trilha de auditoria.
