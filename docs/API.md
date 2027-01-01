# API Reference

Base URL: `http://localhost:8080`

Navegadores usam cookies HttpOnly `enois_session` e `enois_refresh`. Escritas com cookie exigem
`X-CSRF-Protection: 1`. Clientes não navegador usam `X-Session-Token`; não há bearer novo.

## Autenticação

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| POST | `/api/auth/signup` | Cadastro de novo usuário | Não |
| POST | `/api/auth/login` | Login com email + senha | Não |
| POST | `/api/auth/logout` | Revogar sessão atual | Sim |
| GET | `/api/auth/me` | Retorna usuário autenticado (inclui `onboardingCompleted`) | Sim |
| GET | `/api/auth/oauth/{provider}/start` | Iniciar fluxo OAuth | Não |
| GET | `/api/auth/oauth/{provider}/callback` | Callback OAuth | Não |
| POST | `/api/auth/oauth/{provider}/token` | Troca de token OAuth | Não |
| POST | `/api/auth/refresh` | Renovar sessão | Não |
| POST | `/api/auth/password/forgot` | Solicitar reset de senha | Não |
| POST | `/api/auth/password/reset` | Confirmar reset de senha | Não |

### POST /api/auth/signup

```json
{
  "name": "João Silva",
  "email": "joao@email.com",
  "password": "senha123"
}
```

### POST /api/auth/login

```json
{
  "email": "joao@email.com",
  "password": "senha123"
}
```

Resposta de login concluído (o cadastro inicia confirmação por e-mail, sem sessão):
```json
{
  "expiresAt": "2026-11-14T13:00:00Z",
  "refreshExpiresAt": "2026-12-14T12:00:00Z",
  "accessScope": "FULL",
  "user": {
    "id": "user_xxx",
    "username": "joao-silva",
    "name": "João Silva",
    "email": "joao@email.com"
  }
}
```

### POST /api/auth/refresh

No navegador, o refresh vem do cookie HttpOnly, sem corpo. Sessões `SANCTIONS_ONLY` não têm refresh.
Tokens de sessão não aparecem no JSON.

### Sanções e autenticação limitada

`GET /api/me/sanctions` preserva sanções/recursos, inclusive `reason` e `dueAt` nullable da QA,
e acrescenta `serverNow`, `deadline`, `evidence` e `canAppeal`. `dueAt` é prazo de recurso somente
na suspensão ativa; `deadline.kind/at` é a representação autoritativa para a apresentação nova.
`POST /api/me/sanctions/appeals` abre recurso do próprio titular.
Suspensos autenticam com todos os fatores e recebem somente `accessScope: "SANCTIONS_ONLY"`, não
uma sessão normal. `GET /api/auth/me` recusa esse escopo com `403 ACCOUNT_SUSPENDED`.
O contrato completo de campos, prazos, erros, OAuth e `GET /api/auth/2fa/challenge` está em
[`SANCOES.md`](SANCOES.md).

---

## Perfil

### Presença

| Método | Rota | Resultado | Autenticação |
|---|---|---|---|
| GET | `/api/me/presence` | Escolha da própria conta | Sim |
| PUT | `/api/me/presence` | Salva `{"status":"AVAILABLE|AWAY|DO_NOT_DISTURB|INVISIBLE"}` | Sim |
| POST | `/api/me/presence/heartbeat` | Atualiza atividade; resposta 204 | Sim |
| GET | `/api/users/{username}/presence` | Estado público | Não |

As leituras retornam `{"status":"..."}`. Após dois minutos sem atividade, o estado público
é `OFFLINE`; `INVISIBLE` também aparece como `OFFLINE`. `DO_NOT_DISTURB` impede o push das
categorias configuráveis (segurança, moderação, sanção e recurso continuam), mas mantém a
notificação no aplicativo. O status de texto/ícone de `PUT /api/me/status`
é independente.

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/me` | Perfil completo do usuário logado | Sim |
| GET | `/api/users/{username}` | Perfil público por username | Sim |
| GET | `/api/users/by-id/{userId}` | Perfil por ID | Sim |
| GET | `/api/users/{username}/connections` | Conexões aceitas do perfil (`limit` até 100, mais recentes primeiro) | Opcional |
| GET | `/api/users/{username}/followers` | Quem enviou conexão aceita ao perfil (mesmo formato) | Opcional |
| GET | `/api/users/{username}/experiences` | Experiências do perfil público | Não |
| GET | `/api/users/search` | Buscar usuários | Sim |
| GET | `/api/ranking` | Ranking por reputação | Sim |
| PATCH | `/api/me/profile` | Atualizar perfil | Sim |
| GET | `/api/me/experiences` | Listar experiências | Sim |
| POST | `/api/me/experiences` | Adicionar experiência | Sim |
| PUT | `/api/me/experiences/{id}` | Atualizar experiência | Sim |
| DELETE | `/api/me/experiences/{id}` | Remover experiência | Sim |
| GET | `/api/me/education` | Listar formações | Sim |
| POST | `/api/me/education` | Adicionar formação | Sim |
| PUT | `/api/me/education/{id}` | Atualizar formação | Sim |
| DELETE | `/api/me/education/{id}` | Remover formação | Sim |
| GET | `/api/me/certifications` | Listar certificações | Sim |
| POST | `/api/me/certifications` | Adicionar certificação | Sim |
| PUT | `/api/me/certifications/{id}` | Atualizar certificação | Sim |
| DELETE | `/api/me/certifications/{id}` | Remover certificação | Sim |
| POST | `/api/recommendations/{targetId}` | Recomendar usuário | Sim |
| DELETE | `/api/recommendations/{targetId}` | Remover recomendação | Sim |
| GET | `/api/recommendations/received/{userId}` | Recomendações recebidas | Sim |
| GET | `/api/recommendations/given/{userId}` | Recomendações dadas | Sim |

Conta banida responde 404 no perfil (por username e por id), nas conexões, nos seguidores e nas
experiências; conta banida ou excluída não aparece na lista de conexões de ninguém. As páginas
públicas laterais seguem a mesma regra e respondem 404 para conta banida: `/users/{username}/posts`,
`/projects`, `/seals` (e evidências), `/games/{username}` (página de criador e jogos),
`/community-projects/{username}`, `/services/{username}/{slug}`, `/corporate/{username}` (e
`/posts`) e `/recommendations/received|given/{userId}`; recomendação de ou para conta banida some
da lista das outras pessoas.

Listagens e páginas públicas identificam pessoas pelo @ (`username`), não pelo id interno da conta:
freelas, página de criador, projetos da comunidade, anúncios do marketplace, pedidos de serviço e
itens do catálogo comunitário de cosméticos não trazem mais `userId`/`sellerId`/`requesterId`/
`creatorId`. Com sessão, quem lê também não vê
as contas que bloqueou (ou que o bloquearam); o perfil bloqueado responde 404 nas listas.

### Profile garden

`GET /api/users/{username}`, `GET /api/users/by-id/{userId}` and `GET /api/me` carry the reputation
garden next to `reputation`, computed on read in the same pass as the counts (never stored):

```json
"gardenStyle": "garden-cerrado",
"garden": { "trajectory": 2, "relations": 1, "contribution": 0, "tenure": 3, "health": 2 }
```

- `trajectory`, `relations`, `contribution` and `tenure` are stages 0..3 from the fraction of each
  reputation component's cap (195, 300, 420 and 120): below 10% is 0, below 35% is 1, below 70% is
  2, otherwise 3.
- `health` is 0..2 from the integrity penalty: none is 2, up to 150 points is 1, more is 0. It only
  dims the garden colors.
- Every account gets a garden, verified or not; the numeric `reputation` keeps its rule (0 without
  a verified identity).
- Lists and write responses (search, ranking, status and badge updates, profile edit) carry
  `garden: null`.
- `gardenStyle` is the equipped `GARDEN` item id, `null` for the default garden.

### PATCH /api/me/profile

```json
{
  "name": "João Silva",
  "headline": "Desenvolvedor Java",
  "company": "Social Coisa",
  "location": "São Paulo",
  "bio": "Descrição...",
  "availability": "disponivel",
  "portfolio": "https://...",
  "openToWork": true,
  "skills": ["Java", "Spring"],
  "goals": ["Aprender Kotlin"],
  "externalLinks": ["https://linkedin.com/in/..."],
  "city": "Belo Horizonte",
  "state": "MG",
  "showCity": false
}
```

Cidade e UF (`city`, `state`) são estruturadas e separadas do `location` livre, que continua. Regras:

- Os dois juntos ou nenhum: só um preenchido devolve `400 CITY_STATE_INCOMPLETE`. Os dois ausentes
  mantêm o valor atual; os dois como `""` limpam.
- `state` é a sigla de uma das 27 UFs (maiúscula ou minúscula): fora disso, `400 INVALID_STATE`.
  `city` vem aparada, até 80 caracteres (`400 CITY_TOO_LONG`).
- Privacidade: `showCity` nasce `false`. `GET /api/me` sempre devolve `city`, `state` e `showCity`;
  o perfil público (`/api/users/{username}`, busca, ranking) só devolve `city`/`state` quando
  `showCity` é `true` (senão os campos ficam ausentes do JSON).

---

## Feed

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| POST | `/api/feed/posts` | Publicar post | Sim |
| GET | `/api/feed` | Feed principal | Sim |
| GET | `/api/feed/public` | Índice de posts legíveis sem sessão (para sitemap) | Não |
| GET | `/api/feed/posts/{postId}` | Ler um post (link compartilhado; sessão só acrescenta estado) | Não |
| POST | `/api/feed/seen` | Avança o marcador "Você está em dia" | Sim |
| GET | `/api/users/{username}/posts` | Posts do usuário | Sim |
| GET | `/api/users/{username}/diario` | Diário de atividade do perfil (linha do tempo unificada) | Sim |
| DELETE | `/api/feed/posts/{postId}` | Deletar post | Sim |
| POST | `/api/feed/posts/bulk-delete` | Deletar posts em lote | Sim |
| POST | `/api/feed/posts/{postId}/comments` | Comentar em post | Sim |
| GET | `/api/feed/posts/{postId}/comments` | Listar comentários | Sim |
| DELETE | `/api/feed/posts/{postId}/comments/{commentId}` | Deletar comentário | Sim |
| POST | `/api/feed/posts/{postId}/reactions` | Reagir a post | Sim |
| DELETE | `/api/feed/posts/{postId}/reactions` | Remover reação | Sim |
| GET | `/api/feed/posts/{postId}/reactions` | Listar reações | Sim |
| POST | `/api/feed/posts/{postId}/saves` | Salvar post | Sim |
| DELETE | `/api/feed/posts/{postId}/saves` | Remover post salvo | Sim |
| POST | `/api/feed/posts/{postId}/shares` | Compartilhar post | Sim |
| POST | `/api/feed/posts/{postId}/translations` | Traduzir conteúdo do post (LibreTranslate interno; ver `TRADUCAO.md`) | Não (sessão opcional) |
| GET | `/api/feed/saved` | Posts salvos | Sim |
| POST | `/api/feed/posts/{postId}/comments/{commentId}/reactions` | Reagir a comentário | Sim |
| GET | `/api/feed/posts/{postId}/comments/{commentId}/reactions` | Reações do comentário | Sim |
| POST | `/api/feed/posts/{postId}/accepted-answer` | Aceitar a resposta de uma dúvida | Sim |
| DELETE | `/api/feed/posts/{postId}/accepted-answer` | Desfazer a resposta aceita | Sim |
| GET | `/api/feed/draft` | Ver meu rascunho do compositor | Sim |
| PUT | `/api/feed/draft` | Salvar meu rascunho (substitui) | Sim |
| DELETE | `/api/feed/draft` | Descartar meu rascunho | Sim |

### POST /api/feed/posts

```json
{
  "type": "INSIGHT",
  "content": "Conteúdo da postagem",
  "topic": "TECNOLOGIA",
  "visibility": "PUBLIC",
  "tags": ["java", "spring"],
  "mediaIds": ["media_xxx"]
}
```

Tipos: `INSIGHT`, `ARTICLE`, `QUESTION`, `PROJECT`, `OPPORTUNITY`, `PAGE`, `NEWS`, `TUTORIAL`,
`REVIEW`, `DIVERTIDO`, `MOMENT`, `INSTANTE`, `BLOG`, `BUSINESS`, `POLL`, `COMPLAINT`

Efêmeros: `MOMENT` se apaga sozinho em 24 horas e `INSTANTE` em 1 hora, contados da publicação
efetiva (agendado conta da hora em que o worker o publica). A resposta carrega `expiresAt`; vencido,
o post sai das listagens e responde 404 em consulta direta, e o worker de expiração aplica o
soft-delete do fluxo normal (`MomentExpiryScheduler`, a cada 5 min). Efêmero não é republicável
(`400 NOT_REPOSTABLE`) nem vai para o LinkedIn.

Assunto (`topic`): obrigatório em post avulso, um da taxonomia (`ContentTaxonomy.TOPICS`). Sem ele,
`400 TOPIC_REQUIRED`; fora da lista, `400 INVALID_TOPIC`. Post de comunidade ou canal herda o assunto
dela e não manda `topic` (`400 TOPIC_FROM_COMMUNITY` / `TOPIC_FROM_CHANNEL`). A mesma regra vale no
agendamento (`POST /api/feed/scheduled`). Publicações do sistema (blog, jogos) e posts antigos podem
seguir sem assunto.

#### Duplicação de conteúdo

Publicação e comentário repetidos retornam `409 DUPLICATE_CONTENT` somente quando conta,
texto normalizado e contexto validado coincidem na janela configurada. Destino, conversa e
conteúdo efetivo (mídia, artigo, página ou enquete) distinguem contribuições legítimas; uma
transação desfeita não impede a tentativa corrigida. O contrato e os limites estão em
[`DUPLICACAO-CONTEXTUAL.md`](DUPLICACAO-CONTEXTUAL.md).

#### Enquete (`type: "POLL"`)

`content` é o **título da enquete** (até 400 caracteres) e `pollOptions` traz as alternativas: de
**2 a 6**, cada uma com até 120 caracteres, sem repetição (a comparação ignora maiúsculas). Dois
campos opcionais estendem a enquete (V331):

- `pollMultipleChoice` (boolean): **múltipla escolha** — cada pessoa marca várias alternativas; o
  total continua contando **pessoas**, não marcações.
- `pollEndsAt` (ISO-8601): **prazo de encerramento** — precisa ser futuro e de no máximo **30
  dias**; passado o instante, ninguém vota mais e o resultado congela.

```json
{
  "type": "POLL",
  "content": "Qual linguagem você usa no trabalho?",
  "pollOptions": ["Java", "Kotlin", "Go", "TypeScript"],
  "pollMultipleChoice": true,
  "pollEndsAt": "2026-11-25T12:00:00Z"
}
```

Fora de `POLL` os campos de enquete são ignorados (não viram linha no banco). Prazo no passado
responde 400 `POLL_DEADLINE_IN_PAST`; além do teto de 30 dias, 400 `POLL_DEADLINE_TOO_FAR`. O post
volta com
`poll: { options: [...], counts: [0,...], myVotes: [], totalVotes: 0, multipleChoice: false, endsAt: null }`.
Enquetes criadas antes das extensões (sem linha em `poll_configs`) leem como escolha única e sem
prazo. A enquete **agendada** nasce simples (sem múltipla escolha nem prazo).

### POST /api/feed/posts/{postId}/poll/vote

```json
{ "option": 2 }
```

Na **escolha única**, `option` é a **posição** da alternativa (0..5). Na **múltipla escolha**, o
corpo traz a lista:

```json
{ "options": [0, 2] }
```

O voto pode ser **trocado** enquanto a enquete está aberta: na escolha única o novo voto
substitui o anterior; na múltipla a lista passada vira a seleção inteira (sai o que removeu,
entra o que somou). O total segue contando pessoas. Depois do prazo a enquete responde
**409 `POLL_CLOSED`** e a contagem não muda. Alternativa fora do intervalo (ou corpo inválido
para o tipo da enquete) responde 400 `INVALID_POLL_OPTION`; múltipla sem nenhuma alternativa
responde 400 `POLL_OPTION_REQUIRED`; post que não é enquete responde 400 `NOT_A_POLL`.
Sem sessão: 401. A resposta é o estado atualizado da enquete:

```json
{
  "options": ["Java","Kotlin","Go","TypeScript"],
  "counts": [1,0,1,0],
  "myVotes": [0, 2],
  "totalVotes": 1,
  "multipleChoice": true,
  "endsAt": "2026-11-25T12:00:00Z"
}
```

Todo `PostView` de um post `POLL` traz o campo `poll` (nas leituras de feed e de post único); a
contagem é derivada de `poll_votes`, nunca um contador acumulado.

Todo `PostView` traz também `language` (`pt-BR`, `en`, `es` ou `und`), detectado na leitura a partir do conteúdo; é o que o front usa para oferecer ou não a tradução do post.

### GET / PUT / DELETE /api/feed/draft

O rascunho do compositor (V332): um **por pessoa**, atualizado a cada salvamento — é onde a
pessoa parou de escrever, e não um post: nunca aparece em feed, perfil nem busca. Publicar e
agendar seguem pelos endpoints de sempre (`POST /api/feed/posts`, `POST /api/feed/scheduled`);
o compositor apaga o rascunho quando uma das duas dá certo. Tudo exige sessão; sem ela, 401.

- `GET /api/feed/draft` → `200` com `{"draft": {...}}` ou `{"draft": null}` quando não há
  rascunho (ausência não é erro).
- `PUT /api/feed/draft` → salva (substitui o que havia; o `id` e o `createdAt` se preservam).
- `DELETE /api/feed/draft` → descarta; sem rascunho, continua `200` (idempotente).

Corpo do `PUT` (todos os campos opcionais exceto `type`):

```json
{
  "type": "POLL",
  "content": "pesquisa da semana",
  "pageHtml": null,
  "articleBody": null,
  "topic": "TECNOLOGIA",
  "pollOptions": ["cafe", "cha"],
  "pollMultipleChoice": true,
  "pollEndsAt": "2030-01-01T10:00:00Z",
  "mentionedUserIds": ["usr_xxx"]
}
```

Regras:

- A validação aqui é a **mínima** para valer a pena restaurar: tipo válido e algo escrito
  (`400 TIPO_OBRIGATORIO` / `400 CONTEUDO_OBRIGATORIO`). As regras completas — tamanho,
  antiflood, conta restrita, enquete inteira — valem na publicação, pelo caso de uso de sempre.
  Alternativas de enquete pela metade são aceitas (é um rascunho).
- `pollEndsAt` inválido responde `400 DATA_INVALIDA` (ISO-8601); `type` desconhecido,
  `400 TIPO_INVALIDO`.
- **Mídia anexada não entra no rascunho**: os arquivos só sobem no momento de publicar — o
  rascunho guarda texto e estrutura (`mediaIds` do rascunho não existe), e a mídia é reanexada
  ao retomar.
- As extensões da enquete viajam com o rascunho; no **agendamento** a enquete nasce simples
  (regra atual do agendado, sem múltipla escolha nem prazo).

### GET /api/users/{username}/diario

Diário de atividade do perfil: linha do tempo unificada do que a pessoa publicou (`PUBLICACAO`),
repostou (`REPOST`) e — somente quando quem lê é o próprio dono — comentou (`COMENTARIO`), mesma
regra de privacidade da aba de respostas. Derivado dos dados existentes (nada é gravado para o
diário); leitura pública como as demais abas do perfil, com autor banido respondendo 404
`USER_NOT_FOUND`. Query params: `cursor=<base64>`, `limit=<1-50>` (padrão 20).

```json
{
  "itens": [
    {
      "tipo": "COMENTARIO",
      "quando": "2026-11-15T18:03:00Z",
      "postId": "post_123",
      "trecho": "opinião no post do outro",
      "contexto": { "autorNome": "Ana", "autorUsername": "ana", "trecho": "conteúdo do post original" }
    },
    {
      "tipo": "PUBLICACAO",
      "quando": "2026-11-15T17:00:00Z",
      "postId": "post_456",
      "trecho": "conteúdo da própria publicação",
      "contexto": null
    }
  ],
  "nextCursor": "…"
}
```

`contexto` descreve o post original por trás de comentário e repost e vem `null` em publicações;
repost de post apagado e comentário apagado saem da linha. O cliente agrupa os eventos por dia
para montar a linha do tempo.

### GET /api/feed

Query params: `tab=FOR_YOU|FOLLOWING|ALL|DISCUSSIONS|PROJECTS|RECENT`, `cursor=<base64>`, `limit=<1-50>`

Filtro por tipo (aba `ALL`): `type=QUESTION` (repetível). Com `resolved=true` só vêm as dúvidas com
resposta aceita; com `resolved=false`, só as abertas; sem o parâmetro, todas. Ex.:
`GET /api/feed?tab=ALL&type=QUESTION&resolved=false`.

Todo post traz `acceptedCommentId` (string ou `null`) e `resolved` (boolean, `true` quando há
resposta aceita). Todo comentário de `GET /api/feed/posts/{postId}/comments` traz `accepted`
(boolean).

Resposta:
```json
{
  "data": [
    {
      "id": "post_xxx",
      "type": "INSIGHT",
      "content": "...",
      "author": { "id": "user_xxx", "name": "João", "username": "joao", "avatar": "..." },
      "createdAt": "2025-01-01T00:00:00Z",
      "reactions": 5,
      "comments": 2,
      "saves": 1,
      "shares": 0,
      "userReaction": "LIKE",
      "userSaved": true,
      "tags": ["java"],
      "mediaIds": ["media_b", "media_a"],
      "media": [
        { "id": "media_b", "cdnUrl": "https://api.enois.ia.br/api/storage/uploads/media_b/file.mp4",
          "mimeType": "video/mp4", "width": null, "height": null },
        { "id": "media_a", "cdnUrl": "https://api.enois.ia.br/api/storage/uploads/media_a/file.jpg",
          "mimeType": "image/jpeg", "width": 1200, "height": 800 }
      ]
    }
  ],
  "nextCursor": "base64encodedtimestamp",
  "lastSeenAt": "2025-01-01T00:00:00Z"
}
```

`media`: the attachments of `mediaIds`, in the same order, with what the card needs to draw them at
their final size before the files load. It holds only attachments the reader can still see (a media whose
deletion was requested is left out, so `media` can be shorter than `mediaIds`). `width`/`height` are
pixels as displayed (EXIF orientation applied); `null` for videos, audio, PDFs and images not measured yet.
Every post response carries it (feed pages, single post, profile, community, channel, saved, corporate,
publish/edit/restore responses, and group posts under `/api/groups/{id}/posts`), resolved in one query
per page. `mediaIds` stays for older clients.

`lastSeenAt` (ISO-8601 or `null`): the person's "Você está em dia" marker **as it was before this
visit**. Only `tab=FOR_YOU` ("Para você") carries it, and only on the first page (no `cursor`); cursor
pages and every other tab send `null`, and the front keeps the value it got on the first page. `null` on
the first `FOR_YOU` page means the person never marked anything (do not draw the divider).

`FOR_YOU` pages are date windows: page N holds the `limit` newest visible posts older than the cursor, and
the liked-topics boost only reorders posts inside the page. So no post is skipped or repeated, and a later
page never holds a post newer than an earlier one.

`UNSEEN` excludes the reader's own posts and posts they reacted to or commented on **before** the
page limit. `INTERACTED` likewise selects posts with a reaction or comment before applying the limit;
its history is not capped at three pages. Both keep their existing chronological ISO-8601 cursors.

`TRENDING` orders posts by reaction count, creation time and post ID (all descending). Its opaque
`nextCursor` carries that ranking position and fixes the 24-hour window from the first request.
Pass it back unchanged; a null cursor means the query has no next page. Other tabs keep their existing
cursor format. Malformed or legacy ISO-8601 cursors sent to `TRENDING` return `400 INVALID_CURSOR`;
restart that tab without a cursor after upgrading. Reactions remain live: a post whose count changes
between requests can move in the ranking, so this is not a snapshot of reaction counts.

Front contract (`FOR_YOU` only): show the loaded posts with `createdAt` newer than `lastSeenAt` first,
newest first ("new since your last visit"), then the "Você está em dia" divider, then the remaining posts
in API order. Draw the divider only when there is at least one new post above it and one older post loaded
below it. When the person scrolls past the newest post, call `POST /api/feed/seen` with that post's
`createdAt` (once per visit is enough), only from `FOR_YOU`.

### POST /api/feed/seen

```json
{ "seenUntil": "2025-01-01T12:00:00Z" }
```

Responde `204` sem corpo. O marcador só anda para frente (um valor mais antigo que o atual é ignorado) e
nunca passa do relógio do servidor (valor no futuro vira "agora"). Sem sessão: `401`. Sem `seenUntil`:
`400 INVALID_SEEN_UNTIL`.

### POST /api/feed/posts/{postId}/comments

```json
{
  "content": "Excelente post!",
  "parentCommentId": "comment_yyy" // opcional, para respostas
}
```

### POST /api/feed/posts/{postId}/accepted-answer

Só quem publicou a dúvida (`type=QUESTION`) escolhe a resposta. Pode trocar a resposta quando quiser.

```json
{ "commentId": "comment_yyy" }
```

Resposta `200`:
```json
{ "postId": "post_xxx", "acceptedCommentId": "comment_yyy", "resolved": true }
```

O comentário precisa ser desta dúvida (raiz ou resposta), estar ativo e ser de outra pessoa. Quem
respondeu recebe a notificação `ANSWER_ACCEPTED` e, na primeira resposta aceita da dúvida, a
recompensa de ajuda (ver `docs/COIN_ECONOMY.md`).

Erros: `400 NOT_A_QUESTION`, `400 INVALID_ANSWER_COMMENT`, `400 OWN_ANSWER`,
`403 NOT_QUESTION_AUTHOR`, `404 POST_NOT_FOUND`.

Se o comentário aceito for apagado (pelo autor, pela limpeza de banimento ou pela purga de spam), a
dúvida volta a ficar aberta (`acceptedCommentId: null`, `resolved: false`). A recompensa já paga não
volta.

`DELETE /api/feed/posts/{postId}/accepted-answer` reabre a dúvida (mesmas regras de autoria e tipo) e
responde `{ "postId": "post_xxx", "acceptedCommentId": null, "resolved": false }`.

### POST /api/feed/posts/{postId}/reactions

```json
{
  "type": "LIKE"
}
```

Tipos de reação (o enum central é `ReactionType`, compartilhado por post, comentário, grupo,
desabafo, colagem, confessionário e mensagem): são as **76 expressões do pacote É Nóis**, na ordem
do seletor. As primeiras são as originais — `LIKE`, `LOVE`, `LAUGH`, `ROFL`, `SKULL`, `WOW`, `SAD`,
`SOB`, `CELEBRATE`, `SUPPORT`, `INSIGHTFUL`, `ANGRY`, `DISGUST`, `SKEPTICAL`, `EYES`, `NOTE`, `FIRE`,
`CLAP`, `CLOWN`, `NAILS` — e as **contextuais** (`USEFUL` a dica serviu, `RELATABLE` me identifiquei,
`HYPE` empolgação com lançamento/projeto, `THANKS` pela ajuda que resolveu, `VIBE` a estética do
post, `SALUTE` respeito pelo gesto); depois vêm `COOL`, `SLEEP`, `THINK`, `NERD`, `PARTY`, `COFFEE`,
`SELFIE`, `THERMOMETER`, `PIRATE`, `HERO`, `ZANY`, `SCREAM`, `GRIMACE`, `MELTING`, `CRYING`,
`MINDBLOWN`, `VOMIT`, `FUMING`, `EYEROLL`, `ROBOT`, `WIZARD`, `CHEF`, `SURF`, `MAGIC`, `REBEL`,
`WINK`, `ALIEN`, `RAGE`, `MONEY`, `FEAR`, `WAVE`, `PEACE`, `OK`, `ROCK`, `DISLIKE`, `RAISED`, `GASP`,
`POOP`, `TONGUE`, `KISS`, `DROOL`, `STARSTRUCK`, `VULCAN`, `CROSSED`, `POINT_RIGHT`, `FISTBUMP`,
`MASK`, `COWBOY`, `SMIRK` e `GHOST`. Nenhuma reação existe fora do pacote, e cada tipo tem um ícone
próprio (`ReactionIcons`, sem repetição). O tipo é gravado pelo nome, então acrescentar um tipo
novo não mexe no que já foi gravado; tipo desconhecido continua recusado (400).
Uma reação por pessoa — trocar o tipo substitui, sem somar no total.

### GET /api/feed/public

Sem sessão. Lista **só os posts que abrem sem login** — status `ACTIVE`, visibilidade `PUBLIC`, sem
canal de comunidade, fora de efêmeros, `BLOG` e `BUSINESS` — e omite post de autor banido. Serve
ao sitemap do site; não é uma tela nem um feed de leitura.

Query params: `cursor=<base64>` (par `(createdAt, id)` da última linha entregue), `limit=<1-500>`
(padrão `100`). Cursor inválido responde `400 INVALID_CURSOR` como os outros feeds.

```json
{
  "items": [
    { "id": "post_xxx", "createdAt": "2025-01-01T00:00:00Z", "updatedAt": "2025-01-02T10:00:00Z" }
  ],
  "nextCursor": "<base64 ou null>"
}
```

`updatedAt` é o `editedAt` quando o post foi editado depois de publicado, senão o `createdAt`.

### POST /api/feed/posts/bulk-delete

```json
{
  "postIds": ["post_xxx", "post_yyy"],
  "reason": "Conteúdo duplicado"
}
```

---

## Colagem

O feed fotográfico que vive no Explorar. É um espaço próprio: **nada publicado aqui aparece em
`/api/feed`**. Regras completas em [COLAGEM.md](COLAGEM.md).

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/colagem` | feed próprio (grade), `cursor`/`limit` (≤ 48) | Sim |
| POST | `/api/colagem/posts` | publica exatamente uma fotografia (`mediaId`, `description?`, `mediaSpoiler?`) | Sim + idempotência |
| GET | `/api/colagem/posts/{postId}` | foto única com autor, reações e contagem de comentários | Sim |
| DELETE | `/api/colagem/posts/{postId}` | o autor remove a própria foto | Sim + idempotência |
| GET | `/api/colagem/posts/{postId}/comments` | contribuições crônicas (`after`, `limit`) | Sim |
| POST | `/api/colagem/posts/{postId}/comments` | texto e/ou UMA foto; resposta de foto não pode ter foto | Sim + idempotência |
| DELETE | `/api/colagem/posts/{postId}/comments/{commentId}` | o autor do comentário remove o próprio | Sim + idempotência |
| POST | `/api/colagem/posts/{postId}/reactions` | `{ "reaction": "LIKE" }` — uma por pessoa, trocável | Sim + idempotência |
| DELETE | `/api/colagem/posts/{postId}/reactions` | remove a reação de quem pediu | Sim + idempotência |

Erros: `400 MEDIA_REQUIRED`, `400 NOT_IMAGE`, `400 CONTENT_TOO_LONG` (legenda 500),
`400 COMMENT_TOO_LONG` (800), `400 COMMENT_EMPTY`, `400 PHOTO_REPLY_NOT_ALLOWED`,
`400 INVALID_REACTION`, `403 MEDIA_OWNER_MISMATCH`, `403 NOT_AUTHORIZED`, `404 MEDIA_NOT_FOUND`,
`404 POST_NOT_FOUND`, `404 COMMENT_NOT_FOUND`.

---

## Desabafos

O feed de texto acolhedor que vive no Explorar. Espaço próprio com tabelas próprias (fora de
`posts`): **nada publicado aqui aparece em `/api/feed`, no perfil, no diário ou na busca**. É
só texto — sem mídia, sem enquete, sem página. Sem gamificação: o feed é cronológico, sem
pontos e sem ranking. Reação é **contada, nunca nominada** — não existe endpoint nem campo que
liste quem apoiou; a interface oferece as reações de apoio (LOVE, SUPPORT), mas o backend aceita
qualquer `ReactionType` conhecido. Comentários (acolhidas) são planos: respondem o desabafo
direto, sem comentário de comentário. Os mesmos gates da plataforma (idade, sanção, ritmo de
publicação), bloqueios, denúncias (alvos `DESABAFO_POST`/`DESABAFO_COMMENT`) e idempotência se
aplicam.

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/desabafos` | feed próprio cronológico, `cursor`/`limit` (≤ 48) | Sim |
| POST | `/api/desabafos/posts` | publica o desabafo (`content`, ≤ 3000) | Sim + idempotência |
| GET | `/api/desabafos/posts/{postId}` | desabafo com autor, contagens e `myReaction` | Sim |
| DELETE | `/api/desabafos/posts/{postId}` | o autor remove o próprio desabafo | Sim + idempotência |
| GET | `/api/desabafos/posts/{postId}/comments` | acolhidas crônicas | Sim |
| POST | `/api/desabafos/posts/{postId}/comments` | acolhida em texto (`content`, ≤ 800) | Sim + idempotência |
| DELETE | `/api/desabafos/posts/{postId}/comments/{commentId}` | o autor da acolhida remove a própria | Sim + idempotência |
| POST | `/api/desabafos/posts/{postId}/reactions` | `{ "reaction": "SUPPORT" }` — uma por pessoa, trocável; resposta = contagens | Sim + idempotência |
| DELETE | `/api/desabafos/posts/{postId}/reactions` | remove a reação de quem pediu | Sim + idempotência |

Exemplo de desabafo no feed:

```json
{
  "items": [
    {
      "id": "desabafo_9f2c...",
      "author": { "id": "user_...", "name": "Ana", "username": "ana" },
      "content": "Estou cansado de fingir que está tudo bem hoje",
      "createdAt": "2026-11-16T03:00:00Z",
      "reactions": 3,
      "reactionSummary": { "LOVE": 2, "SUPPORT": 1 },
      "myReaction": "SUPPORT",
      "comments": 4
    }
  ],
  "nextCursor": "MjAyNi0xMS0xNlQwMjo1OTo1OVox..."
}
```

Notificação: comentário gera `DESABAFOS_COMMENTED` para o autor do desabafo (categoria SOCIAL).
Reação não gera notificação — é apoio silencioso, contado.

Erros: `400 CONTENT_REQUIRED`, `400 CONTENT_TOO_LONG` (3000), `400 COMMENT_EMPTY`,
`400 COMMENT_TOO_LONG` (800), `400 INVALID_REACTION`, `403 NOT_AUTHORIZED`,
`404 POST_NOT_FOUND`, `404 COMMENT_NOT_FOUND`.

---

## Murais

Coleções **colaborativas** no Explorar: o mural é só o quadro; quem cola aponta publicações que
**JÁ existem no feed**. Regras completas em [MURAIS.md](MURAIS.md).

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/murais` | murais ativos, `cursor`/`limit` (≤ 48) | Sim |
| POST | `/api/murais` | cria o quadro (`title`, `description?`) | Sim + idempotência |
| GET | `/api/murais/{muralId}` | quadro único com dono e contagem | Sim |
| PATCH | `/api/murais/{muralId}` | dono edita título/descrição | Sim |
| DELETE | `/api/murais/{muralId}` | dono remove o quadro (posts ficam no feed) | Sim + idempotência |
| GET | `/api/murais/{muralId}/contribuicoes` | página crônica com posts enriquecidos | Sim |
| POST | `/api/murais/{muralId}/contribuicoes` | cola post existente (`postId`) → 201 | Sim + idempotência |
| DELETE | `/api/murais/{muralId}/contribuicoes/{postId}` | quem colou ou o dono tira o elo | Sim + idempotência |

Erros: `400 MURAL_TITLE_REQUIRED`, `400 MURAL_TITLE_TOO_LONG`, `400 CONTENT_TOO_LONG`,
`403 NOT_AUTHORIZED`, `404 MURAL_NOT_FOUND`, `404 POST_NOT_FOUND`, `404 CONTRIBUICAO_NOT_FOUND`,
`409 JA_NO_MURAL`.

---

## Coleções pessoais

Pastas **privadas** com os posts que você **JÁ salvou**: só o dono vê e mexe; guardar exige o post
salvo no perfil e visível. Regras completas em [COLECOES.md](COLECOES.md).

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/colecoes` | as SUAS coleções, `cursor`/`limit` (≤ 48) | Sim |
| POST | `/api/colecoes` | cria a pasta (`title`, `description?`) | Sim + idempotência |
| GET | `/api/colecoes/{colecaoId}` | pasta única com contagem (dono; alheia = 404) | Sim |
| PATCH | `/api/colecoes/{colecaoId}` | edita título/descrição | Sim |
| DELETE | `/api/colecoes/{colecaoId}` | apaga a pasta e os elos de verdade | Sim + idempotência |
| GET | `/api/colecoes/{colecaoId}/posts` | página crônica com posts enriquecidos | Sim |
| POST | `/api/colecoes/{colecaoId}/posts` | guarda post salvo (`postId`) → 201 | Sim + idempotência |
| DELETE | `/api/colecoes/{colecaoId}/posts/{postId}` | tira o elo; o post segue salvo | Sim + idempotência |

Erros: `400 COLECAO_TITLE_REQUIRED`, `400 COLECAO_TITLE_TOO_LONG`, `400 CONTENT_TOO_LONG`,
`404 COLECAO_NOT_FOUND`, `404 POST_NOT_FOUND`, `404 POST_NAO_NA_COLECAO`, `409 NAO_SALVO`,
`409 JA_NA_COLECAO`.

---

## Onboarding (primeira entrada)

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/me/onboarding/starter-pack?topics=A,B&skills=x,y` | Sugestões para começar | Sim |
| POST | `/api/me/onboarding/complete` | Aplica as escolhas e conclui | Sim |
| POST | `/api/me/onboarding/skip` | Conclui sem mudar nada | Sim |

`onboardingCompleted` (boolean) vem em `/auth/me` e nas respostas de login/verificação: `false`
enquanto a conta ainda não concluiu nem pulou. Vale para toda conta, inclusive as anteriores à
V210 (a V224 desfez o preenchimento que as marcava como concluídas).

`starter-pack` devolve até 6 comunidades (sem as que a pessoa já participa), até 6 grupos ativos
de entrada aberta (sem os que já participa) e até 8 pessoas (contas ativas, verificadas e adultas,
sem conexão, pedido pendente ou bloqueio em qualquer direção, e sem quem a pessoa silenciou; nada é sugerido a quem é menor).
Primeiro o que casa com os assuntos/habilidades, depois o mais popular, então a lista não fica
vazia quando ninguém casa. `topics` usa a taxonomia de `/me/preferences` (desconhecido = `400`).

```json
{
  "communities": [{ "id": "", "name": "", "description": "", "topic": "PETS", "avatar": null, "memberCount": 12 }],
  "groups": [{ "id": "", "slug": "", "name": "", "description": "", "topic": "PETS", "avatar": null, "memberCount": 4 }],
  "people": [{ "id": "", "username": "", "name": "", "headline": null, "avatar": null }]
}
```

`complete` recebe (todos opcionais):

```json
{ "topics": ["PETS"], "skills": ["java"], "communityIds": [], "groupIds": [], "connectUserIds": [] }
```

Assuntos entram em "quero ver" e habilidades no perfil, somando ao que já existe. Entra nas
comunidades e nos grupos de entrada aberta pelas mesmas regras da ação manual (grupo com aprovação
é ignorado, sem pedido) e manda pedido de conexão pela rede. Tetos: 6 comunidades, 6 grupos, 8
pedidos, 20 habilidades de até 60 caracteres; acima disso `400` (`TOO_MANY_COMMUNITIES`,
`TOO_MANY_GROUPS`, `TOO_MANY_CONNECTIONS`, `TOO_MANY_SKILLS`, `SKILL_TOO_LONG`) e nada muda. Id
inválido (inexistente, a própria conta, bloqueio) é pulado. Repetir a chamada não duplica nada. A
resposta lista o que ficou valendo (já existia ou foi feito agora):

```json
{ "onboardingCompleted": true, "joinedCommunityIds": [], "joinedGroupIds": [], "requestedUserIds": [] }
```

`skip` devolve o mesmo formato com as listas vazias.

---

## Rede / Conexões

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/network/users` | Listar conexões | Sim |
| GET | `/api/network/suggestions` | Sugestões de conexão. Amigos de amigos primeiro, ordenados por conexões em comum (`mutualConnections`); completa com outras pessoas. Pessoa bloqueada ou conta removida fica de fora | Sim |
| GET | `/api/network/summary` | Resumo da rede | Sim |
| GET | `/api/network/requests` | Solicitações pendentes (enviadas e recebidas, mais nova primeiro), cada uma com `direction` (`INCOMING`/`OUTGOING`) e `peer` (a pessoa do outro lado). Pessoa bloqueada ou conta removida fica de fora; o `pendingRequests` do `/summary` conta só as recebidas visíveis | Sim |
| POST | `/api/network/connections/{targetUserId}` | Solicitar conexão | Sim |
| PUT | `/api/network/connections/{targetUserId}/accept` | Aceitar conexão | Sim |
| DELETE | `/api/network/connections/{targetUserId}` | Remover conexão | Sim |
| GET | `/api/network/connections/{targetUserId}/status` | Status da conexão | Sim |

Status: `PENDING`, `ACCEPTED`, `REMOVED`, `BLOCKED`, `NONE`

`GET .../status` responde também `requestedByMe`: `true` quando o pedido pendente foi enviado por
quem consulta, `false` quando foi recebido e em qualquer outro status. O `status` é o mesmo para os
dois lados da conexão; é esse campo que diferencia "cancelar" de "aceitar".

Pedir conexão cria, para quem recebe, o aviso `CONNECTION_REQUEST` com `href`
`/api/network/connections/{quem pediu}/accept`. Ele continua não lido enquanto o convite está
pendente e fica lido quando o convite é aceito, recusado ou cancelado. Avisos de convites resolvidos
antes desta regra não são alterados.

Pedir conexão a uma conta que não existe responde `404 USER_NOT_FOUND`.

---

## Miniatura de link

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/link-preview?url=...` | Cartão de um link publicado (página da casa ou site de fora) | Não (sessão opcional) |

Resposta: `200` com `preview` preenchido ou `preview: null` quando não há o que mostrar. A sessão,
quando existe, só muda o que uma página interna privada mostra. Detalhes em
[LINK_PREVIEW.md](LINK_PREVIEW.md).

```json
{
  "preview": {
    "kind": "EXTERNAL",
    "url": "https://exemplo.com/artigo",
    "title": "Título do artigo",
    "description": "Resumo que o site declara para compartilhamento.",
    "imageUrl": "https://exemplo.com/capa.png",
    "siteName": "Exemplo"
  }
}
```

---

## Mídia

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| POST | `/api/media/uploads` | Criar contrato de upload | Sim |
| GET | `/api/media/{mediaId}` | Obter metadados da mídia | Não |
| DELETE | `/api/media/{mediaId}` | Solicitar deleção | Sim |

### POST /api/media/uploads

```json
{
  "fileName": "foto.jpg",
  "mimeType": "image/jpeg",
  "sizeBytes": 1024000,
  "purpose": "POST_IMAGE"
}
```

Propósitos: `AVATAR`, `POST_IMAGE`, `COVER`, `BANNER`, `COMMUNITY_AVATAR`, `EVENT_COVER`, `JOB_LOGO`,
`RESUME` (só PDF) e `REPORT_CAPTURE` (só imagem; captura de denúncia de chamada, servida apenas a
moderadores e nunca publicada).

Resposta:
```json
{
  "mediaId": "media_xxx",
  "cdnUrl": "https://ik.imagekit.io/rede/...",
  "uploadUrl": "https://ik.imagekit.io/rede/...",
  "status": "PENDING"
}
```

### GET /api/media/{mediaId}

Public read (the id only appears in content anyone can already read). Response:

```json
{
  "id": "media_xxx",
  "ownerId": "user_xxx",
  "fileName": "foto.jpg",
  "mimeType": "image/jpeg",
  "size": 1024000,
  "purpose": "POST_IMAGE",
  "objectKey": "uploads/media_xxx/file.jpg",
  "cdnUrl": "https://api.enois.ia.br/api/storage/uploads/media_xxx/file.jpg",
  "status": "PENDING",
  "deleteStatus": "NONE",
  "createdAt": "2026-11-03T12:00:00Z",
  "expiresAt": "2026-11-03T13:00:00Z",
  "deletedAt": null,
  "width": 1200,
  "height": 800
}
```

`width`/`height`: pixels as displayed (EXIF orientation applied). Measured from the sanitized bytes when
`PUT /api/storage/{key}` stores an image; older images are filled by the dimensions backfill (see
[`MIDIA-S3.md`](MIDIA-S3.md)). `null` for non-images and for images that could not be measured.

---

## Figurinhas (emotes de texto)

Leitura pública (sem sessão): post público desenha figurinha para quem nem entrou. O catálogo é
montado no backend e atualizado de 3 em 3 horas; ver [`FIGURINHAS.md`](FIGURINHAS.md).

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/emotes?page=&limit=&q=&provider=` | Página do seletor (40 por padrão, máx. 100) | Não |
| GET | `/api/emotes/index` | `código → endereço da imagem` para a leitura do texto | Não |
| GET | `/api/emotes/image/{provider}/{id}?variant=thumb\|full` | Imagem (cache do backend) | Não |

`/api/emotes` responde:

```json
{
  "items": [
    {
      "code": "catJAM",
      "provider": "FFZ",
      "id": "720564",
      "animated": true,
      "popularRank": 41,
      "image": "/emotes/image/FFZ/720564?variant=full&a=1",
      "thumb": "/emotes/image/FFZ/720564?variant=thumb"
    }
  ],
  "page": 1,
  "limit": 40,
  "total": 1127,
  "totalPages": 29,
  "generatedAt": "2026-10-29T01:53:14.352Z"
}
```

Os caminhos de imagem são **relativos ao host da API** (o gateway tira o `/api`). O `&a=1` marca
figurinha com versão em movimento.

---

## Comunidades

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/communities` | Listar comunidades | Sim |
| POST | `/api/communities` | Criar comunidade | Sim |
| GET | `/api/communities/{communityId}` | Detalhes da comunidade | Sim |
| PATCH | `/api/communities/{communityId}` | Atualizar comunidade | Sim |
| POST | `/api/communities/{communityId}/members` | Entrar na comunidade (`404 COMMUNITY_NOT_FOUND` se não existe) | Sim |
| DELETE | `/api/communities/{communityId}/members` | Sair da comunidade | Sim |
| GET | `/api/communities/{communityId}/members` | Listar membros | Sim |
| GET | `/api/communities/{communityId}/feed` | Feed da comunidade | Sim |
| GET | `/api/communities/local` | Comunidades perto de mim (cidade/UF do perfil) | Sim (sessão obrigatória) |

### Comunidades por cidade

`POST` e `PATCH /api/communities` aceitam `city` e `state` opcionais, com as mesmas regras do
perfil (os dois ou nenhum, UF válida, `""` nos dois limpa no PATCH, ausentes mantêm). O
`CommunityView` devolve `city` e `state` (ausentes quando a comunidade não tem lugar).

- `GET /api/communities?city=<cidade>&state=<UF>`: filtra pela cidade sem acento e sem caixa
  ("sao paulo" acha "São Paulo"). `state` sozinho filtra a UF; `city` sem `state` é
  `400 CITY_STATE_INCOMPLETE`. Combina com `topic`, `q` e `cursor`.
- `GET /api/communities/local?limit=20` (máx. 50): usa a cidade/UF do **próprio** perfil. Vêm as
  comunidades da mesma cidade primeiro, depois as do resto do estado; dentro de cada grupo, por
  número de membros (desc). Perfil sem cidade devolve `{"items": [], "nextCursor": null}`.

---

## Projetos da comunidade

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/community-projects` | Catálogo público (`query`, `order`, `limit`, `cursor`) | Não (sessão marca `owned`) |
| GET | `/api/community-projects/featured` | Projeto `PUBLISHED` sorteado; `204` sem elegíveis | Não (sessão marca `owned`) |
| GET | `/api/community-projects/{username}` | Projetos publicados do criador | Não (sessão marca `owned`) |
| GET | `/api/community-projects/{username}/{projectSlug}` | Detalhe público (dono também vê o próprio não publicado) | Não (sessão marca `owned`) |
| GET | `/api/me/community-projects` | Meus projetos em qualquer status | Sim |
| POST | `/api/community-projects` | Enviar projeto para moderação | Sim |
| PATCH | `/api/community-projects/{projectId}` | Editar projeto próprio | Sim (dono) |
| DELETE | `/api/community-projects/{projectId}` | Excluir projeto próprio definitivamente | Sim (dono) |
| POST | `/api/community-projects/{projectId}/resubmit` | Reenviar projeto recusado | Sim (dono) |

- O catálogo mostra somente projetos `PUBLISHED`; o `CommunityProjectView` traz `id`, `username`,
  `slug`, `title`, `description`, `shortDescription`, `cover`, `url`, `repoUrl`, `tags`, `category`,
  `status`, `reviewNote`, `submittedAt`, `publishedAt` e `owned`.
- `GET /api/community-projects/featured` sorteia a cada leitura entre os projetos `PUBLISHED` de
  criadores existentes, com username público e sem banimento ativo. Sem projeto elegível responde
  `204`. A rota é literal e não colide com `/community-projects/{username}`.
- `cover` é opcional: quando preenchido precisa ser URL http(s) pública de até 500 caracteres, sem
  credenciais embutidas nem caracteres de controle (`400 INVALID_URL`); vazio ou nulo limpa a capa.
  A imagem pode vir do pipeline de mídia com propósito `COVER` (`/api/media/uploads`).
- `PATCH` não altera o status: editar um projeto `PUBLISHED` mantém `PUBLISHED`, sem nova revisão.
  `DELETE` apaga o registro (o projeto sai do catálogo, do destaque e responde `404`); terceiros
  recebem `403 NOT_AUTHORIZED`.
- Páginas públicas de criador banido ou removido respondem `404`; projeto não publicado responde
  `404` para quem não é o dono.

---

## Vagas

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/jobs` | Listar vagas | Sim |
| POST | `/api/jobs` | Criar vaga | Sim |
| GET | `/api/jobs/{jobId}` | Detalhes da vaga | Sim |
| PUT | `/api/jobs/{jobId}` | Atualizar vaga | Sim |
| DELETE | `/api/jobs/{jobId}` | Deletar vaga | Sim |
| POST | `/api/jobs/{jobId}/applications` | Candidatar-se | Sim |
| POST | `/api/jobs/{jobId}/saves` | Salvar vaga | Sim |
| DELETE | `/api/jobs/{jobId}/saves` | Remover vaga salva | Sim |

Nota: Criar vaga requer reputação > 150.

`POST /api/jobs` accepts an optional `companyId`: the poster must be RECRUITER or above on that
company page (403 otherwise) and the job takes the page name and logo. Job views (list and detail)
carry `companySlug` (null when the job is not linked to a page).

---

## Company pages

| Method | Route | Description | Auth |
|---|---|---|---|
| GET | `/api/empresas/diretorio?query=&sector=&limit=60` | Directory (limit 1..200): pages first, then names from jobs, each by open jobs + projects | No |
| GET | `/api/empresas/setores` | Distinct sectors of active pages | No |
| GET | `/api/empresa/{slug}` | Page with projects, jobs, stats, reviews, viewer state | No (session adds viewer state) |

Página fechada (removida pela moderação ou pela própria empresa) sai do diretório (`GET /api/empresas`)
e responde `404 COMPANY_NOT_FOUND` em `/api/empresa/{slug}`; operações sobre ela dão `409 COMPANY_CLOSED`.
| POST / DELETE | `/api/empresas/{companyId}/follow` | Follow / unfollow (idempotent) | Yes |
| PUT / DELETE | `/api/microprojetos/{id}` | Editar ou remover da vitrine um projeto aberto sem candidaturas | Yes (EDITOR or above) |
| POST | `/api/microprojetos/{id}/proposals` | Proposal from the active professional profile | Yes |
| POST | `/api/microprojetos/{id}/complete` | Complete, optionally with a review | Yes (EDITOR or above) |

```text
PersonView     { id, username, name, headline, avatar, identity: "CORPORATE" | "SOCIAL", href }
Directory item { kind: "PAGE" | "JOBS" | "EXTERNAL", slug | null, name, logo | null, sector | null,
                 location | null, openJobs, openProjects, followers }
Page adds      jobs: [{ id, title, location, type, level, createdAt }] (max 20)
               stats: { openProjects, completedProjects, openJobs, followers }
               following: boolean
               reviews: [{ projectId, projectTitle, rating, text | null, createdAt, person }] (latest 6)
               canPropose: "OK" | "SIGN_IN" | "PROFESSIONAL_REQUIRED" | "TEAM"
Follow         -> { following, followers }
Proposal       -> { id, status, conversationId }   (403 NO_ACTIVE_CORPORATE_PROFILE without an
                  active professional profile)
Team proposals { id, userId, message, status, proposedAt, person, conversationId }
Complete body  { rating?: 1..5, text?: <= 500 }     (400 INVALID_RATING)
```

---

## Eventos

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/events` | Listar eventos | Não (viewer opcional) |
| POST | `/api/events` | Criar evento | Sim |
| GET | `/api/events/{eventId}` | Detalhes do evento | Não (viewer opcional) |
| POST | `/api/events/{eventId}/attendees` | Confirmar presença | Sim |
| DELETE | `/api/events/{eventId}/attendees` | Cancelar presença | Sim |
| PATCH | `/api/events/{eventId}/recurrence` | Ligar, trocar ou desligar a recorrência (só quem criou) | Sim |
| PATCH | `/api/events/{eventId}` | Editar o evento (título, data, hora, formato, host, capa, stream, local; só quem criou) | Sim |
| DELETE | `/api/events/{eventId}` | Excluir o evento (só quem criou) | Sim |

`PATCH /api/events/{eventId}` valida exatamente igual à criação (`TextFieldLimit`, horário realista,
`EVENT_CITY_NOT_IN_PERSON`) e devolve o `EventView`. Fora do dono: `403 NOT_EVENT_OWNER`.

`POST /api/events` aceita `city` e `state` opcionais (mesmas regras do perfil). Evento `ONLINE` com
cidade é `400 EVENT_CITY_NOT_IN_PERSON`. `GET /api/events?city=<cidade>&state=<UF>` lista só
encontros não online (`IN_PERSON`, `HYBRID`) daquele lugar, com a cidade comparada sem acento;
`state` sozinho filtra a UF. O `EventView` devolve `city` e `state`.

`EventView` inclui `attending: boolean` — `true` quando o requester autenticado confirmou presença naquele evento; sem sessão, sempre `false`. A listagem permanece pública; com `X-Session-Token` (ou `X-User-Id` + sessão válida) o campo reflete o viewer.

### Rituais (eventos recorrentes)

- `POST /api/events` aceita `recurrence`: `NONE` (padrão, quando ausente), `WEEKLY`, `BIWEEKLY` ou `MONTHLY`.
  Valor fora da lista: `400 INVALID_RECURRENCE`. Evento recorrente precisa de horário `HH:MM`: `400 INVALID_EVENT_TIME`.
- `PATCH /api/events/{eventId}/recurrence` com `{"recurrence": "WEEKLY"}` devolve o `EventView`. Só quem criou
  (`403 NOT_EVENT_OWNER`). A recorrência vale para a série inteira; `NONE` encerra a série.
- `GET /api/events?recurring=true` lista só eventos com recorrência (combina com `format`, `city`, `state`, `includePast`, `cursor`). A ocorrência nova herda `city`/`state` da anterior.
- `EventView` ganha `recurrence: string` (`NONE|WEEKLY|BIWEEKLY|MONTHLY`), `seriesId: string|null` (id da primeira
  ocorrência), `nextOccurrenceDate: string|null` (`AAAA-MM-DD`, calculada; `null` para evento avulso) e
  `canManageRecurrence: boolean` (`true` só quando o viewer autenticado criou o evento; `false` para anônimo e
  para os demais). O id de quem criou não é exposto.
- De hora em hora (`rede.events.recurrence.*`, fuso `America/Sao_Paulo`), a ocorrência mais recente que já terminou
  agenda a próxima (mesmo título, formato, host, capa, link e local; presenças **não** são copiadas) e quem confirmou
  presença recebe a notificação `EVENT_NEXT_OCCURRENCE` com `href` `/eventos?evento={id}`. Mensal conta a partir
  da primeira ocorrência: dia 31 cai no último dia dos meses curtos e volta ao 31 depois.
- A série para (recorrência volta a `NONE`) quando o dono desliga, quando uma ocorrência é apagada (pelo dono ou
  pela moderação), quando a conta do dono foi excluída ou está sancionada, ou quando o evento cai no filtro de
  texto suspeito.

---

## Busca de blogs

`GET /api/blogs` aceita `query` opcional para buscar por título ou descrição antes de aplicar
`limit`. Uma busca em branco mantém a listagem sem filtro. Os caracteres `%`, `_` e `!` são
tratados como texto literal, assim como na busca de mentorias.

A vitrine sai ordenada pela **última publicação** de cada blog (#1283): quem publicou há menos tempo
vem primeiro, e blog que ainda não publicou fica no fim (mesmo que tenha sido criado agora). Posts
apagados não contam. O empate é resolvido pela data de criação do blog e depois pelo id, então a
mesma consulta devolve a mesma página.

## Feed RSS/Atom do blog

`GET /api/blogs/{slug}/feed.xml` devolve o feed Atom 1.0 de um blog (`application/atom+xml`), um
feed por blog, para quem acompanha por um leitor de RSS. É público e **não exige sessão nem
`Origin`** (leitor de RSS não é navegador); as demais rotas de dados do blog continuam exigindo
origem. Mesmas regras de visibilidade da página do blog: conta banida ou título suspeito = `404
BLOG_NOT_FOUND`.

- Os 20 posts mais recentes, cada um com título, link para `/blog/{slug}/{postId}`, datas e um
  **resumo em texto puro** (até 300 caracteres). O corpo completo não vai no feed: ele pode ser
  HTML de tema próprio e o leitor é um cliente que não controlamos.
- Os links usam `rede.frontend.url` (`FRONTEND_URL`) como base.
- Resposta com `Cache-Control: public, max-age=300`.

## Mentoria

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/mentors` | Listar mentores; `query` opcional busca por nome, username ou especialidade, combinado com `expertise`, `cursor` e `limit` | Sim |
| POST | `/api/mentors` | Registrar como mentor | Sim |
| PATCH | `/api/mentors/{mentorId}` | Atualizar perfil de mentor | Sim |
| DELETE | `/api/mentors/{mentorId}` | Remover perfil de mentor | Sim |
| GET | `/api/mentors/{mentorId}/slots` | Listar horários | Sim |
| POST | `/api/mentors/{mentorId}/slots` | Criar horário | Sim |
| POST | `/api/mentors/{mentorId}/sessions` | Agendar sessão | Sim |
| GET | `/api/mentors/{mentorId}/sessions` | Inscrições recebidas (só o dono) | Sim |
| GET | `/api/mentors/sessions/mine` | Minhas sessões como mentorado | Sim |
| POST | `/api/mentors/{mentorId}/sessions/{sessionId}/complete` | Concluir sessão (libera o escrow) | Sim |
| POST | `/api/mentors/{mentorId}/sessions/{sessionId}/cancel` | Cancelar sessão (devolve o escrow) | Sim |
| GET | `/api/mentors/{mentorId}/room` | Sala configurada (só o dono) | Sim |
| POST | `/api/mentors/{mentorId}/sessions/{sessionId}/join` | Entrada na sala da sessão (participantes): chamada P2P nativa ou link externo | Sim |
| GET | `/api/mentors/{mentorId}/room` | Sala configurada do mentor (só o dono) | Sim |

### Sala da sessão

`roomMode` no corpo de `POST`/`PATCH /api/mentors` decide de onde vem a sala:

| `roomMode` | Sala |
|---|---|
| `ENOIS_SESSION` (padrão) | Chamada P2P nativa por sessão (`mentoring_session_id`), criada/reaproveitada no `join` da sessão |
| `ENOIS_PERMANENT` | Chamada P2P nativa fixa do mentor (`mentoring_mentor_id`), reaproveitada nas sessões e na sala permanente |
| `CUSTOM` | Sala própria (`meetingUrl`, https) — Meet, Zoom, o que o mentor já usa |

Valores antigos `EPAPO_SESSION`/`EPAPO_PERMANENT`/`JITSI_*` são lidos como `ENOIS_*`
(`RoomMode.fromStored`) e a migração V428 atualiza o banco e limpa `room_url` das sessões nativas.
Sem `roomMode`, o campo é deduzido: link presente mantém a sala própria (`CUSTOM`) e nenhum link cai
em `ENOIS_SESSION`. Ao voltar para um modo nativo, o `meetingUrl` antigo sai do perfil (e mandar
`meetingUrl` vazio também devolve a sessão ao modo nativo padrão).

A sala é resolvida e gravada na sessão no agendamento (`roomUrl`/`roomMode` em `/mentors/sessions/mine`
e nas inscrições recebidas); em modos nativos `roomUrl` é `null` porque a sala é uma chamada P2P
controlada pelo backend, não um link externo. Trocar a sala do perfil não move uma sessão já marcada.

`POST .../join` é a entrada da tela: confere que quem pede participa da sessão e que ela está
`SCHEDULED` (cancelada → `409 SESSION_CANCELLED`, outra situação → `409 SESSION_COMPLETED`) e devolve
`{sessionId, roomMode, roomUrl, call}`. Em `ENOIS_SESSION`/`ENOIS_PERMANENT`, `call` é o `JoinView`
P2P descrito em "Chamadas de áudio e vídeo" (inclui `iceServers`, sinalização, roster e host lógico);
em `CUSTOM`, `call` é `null` e `roomUrl` é o link externo do mentor.

---

## Par de estudo

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| POST | `/api/study-pairs/requests` | Procurar par para um objetivo (`{goal, topic?}`) | Sim |
| DELETE | `/api/study-pairs/requests/current` | Cancelar o pedido aberto | Sim |
| GET | `/api/study-pairs/me` | Pedido aberto, pares ativos e check-ins das últimas 4 semanas | Sim |
| POST | `/api/study-pairs/{pairId}/checkins` | Check-in da semana (`{note}`, até 500); repetir na semana edita | Sim (membro) |
| POST | `/api/study-pairs/{pairId}/end` | Encerrar o par | Sim (membro) |
| GET | `/api/study-pairs/goals/popular` | Objetivos com pedidos abertos (sem dado pessoal) | Sim |
| GET | `/api/study-pairs/search?q=&limit=` | Buscar objetivos abertos por texto (anônimo, sem revelar quem pediu) | Sim |

Contrato completo, regras e códigos de erro em [`STUDY_PAIRS.md`](STUDY_PAIRS.md).

---

## Mensagens

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/conversations` | Listar conversas (`?context=SOCIAL\|PROFESSIONAL`, see SOCIAL_PROFESSIONAL_CONTEXTS.md); `lastMessageFrom` is the account id of whoever sent the preview | Sim |
| POST | `/api/conversations` | Criar conversa | Sim |
| GET | `/api/conversations/search` | Buscar conversas | Sim |
| GET | `/api/conversations/{conversationId}` | Detalhes da conversa | Sim |
| POST | `/api/conversations/{conversationId}/messages` | Enviar mensagem; `topicId` opcional coloca a mensagem num tópico do grupo | Sim |
| GET | `/api/conversations/{conversationId}/messages` | Listar mensagens; `?topicId=` restringe ao tópico do grupo (cada item traz `topicId`, `null` fora de tópico) | Sim |
| POST | `/api/conversations/{conversationId}/read` | Marcar como lida (as notificações de mensagem da conversa também ficam lidas) | Sim |
| POST | `/api/conversations/{conversationId}/viewing` | Heartbeat da conversa aberta na tela (a cada ~20s): enquanto vale (45s), mensagens novas dela não notificam nem mandam push para quem está olhando. 204 | Sim |
| DELETE | `/api/conversations/{conversationId}/viewing` | A conversa saiu da tela: volta a notificar. 204 | Sim |
| POST | `/api/conversations/{conversationId}/messages/{messageId}/reactions` | Reagir a mensagem | Sim |
| GET | `/api/conversations/{conversationId}/messages/{messageId}/reactions` | Reações da mensagem | Sim |
| GET | `/api/conversations/{conversationId}/group/participants` | Painel do grupo: `{conversationId, myRole, participants}` (quem participa e o papel de cada um) | Sim |
| POST | `/api/conversations/{conversationId}/group/participants` | Convidar alguém para o grupo (`{userId}`); 201 com o participante | Sim |
| DELETE | `/api/conversations/{conversationId}/group/participants/{userId}` | Remover alguém do grupo; 200 com `{"status":"REMOVED"}` | Sim |
| PATCH | `/api/conversations/{conversationId}/group/participants/{userId}` | Promover a administrador ou voltar a membro (`{role: "ADMIN"\|"MEMBER"}`) | Sim |
| POST | `/api/conversations/{conversationId}/group/participants/{userId}/history-keys` | Conceder a quem entrou depois a chave das mensagens antigas (`{keys: {"<messageId>": "<chave cifrada>"}}`); 200 com `{"granted": n}` | Sim |
| GET | `/api/conversations/{conversationId}/group/topics` | Tópicos do grupo, na ordem do grupo (`{items, nextCursor}`) | Sim (participante) |
| POST | `/api/conversations/{conversationId}/group/topics` | Criar tópico (`{name}`); 201 com o tópico | Sim (dono/admin) |
| PATCH | `/api/conversations/{conversationId}/group/topics/{topicId}` | Renomear (`{name}`); sem nome, nada muda | Sim (dono/admin) |
| POST | `/api/conversations/{conversationId}/group/topics/{topicId}/archive` | Arquivar: para de receber mensagem, o histórico continua | Sim (dono/admin) |
| POST | `/api/conversations/{conversationId}/group/topics/reorder` | Nova ordem (`{topicIds}` com todos os tópicos, uma vez cada) | Sim (dono/admin) |
| GET | `/api/conversations/stream` | Stream SSE (`text/event-stream`) da caixa de entrada: evento `conversation` com `{"conversationId"}` a cada mensagem nova, leitura ou reação; comentário `ping` a cada 25s | Sim (cookie) |

O stream só avisa **qual** conversa mudou; o conteúdo (cifrado ou não) é buscado pelas rotas acima,
com a autorização de sempre. O aviso sai depois do commit, então o refetch já enxerga a mudança. Até
5 streams por usuário (abas/aparelhos); o sexto fecha o mais antigo. Sem sessão a resposta é o status
puro (401), sem corpo. O registro de streams vive na memória da instância: correto enquanto a
produção roda um backend só; uma segunda instância exige difusão entre instâncias antes de escalar.

### Painel de admin do grupo (issue #915)

Conversa de grupo aqui é a conversa de chat (`kind=GROUP`), não o grupo de conteúdo. As rotas de
`/api/conversations/{conversationId}/group/...` só existem para conversa de grupo: em conversa
direta o servidor responde 400 `INVALID_CONVERSATION_KIND`.

**Papéis.** O dono é quem criou a conversa (`conversations.created_by`) e o papel gravado na linha
do participante (`conversation_participants.role`) só guarda a promoção a `ADMIN`. São duas
fontes de verdade que discordam entre si. O dono promove e rebaixa administradores e remove
administradores; o administrador convida e remove membros comuns, mas não mexe em outro
administrador nem no dono; o dono não sai do próprio grupo (não há transferência de dono).

Quem não participa da conversa não enxerga o painel: 403 `NOT_PARTICIPANT`. Quem participa e não
administra recebe 403 `GROUP_ADMIN_REQUIRED` ao tentar convidar ou remover. Mudar papel é do dono
e só do dono: 403 `GROUP_OWNER_REQUIRED` para qualquer outra pessoa.

| Situação | Resposta |
|---|---|
| Convidar quem já está no grupo | 409 `ALREADY_PARTICIPANT` |
| Remover quem não está no grupo | 404 `PARTICIPANT_NOT_FOUND` |
| Remover o dono | 403 `GROUP_OWNER_PROTECTED` |
| Administrador remover outro administrador | 403 `GROUP_ADMIN_PROTECTED` |
| Papel fora de `ADMIN`/`MEMBER` | 400 `INVALID_ROLE` |
| Grupo com 100 participantes | 400 `TOO_MANY_PARTICIPANTS` |

Remover alguém apaga a linha de participante e revoga a chave da conversa guardada no servidor
para essa pessoa: ela perde o acesso às mensagens e a conversa sai da caixa dela, enquanto quem
ficou continua com o histórico. A pessoa removida recebe notificação
(`CHAT_GROUP_MEMBER_REMOVED`) e quem entrou recebe `CHAT_GROUP_MEMBER_ADDED`.

**Quem entra depois vê o histórico inteiro.** A chave de cada mensagem é gerada por quem enviou e
chega cifrada para cada participante; o servidor guarda só essa cópia cifrada e não decifra nada.
Por isso a concessão de histórico recebe de quem administra a chave de cada mensagem antiga **já
cifrada para a chave pública de quem entrou**: quem administra abre a chave da mensagem com a
própria chave privada e fecha a chave da pessoa nova com a chave pública dela. O servidor
acrescenta essa chave ao mapa da mensagem (`encryptedKeys`) sem tocar nas chaves de quem já estava
no grupo.

- A concessão aceita no máximo 200 mensagens por vez; o mapa de chaves da mensagem tem limite de
  16.000 caracteres (400 `ENCRYPTED_KEYS_TOO_LONG`).
- Mensagem de outra conversa: 404 `MESSAGE_NOT_FOUND`. Mensagem que não foi cifrada: 409
  `MESSAGE_NOT_ENCRYPTED`. Mensagem no formato legado (sem mapa de chaves): 409
  `HISTORY_KEYS_NOT_SUPPORTED`.
- Conceder de novo é seguro: as mensagens que já têm a chave da pessoa não são reescritas e não
  contam no `granted`.

### Tópicos dentro do grupo (issue #915)

Um grupo grande misturava todos os assuntos numa conversa só. O tópico organiza as mensagens por
assunto, como o grupo de conteúdo faz com os próprios tópicos — mas aqui ele é do chat.

- Qualquer participante lê os tópicos; dono ou administrador criam, renomeam, arquivam e reordenam
  (403 `GROUP_ADMIN_REQUIRED` para os demais). Quem não participa recebe 403 `NOT_PARTICIPANT`, e
  conversa direta responde 400 `INVALID_CONVERSATION_KIND`.
- Nome obrigatório de até 60 caracteres, 400 `INVALID_TOPIC_NAME`; repetido (a comparação da coluna
  não distingue maiúsculas nem acento) é 409 `TOPIC_EXISTS`; até 30 tópicos por grupo, 400
  `TOO_MANY_TOPICS`.
- Enviar mensagem com `topicId` exige tópico daquele grupo e aberto: de outro grupo é 404
  `TOPIC_NOT_FOUND`, arquivado é 409 `TOPIC_ARCHIVED`. Sem `topicId` a mensagem entra na conversa
  como sempre — e todas as mensagens anteriores continuam assim.
- `GET .../messages?topicId=` filtra na consulta (com o mesmo cursor e o mesmo "apagar para mim"),
  então `nextCursor` nunca pula mensagem nem mente sobre haver mais.
- Reordenar exige a lista completa dos tópicos da conversa, uma vez cada: 400 `INVALID_ORDER`.

### Citações no histórico de mensagens

`GET /api/conversations/{conversationId}/messages` retorna `{items, nextCursor}`. Cada item
mantém `replyToId` e traz `replyTo: null` quando não há citação disponível. Quando presente,
`replyTo` contém exatamente estes campos:

```text
{ id: string, from: string, text: string, e2e: boolean,
  iv: string | null, encryptedKeys: string | null,
  mediaIds: string[], mediaSpoiler: boolean }
```

- `id` e `from` identificam a mensagem original e sua conta remetente.
- Com `e2e: true`, `text` é o ciphertext integral, sem truncamento. `iv` e `encryptedKeys`
  preservam os valores da mensagem original. `encryptedKeys` é uma **string contendo JSON**,
  como no item principal, não um objeto JSON aninhado. Mensagens cifradas antigas podem ter
  `encryptedKeys: null` e continuar usando a chave da conversa no cliente.
- Com `e2e: false`, a prévia preserva o contrato legado: textos acima de 100 caracteres
  retornam os primeiros 97 seguidos de `...`; textos até 100 ficam intactos.
- `mediaIds` e `mediaSpoiler` pertencem à mensagem citada, inclusive nas mensagens só com mídia.
- A citação pode estar fora da página atual. Só é preenchida para mensagem da mesma conversa
  que não foi apagada para quem consulta. Mensagem ausente ou indisponível deixa `replyTo: null`,
  sem remover a resposta nem alterar seu `replyToId`.
- A leitura continua exigindo sessão válida (`401` sem sessão) e participação na conversa
  (`403` para não participante). O servidor não decifra o conteúdo.

---

## Chamadas de áudio e vídeo

1:1 na conversa e **"Tamo junto"** no grupo, tópico, encontro, mesa e mentoria. O painel é embutido
no app (sem aba nova) e a **mídia é P2P (WebRTC) entre os aparelhos**; o backend é só o plano de
controle (estado, presença, host lógico, sinais SDP/ICE e credenciais STUN/TURN efêmeras) — detalhes
em [`CHAMADAS.md`](CHAMADAS.md).

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| POST | `/api/conversations/{conversationId}/calls` | Começa (ou devolve) a chamada 1:1. Corpo opcional `{"kind":"AUDIO\|VIDEO"}` (padrão `AUDIO`) | Sim |
| POST | `/api/groups/{groupId}/calls` | Começa (ou devolve) a chamada "Tamo junto" do grupo. Quem abre já entra | Sim |
| POST | `/api/groups/{groupId}/topics/{topicId}/calls` | Começa (ou devolve) o "Tamo junto" do tópico. Corpo opcional `{"kind":"AUDIO\|VIDEO"}` | Sim |
| GET | `/api/conversations/{conversationId}/calls/open` | Chamada aberta da conversa (corpo `null` quando não há) | Sim |
| GET | `/api/groups/{groupId}/calls/open` | Chamada aberta do grupo (só a sala geral, não as de tópico) | Sim |
| GET | `/api/groups/{groupId}/topics/{topicId}/calls/open` | Chamada aberta do tópico | Sim |
| GET | `/api/calls/open` | Chamadas abertas em que a pessoa está — para voltar de outra tela | Sim |
| GET | `/api/calls/{callId}` | Estado da chamada, incluindo `hostUserId` | Sim |
| GET | `/api/calls/{callId}/roster` | Participantes presentes e host lógico: `{callId, hostUserId, participants:[{userId, displayName, host, initiator, joinedAt}]}` | Sim |
| POST | `/api/calls/{callId}/answer` | Atender (só 1:1) | Sim |
| POST | `/api/calls/{callId}/decline` | Recusar | Sim |
| POST | `/api/calls/{callId}/cancel` | Quem iniciou desiste | Sim |
| POST | `/api/calls/{callId}/join` | Autoriza e devolve `{callId, kind, modality, roomId, hostUserId, iceServers, signalPollIntervalMs, signalTtlSeconds, roster, call}` | Sim |
| GET | `/api/calls/{callId}/signals?after=` | Sinais P2P ainda válidos destinados a quem pede: `[{id, fromUserId, kind, payload, createdAt}]` | Sim |
| POST | `/api/calls/{callId}/signals` | Envia `{toUserId, kind:"OFFER"\|"ANSWER"\|"ICE", payload}` a outro participante presente (payload opaco, até 32 KiB) | Sim |
| POST | `/api/calls/{callId}/presence` | Sinal de vida de quem está na sala: mantém a presença contada e a sala ao vivo | Sim |
| POST | `/api/calls/{callId}/leave` | Sair (no grupo a chamada continua) | Sim |
| POST | `/api/calls/{callId}/end` | Encerrar para todos | Sim |
| POST | `/api/calls/{callId}/fail` | A tela perdeu a mídia: falha explícita em vez de sessão pendurada | Sim |
| GET | `/api/calls/{callId}/reportable` | Quem entrou na sala e pode ser denunciado (`[{userId, displayName}]`, sem quem denuncia) | Sim |
| POST | `/api/calls/{callId}/reports` | Denúncia da chamada: `{"reportedUserId","reason","description","mediaId"?}` | Sim |
| POST | `/api/events/{eventId}/calls` | Abre (ou entra n)o "Tamo junto" do encontro | Sim |
| GET | `/api/events/{eventId}/calls/open` | Chamada aberta do encontro | Sim |

A denúncia de chamada exige que quem denuncia também **tenha entrado** na sala (`NOT_IN_CALL`) e
só aceita apontar quem entrou (`NOT_IN_CALL`), recusa apontar a si mesmo
(`INVALID_REPORTED_USER`) e a repetição (`409 ALREADY_REPORTED`). O `mediaId` é a captura do momento,
enviada antes com propósito `REPORT_CAPTURE`; ela não é publicada e só é servida a moderadores.

Estados: `RINGING` (1:1 tocando), `CONNECTING`, `ACTIVE`, `DECLINED`, `MISSED`, `CANCELLED`,
`ENDED`, `FAILED`. Repetir `answer`/`decline`/`cancel`/`start` é idempotente; transições inválidas
respondem `409` com `CALL_STATE_CONFLICT` (ou o código específico do estado, como `CALL_MISSED`).
Sinais exigem remetente e destinatário presentes na sala (`409 CALL_PARTICIPANT_NOT_IN_ROOM`, sala
fechada `409 CALL_NOT_OPEN`); payload acima de 32 KiB responde `413 SIGNAL_TOO_LARGE` e o envio
respeita `CALL_SIGNAL` (600/min por padrão). Sinais expiram em `signalTtlSeconds` (180 s por padrão).

O stream `/api/conversations/stream` emite `event: call` com
`{"callId","state","conversationId"?,"groupId"?,"topicId"?,"eventId"?,"tableId"?,"mentoringSessionId"?,"mentoringMentorId"?,"hostUserId"}` e `event: call-signal`, só para o destinatário, com
`{"callId","signalId","fromUserId","kind"}` (sem o payload). O cliente busca o estado real e os
sinais nas rotas autorizadas.

`iceServers` traz o STUN configurado e, quando houver TURN (`REDE_CALLS_P2P_TURN_URLS` +
`REDE_CALLS_P2P_TURN_SHARED_SECRET`), um servidor TURN com credencial HMAC-SHA1 efêmera
(`username=<expiração>:<userId>`). O segredo compartilhado nunca sai do backend. As antigas rotas
`/gateway/*`, o JWT do Epapo e o erro `503 CALLS_NOT_CONFIGURED` foram aposentados.

---

## Notificações

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/notifications` | Listar notificações (`?context=SOCIAL\|PROFESSIONAL`, `?unreadFirst=true`, `?read=true\|false`, `?excludeKind=A,B`) | Sim |
| POST | `/api/notifications/{notificationId}/read` | Marcar como lida | Sim |
| POST | `/api/notifications/read-all` | Marcar todas como lidas | Sim |
| GET | `/api/notifications/unread-summary` | Unread count per area for menu indicators (`?context=SOCIAL\|PROFESSIONAL`) | Sim |
| GET | `/api/me/notification-preferences` | Preferências de push, resumo semanal e avisos de projetos | Sim |
| PUT | `/api/me/notification-preferences` | Atualização parcial (campo ausente/nulo mantém o valor) | Sim |
| GET | `/api/notifications/digest/unsubscribe?token=` | Descadastro do resumo semanal (link do e-mail, HTML) | Não (token) |
| POST | `/api/notifications/digest/unsubscribe?token=` | Descadastro em um clique (RFC 8058, cliente de e-mail): 200/400 sem corpo | Não (token) |
| POST | `/api/blogs/descadastrar?token=` | Mesmo descadastro em um clique para a newsletter do blog | Não (token) |

Preferências (GET e resposta do PUT):

```json
{ "weeklyDigest": true, "pushSocial": true, "pushMessages": true, "pushGroups": true,
  "pushJobs": true, "pushSystem": true, "communityProjects": false,
  "updatedAt": "2026-10-30T12:00:00Z" }
```

`updatedAt` é `null` enquanto a pessoa nunca mudou nada. `communityProjects` é `false` por padrão,
inclusive para contas existentes; os demais padrões continuam `true`. O PUT autenticado altera só
a conta da sessão: campos ausentes ou nulos preservam o valor, inclusive para clientes anteriores
que não enviam `communityProjects`. Segurança, moderação e sanções sempre viram push.
Regras e categorias em [`DIGEST.md`](DIGEST.md).

Com `communityProjects: true`, a pessoa recebe `NEW_COMMUNITY_PROJECT` para novos projetos
publicados pela primeira aprovação da moderação. A entrega é assíncrona e paginada pela outbox;
o autor não recebe o próprio aviso, bloqueios nos dois sentidos são respeitados e a adesão é
conferida na entrega. Edição e restauração de suspensão não são novos lançamentos.
O aviso tem `context: "SOCIAL"`, `module: "COMMUNITY_PROJECTS"` e `href: "/projetos/{username}/{slug}"`.

Sem `unreadFirst`, a lista de `GET /api/notifications` vem só na ordem de chegada (mais recente
primeiro), lidas ou não. Com `unreadFirst=true`, os avisos **não lidos** vêm primeiro, também na ordem
de chegada, e depois os lidos: assim a aba Novas acha na primeira página o não lido que o
`unread-summary` conta. O ator bloqueado (em qualquer direção) sai da página nos dois modos.

O cursor muda só nesse modo. No default ele continua sendo o instante da última linha. Com
`unreadFirst=true` ele é **opaco** (começa com `s:`; o cliente devolve o `nextCursor` como veio) e
guarda onde a página anterior parou: se o último aviso lido do banco era lido ou não lido, o instante
dele e o id, que desempata avisos do mesmo segundo. A página seguinte pede o que vem depois desse
ponto na ordem, e não "pule as N primeiras". Por isso ler um aviso ou receber um aviso novo entre uma
página e outra não pula nem repete nenhum não lido. Um aviso que já tinha sido entregue como não lido
e foi lido depois aparece de novo, uma vez, entre os lidos.

Filtros sobre o aviso, aplicados **na consulta, antes do `limit`** (issue #1230). Todos opcionais;
sem eles a resposta é a de antes:

| Parâmetro | Valores | Efeito |
| --- | --- | --- |
| `read` | ausente, `true`, `false` | ausente: lidos e não lidos; `false`: só não lidos; `true`: só lidos. Vazio equivale a ausente; outro valor responde `400`. |
| `excludeKind` | tipos separados por vírgula (`CONNECTION_REQUEST,NEW_MESSAGE`) | tira esses tipos da página. Espaços são aparados e vazios descartados (`A,,B`); desconhecido não muda nada; vazio equivale a ausente. |

Combinam com `context`, `cursor` e `limit`. O painel pede a aba Novas com
`?read=false&excludeKind=CONNECTION_REQUEST,NEW_MESSAGE,NEW_WORK_MESSAGE` e o Histórico com
`?read=true&excludeKind=...`: a página volta cheia do que o painel lista, em vez de trazer linhas
que o cliente esconde. Com `excludeKind`, o cursor continua saindo da última linha lida do banco
(página com `items` vazio pode vir com `nextCursor`). `read` usa o índice
`idx_notifications_user_is_read_created`. Com `unreadFirst=true` os filtros rodam sobre a página
que já veio na ordem dos não lidos primeiro; a forma recomendada para só os não lidos é `read=false`.

O `nextCursor` do modo novo sai pela mesma regra de sempre, sobre a página lida do banco
(`page.size() == limit`), e o filtro de ator bloqueado roda depois. Por isso uma página que só tinha
atores bloqueados vem com `items` vazio e **com** `nextCursor`: o cliente pede a próxima em vez de
parar. Cursor inválido, inclusive o formato antigo de posição (`o:<n>`), responde
`400 INVALID_CURSOR`; o cliente deve recomeçar pela primeira página.

```json
{ "items": [ { "id": "notification_...", "read": false, ... } ], "nextCursor": "s:..." }
```

Each item of `GET /api/notifications` carries `module`, the interface area of its kind (same
`NotificationModule` names as below, e.g. `EVENTS`, `OTHER`), so the app hides or flags notifications
by area without guessing from the kind.

Each item also carries `place` and `eventDate`, resolved at read time from its `href` (one query per
kind of target for the whole page):

- `place`: `{ "type": "COMMUNITY" | "GROUP", "id": string, "name": string, "color": null }` or
  `null`. `/comunidades/{id}` and `/api/feed/posts/{postId}` of a post published in a community give
  the community; `/grupos/{slug}` gives the group. A deleted community or a closed group gives
  `null`. `color` is `null` while communities and groups have no color of their own.
- `eventDate`: `"YYYY-MM-DD"`, the day of the event occurrence an `/eventos?evento={id}` href points
  at (each occurrence of a recurring event is its own event), or `null` (other hrefs, deleted event,
  unreadable date).

```json
{ "id": "notification_...", "kind": "GROUP_NEW_POST", "module": "GROUPS", "href": "/grupos/roda-bh",
  "place": { "type": "GROUP", "id": "group_...", "name": "Roda BH", "color": null }, "eventDate": null }
```

Unread summary (`GET /api/notifications/unread-summary`): counts the person's unread notifications,
leaving out those whose actor is blocked (either way) and applying the same `context` filter as the
list. Messages (`NEW_MESSAGE`, `NEW_WORK_MESSAGE`) and `CONNECTION_REQUEST` are not counted: they have
their own unread signals and the notices panel does not list them. Calls (`CALL_INCOMING`,
`CALL_MISSED`, `CALL_ENDED`) stay in the same `MESSAGES` module but ARE counted: the panel lists
them (issue #1230). Only areas with unread notifications appear in `byModule`; an area clears when its
notifications are read (`/read` or `/read-all`). The kind to area mapping is
`NotificationModule` (`MESSAGES`, `EVENTS`, `JOBS`, `COMPANIES`, `MENTORING`, `DAILY_GAMES`,
`COMMUNITY_GAMES`, `COMMUNITY_PROJECTS`, `GROUPS`, `STUDY_PAIRS`, `BLOGS`, `NETWORK`, `OTHER`).

`byCommunity` counts the same unread notifications per community id, for those whose `place` is a
community (only communities with unread ones appear). `eventsToday` is the number of events happening
today (America/Sao_Paulo) whose attendance the person confirmed; events are social, so it is `0` with
`context=PROFESSIONAL`.

```json
{ "total": 4, "byModule": { "MESSAGES": 2, "GROUPS": 1, "OTHER": 1 },
  "byCommunity": { "community_...": 1 }, "eventsToday": 1 }
```

Mudança de estado da candidatura também gera a notificação `JOB_APPLICATION_STATUS`
(`href` = `/vagas/{jobId}`), além da mensagem direta e do e-mail.

---

## Busca

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/search` | Busca global | Sim |

Query params: `q=<termo>`, `types=users,communities,jobs,events,mentors`, `limit=<1-50>`

---

## Moderação

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| POST | `/api/reports` | Reportar conteúdo | Sim |
| GET | `/api/admin/reports` | Listar reports pendentes | Sim |
| POST | `/api/admin/reports/{reportId}/approve` | Aprovar report (remove o alvo quando é post ou comentário do feed) | Sim |
| POST | `/api/admin/reports/{reportId}/dismiss` | Rejeitar report | Sim |

Razões: `AI_GENERATED`, `FAKE_CONTENT`, `SCAM`, `DISCRIMINATION`, `PREJUDICE`, `HARASSMENT`, `SPAM`, `VIOLENCE`, `SEXUAL_CONTENT`, `COPYRIGHT`, `OTHER`

Target types: `POST`, `COMMENT`, `USER`, `JOB`, `GAME`, `GROUP_POST`, `GROUP_COMMENT`, `MESSAGE`, `COMPANY`.
Alvo `COMPANY` se remove por `POST /api/admin/reports/{reportId}/remove-company` (fecha a página, sem tocar
na conta do dono); `ban`/`penalize` recusam esse alvo com `400 COMPANY_TARGET`.

---

## Operacionais

| Método | Rota | Descrição |
|---|---|---|
| GET | `/api/health` | Health check |
| GET | `/api/openapi.json` | Documentação OpenAPI |
| GET | `/actuator/health` | Actuator health |
| GET | `/actuator/metrics` | Métricas |
| GET | `/actuator/prometheus` | Métricas Prometheus |

---

## Paginação

Listas paginadas retornam:

```json
{
  "data": [...],
  "nextCursor": "base64encoded"
}
```

Envie `cursor` como query param para próxima página. Use `limit` para controlar tamanho (default 20, máx 50).

## Idempotência

Para garantir que operações não sejam executadas mais de uma vez, envie o header:

```
Idempotency-Key: <uuid>
```

A resposta será cacheadada e reutilizada se a mesma chave for reenviada.

## Cosmetics shop

| Method | Route | Description | Authentication |
|---|---|---|---|
| GET | `/api/loja?order=oldest\|newest` | The shop of the day: items on sale (collections in season, classics and the permanent one); with a session, also what the person owns (default `oldest`) | No; with a session, adds `owned` and `equipped` |
| GET | `/api/loja/colecoes` | Collections in season, their sale windows and ready-made looks | No; with a session, each look also carries `owned` (every piece is the person's) and `equipped` |
| POST | `/api/loja/{itemId}/comprar` | Buy one item | Yes |
| POST | `/api/loja/looks/{lookId}/comprar` | Buy the missing pieces of a look and wear it | Yes |
| POST | `/api/loja/looks/{lookId}/equipar` / `.../desequipar` | Wear / take off a look the person already owns (`403 NOT_OWNED` without every piece); taking it off clears only the slots still holding the look's own pieces and its status | Yes |
| POST | `/api/loja/{itemId}/equipar` / `.../desequipar` | Equip / unequip an owned item (`none` unequips the frame) | Yes |
| PUT | `/api/me/status` | Status bubble `{ text, icon }` | Yes |
| PUT | `/api/cosmetics/profile/name-style` | Name theme (free preset or owned `NAME_STYLE` id), font, color | Yes |
| GET / POST | `/api/eventos/saci-halloween` / `.../escolha` | Saci x Halloween duel | Read: no; choice: yes |
| GET / POST | `/api/eventos/caca-saci` / `.../achados/{spot}` | Saci hunt | Read: no; find: yes |

The catalog lives in `src/main/resources/cosmetics/catalog.json` and is validated at startup
(unique ids and release orders, known collections, parseable windows, look items that exist and
are for sale); a broken file stops the boot. Each item has `id`, `kind` (`FRAME`, `BADGE`,
`NAME_STYLE`, `NAMEPLATE`, `BANNER`, `CARD_THEME`, `PROFILE_EFFECT`, `GARDEN`), `collection`, `name`,
`description`, `priceMf`, `cssRing`, `releaseOrder`, `available` and `purchasable`.

- `releaseOrder` is the positive, unique order of entry in the catalog. The 26 original frames
  keep 1 to 26 and have `collection: null` (always on sale); the seasonal items follow.
- `essenciais` is the permanent collection: its window covers the whole year (`01-01` to `12-31`),
  so its items and its eleven ready-made looks stay on sale every day. The looks are
  `look-papel`, `look-noite-limpa`, `look-jardim`, `look-fim-de-tarde`, `look-manha-de-domingo`,
  `look-carta-na-gaveta`, `look-sombra-fresca`, `look-quintal-ao-meio-dia`, `look-pedra-fria`,
  `look-nevoeiro` and `look-mar-de-pedra`; each one pairs the Essenciais pieces with a different
  original frame, so no two looks are the same bundle.
- `aparencias` is the second permanent collection: one `CARD_THEME` for each of the 85 appearance
  themes of the design system (`tema-blahaj` … `tema-neumorfismo`, 4 faíscas each) and one
  ready-made look for each of them (85 looks). Every look pairs its theme with an original frame
  and the Essenciais name, plate and effect, so all its pieces are permanent and the look stays on
  sale every day; it is listed last, after `essenciais`.
- `GARDEN` items (`garden-cerrado`, `garden-mata-atlantica`, `garden-caatinga`, `garden-pampa`)
  style the profile garden. They have `collection: null`, so they are always on sale; the equipped
  one is `gardenStyle` on the profile (`users.garden_style`), and none equipped is the default garden.
- Seasons are month-day windows in America/Sao_Paulo, inclusive, and may wrap the year. A
  collection outside its window is not in either listing — it does not appear before the
  opening and is gone after the closing, so the shop only ever shows the season it is in. Buying
  an out-of-season item still answers `409 OUT_OF_SEASON` (the shop no longer offers it, but an
  old client or a stale page still gets a clear answer). A piece the person already owns stays
  in their own listing (`available: false`) so it can always be equipped, and event rewards are
  never for sale (`403 NOT_FOR_SALE`).
- An equipped `BANNER` draws over the person's own cover. Changing the own cover (`banner` or
  `bannerHtml` on `PATCH /api/me/profile`) unequips it; the item stays owned.
- Owning = a PURCHASE ledger entry with ref `cosmetico:{userId}:{itemId}` or a row in
  `cosmetic_grants` (free event rewards). The listing loads ownership in two queries, never per item.
- A look costs 75% of its missing pieces, rounded to whole faíscas; each piece is still charged
  under its own ref, so buying the same look twice never charges twice. It equips every piece,
  replaces the badge list with the look badges and sets the look status.
- A collection may hold several looks. Each look entry takes an optional `id` (a slug such as
  `look-manha-de-domingo`); without it the id stays `look-<collection>`, so the original look of
  every collection keeps its address. The shipped look ids are unique and validated at startup.
  Looks follow their collection's season: the seasonal collections ship one look each, and the
  ready-made looks live in the permanent `essenciais` and `aparencias` collections.
- Badges equip at the front of the list, deduplicated, up to 5 (`409 MAX_BADGES`). Official badges
  (`emblema-*`) can only be shown by who owns them, also through `PUT /me/badges` and the profile
  edit (`403 NOT_OWNED`).
- Status: `text` up to 60 characters (cleaned; empty clears), `icon` is `cafe`, `estrela`,
  `coracao`, `chip` or the icon of an official badge the person owns (`400 INVALID_STATUS_ICON`).
- Events run in the windows set by `COSMETICS_DUEL_STARTS_AT` / `COSMETICS_DUEL_ENDS_AT` and
  `COSMETICS_HUNT_STARTS_AT` / `COSMETICS_HUNT_ENDS_AT` (local date-time in America/Sao_Paulo,
  default 2026-10-31 00:00:00 to 23:59:59). One duel choice per person (`409 ALREADY_CHOSEN`),
  writes only while open (`409 EVENT_CLOSED`); the team badge comes with the choice and, after the
  end, the first reads grant the victory badge to the winning team (a tie: both teams). The hunt
  has 7 spots; the seventh grants `emblema-achei-saci`.
- The equipped nameplate travels with the name style (`nameStyle` / `authorStyle` / `actorStyle` /
  `sellerStyle`: `{ theme, font, color, nameplate }`) in every projection that shows a person,
  community members included; the style is `null` only when all four are empty. Lists load their
  people in one query (`findAllByIds`), never one lookup per row; the blog directory also
  loads bans and post counts for the page in one query each.

`order` accepts only `oldest` and `newest`; anything else returns `400 INVALID_CATALOG_ORDER`. A
session that is sent and invalid returns an authentication error instead of an anonymous read.

## Tratamento de Erros

```json
{
  "error": "tipo_do_erro",
  "message": "Descrição do erro",
  "status": 400
}
```

| Status | Significado |
|---|---|
| 400 | Bad Request (validação) |
| 401 | Não autenticado |
| 403 | Não autorizado |
| 404 | Recurso não encontrado |
| 409 | Conflito (ex: já existe) |
| 429 | Rate limited |
| 500 | Erro interno |
| 503 | Serviço indisponível (circuit breaker) |

## Rate Limiting

| Endpoint | Limite |
|---|---|
| `/api/auth/*` | 10 requisições/minuto |
| `/api/search*` | 30 requisições/minuto |

## Extrato da carteira

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/carteira/extrato?page=0&size=20` | Lançamentos da própria carteira, mais recentes primeiro | Sim |

`page` começa em zero e aceita até 10.000; `size` aceita de 1 a 100 (padrão 20).
Valores fora dessas faixas retornam `400`, código `INVALID_EXTRACT_PAGE`.
Os parâmetros opcionais `from` e `to` usam `YYYY-MM-DD`, podem ser enviados separadamente
e incluem o dia inteiro no fuso `America/Sao_Paulo`, o mesmo usado nas datas do frontend.
Datas inválidas e intervalos invertidos retornam `400`, código `INVALID_EXTRACT_DATE`.

A resposta contém `entries`, `page`, `size` e `hasNext`. Os campos de cada lançamento
são os mesmos do extrato de `/carteira`. A consulta filtra e pagina no banco,
ordenando por `created_at DESC, id DESC`; `hasNext` considera um lançamento adicional
sem alterar o deslocamento entre páginas. Uma última página cheia retorna `hasNext: false`.

Este endpoint só lê os lançamentos existentes: não cria conta nem credita presença ou
distribuição inicial. O contrato de `GET /carteira` permanece igual. Sem migração:
as colunas e o índice por `account_id, created_at` já existem no ledger.

## Sequência de presença

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/me/streak` | Sequência de presença da própria conta | Sim |

Resposta:

```json
{ "currentDays": 4, "longestDays": 9, "todayDone": true, "freezesAvailable": 0, "lastFrozenDay": "2026-10-28" }
```

- `currentDays` (int): dias seguidos até hoje; um ontem faltado e coberto pelo congelamento já aparece
  aplicado, e uma sequência quebrada aparece como `0`.
- `longestDays` (int): maior sequência registrada.
- `todayDone` (boolean): a presença de hoje (fuso `America/Sao_Paulo`) já foi contada.
- `freezesAvailable` (int, 0 ou 1): congelamento ainda disponível na semana ISO atual.
- `lastFrozenDay` (`YYYY-MM-DD` ou `null`): último dia salvo pelo congelamento.

`GET /api/carteira` traz o mesmo objeto no campo `streak` (aditivo). Ler a sequência não credita
nada; a presença é contada pelas ações descritas em `docs/COIN_ECONOMY.md`.

## Release notes ("O que há de novo no Énóis")

| Method | Route | Description | Auth |
|---|---|---|---|
| GET | `/api/novidades/atual` | Current release notes; `204` with no body when nothing is published | No |
| PUT | `/api/admin/novidades` | Publishes or replaces the release notes | Admin |
| DELETE | `/api/admin/novidades` | Takes the release notes down (`204`, idempotent) | Admin |

`PUT` body and `GET`/`PUT` response:

```json
{ "items": [{ "title": "Enquetes", "description": "Agora dá para criar enquete no feed." }] }
```

```json
{
  "id": "ativo",
  "items": [{ "title": "Enquetes", "description": "Agora dá para criar enquete no feed." }],
  "publishedAt": "2026-10-31T13:00:00Z",
  "updatedAt": "2026-10-31T13:00:00Z"
}
```

There is a single release at a time (fixed id `ativo`): publishing replaces it. `publishedAt` is the
first publication and survives edits; `updatedAt` changes on every publish and is the version key
the front uses to show the popup once per release. Items are plain text, trimmed and passed through
the same defense as post content (`PlainText.defuse`). `400` codes: `INVALID_RELEASE_ITEMS` (missing,
empty or more than 8 items), `RELEASE_ITEM_TITLE_REQUIRED`, `RELEASE_ITEM_TITLE_TOO_LONG` (80),
`RELEASE_ITEM_DESCRIPTION_REQUIRED`, `RELEASE_ITEM_DESCRIPTION_TOO_LONG` (240).

## Éroleplay — sistemas de regras

O catálogo público dos sistemas registrados. Leitura sem sessão; é o que a tela usa para montar o
seletor na criação da campanha. Só expõe o que cada adaptador declara — identidade, procedência,
licença e atributos da ficha — nunca conteúdo protegido de sistema comercial.

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/roleplay/systems` | Lista os sistemas de regras registrados | Não |

Resposta (um item por sistema registrado):

```json
[{
  "id": "d20-generico",
  "label": "D20 Éroleplay",
  "family": "D20",
  "author": "Éroleplay",
  "license": "conteúdo original do Éroleplay",
  "officialUrl": null,
  "builtIn": true,
  "attributes": [
    { "key": "forca", "label": "Força", "type": "NUMBER", "required": true, "options": [] },
    { "key": "origem", "label": "Origem", "type": "CHOICE", "required": true,
      "options": ["Acadêmico", "Artista", "Combatente", "Devoto", "Engenhoso", "Forasteiro",
                  "Nômade", "Operário", "Popular", "Sócio"] }
  ]
}]
```

`type` aceita `NUMBER`, `TEXT`, `LONGTEXT`, `BOOLEAN` e `CHOICE`.

## Éroleplay — campanhas

Prefixo do controller: `/roleplay/campaigns` (o gateway remove `/api`). Todas as escritas exigem
sessão autenticada e respondem sob `Idempotency-Key`. A listagem pública devolve apenas
campanhas `PUBLIC` e `ACTIVE`.

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/roleplay/campaigns` | Lista campanhas públicas ativas | Não |
| GET | `/api/roleplay/campaigns/mine` | Lista campanhas em que sou membro | Sim |
| GET | `/api/roleplay/campaigns/{slugOuId}` | Detalhe da campanha | Opcional |
| POST | `/api/roleplay/campaigns` | Cria campanha (criador vira mestre) | Sim |
| PATCH | `/api/roleplay/campaigns/{id}` | Edita a campanha | Mestre |
| POST | `/api/roleplay/campaigns/{id}/join` | Entra na campanha (ou pede entrada) | Sim |
| POST | `/api/roleplay/campaigns/{id}/invite` | Convida alguém para a campanha | Mestre |
| DELETE | `/api/roleplay/campaigns/{id}/members/me` | Sai da campanha | Membro |
| GET | `/api/roleplay/campaigns/{id}/members` | Lista membros | Membro |
| DELETE | `/api/roleplay/campaigns/{id}/members/{membroId}` | Remove um membro | Mestre |
| POST | `/api/roleplay/campaigns/{id}/members/{membroId}/transfer-master` | Transfere a mestria | Mestre |
| GET | `/api/roleplay/campaigns/{id}/requests` | Lista pedidos de entrada pendentes | Mestre |
| POST | `/api/roleplay/campaigns/{id}/requests/{pedidoId}/approve` | Aprova o pedido | Mestre |
| POST | `/api/roleplay/campaigns/{id}/requests/{pedidoId}/reject` | Recusa o pedido | Mestre |
| POST | `/api/roleplay/campaigns/{id}/archive` | Arquiva a campanha | Mestre |
| GET | `/api/roleplay/campaigns/{id}/tables` | Lista as mesas | Membro |
| POST | `/api/roleplay/campaigns/{id}/tables` | Cria uma mesa (`name`, `open`) | Mestre |
| GET | `/api/roleplay/campaigns/{id}/tables/{tableId}/seats` | Lista os lugares da mesa | Membro |
| POST | `/api/roleplay/campaigns/{id}/tables/{mesaId}/sit` | Ocupa um lugar na mesa | Membro |
| DELETE | `/api/roleplay/campaigns/{id}/tables/{mesaId}/sit` | Libera o lugar na mesa | Membro |

### POST /api/roleplay/campaigns

```json
{
  "name": "O Segredo de Várzea",
  "description": "Investigação em uma vila do interior.",
  "setting": "Várzea",
  "gameSystem": "sistema-proprio-d20",
  "systemFamily": "D20",
  "visibility": "INVITE_ONLY"
}
```

`gameSystem` é o identificador do sistema registrado (veja a fase 2 do roadmap). `systemFamily` aceita
`D20`, `D100` e `CUSTOM`; `visibility` aceita `PRIVATE`, `INVITE_ONLY` e `PUBLIC`. Resposta `201`:

```json
{
  "id": "camp_…",
  "slug": "o-segredo-de-varzea",
  "name": "O Segredo de Várzea",
  "description": "Investigação em uma vila do interior.",
  "setting": "Várzea",
  "gameSystem": "sistema-proprio-d20",
  "systemFamily": "D20",
  "visibility": "INVITE_ONLY",
  "status": "ACTIVE",
  "members": 1,
  "viewerRole": "GAME_MASTER",
  "joined": true,
  "createdAt": "2026-11-13T00:00:00Z"
}
```

`viewerRole` e `joined` descrevem a relação de quem pediu com a campanha; para quem não é membro,
`viewerRole` vem nulo.

### POST /api/roleplay/campaigns/{id}/invite

```json
{ "userId": "user_…" }
```

A convite cria o vínculo de membro na hora; a campanha precisa estar em `ACTIVE`.

### POST /api/roleplay/campaigns/{id}/tables

```json
{ "name": "Mesa do Pátio", "open": true }
```

`open` omitido vale `true`. `open=false` cria uma mesa fechada a novos lugares.

### Códigos de erro próprios

| Código | HTTP | Quando |
|---|---|---|
| `CAMPAIGN_NOT_FOUND` | 404 | Campanha inexistente |
| `CAMPAIGN_INVITE_ONLY` | 403 | Campanha privada, sem convite |
| `REQUEST_ALREADY_PENDING` | 409 | Já existe pedido de entrada pendente |
| `REQUEST_NOT_FOUND` | 404 | Pedido inexistente ou não é da campanha |
| `ALREADY_MEMBER` | 409 | Já sou membro da campanha |
| `ALREADY_MASTER` | 409 | A campanha já tem um mestre |
| `CANNOT_REMOVE_MASTER` | 409 | Não se remove o mestre; transfira a mestria |
| `CAMPAIGN_NOT_ACCEPTING_MEMBERS` | 409 | Campanha arquivada ou encerrada |
| `NOT_CAMPAIGN_MEMBER` | 403 | Quem pediu não é membro da campanha |
| `FORBIDDEN` | 403 | Ação exige papel/capacidade que o solicitante não tem |
| `INVALID_NAME` | 400 | Nome da campanha ausente |
| `INVALID_VISIBILITY` | 400 | Visibilidade não reconhecida |
| `SLUG_UNAVAILABLE` | 409 | Não foi possível gerar um slug livre |
| `NOT_MEMBER` | 404 | Membro não encontrado na campanha |
| `TABLE_NOT_OPEN` | 403 | A mesa não está aberta a novos lugares |
| `NOT_SEATED` | 404 | Quem pediu não ocupa lugar na mesa |
| `ALREADY_SEATED` | 409 | Já ocupa lugar nesta mesa |
| `REQUEST_ALREADY_DECIDED` | 409 | Pedido já decidido |
| `MASTERSHIP_TRANSFER_REQUIRED` | 409 | O mestre tentou sair sem transferir a mestria |
| `CAMPAIGN_ARCHIVED` | 409 | Campanha arquivada ou encerrada |
| `INVALID_GAME_SYSTEM` | 400 | Sistema de RPG não reconhecido |
| `GAME_SYSTEM_REQUIRED` | 400 | Criação/edição sem sistema de regras |
| `GAME_SYSTEM_NOT_SUPPORTED` | 400 | Sistema sem adaptador registrado |
| `GAME_SYSTEM_FAMILY_MISMATCH` | 400 | A família informada não bate com a do sistema registrado |
| `TABLE_NOT_FOUND` | 404 | Mesa inexistente ou de outra campanha |

## Éroleplay — fichas de personagem

Prefixo do controller: `/roleplay/campaigns/{id}/sheets` (o gateway remove `/api`). **Nenhuma rota
desta seção é pública**: ficha é dado pessoal de jogo, então toda leitura exige sessão e
participação na campanha. As escritas respondem sob `Idempotency-Key`.

O modelo é definido pelo mestre a partir dos atributos que o sistema da campanha declara — o mestre
não inventa campo, apenas ajusta **até onde cada campo pode abrir**. Cada campo tem uma
visibilidade **máxima** (`PRIVATE` < `GAME_MASTER` < `CAMPAIGN`) e cada valor preenchido carrega a
visibilidade efetiva, que nunca pode ser mais aberta que o máximo do modelo.

| Método | Rota | Descrição | Autenticação |
|---|---|---|---|
| GET | `/api/roleplay/campaigns/{id}/sheets/template` | Modelo da ficha | Membro |
| POST | `/api/roleplay/campaigns/{id}/sheets/template` | Define o modelo (uma vez) | Mestre |
| PUT | `/api/roleplay/campaigns/{id}/sheets/template` | Ajusta a abertura máxima dos campos | Mestre |
| DELETE | `/api/roleplay/campaigns/{id}/sheets/template` | Remove o modelo (só sem ficha preenchida) | Mestre |
| GET | `/api/roleplay/campaigns/{id}/sheets/me` | A própria ficha, inteira | Membro |
| PUT | `/api/roleplay/campaigns/{id}/sheets/me` | Preenche a própria ficha | Membro |
| GET | `/api/roleplay/campaigns/{id}/sheets/board` | Quadro do grupo (só o aberto à campanha) | Membro |
| GET | `/api/roleplay/campaigns/{id}/sheets` | Todas as fichas, no recorte do mestre | Mestre |
| GET | `/api/roleplay/campaigns/{id}/sheets/{userId}` | A ficha de alguém, no recorte permitido | Mestre (ou o dono) |

### GET /api/roleplay/campaigns/{id}/sheets/template

```json
{
  "id": "roleplay_sheet_template_…",
  "campaignId": "camp_…",
  "gameSystem": "d20-generico",
  "fields": [
    { "key": "forca", "label": "Força", "type": "NUMBER", "required": true,
      "options": [], "maxVisibility": "GAME_MASTER" },
    { "key": "historia", "label": "História", "type": "LONGTEXT", "required": false,
      "options": [], "maxVisibility": "CAMPAIGN" }
  ],
  "updatedAt": "2026-11-14T00:00:00Z"
}
```

O campo nasce com o máximo em `GAME_MASTER` — fechar é o padrão, abrir é decisão explícita do mestre.

### POST /api/roleplay/campaigns/{id}/sheets/template

```json
{ "fields": [ { "key": "forca", "maxVisibility": "CAMPAIGN" } ] }
```

`fields` é **opcional**: omitido (ou `[]`), todos os campos ficam com o máximo padrão. Chave que o
sistema não declara responde `SHEET_FIELD_UNKNOWN`. Resposta `201` com o modelo criado.

### PUT /api/roleplay/campaigns/{id}/sheets/template

```json
{ "fields": [ { "key": "historia", "maxVisibility": "PRIVATE" } ] }
```

Só os campos enviados mudam. **Fechar um campo fecha o que já está preenchido**: as fichas da
campanha encolhem junto, senão a regra nova valeria só a partir da próxima gravação.

### PUT /api/roleplay/campaigns/{id}/sheets/me

```json
{
  "name": "Iara, a Cartógrafa",
  "entries": [
    { "key": "forca", "value": "12", "visibility": "CAMPAIGN" },
    { "key": "destreza", "value": "14", "visibility": "GAME_MASTER" },
    { "key": "historia", "value": "Cresceu entre mapas.", "visibility": "PRIVATE" }
  ]
}
```

O corpo substitui a ficha por inteiro. `visibility` omitida vale `PRIVATE` — abrir é ato explícito
de quem preenche. A resposta é a leitura do **dono**, pelo mesmo caminho da leitura, então a
gravação nunca devolve campo que a leitura esconderia.

Normalização e validação são do servidor: número aceita `12`, `12,5` (vira `12.5`) e `-3`, limitado
a `±999999` com 4 casas; escolha é comparada sem diferenciar maiúsculas de minúsculas e devolvida na
grafia da opção; texto não aceita caractere de controle; campo opcional em branco vira ausência.

### Resposta de ficha

```json
{
  "id": "roleplay_sheet_…",
  "campaignId": "camp_…",
  "userId": "user_…",
  "name": "Iara, a Cartógrafa",
  "entries": [
    { "key": "forca", "value": "12", "visibility": "CAMPAIGN" }
  ],
  "derived": [
    { "key": "mod_forca", "label": "Modificador de Força", "value": "1" }
  ],
  "createdAt": "2026-11-14T00:00:00Z",
  "updatedAt": "2026-11-14T00:00:00Z"
}
```

`entries` sai **já filtrado** pelo público de quem pediu. `derived` são os valores que o sistema
calcula e **nunca são persistidos** — são recalculados na leitura e aparecem só quando o público
também enxerga o campo de origem.

### Quem vê o quê

| Leitor | `entries` que recebe |
|---|---|
| Dono (`/me`) | Todas, inclusive as `PRIVATE` |
| Mestre (`/` e `/{userId}`) | `GAME_MASTER` e `CAMPAIGN` de todos; `PRIVATE` de ninguém, nem a própria |
| Outro participante (`/board`) | Só os campos `CAMPAIGN` de todos |
| Jogador pedindo a ficha de outro | `403 FORBIDDEN` — a ficha alheia não é recurso dele |
| Jogador pedindo a lista (`/sheets`) | `403 FORBIDDEN` |

O quadro sempre inclui o `name` do personagem, mesmo quando a ficha está inteiramente fechada: o
grupo precisa saber que aquele personagem existe, e sumir da lista revelaria que há segredo.

### Códigos de erro próprios

| Código | HTTP | Quando |
|---|---|---|
| `SHEET_TEMPLATE_MISSING` | 409 | A campanha ainda não tem modelo de ficha |
| `SHEET_TEMPLATE_EXISTS` | 409 | Já existe modelo; use `PUT` para ajustar |
| `SHEET_TEMPLATE_IN_USE` | 409 | Há ficha preenchida; o modelo não pode ser removido |
| `SHEET_SYSTEM_LOCKED` | 409 | Tentativa de trocar o sistema com ficha preenchida |
| `SHEET_NOT_FOUND` | 404 | Ficha inexistente na campanha |
| `SHEET_NAME_REQUIRED` | 400 | Nome do personagem ausente ou acima de 120 caracteres |
| `SHEET_FIELD_REQUIRED` | 400 | Campo obrigatório veio vazio |
| `SHEET_FIELD_UNKNOWN` | 400 | Chave que o modelo não tem |
| `SHEET_FIELD_DUPLICATED` | 400 | Mesma chave enviada duas vezes |
| `SHEET_FIELDS_REQUIRED` | 400 | Ajuste de modelo sem nenhum campo |
| `SHEET_VISIBILITY_TOO_OPEN` | 400 | Visibilidade acima do máximo do modelo |
| `SHEET_VALUE_TOO_LONG` | 400 | Valor acima do limite do campo |
| `SHEET_VALUE_INVALID` | 400 | Valor incompatível com o tipo do campo |
| `INVALID_SHEET_VISIBILITY` | 400 | Visibilidade não reconhecida ou ausente |
| `GAME_SYSTEM_WITHOUT_ATTRIBUTES` | 400 | Sistema registrado não declara atributos de ficha |
| `GAME_SYSTEM_ATTRIBUTE_DUPLICATED` | 409 | Sistema declara a mesma chave de atributo duas vezes |

## Éroleplay — motor de dados

Prefixo do controller: `/roleplay/campaigns/{id}/rolls` (o gateway remove `/api`). **Nenhuma rota
desta seção é pública**: rolagem é registro do que aconteceu na mesa, e o histórico é visível só
para quem participa. As escritas respondem sob `Idempotency-Key` — repetir a mesma chave devolve o
mesmo registro, não uma nova rolagem.

O resultado **sempre sai do servidor**: o corpo descreve o que rolar (`2d6+3`), e o sorteio usa a
fonte de aleatoriedade do servidor. Não existe campo de resultado no corpo — o que chegasse pronto
seria a mesa escolhendo a própria sorte. O registro é imutável: não há rota que reescreva ou remova
uma rolagem, e cada dado individual fica guardado para a mesa conferir a soma.

### Rotas

| Método | Caminho | Quem | O que faz |
|---|---|---|---|
| `POST` | `/roleplay/campaigns/{id}/rolls` | participante | Rola e registra; corpo `{ "expression", "label"?, "visibility"? }` |
| `GET` | `/roleplay/campaigns/{id}/rolls` | participante | Histórico recente (teto de 100), já recortado por quem pede |
| `GET` | `/roleplay/campaigns/{id}/rolls/{rollId}` | participante | Uma rolagem, no recorte de quem pede |
| `POST` | `/roleplay/campaigns/{id}/rolls/requests` | mestre | Pede rolagem a um jogador; corpo `{ "playerId", "expression", "label"?, "visibility"?, "reason"? }` |
| `GET` | `/roleplay/campaigns/{id}/rolls/requests` | participante | O mestre vê os pedidos que fez; o jogador os que recebeu |
| `GET` | `/roleplay/campaigns/{id}/rolls/requests/{requestId}` | mestre ou jogador do pedido | Um pedido |
| `POST` | `/roleplay/campaigns/{id}/rolls/requests/{requestId}/answer` | jogador do pedido | Responde com uma rolagem; corpo `{ "label"?, "visibility"? }` |

### Visibilidade

A rolagem usa a MESMA régua da ficha (`PRIVATE` / `GAME_MASTER` / `CAMPAIGN`). O valor informado é
o teto, não o pedido: a visibilidade efetiva nunca passa do teto — na rolagem livre o teto é
`CAMPAIGN`, e na resposta a um pedido é o `visibility` que o mestre gravou no pedido. O pedido
respondido aponta para a rolagem que o respondeu (`answeredRollId`), e a rolagem aponta para o
pedido (`requestId`).

Quando o mestre pede uma rolagem, o jogador recebe a notificação `ROLEPLAY_ROLL_REQUESTED` (com
link para a campanha). O corpo da notificação NUNCA leva a expressão nem o motivo — a caixa de
notificações é lida fora da campanha, e o teste do mestre fica dentro dela.

Recortes de leitura, aplicados na resposta:

| Quem pede | Vê |
|---|---|
| Mestre | Todo o histórico da campanha |
| Jogador | As próprias rolagens (inclusive as `PRIVATE`) e as `CAMPAIGN` dos outros |
| Jogador lendo rolagem `PRIVATE`/`GAME_MASTER` de outro | `403 FORBIDDEN` |
| Fora da campanha | `403 FORBIDDEN` em tudo |
| Sem sessão | `401` em tudo |

### Expressão

A gramática é do servidor: grupos `NdF` somados a constantes com sinal (`2d6+3`, `1d8+2d6-1`,
`d20`). Normaliza maiúsculas e espaços; a expressão gravada é a normalizada. Teto por grupo: 100
dados; faces de 1 a 1000; constante até ±999.999; até 8 grupos e 8 constantes; 60 caracteres.
Expressão só de constante (`5`) não é rolagem: sem dado, não há o que sortear nem o que conferir.

### Códigos de erro próprios

| Código | HTTP | Quando |
|---|---|---|
| `DICE_EXPRESSION_REQUIRED` | 400 | Expressão ausente ou vazia |
| `DICE_EXPRESSION_TOO_LONG` | 400 | Expressão acima de 60 caracteres |
| `DICE_EXPRESSION_INVALID` | 400 | Fora da gramática, operador solto, constante sozinha |
| `DICE_GROUPS_TOO_MANY` | 400 | Mais de 8 grupos de dados |
| `DICE_CONSTANTS_TOO_MANY` | 400 | Mais de 8 constantes |
| `DICE_CONSTANT_TOO_LARGE` | 400 | Constante acima de ±999.999 |
| `DICE_COUNT_INVALID` | 400 | Quantidade de dados fora de 1–100 |
| `DICE_FACES_INVALID` | 400 | Faces fora de 1–1000 |
| `DICE_SOURCE_BROKEN` | 500 | Fonte de aleatoriedade devolveu valor fora do intervalo (não registra) |
| `ROLL_PLAYER_REQUIRED` | 400 | Pedido sem o jogador a quem vai |
| `ROLL_REQUEST_SELF` | 400 | Mestre pedindo rolagem a si mesmo |
| `ROLL_REQUEST_NOT_FOUND` | 404 | Pedido inexistente na campanha |
| `ROLL_REQUEST_ALREADY_ANSWERED` | 409 | O pedido já foi respondido — a segunda resposta é recusada |
| `ROLL_LABEL_MISMATCH` | 400 | Rótulo da resposta contradiz o do pedido |
| `ROLL_NOT_FOUND` | 404 | Rolagem inexistente na campanha |

## Éroleplay — chat da campanha

Prefixo do controller: `/roleplay/campaigns/{id}/chat` (o gateway remove `/api`). **Nenhuma rota
desta seção é pública**: o chat é a cena da mesa, e quem não participa não lê nada — nem o canal
público. As escritas respondem sob `Idempotency-Key` — repetir a mesma chave devolve a mesma
mensagem, não uma segunda publicação.

Os canais são dois e a diferença é semântica: `IC` (na voz do personagem — o que se diz é cena) e
`OOC` (coordenação entre as pessoas reais). O par (campanha, canal) é o endereço; não há entidade
de canal para configurar.

### Rotas

| Método | Caminho | Quem | O que faz |
|---|---|---|---|
| `POST` | `/roleplay/campaigns/{id}/chat` | participante | Publica; corpo `{ "channel": "IC\|OOC", "content", "recipientId"? }` |
| `GET` | `/roleplay/campaigns/{id}/chat?channel=IC` | participante | Histórico do canal (teto de 100), já recortado por quem pede |
| `GET` | `/roleplay/campaigns/{id}/chat/pinned` | participante | As fixadas da campanha (teto de 20), no recorte de quem pede |
| `GET` | `/roleplay/campaigns/{id}/chat/{messageId}` | quem pode ler | Uma mensagem; quem não pode ler recebe 404 |
| `POST` | `/roleplay/campaigns/{id}/chat/{messageId}/pin` | mestre | Fixa (não reescreve conteúdo) |
| `POST` | `/roleplay/campaigns/{id}/chat/{messageId}/unpin` | mestre | Desfixa |
| `GET` | `/roleplay/campaigns/{id}/chat/presence` | participante | Quem da mesa está com stream aberto agora (papel + entrada) |

### Regras

- **A mensagem é criada uma vez.** Não há PUT nem DELETE: o que foi dito foi dito. O único estado
  que muda é a fixação — decisão do mestre, idempotente nos dois sentidos, que não altera o
  conteúdo.
- **O aparte privado** (`recipientId`) é visível só para remetente, destinatário e mestre — o
  mestre é da mesa. Na listagem, a mensagem alheia simplesmente não entra; na leitura por id, a
  recusa é `404` ("não existe para você"), porque não confirma existência.
- **Teto do conteúdo:** 1 a 2000 caracteres, aparado no servidor.
- **Tempo real:** o aviso de mudança sai pelo evento `campaign` do stream de mensagens
  (`GET /conversations/stream`, o mesmo canal da caixa de entrada e das chamadas). O corpo do
  evento só leva `campaignId` — a mensagem nunca viaja no stream; o cliente recarrega pelos
  endpoints desta seção, que autorizam de novo.
- **Presença:** participante + papel + data de entrada de quem tem stream aberto. Nunca duração de
  sessão nem identificador de conexão.

### Códigos de erro próprios

| Código | HTTP | Quando |
|---|---|---|
| `CHAT_CHANNEL_REQUIRED` | 400 | Canal ausente ou vazio |
| `CHAT_CHANNEL_INVALID` | 400 | Canal fora de `IC`/`OOC` |
| `CHAT_MESSAGE_EMPTY` | 400 | Conteúdo vazio ou só de espaços |
| `CHAT_MESSAGE_TOO_LONG` | 400 | Conteúdo acima de 2000 caracteres |
| `CHAT_RECIPIENT_SELF` | 400 | Aparte privado para si mesmo |
| `CHAT_MESSAGE_NOT_FOUND` | 404 | Mensagem inexistente na campanha — ou não é do leitor |
| `CHAT_MASTER_REQUIRED` | 403 | Fixar/desfixar sem ser o mestre |
| `CAMPAIGN_NOT_A_MEMBER` | 403 | Ler o chat sem participar da campanha |

## Éroleplay — voz e estado da mesa

Prefixo do controller: `/roleplay/campaigns/{campaignId}/tables/{tableId}` (o gateway remove
`/api`). Leitura exige participação na campanha; a mudança do estado vivo (ordem de fala, cena,
tokens de cenário) é do mestre. Toda escrita exige `Idempotency-Key`.

### Rotas

| Método | Rota | Quem | O que faz |
|---|---|---|---|
| `GET` | `/state` | participante | O estado vivo: ordem de fala, vez, cena (nasce vazio na primeira leitura) |
| `POST` | `/state/turn-order` | mestre | Grava a ordem de fala; corpo `{ "order": ["userId", …] }` (nulo limpa) |
| `POST` | `/state/turn` | mestre para outrem; jogador para si | Passa a vez; corpo `{ "userId"? }` (nulo = si mesmo) |
| `POST` | `/state/turn/clear` | mestre para outrem; jogador para a própria vez | Encerra a vez sem próximo |
| `POST` | `/state/scene` | mestre | Grava a cena visível; corpo `{ "scene"? }` (nulo limpa; teto 600) |
| `GET` | `/tokens` | participante | Os tokens posicionados na mesa |
| `POST` | `/tokens` | mestre (cenário); dono (personagem) | Cria token; corpo `{ "ownerId"?, "label", "color", "posX", "posY" }` |
| `POST` | `/tokens/{tokenId}/move` | dono; mestre | Move o token para outra célula `{ "posX", "posY" }` |
| `POST` | `/tokens/{tokenId}/remove` | dono; mestre | Remove o token |
| `POST` | `/voice` | mestre | Abre (ou devolve) a chamada P2P nativa da mesa; corpo `{ "kind"? }` (`AUDIO` padrão); resposta é o `CallView` |
| `GET` | `/voice/open` | participante | A chamada aberta da mesa (corpo vazio quando ninguém está na voz) |

### Regras

- **A voz não tem sala própria.** `/voice` cria uma chamada P2P nativa com vínculo `table_id`
  (espelho do vínculo de encontro). A resposta é o `CallView` da mesa dentro da abertura — o
  `voice/open` devolve a chamada "ao vivo", e a entrada é o `POST /calls/{id}/join` de sempre,
  que devolve os parâmetros P2P e reavalia a autorização. A mesa guarda só o id da chamada.
- **Abrir a voz é estado da mesa, então é do mestre** (403 `FORBIDDEN` para participante); a
  consulta da sala aberta é leitura de participante. Quem não participa leva 403 no join e não
  vê a sala em `/voice/open`. Quem abre já está dentro; a segunda abertura devolve a MESMA
  chamada enquanto ela estiver aberta, e uma chamada encerrada libera a abertura de uma nova.
- **O path cruza campanha com mesa.** As rotas de voz reavaliam que a mesa pertence à campanha
  informada antes de delegar ao serviço de chamadas: mesa desconhecida ou de outra campanha é
  404 — o id da mesa sozinho não autoriza. A leitura da sala é tolerante (não-participante lê
  corpo vazio, como toda leitura pública); a recusa de entrada é do join, que reavalia o papel.
- **Aviso de mesa ao vivo:** os participantes (menos quem abriu) recebem `CALL_TABLE_LIVE`, uma
  vez por chamada (contada por `call_live:<callId>`), na preferência de push de grupos. Ninguém
  é chamado com `CALL_INCOMING`: a mesa avisa, não toca.
- **Estado é vivo, histórico é imutável.** Estado (uma linha por mesa) reescreve a cada clique;
  chat e rolagens continuam só acrescentando.
- **Tempo real:** toda mudança publica o evento `campaign` do stream de mensagens; o corpo só
  leva o id da campanha. O cliente recarrega por GET, que autoriza de novo.
- **Tokens:** cor em hex (`RRGGBB`/`RRGGBBAA`, com ou sem `#`); posição em células de grid
  (−9999 a 9999). Token sem `ownerId` é do cenário (só o mestre cria/move/remove); token com
  `ownerId` é de personagem (o dono move e remove; o mestre, qualquer um). Token de outra mesa
  não é encontrado pelas rotas desta (404).

### Códigos de erro próprios

| Código | HTTP | Quando |
|---|---|---|
| `TABLE_NOT_FOUND` | 404 | Mesa inexistente |
| `NOT_CAMPAIGN_MEMBER` | 403 | Ler/participar sem participar da campanha |
| `FORBIDDEN` | 403 | Escrever no estado sem ser mestre; mover token que não é seu |
| `TURN_ORDER_TOO_LONG` | 400 | Ordem de fala acima de 20 pessoas |
| `NOT_IN_TURN_ORDER` | 409 | Passar a vez a quem não está na ordem (quando a ordem existe) |
| `SCENE_TOO_LONG` | 400 | Cena acima de 600 caracteres |
| `TOKEN_LABEL_REQUIRED` | 400 | Token sem nome |
| `TOKEN_LABEL_TOO_LONG` | 400 | Nome acima de 60 caracteres |
| `TOKEN_COLOR_INVALID` | 400 | Cor fora do hex `RRGGBB`/`RRGGBBAA` |
| `TOKEN_POSITION_INVALID` | 400 | Posição fora de −9999..9999 |
| `TOKEN_NOT_FOUND` | 404 | Token inexistente nesta mesa |
| `CALL_KIND_INVALID` | 400 | Tipo de chamada fora de `AUDIO`/`VIDEO` |

## Éroleplay — World Builder (atlas do mundo)

Prefixo do controller: `/roleplay/campaigns/{campaignId}/world` (o gateway remove `/api`).
Leitura e escrita exigem sessão; leitura exige participação na campanha — o atlas nunca sai dela.
Criar exige participação (`POST_IN_CAMPAIGN`); editar/apagar é do autor no que é dele e do mestre
em tudo. Toda escrita exige `Idempotency-Key`.

### Rotas

| Método | Rota | Quem | O que faz |
|---|---|---|---|
| `POST` | `` | participante | Registra entrada; corpo `{ "kind", "title", "body"?, "tags"?, "sheetId"? }` |
| `GET` | `` | participante | O atlas, filtrável: `?kind=LOCALE|CHARACTER|ITEM|PLOT|LORE` e `?q=texto` (título, corpo e tags) |
| `GET` | `/{entryId}` | participante | Uma entrada; entrada de outra campanha é 404 |
| `PUT` | `/{entryId}` | autor; mestre | Reescreve conteúdo (mesmos campos do POST) |
| `DELETE` | `/{entryId}` | autor; mestre | Apaga a entrada |

### Regras

- Tipos: `LOCALE` (local), `CHARACTER` (NPC), `ITEM` (item), `PLOT` (pista/rumor), `LORE` (história
  do mundo). Título 1–120; corpo até 20.000 (nulo/vazio = sem corpo); tags minúsculas, sem
  repetição, soma até 600 caracteres.
- `sheetId` vincula a ficha de um personagem da MESMA campanha — id fora dela recusa com 404. O id
  da ficha NUNCA sai na resposta: sai `linkedSheetName` (nome do personagem) e `linkedToSheet`
  (booleano).
- A resposta da entrada: `{ id, campaignId, kind, title, body, tags, linkedToSheet, linkedSheetName,
  authorId, createdAt, updatedAt }`.

### Códigos de erro próprios

| Código | HTTP | Quando |
|---|---|---|
| `WORLD_KIND_REQUIRED` | 400 | Entrada sem tipo |
| `WORLD_KIND_INVALID` | 400 | Tipo fora dos cinco |
| `WORLD_TITLE_REQUIRED` | 400 | Entrada sem título |
| `WORLD_TITLE_TOO_LONG` | 400 | Título acima de 120 caracteres |
| `WORLD_BODY_TOO_LONG` | 400 | Corpo acima de 20.000 caracteres |
| `WORLD_TAGS_TOO_LONG` | 400 | Tags somando acima de 600 caracteres |
| `WORLD_ENTRY_NOT_FOUND` | 404 | Entrada inexistente nesta campanha (inclui a de outra campanha) |
| `SHEET_NOT_FOUND` | 404 | Ficha vinculada inexistente nesta campanha |
| `FORBIDDEN` | 403 | Editar/apagar entrada de outra pessoa sem ser mestre; ler sem participar |

## Éroleplay — biblioteca de personagens (Fase 8)

A biblioteca é o catálogo público de fichas publicadas. O que o catálogo expõe é uma **cópia**
da ficha: o recorte que o dono já abriu à campanha, com id de publicação próprio — nunca o id da
ficha, da campanha ou do dono. Leitura pública, escrita só pelo dono da ficha.

### Rotas

| Método | Rota | Quem pode |
|---|---|---|
| GET | `/api/roleplay/library` | Público — catálogo com busca (`?q=`) e cursor (`?before=`, `?limit=`) |
| GET | `/api/roleplay/library/{publicationId}` | Público — uma publicação |
| POST | `/api/roleplay/campaigns/{id}/sheets/{sheetId}/publish` | Dono da ficha (mestre NÃO publica ficha alheia) |
| DELETE | `/api/roleplay/campaigns/{id}/sheets/{sheetId}/publish` | Dono da publicação |

Publicar e despublicar exigem cabeçalho `Idempotency-Key` (o mesmo da rota, na resposta de erro
`IDEMPOTENCY_KEY_REQUIRED` se faltar).

### POST /api/roleplay/campaigns/{id}/sheets/{sheetId}/publish

Sem corpo. A cópia recebe exatamente o recorte `MEMBER` da ficha na hora da publicação — não é
referência viva: mudanças posteriores na ficha só entram com republicação. Republicar a mesma
ficha atualiza a MESMA publicação (mesmo id, mesmo `publishedAt`, `updatedAt` novo). Resposta
`201`:

```json
{
  "id": "roleplay_library_…",
  "characterName": "Iara, a Cartógrafa",
  "gameSystem": "d20-generico",
  "fields": { "forca": "12", "destreza": "14" },
  "publishedAt": "2026-11-15T00:00:00Z",
  "updatedAt": "2026-11-15T00:00:00Z"
}
```

`DELETE` na mesma rota devolve `{ "status": "unpublished" }` e apaga só a cópia — a ficha
continua na campanha.

### Regras

- Fechar todos os campos e publicar recusa com `LIBRARY_EMPTY` — cópia sem conteúdo público não
  existe.
- Ficha inexistente, ficha de outro jogador e publicação de outra pessoa devolvem o MESMO 404
  (`LIBRARY_NOT_FOUND` / `SHEET_NOT_FOUND` conforme a etapa), sem distinguir os casos.
- A busca do catálogo é sobre o nome do personagem e o sistema de jogo; o recorte de campos vem
  do dono da ficha.

### Códigos de erro próprios

| Código | HTTP | Quando |
|---|---|---|
| `LIBRARY_NAME_REQUIRED` | 400 | Cópia sem nome do personagem |
| `LIBRARY_NAME_TOO_LONG` | 400 | Nome acima de 120 caracteres |
| `LIBRARY_SYSTEM_REQUIRED` | 400 | Cópia sem sistema de jogo |
| `LIBRARY_FIELD_TOO_LONG` | 400 | Valor de campo acima de 2.000 caracteres |
| `LIBRARY_FIELDS_TOO_MANY` | 400 | Mais de 200 campos na cópia |
| `LIBRARY_EMPTY` | 400 | Nada aberto à campanha — a cópia ficaria vazia |
| `LIBRARY_NOT_FOUND` | 404 | Publicação inexistente, ou de outra pessoa para despublicar |
| `SHEET_NOT_FOUND` | 404 | Ficha inexistente nesta campanha (inclui a de outro jogador) |

## Éroleplay — histórico de auditoria da campanha (Fase 10)

Os atos de campanha ficam na trilha única de auditoria do sistema (`audit_logs`), com ação com
prefixo `ROLEPLAY_*` e a campanha como alvo. A leitura do histórico é do painel administrativo e
segue o mesmo padrão do histórico de rede: dupla trava (interceptador de `/admin/**` +
`requireAdmin`), sem trilha própria do módulo e sem conteúdo da campanha no metadata.

### Rotas

| Método | Rota | Quem pode | O que faz |
|---|---|---|---|
| GET | `/api/admin/roleplay/campaigns/{id}/history` | Admin | O histórico de atos da campanha, do mais novo para o mais antigo (`?limit=`, padrão 50, teto 200, piso 1) |

Cada entrada devolve `{ "id", "actorId", "action", "metadata", "createdAt" }`, com `metadata` como
JSON mínimo (identificadores e mudanças de estado — a criação traz também `name`, `slug`,
`visibility` e `system` para identificar a campanha no painel; descrição e ambientação nunca
entram).

### Regras

- Sem sessão é 401; sessão válida sem ser admin é 403; campanha desconhecida é 404 — não é uma
  lista vazia.
- Ações gravadas: `ROLEPLAY_CAMPAIGN_CREATED`, `ROLEPLAY_CAMPAIGN_UPDATED`,
  `ROLEPLAY_CAMPAIGN_MEMBER_JOINED`, `ROLEPLAY_CAMPAIGN_JOIN_REQUESTED`,
  `ROLEPLAY_CAMPAIGN_JOIN_REQUEST_APPROVED`, `ROLEPLAY_CAMPAIGN_JOIN_REQUEST_REJECTED`,
  `ROLEPLAY_CAMPAIGN_MEMBER_INVITED`, `ROLEPLAY_CAMPAIGN_MEMBER_LEFT`,
  `ROLEPLAY_CAMPAIGN_MEMBER_REMOVED`, `ROLEPLAY_CAMPAIGN_MASTERSHIP_TRANSFERRED`,
  `ROLEPLAY_CAMPAIGN_ARCHIVED`, `ROLEPLAY_TABLE_CREATED`.
- A trilha é a mesma de todo o sistema; não há rota para participantes — o histórico é do painel.

## Éroleplay — métricas do módulo no painel (Fase 10)

A observabilidade do Éroleplay vive no painel de monitorabilidade, não num painel próprio: o
mesmo gate de `/admin/monitoring/**` (interceptador + `requireModerator`) protege a leitura, e o
que sai é só agregado — número de campanhas por estado e visibilidade, distribuição por sistema,
volume de dados guardados pelo módulo e ritmo de criação. Nunca conteúdo de campanha, slug,
descrição ou identidade de pessoa.

### Rotas

| Método | Rota | Quem pode | O que faz |
|---|---|---|---|
| GET | `/api/admin/monitoring/roleplay` | Moderador ou admin | O agregado do módulo, calculado na hora (cache de 1 minuto) |

### Resposta

```json
{
  "generatedAt": "2026-11-16T03:12:00Z",
  "campaigns": 12,
  "activeCampaigns": 10,
  "archivedCampaigns": 2,
  "publicCampaigns": 6,
  "inviteOnlyCampaigns": 4,
  "privateCampaigns": 2,
  "bySystem": { "d20-generico": 12 },
  "campaignsLast7Days": 3,
  "campaignsLast30Days": 9,
  "members": 40,
  "pendingJoinRequests": 1,
  "tables": 15,
  "seats": 55,
  "characterSheets": 22,
  "sheetTemplates": 4,
  "chatMessages": 310,
  "diceRolls": 180,
  "rollRequests": 12,
  "worldEntries": 35,
  "publishedSheets": 8
}
```

### Regras

- Sem sessão é 401; sessão válida sem ser moderador é 403.
- O cache (`rede.monitoring.roleplay-cache-ms`, padrão 60000) serve leituras repetidas do painel;
  `0` rele o agregado a cada leitura.
- Só agregado: nenhuma consulta toca conteúdo livre da campanha e nenhuma linha devolve id de
  pessoa — o mesmo recorte de privacidade do histórico de auditoria.
