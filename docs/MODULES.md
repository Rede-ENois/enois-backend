# Módulos — Documentação Completa de Funções

## 1. RedeApplication (Main)

**Arquivo**: `src/main/java/com/socialcoisa/rede/RedeApplication.java`

| Função | Descrição |
|---|---|
| `main(String[] args)` | Entry point da aplicação Spring Boot |

---

## 2. Shared (Infraestrutura Compartilhada)

### InfrastructureConfig

**Arquivo**: `src/main/java/com/socialcoisa/rede/shared/application/InfrastructureConfig.java`

| Função | Descrição |
|---|---|
| `systemClock()` | Bean que fornece `Clock.systemUTC()` |
| `idGenerator()` | Bean `IdGenerator` que gera IDs no formato `post_<uuid>` |
| `oAuthProperties()` | Bean que carrega properties `rede.oauth.*` como `OAuthProperties` |

### CorsConfig

**Arquivo**: `src/main/java/com/socialcoisa/rede/shared/web/CorsConfig.java`

| Função | Descrição |
|---|---|
| `corsConfigurer()` | Configura CORS a partir do `AppOriginRegistry` — a mesma lista de origens que o portão de origem usa (`rede.cors.allowed-origins` + `rede.origins.trusted`) |

### Processamento compartilhado de caminhos

**Arquivo**: `src/main/java/com/socialcoisa/rede/shared/web/RequestPath.java`

Os filtros web e o interceptor administrativo usam uma leitura compartilhada do caminho da
requisição. A leitura considera o contexto da aplicação e não reescreve URI, query ou corpo.
A seleção de permissões de administrador e moderador permanece no `AdminRouteInterceptor`. Ele cobre
`/admin/**` e `/moderation/**`: toda rota de `/moderation` exige moderador (ou admin) antes do controller,
exceto `GET /moderation/me` e `POST /moderation/applications`, que só exigem sessão. A classificação
usa os padrões e segmentos do Spring MVC. Entradas com escape inválido que alcancem a cadeia
de filtros recebem 400 antes do roteamento. Os testes integrados também conferem que uma
requisição sem permissão não executa o método protegido do controller.
As rotas públicas e o comportamento de caminhos fora da superfície continuam cobertos por testes.

### OpenApiConfig

**Arquivo**: `src/main/java/com/socialcoisa/rede/shared/web/OpenApiConfig.java`

| Função | Descrição |
|---|---|
| `redeOpenAPI()` | Configura info OpenAPI (título, versão) e tags |

### GlobalExceptionHandler

**Arquivo**: `src/main/java/com/socialcoisa/rede/shared/web/GlobalExceptionHandler.java`

| Função | Descrição |
|---|---|
| `handleApiException(ApiException)` | Trata erros 400/401/403/404/409 da `ApiException` |
| `handleBadRequest(Exception)` | Erro 400 para validação de entrada |
| `handleRateLimit(RequestNotPermitted)` | Erro 429 para rate limiting |
| `handleUnavailable(RuntimeException)` | Erro 503 para circuit breaker/bulkhead |
| `handleUnexpected(Exception)` | Erro 500 para exceções inesperadas |

### CurrentUserResolver

**Arquivo**: `src/main/java/com/socialcoisa/rede/shared/web/CurrentUserResolver.java`

| Função | Descrição |
|---|---|
| `resolve(String sessionToken)` | Resolve usuário a partir do token de sessão |
| `resolve(String userId, String sessionToken)` | Resolve a partir de userId ou token |
| `resolveById(String userId)` | Resolve usuário apenas pelo ID |

### RequestObservabilityFilter

**Arquivo**: `src/main/java/com/socialcoisa/rede/shared/web/RequestObservabilityFilter.java`

| Função | Descrição |
|---|---|
| `doFilterInternal(...)` | Loga cada requisição com `X-Request-Id` |
| `requestId(HttpServletRequest)` | Extrai ou gera ID de requisição |

### CursorCodec

**Arquivo**: `src/main/java/com/socialcoisa/rede/shared/web/CursorCodec.java`

| Função | Descrição |
|---|---|
| `decode(String cursor)` | Decodifica cursor base64 para Instant |
| `encode(Instant instant)` | Codifica Instant para string base64 |

### OperationalController

**Arquivo**: `src/main/java/com/socialcoisa/rede/shared/web/OperationalController.java`

| Função | Descrição |
|---|---|
| `health()` | GET /api/health → `{"status": "UP"}` |
| `openapi()` | GET /api/openapi.json → OpenAPI specification |

### Outbox

**Arquivo**: `src/main/java/com/socialcoisa/rede/shared/outbox/OutboxWorker.java`

| Função | Descrição |
|---|---|
| `processPendingEvents()` | Scheduled task que processa eventos pendentes da outbox |
| `processOne(String eventId)` | Reserva (claim) e executa um evento; retorna false se outra rodada já reservou |

Tabela de recibos: `processed_event_handlers` (par evento + handler), gravada na mesma transação dos efeitos do handler. Estado de falha: `attempts`, `last_error` e `next_attempt_at` na própria linha da outbox.

**Arquivo**: `src/main/java/com/socialcoisa/rede/shared/outbox/OutboxEventPersistenceAdapter.java`

| Função | Descrição |
|---|---|
| `append(String eventType, String aggregateId, String payload)` | Adiciona evento à tabela outbox_events |

### Audit

**Arquivo**: `src/main/java/com/socialcoisa/rede/shared/audit/AuditLogPersistenceAdapter.java`

| Função | Descrição |
|---|---|
| `record(UserId actorId, String action, String targetId, String metadata)` | Registra log de auditoria |

### ApiResponse / PageResponse / ErrorResponse

**Arquivos**: shared/web/

| Classe | Descrição |
|---|---|
| `ApiResponse<T>` | Resposta padrão da API |
| `PageResponse<T>` | Resposta paginada com `data` e `nextCursor` |
| `ErrorResponse` | Resposta de erro com `error`, `message`, `status` |
| `StatusResponse` | Resposta simples com status |
| `ApiException` | Exceção com status HTTP e mensagem |
| `CurrentUser` | Record contendo `UserId id` |

---

## 3. Identity (Autenticação)

### AuthService

**Arquivo**: `src/main/java/com/socialcoisa/rede/identity/application/AuthService.java`

Implementa: `LoginUseCase`, `SignupUseCase`, `LogoutUseCase`, `GetAuthenticatedUserUseCase`, `RefreshSessionUseCase`, `RequestPasswordResetUseCase`, `ResetPasswordUseCase`

| Função | Descrição |
|---|---|
| `signup(SignupCommand cmd)` | Valida dados, cria usuário, salva credenciais, retorna AuthResponse com sessão |
| `login(LoginCommand cmd)` | Valida credenciais (email + senha), retorna AuthResponse |
| `logout(String token)` | Revoga sessão pelo token |
| `getAuthenticatedUser(String token)` | Retorna usuário autenticado a partir do token |
| `requestReset(String email)` | Gera token de reset de senha e retorna |
| `reset(String token, String newPassword)` | Valida token e redefine a senha |
| `refreshSession(String refreshToken)` | Renova sessão usando refresh token |
| `refresh(String refreshToken)` | Valida refresh token e cria nova sessão |
| `createResponse(UserProfile user)` | Cria sessão e monta AuthResponse |
| `newToken()` | Gera token aleatório de 32 bytes (Base64url) |
| `newResetToken()` | Gera token de reset de senha |
| `uniqueUsername(String name, String email)` | Gera username único a partir de nome + email |
| `slug(String value)` | Cria slug URL-safe a partir de string |
| `validateSignup(SignupCommand cmd)` | Valida campos de cadastro |
| `validateLogin(LoginCommand cmd)` | Valida campos de login |

### SocialLoginService

**Arquivo**: `src/main/java/com/socialcoisa/rede/identity/application/SocialLoginService.java`

Implementa: `OAuthUseCase`

| Função | Descrição |
|---|---|
| `start(OAuthProvider provider)` | Retorna URL de autorização para o OAuth provider |
| `buildAuthorizationUrl(OAuthProvider provider, String state)` | Constrói URL de autorização Google/Apple |
| `callback(OAuthProvider provider, String code, String state)` | Processa callback OAuth: valida token, encontra ou cria usuário |
| `findOrCreateUser(OAuthProvider provider, TokenValidationResult result)` | Vincula identidade externa a conta existente ou cria nova |
| `createSession(String userId)` | Cria sessão para usuário OAuth |
| `uniqueUsername(...)` | Gera username único |
| `slug(String value)` | Slugifica string |

### PasswordHasher

**Arquivo**: `src/main/java/com/socialcoisa/rede/identity/application/PasswordHasher.java`

| Função | Descrição |
|---|---|
| `hash(String password)` | Hash PBKDF2 com HMAC-SHA256, 120k iterações, salt de 16 bytes |
| `matches(String password, String storedHash)` | Verifica senha contra hash armazenado |
| `pbkdf2(String password, byte[] salt)` | Cálculo interno PBKDF2 |

### OAuth Token Validators

**GoogleTokenValidator**: `src/main/java/com/socialcoisa/rede/identity/adapters/out/oauth/GoogleTokenValidator.java`

| Função | Descrição |
|---|---|
| `validate(OAuthProvider, String authorizationCode)` | Valida ID token Google ou troca código por tokens |
| `isJwt(String)` | Verifica se string é um JWT (contém 2 pontos) |
| `verifyIdToken(String)` | Verifica assinatura JWT usando JWKS do Google |
| `exchangeCodeForTokens(String)` | Troca código de autorização por tokens |
| `findRsaKey(SignedJWT)` | Encontra chave RSA no JWKS pelo kid |
| `refreshJwkSetIfStale()` | Cache JWKS por 1 hora |

**AppleTokenValidator**: `src/main/java/com/socialcoisa/rede/identity/adapters/out/oauth/AppleTokenValidator.java`

| Função | Descrição |
|---|---|
| `validate(OAuthProvider, String authorizationCode)` | Valida identity token da Apple |
| `verifyIdentityToken(String)` | Verifica JWT da Apple com JWKS |
| `findRsaKey(SignedJWT)` | Encontra chave RSA no JWKS da Apple |
| `refreshJwkSetIfStale()` | Cache Apple JWKS |

### AuthController

**Arquivo**: `src/main/java/com/socialcoisa/rede/identity/adapters/in/web/AuthController.java`

| Função | Rota | Descrição |
|---|---|---|
| `signup(...)` | POST /api/auth/signup | Cadastro de usuário |
| `login(...)` | POST /api/auth/login | Login |
| `logout(...)` | POST /api/auth/logout | Logout |
| `me(...)` | GET /api/auth/me | Usuário autenticado |
| `oauthStart(...)` | GET /api/auth/oauth/{provider}/start | Iniciar OAuth |
| `oauthCallback(...)` | GET /api/auth/oauth/{provider}/callback | Callback OAuth |
| `oauthToken(...)` | POST /api/auth/oauth/{provider}/token | Troca de token |
| `oauthWriteLink(...)` | POST /api/auth/oauth/github/write-link | Vínculo GitHub com escrita (revisar PRs/responder issues) |
| `refreshSession(...)` | POST /api/auth/refresh | Refresh de sessão |
| `forgotPassword(...)` | POST /api/auth/password/forgot | Solicitar reset |
| `resetPassword(...)` | POST /api/auth/password/reset | Resetar senha |
| `authScope(String email)` | Interna | Gera scope string para idempotência |
| `parseProvider(String)` | Interna | Parseia string para OAuthProvider |

### Persistence Adapters

**AuthSessionPersistenceAdapter**: Gerencia sessões (save, findActiveUserId, findActiveUserIdByRefreshToken, revoke, revokeByRefreshToken, revokeAllByUser)

**CredentialPersistenceAdapter**: Gerencia credenciais (save, findByEmail, findByUserId, existsByEmail)

**PasswordResetTokenPersistenceAdapter**: Gerencia tokens de reset (save, findByToken, markUsed)

**UserExternalIdentityPersistenceAdapter**: Gerencia identidades externas (save, findUserIdByProviderAndExternalId, existsByProviderAndExternalId)

### Domain Objects

| Classe | Descrição |
|---|---|
| `OAuthProvider` | Enum: `GOOGLE`, `APPLE` |
| `PasswordResetToken` | Entidade com token, userId, expiresAt, usado |
| `SignupCommand` | Record: name, email, password |
| `LoginCommand` | Record: email, password |
| `AuthResponse` | Record: token, refreshToken, user (AuthUserView) |
| `AuthUserView` | Record: id, username, name, email |

---

## 4. Feed (Postagens)

### PublishPostService

**Arquivo**: `src/main/java/com/socialcoisa/rede/feed/application/PublishPostService.java`

Implementa: `PublishPostUseCase`

| Função | Descrição |
|---|---|
| `publish(PublishPostCommand cmd)` | Cria post, salva no banco, distribui para seguidores, registra evento outbox |
| `notifyMentions(Post post, List<String> mentionedUsernames)` | Cria notificações para usuários mencionados |
| `validate(PublishPostCommand cmd)` | Valida campos do post (content obrigatório, type válido) |

O worker de agendamentos bloqueia cada item antes de publicar e confirma a publicação e a remoção
da fila na mesma transação. A recusa de um item não desfaz os demais itens do lote.

### GetFeedService

**Arquivo**: `src/main/java/com/socialcoisa/rede/feed/application/GetFeedService.java`

Implementa: `GetFeedUseCase`, `GetProfilePostsUseCase`

| Função | Descrição |
|---|---|
| `getFeed(GetFeedQuery query)` | Retorna feed paginado para usuário, com abas: FOR_YOU, FOLLOWING, ALL, DISCUSSIONS, PROJECTS, RECENT |
| `getProfilePosts(GetProfilePostsQuery query)` | Retorna posts de um perfil específico |
| `getSavedFeed(UserId userId)` | Retorna posts salvos pelo usuário, preservando a ordem com mapa por id em O(S) |
| `getCommunityFeed(String communityId, Instant cursor, int limit, UserId currentUser)` | Retorna feed de uma comunidade |
| `enrich(List<Post> posts, UserId currentUserId)` | Enriquece posts com dados do autor e reação do usuário |
| `filterByTab(List<Post> posts, FeedTab tab, UserId userId)` | Filtra posts por tipo de aba |
| `matchesTab(Post post, FeedTab tab)` | Verifica se post corresponde à aba |
| `fromCache(UserId userId, Instant cursor, int limit)` | Obtém feed do cache in-memory |
| `page(List<PostView> items, int limit)` | Cria PageResponse com cursor |
| `normalizeLimit(int limit)` | Normaliza limit entre 1 e 50 |

### DeletePostService

**Arquivo**: `src/main/java/com/socialcoisa/rede/feed/application/DeletePostService.java`

Implementa: `DeletePostUseCase`, `BulkDeletePostsUseCase`

| Função | Descrição |
|---|---|
| `delete(DeletePostCommand cmd)` | Soft-delete de um post (marca status=DELETED, deleted_at=now) |
| `delete(BulkDeletePostsCommand cmd)` | Bulk delete de múltiplos posts |
| `normalizePostIds(List<String> postIds)` | Valida lista de IDs |
| `normalizeReason(String reason)` | Normaliza razão da deleção |
| `requestMediaDeletion(Post post)` | Inicia job de deleção de mídia associada |

A expiração de Momento e Instante busca no banco até 200 posts ativos por rodada, ordenados por
vencimento e id; somente prazos anteriores ao instante da rodada entram no lote.

### PostInteractionService

**Arquivo**: `src/main/java/com/socialcoisa/rede/feed/application/PostInteractionService.java`

Implementa: `CommentOnPostUseCase`, `GetCommentsUseCase`, `ReactToPostUseCase`, `SavePostUseCase`, `SharePostUseCase`

| Função | Descrição |
|---|---|
| `comment(CommentOnPostCommand cmd)` | Adiciona comentário a um post, dispara notificação |
| `getComments(GetCommentsQuery query)` | Lista comentários com paginação por cursor |
| `react(ReactToPostCommand cmd)` | Adiciona/toggle reação em post |
| `removeReaction(ReactToPostCommand cmd)` | Remove reação do post |
| `save(PostActionCommand cmd)` | Salva post nos favoritos |
| `removeSave(PostActionCommand cmd)` | Remove post dos salvos |
| `share(PostActionCommand cmd)` | Compartilha post |
| `activePost(PostId postId)` | Encontra post ativo ou lança 404 |
| `normalizeContent(String content)` | Valida conteúdo do comentário |
| `normalizeParentComment(Comment parentComment, Post post)` | Valida parent comment |
| `normalizeLimit(int limit)` | Normaliza limit entre 1 e 50 |

### QuestionAnswerService

**Arquivo**: `src/main/java/com/socialcoisa/rede/feed/application/QuestionAnswerService.java`

Dúvidas (`QUESTION`) com resposta aceita. Estado em `posts.accepted_comment_id` e `posts.resolved_at`
(V213), gravado só por `PostRepository.updateAcceptedAnswer` (o `save()` do post não toca essas
colunas, então salvar contadores nunca desfaz a escolha).

| Função | Descrição |
|---|---|
| `accept(PostId, UserId, String commentId)` | Só o autor da dúvida; comentário ativo, da mesma dúvida e de outra pessoa. Notifica `ANSWER_ACCEPTED` e paga a recompensa de ajuda depois do commit (uma vez por dúvida; contas com menos de 7 dias não recebem) |
| `unaccept(PostId, UserId)` | Reabre a dúvida (zera as duas colunas) |

Comentário aceito apagado reabre a dúvida na mesma transação: `CommentRepository.deleteById` (autor),
`CommentRepository.markDeleted` (moderação e limpeza de banimento) e a purga de spam (`UserContentPurgeService`) zeram as duas colunas de quem
apontava para ele. A recompensa já paga fica (a ref é por dúvida).

`PostView` expõe `acceptedCommentId` e `resolved`; `CommentView` expõe `accepted`. O feed `ALL`
filtrado por tipo aceita `resolved=true|false`. O limite de texto da dúvida é o padrão (1.200),
o mesmo do post comum: pergunta técnica precisa de espaço para código.

### FeedDistributionService

**Arquivo**: `src/main/java/com/socialcoisa/rede/feed/application/FeedDistributionService.java`

| Função | Descrição |
|---|---|
| `distribute(Post post)` | Distribui post para o feed do autor, amigos e amigos-de-amigos |
| `limitFanout(Set<UserId> recipients)` | Limita fanout ao máximo configurado |
| `applyTagBoost(FeedItem item, Set<String> userTags)` | Aumenta score se tags do post correspondem às do usuário |
| `calculateEngagementBoost(Post post)` | Calcula boost de score baseado em engajamento |

### Domain Objects

| Classe | Descrição |
|---|---|
| `Post` | Entidade principal: id, authorId, type, content, visibility, counters, status, createdAt |
| `PostId` | Value object para ID de post (`post_<uuid>`) |
| `UserId` | Value object para ID de usuário |
| `PostType` | Enum: `INSIGHT`, `ARTICLE`, `QUESTION`, `PROJECT`, `OPPORTUNITY`, `POLL` (enquete), ... |
| `Visibility` | Enum: `PUBLIC`, `CONNECTIONS`, `COMMUNITY` |
| `PostStatus` | Enum: `ACTIVE`, `DELETED` |
| `Comment` | Entidade: id, postId, authorId, parentCommentId, content, status |
| `CommentStatus` | Enum: `ACTIVE`, `DELETED` |
| `ReactionType` | Enum: `LIKE`, `LOVE`, `CONGRATS`, `INSIGHTFUL`, `CURIOUS` |
| `FeedItem` | Record: postId, authorId, score, createdAt |
| `FeedReason` | Enum: `AUTHOR`, `FRIEND`, `FRIEND_OF_FRIEND`, `TAG`, `TRENDING` |
| `FeedTab` | Enum: `FOR_YOU`, `FOLLOWING`, `ALL`, `DISCUSSIONS`, `PROJECTS`, `RECENT` |
| `Counters` | Record: reactions, comments, saves, shares |

### Ports (In)

| Interface | Método principal |
|---|---|
| `PublishPostUseCase` | `publish(PublishPostCommand)` |
| `GetFeedUseCase` | `getFeed(GetFeedQuery)` |
| `GetProfilePostsUseCase` | `getProfilePosts(GetProfilePostsQuery)` |
| `DeletePostUseCase` | `delete(DeletePostCommand)` |
| `BulkDeletePostsUseCase` | `delete(BulkDeletePostsCommand)` |
| `CommentOnPostUseCase` | `comment(CommentOnPostCommand)` |
| `GetCommentsUseCase` | `getComments(GetCommentsQuery)` |
| `ReactToPostUseCase` | `react(ReactToPostCommand)` |
| `SavePostUseCase` | `save(PostActionCommand)` / `removeSave(PostActionCommand)` |
| `SharePostUseCase` | `share(PostActionCommand)` |

### Ports (Out)

| Interface | Métodos principais |
|---|---|
| `PostRepository` | `save`, `findById`, `findByIds`, `findActiveByAuthors`, `findActiveByAuthor`, `findActiveAll`, `findActiveByType`, `findActiveByCommunity` |
| `CommentRepository` | `save`, `findById`, `deleteById`, `markDeleted`, `findActiveByPost`, `findPostIdsByAuthor` |
| `PostInteractionRepository` | `addReaction`, `removeReaction`, `addSave`, `removeSave`, `addShare`, `addCommentReaction`, `removeCommentReaction`, `findReactionsByPostId`, `findReactionsByCommentId`, `findSavedPostIdsByUserId`, `findReactionsByUserAndPostIds` |
| `IdGenerator` | `generate()` |
| `ConnectionGraphRepository` | `findFriends`, `findFriendsOfFriends`, `findUserTags` |
| `FeedCacheRepository` | `prepend`, `get`, `removeEverywhere` |
| `FeedSeenMarkerRepository` | `lastSeenAt`, `advance` (marcador "Você está em dia") |
| `AuditLogRepository` | `record` |
| `OutboxEventRepository` | `append` |

### Controllers

**FeedController**: `src/main/java/com/socialcoisa/rede/feed/adapters/in/web/FeedController.java`

| Função | Rota |
|---|---|
| `publish(...)` | POST /api/feed/posts |
| `feed(...)` | GET /api/feed |
| `userPosts(...)` | GET /api/users/{username}/posts |
| `delete(...)` | DELETE /api/feed/posts/{postId} |
| `bulkDelete(...)` | POST /api/feed/posts/bulk-delete |
| `comment(...)` | POST /api/feed/posts/{postId}/comments |
| `comments(...)` | GET /api/feed/posts/{postId}/comments |
| `deleteComment(...)` | DELETE /api/feed/posts/{postId}/comments/{commentId} |
| `communityNote(...)` | POST /api/feed/posts/{postId}/notes (nota de rodapé; vai para a moderação) |
| `communityNotes(...)` | GET /api/feed/posts/{postId}/notes (aprovadas + a do leitor) |
| `react(...)` | POST /api/feed/posts/{postId}/reactions |
| `removeReaction(...)` | DELETE /api/feed/posts/{postId}/reactions |
| `reactions(...)` | GET /api/feed/posts/{postId}/reactions |
| `save(...)` | POST /api/feed/posts/{postId}/saves |
| `removeSave(...)` | DELETE /api/feed/posts/{postId}/saves |
| `share(...)` | POST /api/feed/posts/{postId}/shares |
| `saved(...)` | GET /api/feed/saved |
| `reactToComment(...)` | POST /api/feed/posts/{postId}/comments/{commentId}/reactions |
| `commentReactions(...)` | GET /api/feed/posts/{postId}/comments/{commentId}/reactions |

**FeedSeenController**: `src/main/java/com/socialcoisa/rede/feed/adapters/in/web/FeedSeenController.java`

| Função | Rota |
|---|---|
| `seen(...)` | POST /api/feed/seen (avança o marcador "Você está em dia") |

### Marcador "Você está em dia"

Um ponto de parada explícito no feed ("você já viu tudo o que é novo desde a última visita"), em vez de
rolagem infinita. Uma linha por pessoa em `feed_seen_markers` (V214), lida e gravada por
`FeedSeenMarkerRepository` (`FeedSeenMarkerJdbcAdapter`).

- `GET /api/feed?tab=FOR_YOU` without `cursor` returns `lastSeenAt`: the marker **before** this visit (or
  `null`). Cursor pages and every other tab return `null` (maintainer decision: the marker belongs to
  "Para você" only). The front keeps the first page's value for the whole visit.
- `FOR_YOU` pages are date windows (`GetFeedService.forYou`): the `limit` newest visible posts, cursor =
  the oldest of them; the liked-topics boost reorders only inside the page.
- `POST /api/feed/seen {seenUntil}` é um único upsert com `greatest(...)`: o marcador nunca volta, mesmo
  com chamadas concorrentes ou fora de ordem, e o valor é limitado ao relógio do servidor (sem futuro).
- Front: on "Para você", posts newer than `lastSeenAt` go first (newest first), then the divider, then
  the rest in API order; `POST /api/feed/seen` with the newest `createdAt` once the person scrolls past it.

---

## 5. Profile (Perfil)

### ProfileService

**Arquivo**: `src/main/java/com/socialcoisa/rede/profile/application/ProfileService.java`

Implementa: `GetMeUseCase`, `GetUserProfileUseCase`, `UpdateProfileUseCase`

| Função | Descrição |
|---|---|
| `getMe(String userId)` | Retorna perfil completo com reputação |
| `getByUsername(String username)` | Retorna perfil por username |
| `getById(String userId)` | Retorna perfil por ID |
| `populateCounts(UserProfile profile)` | Calcula e seta pontuação de reputação |
| `search(String query)` | Busca perfis |
| `getRanking(int limit)` | Top usuários por reputação |
| `update(UpdateProfileCommand cmd)` | Atualiza campos do perfil, incluindo cidade/UF (`CityState`, os dois ou nenhum) e `showCity` (cidade no perfil público só por opção, padrão desligado) |

`ReputationRefreshWorker` percorre os IDs em ordem crescente por cursor, em lotes de até 500.
Cada rodada começa do início, e a falha de uma conta não impede as demais.

### ProfileExtensionService

**Arquivo**: `src/main/java/com/socialcoisa/rede/profile/application/ProfileExtensionService.java`

Implementa: `ManageProfileExtensionUseCase`

| Função | Descrição |
|---|---|
| `getExperiences(String userId)` | Lista experiências do usuário |
| `addExperience(String userId, Experience data)` | Adiciona experiência |
| `updateExperience(String userId, Long id, Experience data)` | Atualiza experiência |
| `removeExperience(String userId, Long id)` | Remove experiência |
| `getEducations(String userId)` | Lista formações |
| `addEducation(String userId, Education data)` | Adiciona formação |
| `updateEducation(String userId, Long id, Education data)` | Atualiza formação |
| `removeEducation(String userId, Long id)` | Remove formação |
| `getCertifications(String userId)` | Lista certificações |
| `addCertification(String userId, Certification data)` | Adiciona certificação |
| `updateCertification(String userId, Long id, Certification data)` | Atualiza certificação |
| `removeCertification(String userId, Long id)` | Remove certificação |
| `toExperienceView(Experience exp)` | Mapeia Experience para ExperienceView |
| `toEducationView(Education edu)` | Mapeia Education para EducationView |
| `toCertificationView(Certification cert)` | Mapeia Certification para CertificationView |

### RecommendationService

**Arquivo**: `src/main/java/com/socialcoisa/rede/profile/application/RecommendationService.java`

| Função | Descrição |
|---|---|
| `recommend(String recommenderId, String targetId, String comment)` | Cria recomendação de usuário |
| `remove(String recommenderId, String targetId)` | Remove recomendação |
| `listReceived(String userId)` | Lista recomendações recebidas |
| `listGiven(String userId)` | Lista recomendações dadas |
| `countReceived(String userId)` | Conta recomendações recebidas |

### Domain Objects

| Classe | Descrição |
|---|---|
| `UserProfile` | Entidade: id, username, name, headline, email, company, location, avatar, banner, bio, availability, portfolio, openToWork, isMentor, skills, goals, externalLinks, reputation |
| `Experience` | Entidade: id, title, company, location, description, currentlyHere, startDate, endDate, displayOrder |
| `Education` | Entidade: id, school, degree, field, description, currentlyHere, startDate, endDate, displayOrder |
| `Certification` | Entidade: id, name, issuer, description, issueDate, expirationDate, credentialUrl |
| `Recommendation` | Entidade: id, recommenderId, recommendedId, comment, createdAt |
| `UserProfileView` | View do profile para API |
| `UpdateProfileCommand` | Comando para atualização |

### Controllers

**ProfileController**: `src/main/java/com/socialcoisa/rede/profile/adapters/in/web/ProfileController.java`

| Função | Rota |
|---|---|
| `me(...)` | GET /api/me |
| `userById(...)` | GET /api/users/by-id/{userId} |
| `user(...)` | GET /api/users/{username} |
| `searchUsers(...)` | GET /api/users/search |
| `ranking(...)` | GET /api/ranking |
| `update(...)` | PATCH /api/me/profile |
| `getExperiences(...)` | GET /api/me/experiences |
| `addExperience(...)` | POST /api/me/experiences |
| `updateExperience(...)` | PUT /api/me/experiences/{id} |
| `removeExperience(...)` | DELETE /api/me/experiences/{id} |
| `getEducation(...)` | GET /api/me/education |
| `addEducation(...)` | POST /api/me/education |
| `updateEducation(...)` | PUT /api/me/education/{id} |
| `removeEducation(...)` | DELETE /api/me/education/{id} |
| `getCertifications(...)` | GET /api/me/certifications |
| `addCertification(...)` | POST /api/me/certifications |
| `updateCertification(...)` | PUT /api/me/certifications/{id} |
| `removeCertification(...)` | DELETE /api/me/certifications/{id} |

**RecommendationController**: `src/main/java/com/socialcoisa/rede/profile/adapters/in/web/RecommendationController.java`

| Função | Rota |
|---|---|
| `recommend(...)` | POST /api/recommendations/{targetId} |
| `remove(...)` | DELETE /api/recommendations/{targetId} |
| `received(...)` | GET /api/recommendations/received/{userId} |
| `given(...)` | GET /api/recommendations/given/{userId} |

### Persistence Adapters

**UserProfilePersistenceAdapter**: Implementa UserProfileRepository com JPA (save, findById, findAllByIds, findByUsername, findByEmail, existsByUsername, existsByEmail, count methods, searchByQuery, findTopByReputation)

**ProfileExtensionPersistenceAdapter**: CRUD para Experience, Education, Certification

**RecommendationPersistenceAdapter**: CRUD para Recommendation

---

## 6. Network (Conexões)

### NetworkService

**Arquivo**: `src/main/java/com/socialcoisa/rede/network/application/NetworkService.java`

| Função | Descrição |
|---|---|
| `requestConnection(String requesterId, String receiverId)` | Cria ou reativa solicitação de conexão, envia notificação |
| `notifyConnectionRequest(String requesterId, String receiverId)` | Envia notificação de solicitação |
| `acceptConnection(String userId, String requesterId)` | Aceita conexão pendente |
| `removeConnection(String userId, String targetUserId)` | Remove/soft-delete conexão |
| `getConnectionState(String userId, String targetUserId)` | Retorna status (PENDING, ACCEPTED, REMOVED, BLOCKED, NONE) e `requestedByMe` (pedido pendente enviado por quem consulta) |
| `getConnections(String userId)` | Conexões aceitas |
| `getPendingRequests(String userId)` | Solicitações pendentes |
| `contarSolicitacoesRecebidasVisiveis(String userId)` | Conta pedidos recebidos visíveis no banco |
| `countConnections(String userId)` | Conta conexões aceitas |
| `getSuggestions(String userId, int limit)` | Sugere conexões baseadas em conexões mútuas |
| `findFriends(UserId userId)` | Retorna IDs dos amigos (para feed) |
| `findFriendsOfFriends(UserId userId)` | Retorna IDs de amigos-de-amigos (para feed) |
| `findUserTags(UserId userId)` | Retorna skills do usuário como tags |

### ConnectionPersistenceAdapter

**Arquivo**: `src/main/java/com/socialcoisa/rede/network/adapters/out/persistence/ConnectionPersistenceAdapter.java`

| Função | Descrição |
|---|---|
| `save(UserConnection)` | Salva conexão |
| `findBetweenUsers(String userA, String userB)` | Busca conexão entre dois usuários |
| `findConnections(String userId, ConnectionStatus status)` | Conexões por status |
| `findRequests(String userId, ConnectionStatus status)` | Solicitações recebidas |
| `countByUserAndStatus(String userId, ConnectionStatus status)` | Conta por status |
| `existsActiveConnection(String userId, String targetUserId)` | Verifica se conexão ativa existe |
| `findAcceptedFriendIds(UserId userId)` | Retorna set de IDs de amigos |
| `findSuggestions(String userId, int limit)` | Sugestões via native query |
| `countMutualConnections(String userIdA, String userIdB)` | Conta conexões mútuas |

### Domain Objects

| Classe | Descrição |
|---|---|
| `UserConnection` | Entidade: id, requesterUserId, receiverUserId, status, createdAt, acceptedAt, removedAt |
| `ConnectionStatus` | Enum: `PENDING`, `ACCEPTED`, `BLOCKED` |
| `ConnectionSuggestion` | Record: suggestedUserId, mutualConnections, name, headline, avatar |

### NetworkContractController

**Arquivo**: `src/main/java/com/socialcoisa/rede/network/adapters/in/web/NetworkContractController.java`

| Função | Rota |
|---|---|
| `users(...)` | GET /api/network/users |
| `suggestions(...)` | GET /api/network/suggestions |
| `summary(...)` | GET /api/network/summary |
| `requests(...)` | GET /api/network/requests |
| `connect(...)` | POST /api/network/connections/{targetUserId} |
| `accept(...)` | PUT /api/network/connections/{targetUserId}/accept |
| `status(...)` | GET /api/network/connections/{targetUserId}/status |
| `remove(...)` | DELETE /api/network/connections/{targetUserId} |

---

## 7. Media (Mídia)

### MediaService

**Arquivo**: `src/main/java/com/socialcoisa/rede/media/application/MediaService.java`

Implementa: `CreateMediaUploadUseCase`, `GetMediaAssetUseCase`, `GetMediaSummariesUseCase`, `RequestMediaDeletionUseCase`, `RequestPostMediaDeletionUseCase`, `ValidateMediaOwnershipUseCase`

| Função | Descrição |
|---|---|
| `createUpload(CreateMediaUploadCommand cmd)` | Cria contrato de upload (media_asset com status PENDING) |
| `getMedia(String mediaId)` | Retorna metadados da mídia (URL do CDN, `width`/`height`) |
| `visibleByIds(Collection<String> mediaIds)` | `MediaSummaryView` (id, cdnUrl, mimeType, width, height) das mídias não removidas, por id, em UMA consulta. O feed (`GetFeedService.enrich`), publicar/editar/restaurar post e os posts de grupo chamam uma vez por página e preenchem `media` na ordem de `mediaIds` |
| `requestDeletion(RequestMediaDeletionCommand cmd)` | Solicita deleção de uma mídia |
| `requestPostMediaDeletion(UserId ownerId, PostId postId, List<String> mediaIds)` | Solicita deleção de mídias associadas a um post |
| `validateOwnedBy(UserId userId, List<String> mediaIds)` | Valida que todas as mídias pertencem ao usuário |
| `requestDeletion(MediaAsset media, PostId postId)` | Cria job de deleção interno |
| `findMedia(String mediaId)` | Busca mídia ou lança 404 |
| `validate(CreateMediaUploadCommand cmd)` | Valida parâmetros de upload (fileName, mimeType, sizeBytes) |

### MediaDimensionsService / MediaDimensionsBackfillWorker

**Arquivos**: `media/application/MediaDimensionsService.java`, `media/application/MediaDimensionsBackfillWorker.java`

| Função | Descrição |
|---|---|
| `recordUploaded(MediaAsset, byte[])` | Chamado pelo `PUT /storage/{key}` com os bytes já limpos: lê largura/altura só do cabeçalho (`ImageDecoding.displayDimensions`, sem decodificar o bitmap) e grava. Só imagens; falha de leitura não derruba o upload (fica `null`) |
| `backfill(int batchSize)` | Rodada do backfill: imagens no S3, não removidas, sem `width`, fora da janela de upload (1h) e com menos de 3 tentativas. Lê só o primeiro 1MB do objeto (Range); leitura que falha soma `dimension_attempts` |
| `MediaDimensionsBackfillWorker.run()` | Agendado (`rede.media.dimensions.backfill.*`, ligado por padrão, lote 20, a cada 60s) |

### MediaDeletionWorker

**Arquivo**: `src/main/java/com/socialcoisa/rede/media/application/MediaDeletionWorker.java`

| Função | Descrição |
|---|---|
| `processPendingJobs()` | Scheduled task: processa jobs de deleção pendentes (purge CDN + delete object) |

### Domain Objects

| Classe | Descrição |
|---|---|
| `MediaAsset` | Entidade: id, ownerId, fileName, mimeType, sizeBytes, purpose, objectKey, cdnUrl, status, deleteStatus, width, height (pixels exibidos; V236), dimensionAttempts |
| `MediaStatus` | Enum: `PENDING`, `READY`, `FAILED` (hoje todo asset fica `PENDING`: nenhum fluxo grava outro valor) |
| `MediaDeleteStatus` | Enum: `NONE`, `REQUESTED`, `DELETED` |
| `MediaDeletionJob` | Entidade: id, mediaId, postId, ownerId, status, attempts |
| `MediaAssetView` | View de `GET /media/{id}`: id, ownerId, fileName, mimeType, size, purpose, objectKey, cdnUrl, status, deleteStatus, createdAt, expiresAt, deletedAt, width, height |
| `MediaSummaryView` | Anexo embutido no post (`media`): id, cdnUrl, mimeType, width, height |
| `MediaUploadView` | View: mediaId, cdnUrl, uploadUrl, status |

### Storage Gateways

**DevMediaStorageGateway**: Implementação dev (no-op)

**DevStorageUrlFactory**: Gera URLs `/dev/cdn/...` e `/dev/uploads/...`

**ImageKitMediaStorageGateway**: Gateway real ImageKit

| Função | Descrição |
|---|---|
| `purgeCdn(MediaAsset)` | Chama API de purge do ImageKit |
| `deleteObject(MediaAsset)` | Chama API de delete do ImageKit |

**ImageKitStorageUrlFactory**: Gera URLs para ImageKit

| Função | Descrição |
|---|---|
| `objectKey(MediaAsset)` | `uploads/{mediaId}/{fileName}` |
| `cdnUrl(MediaAsset)` | URL de CDN para ImageKit |
| `uploadUrl(MediaAsset)` | URL de upload para ImageKit |

### MediaContractController

**Arquivo**: `src/main/java/com/socialcoisa/rede/media/adapters/in/web/MediaContractController.java`

| Função | Rota |
|---|---|
| `upload(...)` | POST /api/media/uploads |
| `media(...)` | GET /api/media/{mediaId} |
| `delete(...)` | DELETE /api/media/{mediaId} |

---

## 8. Communities (Comunidades)

### CommunityService

**Arquivo**: `src/main/java/com/socialcoisa/rede/communities/application/CommunityService.java`

| Função | Descrição |
|---|---|
| `create(name, description, topic, cover, avatar, city, state, userId)` | Cria comunidade com criador como ADMIN; cidade/UF opcionais (os dois ou nenhum) |
| `update(communityId, name, description, topic, cover, avatar, bannerHtml, city, state, userId)` | Atualiza comunidade (apenas o dono); cidade/UF ausentes mantêm, vazias limpam |
| `join(String communityId, String userId)` | Usuário entra na comunidade como MEMBER |
| `leave(String communityId, String userId)` | Usuário sai da comunidade; se ADMIN, transfere ou deleta |
| `list(topic, query, city, state, before, limit)` | Lista comunidades; filtros por tópico, texto e lugar (cidade sem acento via `city_key`) |
| `listLocal(CityState viewerPlace, int limit)` | Comunidades da UF do perfil: mesma cidade primeiro, depois o estado, por membros; vazio sem cidade |
| `getById(String communityId)` | Busca comunidade por ID |
| `isMember(String communityId, String userId)` | Verifica se é membro |
| `countMembers(String communityId)` | Conta membros |
| `findMembers(String communityId)` | Lista membros |

### CommunityPersistenceAdapter

| Função | Descrição |
|---|---|
| CRUD para `Community` e `CommunityMember` via JPA |

### Domain Objects

| Classe | Descrição |
|---|---|
| `Community` | Entidade: id, name, description, topic, cover, avatar, bannerHtml, place (`CityState`, opcional), createdBy |
| `CommunityMember` | Entidade: communityId, userId, role |
| `MemberRole` | Enum: `ADMIN`, `MODERATOR`, `MEMBER` |

### CommunityContractController

**Arquivo**: `src/main/java/com/socialcoisa/rede/communities/adapters/in/web/CommunityContractController.java`

| Função | Rota |
|---|---|
| `communities(...)` | GET /api/communities (`topic`, `q`, `city`, `state`, `cursor`) |
| `local(...)` | GET /api/communities/local (sessão) |
| `community(...)` | GET /api/communities/{communityId} |
| `create(...)` | POST /api/communities |
| `update(...)` | PATCH /api/communities/{communityId} |
| `join(...)` | POST /api/communities/{communityId}/members |
| `leave(...)` | DELETE /api/communities/{communityId}/members |
| `members(...)` | GET /api/communities/{communityId}/members |
| `communityFeed(...)` | GET /api/communities/{communityId}/feed |

---

## 9. Jobs (Vagas)

### JobService

**Arquivo**: `src/main/java/com/socialcoisa/rede/jobs/application/JobService.java`

| Função | Descrição |
|---|---|
| `create(String title, String company, String logo, String location, String type, String level, String salary, List<String> skills, String postedBy)` | Cria vaga (requer reputação >= 300) |
| `update(String jobId, ...)` | Atualiza vaga (apenas owner) |
| `delete(String jobId, String userId)` | Deleta vaga (apenas owner) |
| `apply(String jobId, String userId)` | Candidata-se a vaga |
| `save(String jobId, String userId)` | Salva/bookmark vaga |
| `removeSave(String jobId, String userId)` | Remove vaga salva |
| `list(String type, String level, int limit)` | Lista vagas com filtros |
| `getById(String jobId)` | Busca vaga por ID |

### Domain Objects

| Classe | Descrição |
|---|---|
| `Job` | Entidade: id, title, company, logo, location, type, level, salary, skills, postedBy |

### JobController / JobApplicationController

A superfície `/api/jobs/**` (antes num único `JobContractController`) é hoje dois arquivos, um por
lado do contrato; os tipos de resposta ficam em `JobContractViews`.

| Arquivo | Papel | Rota |
|---|---|---|
| `JobController` | a VAGA | POST /api/jobs, GET /api/jobs, GET/PUT/DELETE /api/jobs/{jobId}, /close, /reopen, /deadline, /mine, /saved, /companies, /platforms |
| | vagas externas | POST /api/jobs/external, /external/mine, /external/{externalJobId}, /external/{externalJobId}/application, /external/applications/mine |
| `JobApplicationController` | candidaturas | POST/GET /api/jobs/{jobId}/applications, /applications/mine, /applications, /draft, /{applicationId} (PATCH), /journey |
| | entrevista | /api/jobs/{jobId}/applications/{applicationId}/interview |
| | favoritas | POST/DELETE /api/jobs/{jobId}/saves |

### Processo seletivo (ATS)

Etapas configuráveis por vaga (`selection_stages`), histórico de movimentos
(`stage_movements` — a etapa atual é o destino do último movimento), notas internas
(`stage_notes`, nunca expostas ao candidato) e board por etapa. Entrevistas entram na agenda
central pela origem `JOB_INTERVIEW`. Cada candidatura tem no máximo uma entrevista agendada
(índice único em `job_interviews.active_application_id`, V340) e guarda quantas canceladas o
processo tiver: cancelar libera a candidatura para uma entrevista nova.

| Classe | Papel |
|---|---|
| `SelectionProcessController` | `/jobs/{jobId}/process/**` — etapas, board, movimentos e notas |
| `SelectionProcessService` | Etapas, movimentos, notas e board; autoriza pelo autor da vaga |
| `RecruitmentHubController` / `RecruitmentHubService` | `GET /jobs/recruitment` — minhas vagas com o funil |
| `JobInterviewService` | Agenda a entrevista e escreve nas duas agendas pela origem |

Detalhes em [`SELECTION_PROCESS.md`](SELECTION_PROCESS.md).

---

## 10. Events (Eventos)

### EventService

**Arquivo**: `src/main/java/com/socialcoisa/rede/events/application/EventService.java`

| Função | Descrição |
|---|---|
| `create(title, date, time, format, host, cover, streamUrl, location, recurrence, city, state, userId)` | Cria evento (avulso ou ritual recorrente); cidade/UF opcionais, recusadas em evento `ONLINE` |
| `changeRecurrence(String eventId, String recurrence, String userId)` | Liga/troca/desliga a recorrência da série (só o dono) |
| `delete(String eventId, String userId, boolean admin)` | Apaga o evento; se for de uma série, encerra a série |
| `attend(String eventId, String userId)` | Confirma presença |
| `cancelAttendance(String eventId, String userId)` | Cancela presença |
| `list(format, city, state, before, limit, includePast, recurringOnly)` | Lista eventos com filtro de formato, de recorrência e de lugar (com `state`/`city`, só os não online daquele lugar) |
| `getById(String eventId)` | Busca evento por ID |
| `countAttendees(String eventId)` | Conta participantes |

### EventRecurrenceService

**Arquivo**: `src/main/java/com/socialcoisa/rede/events/application/EventRecurrenceService.java`

Rituais: a ocorrência mais recente de uma série, depois de terminar, agenda a próxima uma única vez
(`uk_events_series_date` em `(series_id, date)`) e avisa quem confirmou presença
(`EVENT_NEXT_OCCURRENCE`). Presença não é copiada. A série para quando o dono sai da rede (conta
excluída ou sancionada) ou o evento cai na moderação de texto. Cron por propriedade
(`rede.events.recurrence.enabled|cron|zone`, padrão de hora em hora em `America/Sao_Paulo`).

| Função | Descrição |
|---|---|
| `scheduledSpawn()` | Execução agendada (respeita `rede.events.recurrence.enabled`) |
| `spawnNextOccurrences()` | Cria as próximas ocorrências; idempotente, cada série falha sozinha |
| `nextOccurrenceDate(Event)` | Data da ocorrência seguinte (exposta como `nextOccurrenceDate`) |

A ocorrência nova herda cidade/UF da anterior (o encontro segue no mesmo lugar e no filtro por cidade).

### Domain Objects

| Classe | Descrição |
|---|---|
| `Event` | Entidade: id, title, date, time, format, host, cover, streamUrl, location, place (`CityState`, opcional), createdBy, recurrence, seriesId |
| `EventRecurrence` | `NONE`, `WEEKLY`, `BIWEEKLY`, `MONTHLY`; calcula a próxima data (mensal ancorada na 1ª ocorrência) |
| `EventAttendee` | Entidade: eventId, userId |

### EventContractController

**Arquivo**: `src/main/java/com/socialcoisa/rede/events/adapters/in/web/EventContractController.java`

| Função | Rota |
|---|---|
| `events(...)` | GET /api/events |
| `event(...)` | GET /api/events/{eventId} |
| `create(...)` | POST /api/events |
| `attend(...)` | POST /api/events/{eventId}/attendees |
| `cancel(...)` | DELETE /api/events/{eventId}/attendees |
| `changeRecurrence(...)` | PATCH /api/events/{eventId}/recurrence |

---

## 11. Mentoring (Mentoria)

### MentorService

**Arquivo**: `src/main/java/com/socialcoisa/rede/mentoring/application/MentorService.java`

| Função | Descrição |
|---|---|
| `create(String userId, String expertise, double price)` | Registra como mentor (com `meetingUrl` opcional) |
| `update(String mentorId, String expertise, Double price)` | Atualiza perfil de mentor |
| `createSlot(String mentorId, Instant startsAt, Instant endsAt)` | Cria horário disponível |
| `scheduleSession(String mentorId, String menteeId, String slotId, String message)` | Agenda sessão; com `sparksPrice` o valor do mentorado vai para o escrow no ato (sem saldo, a inscrição falha e o horário continua livre) |
| `completeSession(...)` / `cancelSession(...)` | Conclusão libera o escrow (−10% de taxa); cancelamento devolve integral |
| `completeFinishedSessions()` | Worker de 5 min (e a leitura das duas agendas): sessão cujo horário terminou vira `COMPLETED` e sai das próximas — sem mexer no escrow |
| `settleExpiredSessions()` | Worker horário: sete dias depois do fim do horário, libera o escrow sem depender da confirmação do mentor (também as sessões que o relógio já concluiu) |
| `delete(String mentorId, String userId)` | Remove perfil de mentor |
| `list(String expertise, int limit)` | Lista mentores, filtro por expertise |
| `getById(String mentorId)` | Busca mentor por ID |
| `getSlots(String mentorId)` | Lista horários do mentor |
| `roomUrlFor(MentorSession)` | Link externo da sessão só em `CUSTOM`; nos modos nativos devolve nulo (a sala é uma chamada P2P) |
| `mentorRoomSlug(Mentor)` | Slug da sala fixa (`ENOIS_PERMANENT`), para o painel do mentor |

### Salas da mentoria (nativas)

A sala é uma chamada P2P nativa, a mesma das chamadas ([`CHAMADAS.md`](CHAMADAS.md)). Em
`ENOIS_SESSION` (padrão) cada sessão tem a sua chamada (`mentoring_session_id`), criada ou
reaproveitada no `join`; em `ENOIS_PERMANENT` o mentor tem uma chamada fixa (`mentoring_mentor_id`)
reaproveitada nas sessões; em `CUSTOM` vale o link externo (`meetingUrl`, https), que abre em outra
aba e não cria chamada nativa. Entrar é `POST /mentors/{id}/sessions/{sessionId}/join`: o backend
confere o vínculo de mentor ou mentorado, exige a sessão `SCHEDULED` (cancelada/concluída → `409
SESSION_CANCELLED`/`SESSION_COMPLETED`) e devolve `{sessionId, roomMode, roomUrl, call}`, com
`call` sendo o `JoinView` P2P (ICE, sinalização, roster, host lógico). Não há JWT nem gateway
externo; a autorização e a sinalização passam pelo próprio Énóis.

| Classe | Papel |
|---|---|
| `MentoringRooms` | Resolve o link externo só em `CUSTOM` e os slugs das salas nativas (`rede-mentoria-…`, `rede-mentor-…`) |
| `MentoringCallLookup` / `MentoringCallLookupAdapter` | Sessão/mentor e audiência da sala de mentoria (participante, sessão aberta/permanente) |
| `RoomMode` | `ENOIS_SESSION` (padrão), `ENOIS_PERMANENT` (chamada fixa do mentor) ou `CUSTOM` (link externo); valores antigos `EPAPO_*`/`JITSI_*` são lidos como `ENOIS_*` (`RoomMode.fromStored`) |

A migração V428 normaliza valores antigos (`EPAPO_*`/`JITSI_*` → `ENOIS_*`) e limpa `room_url` das
sessões nativas. O "entrar por telefone" (dial-in) não existe mais.

### Domain Objects

| Classe | Descrição |
|---|---|
| `Mentor` | Entidade: user, expertise, rating, sessionsCount, price, meetingUrl (sala externa https opcional só em `CUSTOM`), roomMode + roomSlug (sala fixa nativa em `ENOIS_PERMANENT`), sparksPrice (milésimos de faísca por sessão; null = não aceita faíscas) |
| `MentorSlot` | Entidade: mentor, startsAt, endsAt, available |
| `MentorSession` | Entidade: mentor, mentee, slot, message, status, priceSparks (valor retido no escrow), settledAt (quando o valor foi pago/devolvido; null = ainda no escrow), roomMode + roomSlug congelados no agendamento |
| `MentorAvailability` | Regra semanal: mentorId, dayOfWeek (1=segunda..7=domingo), timeOfDay ("HH:mm") |
| `SessionStatus` | Enum: `SCHEDULED`, `COMPLETED`, `CANCELLED` |

### MentoringContractController

**Arquivo**: `src/main/java/com/socialcoisa/rede/mentoring/adapters/in/web/MentoringContractController.java`

| Função | Rota |
|---|---|
| `mentors(...)` | GET /api/mentors |
| `mentor(...)` | GET /api/mentors/{mentorId} |
| `slots(...)` | GET /api/mentors/{mentorId}/slots |
| `create(...)` | POST /api/mentors (aceita `sparksPrice` em milésimos de faísca) |
| `update(...)` | PATCH /api/mentors/{mentorId} |
| `delete(...)` | DELETE /api/mentors/{mentorId} |
| `createSlot(...)` | POST /api/mentors/{mentorId}/slots |
| `session(...)` | POST /api/mentors/{mentorId}/sessions |
| `sessions(...)` | GET /api/mentors/{mentorId}/sessions — agenda do mentor (só o dono): quem se inscreveu, horário, mensagem e status; sessão cujo horário terminou volta como `COMPLETED` |
| `availability(...)` | GET /api/mentors/{mentorId}/availability — regras semanais do dono (dia 1..7 + horários HH:mm) |
| `saveAvailability(...)` | PUT /api/mentors/{mentorId}/availability — substitui as regras, gera horários por 28 dias (fuso America/Sao_Paulo, duração 60 min) e retira horários livres que saíram das regras; horário reservado nunca é tocado |
| `mySessions(...)` | GET /api/mentors/sessions/mine — o que EU agendei: mentor, horário, valor retido, status e sala; sessão cujo horário terminou volta como `COMPLETED` |
| `completeSession(...)` | POST /api/mentors/{mentorId}/sessions/{sessionId}/complete — só o dono; libera o escrow para o mentor menos os 10% da plataforma |
| `cancelSession(...)` | POST /api/mentors/{mentorId}/sessions/{sessionId}/cancel — reembolso integral; o mentorado cancela até o horário começar, o mentor até a conclusão; horário futuro volta para a agenda |
| `room(...)` | GET /api/mentors/{mentorId}/room — modo da sala, link e slug para o painel do mentor |
| `join(...)` | POST /api/mentors/{mentorId}/sessions/{sessionId}/join — só participante: devolve `{sessionId, roomMode, roomUrl, call}` (chamada P2P nativa) ou `roomUrl` externo e `call: null` em `CUSTOM`; sessão cancelada/concluída → `409` |

---

## 12. Messaging (Mensagens)

### MessagingService

**Arquivo**: `src/main/java/com/socialcoisa/rede/messaging/application/MessagingService.java`

| Função | Descrição |
|---|---|
| `createConversation(String kind, String title, String createdBy, List<String> participantIds)` | Cria conversa com participantes |
| `sendMessage(String conversationId, String senderId, String text)` | Envia mensagem e notifica os participantes que não estão com a conversa aberta: uma notificação contada por conversa (grupo `conversation:{id}`) e um push por mensagem com `tag` = o grupo, que substitui o anterior no aparelho |
| `markRead(String conversationId, String userId)` | Marca conversa como lida para o usuário, junto com as notificações que apontam para ela |
| `viewing(String conversationId, String userId)` / `leftConversation(...)` | Conversa aberta na tela / saiu da tela (`ConversationViewers`, em memória, TTL 45s) |
| `listConversations(String userId)` | Lista conversas do usuário |
| `isParticipant(String conversationId, String userId)` | Verifica se é participante |
| `getConversation(String conversationId)` | Busca conversa por ID |
| `getParticipants(String conversationId)` | Lista participantes |
| `countUnread(String conversationId, String userId)` | Conta mensagens não lidas |
| `getMessages(String conversationId, Instant cursor, int limit)` | Lista mensagens com cursor |
| `hideMessages(String conversationId, String userId, List<String> messageIds)` | Valida o lote e oculta mensagens somente para o solicitante |
| `getLastMessageText(String conversationId)` | Texto da última mensagem |
| `getLastMessageTime(String conversationId)` | Timestamp da última mensagem |
| `addReaction(String messageId, String userId, String reactionType)` | Adiciona/toggle reação em mensagem |
| `getReactions(String messageId)` | Lista reações da mensagem |

### ConversationReachPolicy

Quem pode alcançar quem numa conversa. As regras olham o estado **atual** das pessoas e rodam ao
abrir uma conversa, ao reabrir uma existente (DM, candidatura, serviço, freela, DM corporativa) e
a cada mensagem enviada, não só na criação:

- bloqueio em qualquer sentido entre quem envia e quem recebe: 403 `USER_BLOCKED` (em `GROUP` o
  bloqueio entre dois membros não silencia o grupo);
- menor de idade só é alcançado por quem tem conexão aceita com ele: 403 `MINOR_DM_RESTRICTED`
  (conversas `JOB` e `SERVICE` ficam fora, porque nascem de uma ação do próprio menor).

### Domain Objects

| Classe | Descrição |
|---|---|
| `Conversation` | Entidade: id, kind (DIRECT/GROUP), title, createdBy |
| `ConversationParticipant` | Entidade: conversationId, userId, role (OWNER/ADMIN/MEMBER), lastReadAt |
| `Message` | Entidade: id, conversationId, senderId, text, createdAt |

O papel `OWNER` é **derivado** de `Conversation.createdBy` e não é gravado: a coluna
`conversation_participants.role` (V370) guarda a promoção a `ADMIN`, e quem não tem valor
gravado é `MEMBER`. Guardar o dono em dois lugares deixaria a linha do participante e a conversa
discordarem sobre quem manda no grupo.

### ConversationGroupService

**Arquivo**: `src/main/java/com/socialcoisa/rede/messaging/application/ConversationGroupService.java`

Gestão do grupo de chat (issue #915): quem participa, quem administra, e a concessão do histórico
a quem entrou depois. Fica num serviço próprio porque `MessagingService` já carrega o contrato
inteiro da conversa e o painel de grupo tem guardas diferentes (só dono ou administrador mexe).

| Função | Descrição |
|---|---|
| `listParticipants(conversationId, actorId)` | Participantes com o papel de cada um (`OWNER`/`ADMIN`/`MEMBER`) |
| `addParticipant(conversationId, actorId, targetId)` | Convida alguém (dono ou administrador), passando pelas mesmas regras de alcance da criação da conversa; notifica e avisa osstreams |
| `removeParticipant(conversationId, actorId, targetId)` | Remove alguém: apaga a linha, revoga a chave da conversa guardada no servidor, notifica; o dono é protegido e o administrador não remove outro administrador |
| `changeRole(conversationId, actorId, targetId, role)` | Promove a `ADMIN` ou rebaixa a `MEMBER` — só o dono |
| `grantHistoryKeys(conversationId, actorId, targetId, keys)` | Acrescenta ao mapa de chaves de cada mensagem a chave cifrada da pessoa que entrou depois (chave chega pronta: o servidor não decifra); devolve quantas mensagens receberam a chave |

A concessão de histórico é o que faz quem entra depois ver o grupo inteiro: a chave de cada
mensagem antiga é gerada pelo aparelho de quem administra e entregue já cifrada para a chave
pública da pessoa nova. O servidor só guarda a cópia cifrada, sem tocar nas chaves de quem já
estava no grupo e sem reescrever as mensagens que já têm a chave.

### ConversationGroupAdminController

**Arquivo**: `src/main/java/com/socialcoisa/rede/messaging/adapters/in/web/ConversationGroupAdminController.java`

| Função | Rota |
|---|---|
| `participants(...)` | GET /api/conversations/{conversationId}/group/participants |
| `addParticipant(...)` | POST /api/conversations/{conversationId}/group/participants |
| `removeParticipant(...)` | DELETE /api/conversations/{conversationId}/group/participants/{userId} |
| `changeRole(...)` | PATCH /api/conversations/{conversationId}/group/participants/{userId} |
| `grantHistoryKeys(...)` | POST /api/conversations/{conversationId}/group/participants/{userId}/history-keys |

As rotas de escrita exigem chave de idempotência. A remoção responde 200 com
`{"status":"REMOVED"}` (e não 204) porque a resposta de comando precisa ter corpo para ser
repetida no replay da idempotência.

### ConversationTopicService e ConversationTopicController

**Arquivo**: `src/main/java/com/socialcoisa/rede/messaging/application/ConversationTopicService.java`

Tópicos do grupo de conversa (issue #915): organizam as mensagens por assunto. Qualquer
participante lê; dono ou administrador criam, renomeam, arquivam e reordenam — a mesma derivação de
papel da gestão de participantes (dono = criador da conversa). O tópico pertence a uma conversa e a
mensagem confere isso antes de gravar, porque o id existir não basta.

| Função | Descrição |
|---|---|
| `listTopics(conversationId, actorId)` | Tópicos da conversa, na ordem do grupo |
| `createTopic(conversationId, actorId, name)` | Cria (até 30 por grupo, nome único, até 60 caracteres) |
| `renameTopic(...)` | Renomeia; nome nulo mantém |
| `archiveTopic(...)` | Para de receber mensagem nova; o histórico continua legível |
| `reorderTopics(conversationId, actorId, orderedTopicIds)` | A lista enviada precisa ser a lista inteira |
| `requireUsableTopic(conversationId, rawTopicId)` | Confere o tópico de uma mensagem nova: da conversa e aberto; devolve `null` sem tópico |

**Arquivo**: `src/main/java/com/socialcoisa/rede/messaging/adapters/in/web/ConversationTopicController.java`

| Função | Rota |
|---|---|
| `list(...)` | GET /api/conversations/{conversationId}/group/topics |
| `create(...)` | POST /api/conversations/{conversationId}/group/topics |
| `rename(...)` | PATCH /api/conversations/{conversationId}/group/topics/{topicId} |
| `archive(...)` | POST /api/conversations/{conversationId}/group/topics/{topicId}/archive |
| `reorder(...)` | POST /api/conversations/{conversationId}/group/topics/reorder |

A mensagem guarda o tópico em `messages.topic_id` (V371, nula fora de tópico e em todas as
mensagens anteriores) e `GET .../messages?topicId=` filtra na consulta, junto com o cursor e o
"apagar para mim".

### MessagingContractController

**Arquivo**: `src/main/java/com/socialcoisa/rede/messaging/adapters/in/web/MessagingContractController.java`

| Função | Rota |
|---|---|
| `conversations(...)` | GET /api/conversations |
| `search(...)` | GET /api/conversations/search |
| `conversation(...)` | GET /api/conversations/{conversationId} |
| `messages(...)` | GET /api/conversations/{conversationId}/messages |
| `hideMessages(...)` | POST /api/conversations/{conversationId}/messages/hide |
| `send(...)` | POST /api/conversations/{conversationId}/messages |
| `read(...)` | POST /api/conversations/{conversationId}/read |
| `viewing(...)` | POST /api/conversations/{conversationId}/viewing |
| `leftConversation(...)` | DELETE /api/conversations/{conversationId}/viewing |
| `create(...)` | POST /api/conversations |
| `reactToMessage(...)` | POST /api/conversations/{conversationId}/messages/{messageId}/reactions |
| `listMessageReactions(...)` | GET /api/conversations/{conversationId}/messages/{messageId}/reactions |

A ocultação afeta somente o solicitante e aceita mensagens da conversa informada. Seleções
inválidas são rejeitadas integralmente. A operação exige autenticação e chave de idempotência.

---

## 13. Notifications (Notificações)

### NotificationService

**Arquivo**: `src/main/java/com/socialcoisa/rede/notifications/application/NotificationService.java`

| Função | Descrição |
|---|---|
| `create(String userId, String kind, String actorId, String title, String body, String href, String ctaLabel)` | Cria notificação |
| `createGrouped(userId, kind, groupKey, actorId, title, body, groupedBody, href, ctaLabel)` | Agrupa com a notificação NÃO lida do mesmo alvo (`groupKey`): a pessoa mais recente lidera, `actorCount` cresce (a mesma pessoa não conta duas vezes), o texto vira "Ana e mais 14 pessoas reagiram ao seu post." e ela volta ao topo; com mais de uma pessoa o `href` vira o do agrupado (no post: `?reacoes=1`, que abre a lista de quem reagiu). Só a primeira gera push. Depois de lida, a próxima reação abre outra. Usado em `NEW_REACTION` (`NEW_REACTION:post:{id}`) e `COMMENT_REACTION` (`COMMENT_REACTION:comment:{id}`); colunas `group_key` e `actor_count` (V220). A API devolve `actorCount`. |
| `createCounted(userId, kind, groupKey, actorId, title, body, countedBody, href, ctaLabel)` | Como `createGrouped`, mas toda chamada conta (não só pessoa nova): a notificação NÃO lida do `groupKey` vira "3 novas publicações em X" (`countedBody` do novo total), volta ao topo e não gera push; `actorCount` guarda o número de eventos. Depois de lida, a próxima abre outra. Usado em `GROUP_NEW_POST` (`GROUP_NEW_POST:group:{id}`). |
| `markRead(String notificationId, String userId)` | Marca como lida |
| `markAllRead(String userId)` | Marca todas como lidas |
| `list(String userId, int limit)` | Lista notificações |
| `unreadSummary(userId, context, hiddenActorIds)` | Unread count per area (`NotificationModule`) and per community (`byCommunity`), from one `GROUP BY kind, actor, href` query over the unread rows (hidden actors, messages and connection requests are dropped, hrefs resolved by `NotificationPlaces`), plus `eventsToday` (0 in the professional context) |

### NotificationPlaces

**Arquivo**: `src/main/java/com/socialcoisa/rede/notifications/application/NotificationPlaces.java`

| Função | Descrição |
|---|---|
| `resolve(hrefs)` | Read-time enrichment by href: `place` (community or group) and `eventDate`. `NotificationTarget.of(href)` reads `/comunidades/{id}`, `/api/feed/posts/{id}`, `/grupos/{slug}` and `/eventos?evento={id}`; `NotificationPlaceRepository` (plain SQL over the communities, posts, groups and events tables, like the weekly digest) runs one query per kind of target for the whole set. Deleted communities and events and closed groups resolve to null |
| `eventsToday(userId)` | Confirmed events (`WeeklyDigestRepository.attendingEvents`) whose date is today in America/Sao_Paulo |

### NotificationOutboxEventHandler

**Arquivo**: `src/main/java/com/socialcoisa/rede/notifications/application/NotificationOutboxEventHandler.java`

| Função | Descrição |
|---|---|
| `handle(String eventType, String aggregateId, String payload)` | Processa evento outbox e cria notificação |
| `handlePostCommented(String payload)` | Cria notificação de comentário |
| `handlePostReacted(String payload)` | Cria notificação de reação |
| `extractValue(String json, String key)` | Extrai valor simples de JSON string |

### Domain Objects

| Classe | Descrição |
|---|---|
| `Notification` | Entidade: id, userId, kind, actorId, title, body, href, ctaLabel, read, createdAt |

### NotificationContractController

**Arquivo**: `src/main/java/com/socialcoisa/rede/notifications/adapters/in/web/NotificationContractController.java`

| Função | Rota |
|---|---|
| `notifications(...)` | GET /api/notifications (each item has `module` from `NotificationModule.of(kind)`, plus `place` and `eventDate` from `NotificationPlaces`) |
| `read(...)` | POST /api/notifications/{notificationId}/read |
| `readAll(...)` | POST /api/notifications/read-all |
| `unreadSummary(...)` | GET /api/notifications/unread-summary |

### Preferências e resumo semanal

Detalhes em [`DIGEST.md`](DIGEST.md).

| Classe | Descrição |
|---|---|
| `NotificationCategory` | Mapa único kind → categoria de push (`ALWAYS` para segurança/moderação/sanção) |
| `NotificationModule` | Single kind → interface area mapping (menu indicators); case-insensitive, unknown kinds are `OTHER` |
| `NotificationPreferenceService` | Lê/grava as preferências (`notification_preferences`); `allowsPush(userId, kind)` |
| `NotificationPreferenceRepository.findCommunityProjectSubscriberIds` | Página por `user_id` apenas de assinantes de projetos, limitada a 200 |
| `NotificationPreferenceController` | GET/PUT /api/me/notification-preferences, GET /api/notifications/digest/unsubscribe |
| `WeeklyDigestService` | Agendamento, conteúdo, envio único por semana ISO e token de descadastro |

---

## 14. Search (Busca)

### SearchService

**Arquivo**: `src/main/java/com/socialcoisa/rede/search/application/SearchService.java`

| Função | Descrição |
|---|---|
| `search(String query, List<String> types, int limit)` | Busca global entre types especificados |

### SearchPersistenceAdapter

**Arquivo**: `src/main/java/com/socialcoisa/rede/search/adapters/out/persistence/SearchPersistenceAdapter.java`

| Função | Descrição |
|---|---|
| `searchUsers(String query, int limit)` | Busca usuários por nome, username, headline com relevância |
| `searchCommunities(String query, int limit)` | Busca comunidades por nome, descrição, tópico |
| `searchJobs(String query, int limit)` | Busca vagas por título, empresa |
| `searchEvents(String query, int limit)` | Busca eventos por título, host |
| `searchMentors(String query, int limit)` | Busca mentores por nome, expertise |
| `mapResults(List<Object[]> rows)` | Mapeia resultados para SearchResult records |
| `mapUserResults(List<Object[]> rows)` | Formato específico para usuários |

### SearchContractController

**Arquivo**: `src/main/java/com/socialcoisa/rede/search/adapters/in/web/SearchContractController.java`

| Função | Rota |
|---|---|
| `search(...)` | GET /api/search |

---

## 15. Moderation (Moderação)

### ModerationService

**Arquivo**: `src/main/java/com/socialcoisa/rede/moderation/application/ModerationService.java`

| Função | Descrição |
|---|---|
| `report(String reporterId, String targetType, String targetId, String reason, String description)` | Cria report de conteúdo |
| `approve(String reportId, String reviewerId, String note)` | Aprova report e remove o alvo quando é post ou comentário do feed (soft-delete) |
| `ban(String reportId, String reviewerId, AuthSessionRepository sessions)` | Remove o alvo (post ou comentário), bane o autor e revoga as sessões |
| `dismiss(String reportId, String reviewerId)` | Rejeita report |
| `listPending(int limit)` | Lista reports pendentes |

**Remoção do alvo confirmado** (`ReportedContentRemover`): aprovar, penalizar (IA ou voto de
moderadores) e banir removem o conteúdo denunciado pelo mesmo caminho. Post sai por
`ModerationRemovePostUseCase`; comentário do feed sai por `ModerationRemoveCommentUseCase`
(`DeleteCommentService.removeAsModerator`): status `DELETED`, some das listas, o contador de
comentários do post devolve a unidade, o aceite de resposta é desfeito e a ação vai para o audit log
(`COMMENT_DELETED_BY_MODERATION`). A linha fica (soft-delete) para a revisão da denúncia, o recurso e a
contagem de fatos confirmados da reputação. Respostas ao comentário removido continuam no ar; o
front as mostra como comentário de primeiro nível. Os demais alvos (perfil, vaga, jogo, grupo,
mensagem) não têm remoção automática: o time age no módulo do alvo. A limpeza de banimento
(`BanCleanupService`) remove os comentários do banido pelo mesmo caso de uso.

### Domain Objects

| Classe | Descrição |
|---|---|
| `Report` | Entidade: id, reporterId, targetType, targetId, reason, description, status |
| `ReportReason` | Enum: `AI_GENERATED`, `FAKE_CONTENT`, `SCAM`, `DISCRIMINATION`, `PREJUDICE`, `HARASSMENT`, `SPAM`, `VIOLENCE`, `SEXUAL_CONTENT`, `COPYRIGHT`, `OTHER` |
| `ReportStatus` | Enum: `PENDING`, `AUTO_PENALIZED`, `APPROVED`, `DISMISSED` |
| `TargetType` | Enum: `POST`, `COMMENT`, `USER`, `JOB`, `GAME`, `GROUP_POST`, `GROUP_COMMENT`, `MESSAGE` |

### ReportController

**Arquivo**: `src/main/java/com/socialcoisa/rede/moderation/adapters/in/web/ReportController.java`

| Função | Rota |
|---|---|
| `report(...)` | POST /api/reports |
| `listPending(...)` | GET /api/admin/reports |
| `approve(...)` | POST /api/admin/reports/{reportId}/approve |
| `dismiss(...)` | POST /api/admin/reports/{reportId}/dismiss |

### SanctionService (fila de penalidades do admin)

**Arquivo**: `src/main/java/com/socialcoisa/rede/moderation/application/SanctionService.java`

Correção manual de penalidades aplicadas erradas: o admin lista quem está penalizado, remove a
sanção (conta liberada, denúncia de origem descartada) ou corrige o tipo/motivo sem remover.
Rebaixar um ban libera o login de volta — o conteúdo purgado pelo ban não volta.

| Função | Rota |
|---|---|
| `adminSanctions(status, limit)` | GET /api/admin/sanctions?status=ACTIVE\|REMOVED |
| `revokeSanction(adminId, sanctionId, reason)` | POST /api/admin/sanctions/{sanctionId}/revoke |
| `editSanction(adminId, sanctionId, type, reason)` | POST /api/admin/sanctions/{sanctionId}/edit |

### Ações administrativas DIRETAS (AdminModerationService / UserWarningService)

**Arquivos**: `moderation/application/AdminModerationService.java`, `UserWarningService.java`,
`moderation/adapters/in/web/AdminModerationController.java`

O administrador decide direto sobre uma CONTA ou uma PUBLICAÇÃO, sem denúncia e sem votação:
advertir, sancionar (restrição, suspensão, banimento, banimento permanente) e remover publicação.
O sistema de votação (`ModeratorService.vote`, `SanctionProposalService`) não muda e continua sendo
o único caminho dos moderadores: nada aqui conta voto, e as rotas são de ADMIN em bloco
(`AdminRouteInterceptor.ADMIN_MODERATION_PATH` recusa antes do MVC; cada método confirma com
`AdminGuard`).

| Função | Rota | Efeito |
|---|---|---|
| `user(username)` | GET /api/admin/moderation/users/{username} | Perfil público + `activeWarnings` (contagem) |
| `user summary` | GET /api/admin/moderation/users/{username}/summary | Sanção ativa + advertências ativas |
| `history(username, limit)` | GET /api/admin/moderation/users/{username}/history | Advertências e sanções juntas, mais recente primeiro |
| `warn(...)` | POST /api/admin/moderation/users/{username}/warnings | Cria `user_warnings`, notifica, audita `ADMIN_WARNING_ISSUED` |
| `warningHistory(...)` | GET /api/admin/moderation/users/{username}/warnings | Histórico da conta (ativas e revogadas) |
| `revoke(...)` | POST /api/admin/moderation/warnings/{warningId}/revoke | Revoga sem apagar (histórico preservado), audita `ADMIN_WARNING_REVOKED` |
| `sanction(...)` | POST /api/admin/moderation/users/{username}/sanction | Reaproveita `ModeratorService.sanctionUser` (revoga sessões, purga conteúdo no ban), audita `ADMIN_SANCTION_APPLIED` |
| `removePost(...)` | POST /api/admin/moderation/posts/{postId}/remove | `ModerationRemovePostUseCase.removeAsAdminWithOutcome` (soft delete, mídia, republicações), audita `ADMIN_POST_REMOVED` |

Motivo obrigatório (10 a 2000 caracteres) em toda escrita; `Idempotency-Key` devolve a mesma
resposta (replay) sem repetir a decisão. `user_warnings` (`V330`) é o histórico que faltava: antes
"avisar" numa denúncia só mudava o status e mandava uma notificação, sem registro por conta.

### AdminEntityService (comunidades e grupos)

**Arquivo**: `src/main/java/com/socialcoisa/rede/moderation/application/AdminEntityService.java`

Gerenciamento de comunidades e grupos pela administração da plataforma, sem votação e sem papel
local. Mesma trava de `AdminModerationService`: `AdminRouteInterceptor` recusa antes do MVC e cada
método confirma com `AdminGuard`.

As escritas são `POST` com o motivo no corpo (o motivo é o que fica na auditoria; o `DELETE` do
cliente não carrega corpo). Leitura nunca é auditada; toda escrita registra admin, alvo, operação,
horário, resultado e motivo.

| Função | Rota | Efeito |
|---|---|---|
| `communityOverview(id)` | GET /api/admin/moderation/communities/{id} | Dono, número de membros e de admins |
| `communityMembers(id, q, page, size)` | GET /api/admin/moderation/communities/{id}/members | Lista completa (papel, entrada), busca por nome/@, páginas; audita nada (leitura) |
| `deleteCommunity(id, reason)` | POST /api/admin/moderation/communities/{id}/delete | Reaproveita `CommunityService.deleteCommunity(..., adminOverride)`; audita `ADMIN_COMMUNITY_DELETED` |
| `removeCommunityMember(id, userId, reason)` | POST /api/admin/moderation/communities/{id}/members/{userId}/remove | Remove inclusive o dono; audita `ADMIN_COMMUNITY_MEMBER_REMOVED` |
| `groupOverview(id)` | GET /api/admin/moderation/groups/{id} | Dono, estado, número de membros |
| `groupMembers(id, q, page, size)` | GET /api/admin/moderation/groups/{id}/members | Lista completa; mesmo contrato de páginas |
| `deleteGroup(id, reason)` | POST /api/admin/moderation/groups/{id}/delete | `GroupService.purgeByAdmin`: membros, pedidos, tópicos, publicações, comentários e reações saem na mesma transação; audita `ADMIN_GROUP_DELETED` |
| `closeGroup(id, reason)` | POST /api/admin/moderation/groups/{id}/close | `GroupService.closeByAdmin`: estado CLOSED com o conteúdo preservado; audita `ADMIN_GROUP_CLOSED` |
| `removeGroupMember(id, userId, reason)` | POST /api/admin/moderation/groups/{id}/members/{userId}/remove | `GroupService.removeMemberByAdmin`; dono removido passa a propriedade ao membro mais antigo; audita `ADMIN_GROUP_MEMBER_REMOVED` |

Exclusão de grupo é apagar de fato: o conteúdo do grupo é dele (tabelas próprias, sem vínculo com o
feed), então sai inteiro junto com o grupo. Quando o conteúdo é histórico e não objeto da decisão, o
painel usa `close`: o grupo sai da descoberta, não aceita gente nova e o que existia continua no
banco (inacessível pela leitura normal, porque CLOSED não é legível por membros). A comunidade é
apagada pelo caminho que já existia, com membros e vínculos na mesma transação.

### ContentQuarantineReviewService

**Arquivo**: `src/main/java/com/socialcoisa/rede/moderation/application/ContentQuarantineReviewService.java`

Fila de revisão do que a barreira de conteúdo automatizado tirou do ar. Liberar devolve o post ao
ar; remover apaga o post. Nenhuma das duas pune a conta. Ver `docs/MODERACAO-CONTEUDO.md`.

| Função | Rota |
|---|---|
| `pending(limit)` | GET /api/moderation/quarantine |
| `release(reviewerId, postId)` | POST /api/moderation/quarantine/{postId}/release |
| `remove(reviewerId, postId)` | POST /api/moderation/quarantine/{postId}/remove |

---

## 16. Idempotency

### IdempotencyApplicationService

**Arquivo**: `src/main/java/com/socialcoisa/rede/idempotency/application/IdempotencyApplicationService.java`

| Função | Descrição |
|---|---|
| `execute(UserId userId, String method, String route, String idempotencyKey, String requestHash, Supplier<CommandResponse> operation)` | Execução idempotente para usuários autenticados |
| `execute(String userScope, String method, String route, String idempotencyKey, String requestHash, Supplier<CommandResponse> operation)` | Execução idempotente com escopo string |
| `hash(Object value)` | SHA-256 do payload JSON |
| `replayOrReject(IdempotencyKeyEntity existing)` | Replay de resposta cacheada ou rejeição por conflito |
| `json(int status, String body)` | Constrói ResponseEntity |
| `writeJson(Object body)` | Serializa para JSON |

### Domain Objects

| Classe | Descrição |
|---|---|
| `IdempotencyStatus` | Enum: `IN_PROGRESS`, `COMPLETED`, `CONFLICT` |
| `CommandResponse` | Record: statusCode, body |
| `IdempotencyKeyEntity` | JPA entity para tabela idempotency_keys |

---

## 17. Coin (Carteira e disputas)

Carteira em "faíscas" (a moeda da comunidade) com transferências diretas, prêmios, contestação de
transações (golpe) e fila de disputas para a moderação. A contagem e o formato dos valores usam o
mesmo formato pt-BR do frontend (`50.000 mf` = "50").

| Rota | Descrição |
|---|---|
| `GET /carteira` | Carteira do usuário logado (saldo, histórico, prizes) |
| `POST /carteira/transferencias` | Transferência direta para outro usuário |
| `POST /carteira/premios` | Crédito de prêmio |
| `POST /carteira/transacoes/{refId}/contestar` | Contestar uma transação (suspeita de golpe) |
| `GET /carteira/contestacoes` | Minhas contestações |
| `GET /coin/cotacao` / `POST /coin/cotacao` | Cotação da moeda (leitura pública / atualização) |
| `GET /admin/carteira/economia` | Métricas do cálculo automático da cotação (uso, emissão, índice e valor sugerido) |
| `POST /admin/carteira/economia/recalcular` | Roda o cálculo agora e publica se o valor mudou (admin) |
| `GET /admin/carteira/disputas` | Fila de disputas para a moderação |
| `POST /admin/carteira/disputas/{id}/deferir` | Disputa verdadeira: reverte a transferência e restringe o golpista |
| `POST /admin/carteira/disputas/{id}/rejeitar` | Disputa falsa: restringe quem contestou de má-fé |
| `GET /admin/carteira/usuarios/{username}/extrato` | Extrato completo de um usuário (moderação) |

Arquivos: `CoinController`, `CoinService`, `CoinRateService`, `CoinEconomyService`,
`CoinEconomyCalculator`, `coin/dispute/CoinDisputeService`.

A cotação de referência é **recalculada automaticamente pelo uso** da moeda e a **emissão
automática é convertida** por ela (mesmo valor em reais quando a faísca sobe ou desce). Fórmula,
parâmetros e salvaguardas em [`COIN_ECONOMY.md`](COIN_ECONOMY.md).

## 18. Marketplace

Loja de itens digitais: anúncios criados pela comunidade, compra com escrow (o valor só é liberado ao
vendedor após a confirmação do comprador) e sanitização pela moderação.

| Rota | Descrição |
|---|---|
| `GET /marketplace` / `GET /marketplace/mine` / `GET /marketplace/vendas` | Catálogo, meus anúncios, minhas vendas |
| `POST /marketplace/items` / `POST /marketplace/{listingId}/buy` | Criar anúncio / comprar (escrow) |
| `GET /marketplace/compras` / `GET /marketplace/purchases/{id}/content` | Minhas compras / conteúdo da compra |
| `POST /marketplace/purchases/{id}/confirm` / `.../refund` | Confirmar recebimento / reembolso |
| `POST /admin/marketplace/sanitize` | Sanitizar anúncio (moderação) |

## 19. Games (Jogos da comunidade)

Catálogo de jogos criados pela comunidade, jogáveis no site (sandbox), com biblioteca, favoritos,
avaliações, comentários, analíticos de uso e fila de revisão pela moderação.

| Rota | Descrição |
|---|---|
| `GET /games` / `GET /games/colecoes` / `GET /games/hoje` / `GET /games/library` | Catálogo, coleções, jogados hoje, biblioteca |
| `POST /games` (implícito no painel) / `DELETE /games/{gameId}` | Publicar / excluir jogo |
| `GET /games/{gameId}/stats` / `.../analytics` / `.../updates` | Uso (jogadores distintos), analíticos, novidades |
| `GET /comments` / `DELETE /comments/{commentId}` | Comentários do jogo |
| `GET /admin/games` | Fila de revisão (moderação) |

O jogo roda em `sandboxed-html-frame` com tela cheia; o dono tem painel de administração em
`/games/painel` (ver a documentação do frontend).

## 20. Services (Serviços: contratar e gerenciar)

Serviços profissionais entre membros: ofertas com preço em faíscas (escrow) ou BRL (direto),
contratos com aceite/entrega/reembolso e chat por oferta.

| Rota | Descrição |
|---|---|
| `GET /servicos` / `GET /servicos/minhas` | Catálogo com busca / minhas ofertas |
| `POST /servicos/ofertas` / `PATCH /{serviceId}` / `DELETE /{serviceId}` | Criar, editar, excluir oferta |
| `GET /{username}/{serviceSlug}` | Página pública da oferta |
| `POST /servicos/ofertas/{listingId}/contratar` / `.../chat` | Contratar / abrir conversa |
| `POST /servicos/contratos/{contractId}/aceitar` / `.../entregar` / `.../reembolso` | Ciclo do contrato |
| `POST /{serviceId}/resubmit` | Reenviar oferta rejeitada pela moderação |

## 21. Freelances

Vagas freelancer da comunidade (separadas das vagas de emprego em `/vagas`): sem barreira de
reputação, mesmas regras de moderação.

| Rota | Descrição |
|---|---|
| `GET /freelances` / `GET /me/freelances` | Catálogo / meus freelances |
| `POST /freelances` / `POST /freelances/{id}/close` | Publicar / encerrar |

## 22. Support (Suporte e tickets)

Canal de contato categorizado: pedidos de suporte viram tickets com status, resposta da equipe,
integração com issues do GitHub e log de e-mails no painel.

O comentário espelhado mantém a resposta original do painel e sua autoria, mesmo quando o webhook
chega antes da confirmação do GitHub.

| Rota | Descrição |
|---|---|
| `GET /support/config` | Configuração pública (e-mail do time, categorias) |
| `POST /support/requests` / `GET /support/requests/mine` | Abrir pedido / meus pedidos |
| `GET /admin/support` / `PATCH /admin/support/{id}` / `POST /admin/support/{id}/reply` | Fila, atualizar status, responder (equipe de moderação) |
| `GET /admin/support/{id}/messages` | Conversa do ticket: respostas do painel + comentários da issue |
| `GET /admin/support/github` / `PUT /admin/support/github` / `POST /webhooks/github` | Integração de issues (espelho, comentários e estado) |
| `GET /admin/emails` | Log de metadados de e-mails enviados (sem conteúdo de 2FA) |

### 22.1 Suggestions (Sugestões da comunidade)

Separado do suporte. A pessoa escolhe o destino (`BACKEND`, `FRONTEND` ou `DESIGN_SYSTEM`) e envia
título + texto. A sugestão nasce `PENDING`; um moderador aprova e só então o app abre uma issue
**pública** no repositório do destino. A issue leva apenas o título e o texto: nome, e-mail e id de quem sugeriu nunca vão junto, e a tabela
`suggestions` nem guarda e-mail de contato. Limite de 5 sugestões por pessoa em 24h.

A aprovação é reivindicada de forma atômica (`PENDING` -> `PUBLISHED`) antes de falar com o GitHub:
duas aprovações simultâneas não abrem duas issues, e falha do GitHub devolve a sugestão para a fila.
A publicação é idempotente: a issue leva o id da sugestão num comentário HTML oculto, e a primeira
tentativa fica registrada (`publish_attempted_at`, V251). Se uma tentativa terminou sem resposta (o
GitHub pode ter aberto a issue), a próxima aprovação procura a issue com aquele id antes de abrir
outra (paginando até 10 páginas de 100 issues); se a busca falhar ou não terminar, nada é criado e a sugestão continua pendente.

O texto público é neutralizado: menções (`@pessoa`), referências (`#12`, `GH-12`, `dono/repo#12`) e
links de issue do GitHub recebem um espaço de largura zero, então a issue não notifica ninguém nem
aparece referenciada em outra issue. O limite diário é contado e gravado sob lock da linha da pessoa
em `users` (o mesmo handle de `studypairs`), então envios simultâneos não passam de 5.

#### Configuração e operação

**Token próprio.** As sugestões têm um token só delas (`SUGGESTIONS_GITHUB_TOKEN`), separado do
token das issues do suporte, que enxerga o repositório privado com dados pessoais. Use um token
fine-grained com **Issues: write somente nos repositórios públicos de destino**. Ele vem do deploy
(secret `SUGGESTIONS_GITHUB_TOKEN` em produção, `QA_SUGGESTIONS_GITHUB_TOKEN` na QA); trocar exige
um novo deploy. Sem token a aprovação responde 503 `SUGGESTIONS_GITHUB_TOKEN_MISSING` e a sugestão
continua pendente: o módulo nunca usa outro token no lugar.

**Repositórios de destino, por ambiente** (variáveis de ambiente; vêm do deploy como `vars` do GitHub
Actions `SUGGESTIONS_REPO_*` em produção e `QA_SUGGESTIONS_REPO_*` na QA):

| Variável | Descrição |
|---|---|
| `SUGGESTIONS_GITHUB_TOKEN` | Token das sugestões (Issues: write nos repositórios de destino) |
| `GITHUB_SUGGESTIONS_REPO_BACKEND` / `_FRONTEND` / `_DESIGN_SYSTEM` | Repositório de cada destino, no formato `dono/nome` |

Destino sem repositório (ou com formato inválido) fica desligado: a aprovação responde 503
`SUGGESTIONS_GITHUB_DISABLED` e a sugestão continua pendente.

**A QA aponta para um repositório sandbox**, nunca para os oficiais: aprovar uma sugestão na QA abre
uma issue pública de verdade no repositório configurado. Sem as variáveis `QA_SUGGESTIONS_REPO_*` a
aprovação na QA fica desligada.

**Falhas comuns na aprovação:** 503 `SUGGESTIONS_GITHUB_TOKEN_MISSING` = token ausente; 503
`SUGGESTIONS_GITHUB_DISABLED` = destino sem repositório; 502 `GITHUB_UNAVAILABLE` = o GitHub recusou
(token sem escrita em Issues naquele repositório, token expirado ou GitHub fora do ar). Em todos a
sugestão continua `PENDING` e pode ser aprovada de novo depois de corrigir.

| Rota | Descrição |
|---|---|
| `POST /suggestions` / `GET /suggestions/mine` | Enviar sugestão / minhas sugestões (com o link da issue após aprovação) |
| `GET /admin/suggestions` / `POST /admin/suggestions/{id}/approve` / `POST /admin/suggestions/{id}/reject` | Fila, aprovar e publicar, rejeitar (equipe de moderação) |

## 23. Ops (Monitoramento e operação)

Painel de monitorabilidade: KPIs de tráfego, latência, recursos do pod, pool do banco, e a lista de
eventos/logs/erros. Documentação completa em [`MONITORAMENTO.md`](MONITORAMENTO.md).

| Rota | Descrição |
|---|---|
| `GET /admin/monitoring/overview` | KPIs, séries por minuto, recursos, eventos recentes |
| `GET /admin/monitoring/events` | Lista de eventos com filtros (nível, tipo, busca, **intervalo de data/hora**, paginação por cursor) |
| `GET /admin/monitoring/users` | Contas da comunidade: total, entradas por dia (30 dias), crescimento diário e projeções |
| `GET /admin/monitoring/denied-admin` | Recusas de autorização em `/admin/**` e `/moderation/**`: total, avisos de repetição, contas acima do limiar da janela e varreduras sem sessão acima do limiar |
| `GET /admin/emails` | Log de e-mails enviados |

Toda recusa decidida pelo `AdminRouteInterceptor` (sem sessão, só admin ou só moderação) grava uma
linha em `audit_logs` com ação `ADMIN_AUTHORITY_DENIED`, a rota sem id e o motivo
(`SESSION_MISSING`, `ADMIN_ONLY`, `MODERATOR_ONLY`) — nunca corpo de requisição nem token. O 401/403
recusado antes do interceptor (rota inexistente, cabeçalho de sessão ausente, escrita sem sessão) é
contado em memória por pod e vira UMA linha de auditoria com escopo `admin-baseline` só quando a
mesma origem repete acima do limiar (`rede.security.denied-admin-alerts.threshold`, padrão 20, em
`window-minutes`, padrão 10) — gravar uma linha por recusa transformaria varredura em carga de
escrita.

O painel de log aceita "mostrar mais", cópia individual e cópia completa, e o modo pânico (chave de
sistema que responde 429 em toda escrita) fica no módulo shared (`PanicController`).

## 24. Themes + Cosmetics (Aparência)

Temas da galeria (criados pela comunidade, instaláveis com um clique) e cosméticos do perfil
(bordas, name-style, itens equipáveis comprados na loja).

| Rota | Descrição |
|---|---|
| `GET /temas/galeria` / `.../mine` / `.../{themeId}` | Galeria pública / meus temas / detalhe |
| `POST /temas/galeria` / `.../install` / `.../hide` / `.../report` | Publicar, instalar, ocultar, denunciar |
| `GET /cosmetics/catalog` / `.../mine` | Community cosmetics catalog, my items |
| `GET /loja` / `/loja/colecoes` | Native shop catalog / collections (seasonal and the permanent `essenciais` and `aparencias`) with their looks |
| `POST /loja/{itemId}/comprar` / `.../equipar` / `.../desequipar`, `POST /loja/looks/{lookId}/comprar` / `.../equipar` / `.../desequipar` | Buy, equip, unequip, buy, wear and take off a look |
| `PUT /me/status` | Profile status bubble |
| `GET`/`POST /eventos/saci-halloween`, `/eventos/caca-saci` | Free cosmetic events (duel, hunt) |
| `PUT /cosmetics/profile/name-style` | Estilo do nome no perfil e em todo lugar onde o nome aparece |

## 25. DailyGames (Jogos diários)

Jogos com desafio por dia (palavra, labirinto, blocos) e recompensas em faíscas com scheduler de
distribuição.

Arquivos: `DailyWordController`, `DailyMazeController`, `DailyBlocksController`,
`DailyGameRewardsController` + `DailyGameRewardsScheduler`.

Integrity of the ranking and the prizes:

- **Plausible time** (`dailygames/domain/PlayPlausibility`): a Words win faster than 750 ms per guess
  or a Maze run faster than 50 ms per step of the maze's shortest route ends the game normally for the
  player, but the session stores `integrity_flag = 'TOO_FAST'` (V247) and stays out of the
  leaderboard and the prize queue. Blocks is bounded by its own rules: one action per 80 ms and a
  server-side replay where gravity runs in real time.
- **Maze moves** are capped at 20 per second per account (`ActionThrottle`, `429 ACTION_THROTTLED`).
- **Blocks pieces**: `GET /daily-games/blocks/today` returns the next `DailyBlocksService.PIECES_AHEAD`
  (24, above the client's refill threshold of 20) pieces of the official sequence while the game is `PLAYING`; the client refills from the same
  endpoint as it plays.
- **Prizes** (`DailyGameRewardsService`): paid two days after the challenge day, only to accounts with
  a verified identity (e-mail or second factor) that existed for the whole new-account window (7 days,
  `RewardEligibility`) before the challenge day started. Ranks are counted among eligible accounts,
  so an ineligible account does not hold a prize back. Each credit commits in its own transaction
  with up to 3 attempts on `COIN_CONCURRENCY` or a lock timeout; a credit that still fails is logged
  (`daily_game_reward_failed`) and paid by the next daily run (the run looks back 7 days; the ledger
  reference `jogos:<jogo>:<dia>:<conta>` keeps it idempotent).

## 26. Push (Notificações web push)

Notificações push no navegador (VAPID): inscrição, cancelamento e configuração.

| Rota | Descrição |
|---|---|
| `GET /push/config` | Chave pública VAPID |
| `POST /push/subscriptions` / `DELETE /push/subscriptions` | Inscrever / cancelar dispositivo |

`PushNotificationListener` espelha cada notificação criada como push depois do commit, **exceto** quando
a pessoa desligou a categoria do kind (`NotificationPreferenceService.allowsPush`). A notificação
in-app é criada do mesmo jeito; segurança, moderação e sanção sempre viram push. Ver [`DIGEST.md`](DIGEST.md).

Push payload (JSON, encrypted per device by `WebPushSender`):

```json
{ "title": "...", "body": "...", "url": "/feed", "notificationId": "notification_..." }
```

`url` falls back to `/feed` when the notification has no `href`. `notificationId` is the notification
the push mirrors (for a grouped one, the group row; only the first of a group pushes), so the app can
call `POST /api/notifications/{notificationId}/read` when the push is opened.

## 27. Gifs (Busca de GIFs)

Busca de GIFs para os comentários, via provedores externos (Tenor/Giphy).

| Rota | Descrição |
|---|---|
| `GET /gifs/search` | Busca por termo (resultados do provedor configurado) |

## 28. Groups (Grupos)

Grupos da comunidade: membership, tópicos, posts, comentários, reações, posts fixados e moderação
interna (remover membro, remover post).

| Rota | Descrição |
|---|---|
| `GET /{slug}` | Página pública do grupo |
| `GET /{groupId}/posts` / `.../comments` / `.../reactions` | Conteúdo do grupo |
| `GET /{groupId}/members` / `.../requests` / `.../topics` | Membros, pedidos de entrada, tópicos |
| `PATCH /{groupId}` / `DELETE /{groupId}/members/{memberId}` | Editar grupo / remover membro |
| `DELETE /{groupId}/posts/{postId}` / `.../pin` | Remover / fixar post (moderação interna) |

## 29. Companies + Corporate (Empresas)

Páginas de empresa (derivadas das vagas ou criadas diretamente), membros, microprojetos e perfil
corporativo do usuário (importável do LinkedIn).

| Rota | Descrição |
|---|---|
| `GET /empresas` / `GET /empresa/{slug}` / `GET /empresas/mine` | Páginas criadas, página, as páginas de que a pessoa faz parte (qualquer papel) |
| `POST /empresas` / `PATCH /empresas/{companyId}` / `.../members` | Criar, editar, membros (a lista da equipe só para quem é da equipe; cada membro vem com `person`) |
| `GET /empresas/diretorio` / `GET /empresas/setores` | Public directory (pages, names on internal jobs, names on external jobs) / sectors of active pages |
| `POST /empresas/{companyId}/follow` / `DELETE .../follow` | Follow / unfollow a page (idempotent; team members can follow too) |
| `GET /microprojetos` / `POST /empresas/{companyId}/microprojetos` | Catálogo / criar microprojeto |
| `POST /microprojetos/{projectId}/proposals` / `.../complete` / `.../select` | Propostas, concluir, selecionar |
| `PUT /microprojetos/{projectId}` / `DELETE /microprojetos/{projectId}` | Editar ou remover da vitrine projeto aberto sem candidaturas (EDITOR ou superior); remoção preserva o histórico |
| `GET /microprojetos/{projectId}` | Projeto; as propostas (com `person`) só para quem gerencia a página (EDITOR ou acima) |
| `POST /me/business-profile` / `.../import` / `.../activate` | Perfil corporativo, importar, ativar |
| `POST /me/business-profile/username` | Troca o nametag (o `@` e o fim de `/profissional/{nametag}`) |

Na página (`GET /empresa/{slug}`) cada microprojeto traz `myProposal` (o status da proposta de
quem vê, ou nulo) e, para quem gerencia a página, `proposalCount`.

The page also carries `jobs` (up to 20 open jobs linked to it), `stats` (`openProjects`,
`completedProjects`, `openJobs`, `followers`), `following` (false for visitors), `reviews` (latest
6) and `canPropose` (`SIGN_IN`, `TEAM`, `PROFESSIONAL_REQUIRED` or `OK`).

**People.** Members, proposals and reviews carry a `person`
`{ id, username, name, headline, avatar, identity, href }`: the account's ACTIVE professional
profile (`identity: CORPORATE`, `href: /profissional/{username}`), or the social profile
(`SOCIAL`, `/perfil/{username}`) only when the account has no active professional profile.

**Proposals.** Sending one requires an active professional profile (403
`NO_ACTIVE_CORPORATE_PROFILE`). It opens (or reuses) a professional conversation between the
proposer and the page owner (kind `FREELANCE`, titled `Microprojeto: {title}`), posts the proposal
in it and stores the conversation id on the proposal (`conversationId`, in the response and in
the team's proposal list). Blocked pairs get 403 `USER_BLOCKED`.

**Completing with a review.** `POST /microprojetos/{id}/complete` takes an optional
`{ rating: 1..5, text?: up to 500 }`; it becomes the page's one review of the selected
professional (`micro_project_reviews`, one row per project). A rating outside 1..5, or a text
without a rating, is 400 `INVALID_RATING`.

**Directory.** Entries are `{ kind, slug, name, logo, sector, location, openJobs, openProjects,
followers }`. `PAGE` = an active page (counts from grouped reads, no per-page query). `JOBS` = open
internal jobs not linked to a page whose name (case-insensitive) no active page has; `slug` null.
`EXTERNAL` = external job names that no page has; when the same name also has internal jobs, the
counts add up in that one `JOBS` entry. Order: `openJobs + openProjects` desc, then pages first,
then name. `query` matches the name (case-insensitive); `sector` filters pages only, so a sector
filter returns pages alone.

**Jobs linked to a page.** `jobs.company_id` (V219). `POST /jobs` accepts `companyId`: the poster
must be RECRUITER or above on that page (403 otherwise) and the job takes the page name and logo.
Editing keeps the link and the page name. Job views (list and detail) carry `companySlug` (null
when not linked). V219 linked existing jobs only when the poster is a member of an active page with
the same name; a name match alone never links.

**Followers are told.** Publishing a microproject or a linked job notifies the page followers
(except the publisher) with kind `COMPANY_NEW_OPPORTUNITY` (professional context, push category
JOBS), linking to `/empresa/{slug}`.

O **nametag** do perfil profissional vive em namespace próprio (índice único no banco) e é
independente do `@` social: a mesma conta pode ser `aminadojava` no social e `melsantos` no
profissional. É ele que aparece como `@` e no fim da URL pública; trocar muda o endereço (o antigo
deixa de responder) sem tocar no perfil social. A importação do perfil social aceita
`name`, `headline`, `bio`, `avatar`, `banner`, `bannerHtml` e `location` — campo a campo, e a
comparação do nome do campo ignora maiúsculas (`bannerHtml` chega como o cliente escreve).

## 30. CommunityProjects + Projects (Projetos)

Projetos da comunidade (páginas públicas com moderação própria) e projetos no perfil do usuário.

| Rota | Descrição |
|---|---|
| `GET /community-projects` / `.../featured` / `.../{username}` / `.../{username}/{projectSlug}` | Catálogo, destaque aleatório e páginas públicas |
| `POST /community-projects` / `PATCH /{projectId}` / `DELETE /{projectId}` / `POST /{projectId}/resubmit` | Criar, editar, excluir, reenviar |
| `GET /moderation/community-projects` / `POST /moderation/.../approve` / `.../reject` | Fila de revisão |
| `POST /admin/.../suspend` / `.../unsuspend` | Suspender (admin) |
| `GET /me/projects` / `POST /me/projects` / `PUT /me/projects/{projectId}` | Projetos do perfil |

`communityProjects` é uma adesão explícita, desligada por padrão para contas novas e existentes
(V292). A primeira aprovação registra `CommunityProjectPublished` junto da publicação, com bloqueio
da linha para serializar aprovações. `NotificadorProjetoComunidade` entrega `NEW_COMMUNITY_PROJECT`
em lotes de até 200 assinantes por evento da outbox, com continuação e recibo na mesma transação.
Não avisa o autor nem identidades bloqueadas nos dois sentidos; revalida publicação, conta e adesão
na entrega. Recusa, edição e restauração não geram novo lançamento. Contrato e limites em
[`DIGEST.md`](DIGEST.md#novos-projetos-da-comunidade).

`cover` é opcional e, quando presente, precisa ser URL http(s) pública de até 500 caracteres, sem
credenciais embutidas nem caracteres de controle; vazio ou nulo limpa a capa (`400 INVALID_URL`).
A edição mantém o status atual — um projeto `PUBLISHED` editado continua publicado, sem voltar à
moderação — e a exclusão é definitiva, removendo o projeto do catálogo e do destaque. Só o dono
edita ou exclui (terceiros recebem `403 NOT_AUTHORIZED`). `GET /community-projects/featured` é
declarado antes de `/{username}` e sorteia um projeto `PUBLISHED` cujo criador ainda existe, tem
username público e não está banido; sem elegíveis responde `204`. A resposta usa o mesmo
`CommunityProjectView` do catálogo e, com sessão, marca `owned`.

O HTML dos projetos passa pelo `SafeHtml` e tem teto de 200.000 caracteres no documento colado (e depois da limpeza).
A coluna `user_projects.html` é `LONGTEXT` com charset `utf8mb4`, inclusive em bancos legados:
a V287 aplica essa conversão em uma versão nova, sem depender da alteração histórica da V117.
Conteúdo existente e nulidade são preservados; ids e referências não mudam. Não há alteração
de contrato HTTP, sanitização ou limite de entrada.

O teste `scripts/tests/user-project-html-migration-test.py` monta uma coluna legada Latin-1
em MariaDB isolado e verifica conversão, criação/edição Unicode, HTML acima de 64 KiB e
preservação de registros e nulos. Ele roda no job `schema-check`, sem publicar porta e sem rede;
a imagem fixada de MariaDB usada pela CI precisa estar presente localmente antes da execução.
Para executar: `python3 scripts/tests/user-project-html-migration-test.py`.

## 31. Preferences (Preferências)

Preferências do usuário: tema, modo de exibição, notificações e toggles de experiência.

| Rota | Descrição |
|---|---|
| `GET /me/preferences` / `PUT /me/preferences` | Ler / salvar preferências (`whatsNewEnabled` padrão `false`: changelog automático opt-in) |
| `PUT /me/theme` | Salvar tema selecionado |

## 32. Stats (Estatísticas públicas)

Números públicos da comunidade para a página inicial e o hero.

| Rota | Descrição |
|---|---|
| `GET /stats/community` | Estatísticas agregadas da comunidade |

## 33. Age (Faixa etária)

Fluxo de faixa etária e responsabilidade parental (ECA/Lei 15.211): aceite, convite de responsável,
aceite/recusa/revoada. O admin vê o estado e a faixa, nunca a data exata.

| Rota | Descrição |
|---|---|
| `POST /age/parental/accept` / `.../invite` / `.../reject` / `.../revoke` | Fluxo de responsável |
| `GET /age/parental/mine` | Estado do fluxo |

## 34. Apiv1 (API versionada)

A versão fixada da API: `/api/v1/...` responde o mesmo que `/api/...` (o filtro reescreve o caminho),
e `GET /api/v1` lista o que existe — montado do roteador em tempo real, nunca de lista manual.

Arquivos: `V1ApiController`, `V1AliasFilter`.

## 35. Blog

Blogs com assinatura: posts por usuário, página pública, assinantes e newsletter por e-mail no
publish.

Teto de conteúdo: HTML (tema e post) e markdown do post têm o mesmo limite, 200.000 caracteres —
o mesmo do post de página e da página do portfólio. O teto vale sobre o documento colado, não sobre
o que sobra depois da limpeza.

| Rota | Descrição |
|---|---|
| `GET /blogs/{slug}` | Blog público |
| `GET /blogs/{slug}/feed.xml` | Feed Atom do blog (público, sem sessão nem `Origin`) |
| `POST /me/posts` / `PATCH /me/posts/{postId}` / `DELETE /me/posts/{postId}` | Publicar, editar, excluir |
| `POST /{slug}/subscription` / `DELETE /{slug}/subscription` | Assinar / cancelar assinatura |

## 36. Import (LinkedIn e currículo)

Importação de dados do LinkedIn (ZIP do arquivo exportado) e do currículo (PDF) para preencher o
perfil e o diário, com tetos de tamanho e dedupe.

O `Connections.csv` do mesmo arquivo de dados vira uma lista de contatos: cada um é casado por
e-mail exato ou nome completo idêntico (sem ambiguidade) com uma conta do Énóis, e o botão de
convite automático manda a solicitação de conexão para quem ainda não é conexão. O LinkedIn não
expõe a lista de conexões por API (escopo restrito a parceiros aprovados), então o arquivo
exportado é o caminho sancionado. Convites já resolvidos não se repetem em reimportações.

| Rota | Descrição |
|---|---|
| `POST /me/import/linkedin` | Importar o ZIP do export do LinkedIn (prévia) |
| `POST /me/import/linkedin/texto` | Importar texto do export do LinkedIn |
| `POST /me/import/linkedin/contatos` | Importar `Connections.csv` (CSV avulso ou dentro do ZIP) e convidar quem casar |
| `GET /me/import/linkedin/contatos/resumo` | Contagem por estado e o botão de convite automático |
| `PUT /me/import/linkedin/contatos/auto-convite` | Ligar/desligar o convite automático (ligar processa a fila) |
| `GET /me/import/linkedin/contatos` | Lista dos contatos importados e o motivo de cada estado |
| `POST /me/import/resume` | Importar currículo |
| `POST /me/integrations/linkedin` | Integração com a conta do LinkedIn |

Documentação detalhada do fluxo de import em [`JOB_IMPORT_JOBRADAR.md`](JOB_IMPORT_JOBRADAR.md).

## 37. Emotes (Figurinhas de chat)

Catálogo de figurinhas montado **no backend**, em memória, e atualizado de 3 em 3 horas: coleções
globais do BTTV e do FFZ, as mais usadas do FFZ (com o recorte animado) e um retrato popular
embarcado como reserva. O navegador lê uma página por vez e recebe as imagens pelo proxy deste
backend — era o CDN do FFZ que deixava metade da grade vazia (30% de falha, timeout de 12s).

| Rota | Descrição |
|---|---|
| `GET /emotes?page&limit&q&provider` | Página do seletor (40 por padrão, máx. 100) |
| `GET /emotes/index` | Índice compacto `código → imagem` para o texto |
| `GET /emotes/image/{provider}/{id}?variant=thumb\|full` | Imagem com cache em memória |

Todas são leitura pública. Documentação detalhada em [`FIGURINHAS.md`](FIGURINHAS.md).

## 38. Onboarding (primeira entrada)

Conta nova sai da confirmação de e-mail para um feed vazio; o onboarding sugere por onde começar
(comunidades, grupos abertos e pessoas) e aplica o que a pessoa escolheu. `users.onboarding_completed_at`
(V210) marca o fim, concluído ou pulado; contas que já existiam na V210 foram marcadas como
concluídas. O estado sai em `onboardingCompleted` de `/auth/me`.

O ranking do pacote fica no SQL (`JdbcStarterPackAdapter`): o que casa primeiro, o popular depois.
As escritas passam pelos serviços da ação manual (`CommunityService.join`, `GroupService.join` só
para grupo `OPEN`, `NetworkService.requestConnection`), com tetos baixos para ser escolha de pessoa,
não automação. `complete` não é uma transação única: cada entrada confirma sozinha e a repetição
pula o que já existe.

| Rota | Descrição |
|---|---|
| `GET /me/onboarding/starter-pack` | Sugestões (até 6 comunidades, 6 grupos, 8 pessoas) |
| `POST /me/onboarding/complete` | Aplica as escolhas e marca como concluído |
| `POST /me/onboarding/skip` | Marca como concluído sem mudanças |

Arquivos: `OnboardingController`, `OnboardingService`, `StarterPackReader`, `JdbcStarterPackAdapter`.

## 39. StudyPairs (Par de estudo)

Duas pessoas com o mesmo objetivo de estudo e um check-in por semana. O pedido fica aberto até
aparecer alguém com o mesmo objetivo normalizado (`StudyGoal.key`: minúsculo, sem acento); o mais
antigo na fila casa primeiro. Só adultos com data de nascimento declarada e e-mail confirmado;
bloqueio ou silenciamento em qualquer sentido impede o par e, depois do par, o encerra em silêncio. Até 2 pares ativos
e 1 pedido aberto por pessoa. Desativável pela chave `STUDY_PAIRS` em `disabledModules` (pedido pausado, sem lembrete). Lembrete semanal (quinta, 18h de Brasília) só para quem ainda não fez
o check-in da semana, reivindicado em `study_pair_reminders` (seguro com várias réplicas).

| Classe | Papel |
|---|---|
| `StudyPairService` | Pedido e casamento (reivindicação atômica do pedido da fila), check-in, encerramento, lembrete, objetivos populares |
| `StudyPairReminderScheduler` | Dispara o lembrete pelo cron `rede.study-pairs.reminder-cron` |
| `StudyPairPersistenceAdapter` | SQL direto nas tabelas `study_pair_requests`, `study_pairs`, `study_checkins`, `study_pair_reminders` (V216) |
| `StudyPairController` | Rotas `/study-pairs/**` |

Detalhes e contrato em [`STUDY_PAIRS.md`](STUDY_PAIRS.md).

## 40. ReleaseNotes (Novidades)

The "O que há de novo no Énóis" popup: admins publish a short list of plain text items from the
panel and the front shows it once per release. Separate from the admin notice (`notices/`), which is
sanitized HTML for a banner/modal. A single row in `release_note` (V225, fixed id `ativo`) with the
items as a JSON array; publishing replaces it, keeping `publishedAt` and bumping `updatedAt` (the
version key the front uses).

| Route | Description |
|---|---|
| `GET /novidades/atual` | Public read; `204` when nothing is published |
| `PUT /admin/novidades` | Publish or replace (admin) |
| `DELETE /admin/novidades` | Take it down (admin) |

Validation: 1 to 8 items, title up to 80 and description up to 240 characters, both required after
trim and `PlainText.defuse`. Contract in [`API.md`](API.md#release-notes-o-que-há-de-novo-no-énóis).

Files: `ReleaseNoteController`, `ReleaseNoteService`, `ReleaseNoteRepository`,
`ReleaseNotePersistenceAdapter`, `ReleaseNoteJpaEntity`.

## 41. Calls (Chamadas de áudio/vídeo)

1:1 na conversa e "Tamo junto" no grupo, com o painel embutido no app. Toda chamada de grupo se
chama "Tamo junto" — "Tamo junto voz" ou "Tamo junto vídeo" conforme a modalidade — e cada tópico
do grupo tem a sua própria sala, independente da sala geral. O servidor decide tudo:
quem pode começar (participante da conversa, membro do grupo), quem pode entrar (conferido no
vínculo a cada pedido e no `POST /calls/{id}/join`), em que estado a chamada está e quando vence.
Quem abre a sala já entra nela, e a sala de grupo que fica sem ninguém por mais de um minuto é
encerrada pelo servidor.
O nome da sala é um UUID gerado no servidor e **a mídia é P2P (WebRTC) entre os aparelhos**: o
backend é só o plano de controle (estado, presença, roster/host lógico, sinais SDP/ICE e
credenciais STUN/TURN efêmeras). O host lógico é o primeiro participante presente por
`(joinedAt, userId)`; se ele cair, o próximo assume sem renegociar a mídia de todos. Acima de uma
malha pequena, o app usa um anel determinístico com encaminhamento distribuído entre os
participantes. Nada de Epapo/Jitsi, gateway ou JWT externo.

| Classe | Papel |
|---|---|
| `CallService` | Começar, atender, recusar, cancelar, entrar, sair, encerrar, falhar, expirar; `joinMentoring`; host lógico e roster |
| `CallSession` / `CallState` | Agregado e máquina de estados fechada |
| `CallAudience` | Autorização pelo vínculo (conversa/grupo/evento/mesa/mentoria) |
| `CallMediaSettings` | STUN/TURN, credencial HMAC-SHA1 efêmera, prazos e limites da sinalização |
| `CallSignalService` / `CallSignalController` | Caixa de entrada e envio de sinais P2P; TTL, limite de 32 KiB e rate limit `CALL_SIGNAL` |
| `CallSignalRepository` / `CallSignalPersistenceAdapter` | Tabela `call_signals` (V428), leitura por destinatário (`after`) e purge |
| `CallExpiryWorker` | 1:1 sem resposta (40s → `MISSED`), sala de grupo vazia (1 min → `ENDED`), abandono (30 min), purge de sinais |
| `CallPersistenceAdapter` | Transições condicionais em `call_sessions`/`call_participants` (V240, `topic_id` na V250, mentoria na V428) |
| `MentoringCallLookup` / `MentoringCallLookupAdapter` | Sessão/mentor e audiência da sala de mentoria |
| `TopicLookup` / `GroupTopicLookup` | Confere que o tópico é daquele grupo antes de abrir a sala |
| `CallController` | Rotas `/calls/**` (inclui `roster` e sinais), início por vínculo e `/events/{id}/calls` |
| `CallReportService` / `CallReportController` | Denúncia da sala: quem entrou pode ser apontado; contexto em `call_reports` (V241) |

Denúncia de chamada entra na moderação como alvo `CALL`, com a captura do momento (propósito
`REPORT_CAPTURE`, servida só a moderadores) e o relato. A triagem por IA lê tudo e **não penaliza
sozinha** esse alvo: penalidade e banimento são decisão humana no painel de revisão.

Detalhes, escolha de infraestrutura e contrato em [`CHAMADAS.md`](CHAMADAS.md).

## 42. Calendar (Agenda central)

Fonte temporal única do app. Todo compromisso é uma linha de `calendar_entries` com dois escopos
independentes (`SOCIAL`, `PROFESSIONAL`), tipo só para a tela, fuso do organizador ao lado do
instante e uma origem opcional (`source_type` + `source_id`) que diz qual módulo o criou. Convites
com resposta, disponibilidade semanal, lembretes, recorrência materializada e `.ics` (export,
import e assinatura privada) vivem no mesmo módulo.

Entrada **com origem é somente leitura** na rota da agenda (409 `CALENDAR_ENTRY_SOURCE_OWNED`): quem
muda o fato é o módulo dono, por `CalendarSourceService.upsert`, que é idempotente pela origem.
Mentoria, evento e entrevista de vaga já escrevem aí; não existe segunda agenda.

| Classe | Papel |
|---|---|
| `CalendarEntry` / `CalendarEntryState` | Agregado e máquina de estados (ativo/cancelado) |
| `CalendarEntrySource` | Origem: nula ou tipo + id, nunca meio par |
| `CalendarCommandService` | Criar, editar, cancelar; recusa escrita em entrada com origem |
| `CalendarQueryService` | Agenda lida pelo dono, com o lugar dele em cada item |
| `CalendarConflictService` | O que ocupa o intervalo (leitura; sobrepor é permitido) |
| `CalendarSourceService` | Upsert idempotente por origem, para os módulos donos |
| `CalendarInvitationService` | Convites e respostas (teto de 100 participantes) |
| `CalendarAvailabilityService` | Semana substitutiva, sem janelas sobrepostas |
| `CalendarReminderService` / `CalendarReminderWorker` | Criação pela tela; envio a cada 30 s |
| `CalendarRecurrenceService` / `CalendarRecurrence` | Série materializada por relógio de parede |
| `CalendarIcsService` | Export/import com `UID` estável, `TZID` e cancelamento |
| `CalendarSubscriptionService` | Assinatura `.ics` por token (hash no banco) |
| `CalendarWindows` | Teto de um ano em toda leitura por intervalo |

Contrato completo em [`CALENDAR.md`](CALENDAR.md).

---

## 43. Éroleplay (RPG de mesa e RPG textual)

Plataforma de campanha dentro do Énóis. O produto **não depende de um sistema de RPG
específico**: os dados (campanha, ficha, mesa, mensagem, rolagem) são compartilháveis, as regras
não — cada sistema tem um adaptador próprio e um registro resolve o adaptador pelo identificador.
Um sistema sem adaptador registrado responde com erro explícito, nunca com um comportamento
genérico inventado.

Isolamento por módulo, no mesmo desenho do módulo `groups`: tabelas próprias e decisão de acesso
por matriz de capacidades, com a autorização sempre no back-end.

| Classe | Papel |
|---|---|
| `Campaign` | Campanha: slug, nome, ambientação, sistema, visibilidade, estado, dono, contagem de membros |
| `CampaignRole` / `CampaignCapability` / `CampaignPermissions` | Papel (mestre/jogador), capacidades e a matriz que decide tudo |
| `CampaignVisibility` / `CampaignStatus` | Quem entra e quem descobre; campanha arquivada sai da descoberta e recusa entrada |
| `CampaignMember` / `CampaignMembership` | Vínculo de participação e papel efetivo |
| `CampaignJoinRequest` / `CampaignJoinRequestStatus` | Pedido de entrada e sua decisão (aprovado, recusado, cancelado) |
| `CampaignSlug` | Slug legível, com dobra de acento e palavra reservada |
| `GameSystemFamily` | Família do sistema (D20, D100, custom); valor desconhecido é erro, não palpite |
| `GameTable` / `TableSeat` | Mesa da campanha (com referência opcional a uma chamada P2P nativa de voz) e lugar ocupado |
| `CampaignService` | Criar, editar, entrar, convidar, sair, remover, transferir mestria, decidir pedido, arquivar, mesas e lugares |
| `CampaignNotifier` | Avisos de entrada, pedido, convite, decisão e transferência de mestria |
| `EroleplayRepository` | Porta de saída (campanhas, membros, pedidos, mesas, lugares) |
| `EroleplayPersistenceAdapter` | Implementação JPA da porta |
| `CampaignController` | API REST em `/roleplay/campaigns` |
| `AttributeType` / `SheetAttribute` | Tipo e descritor de um atributo de ficha que o sistema define |
| `SystemAdapter` | Contrato de um sistema: identidade, procedência, família e atributos da ficha |
| `D20System` | Sistema D20 ORIGINAL do Éroleplay (`d20-generico`), não cópia de sistema comercial |
| `GameSystemRegistry` | Resolve o sistema pelo identificador; sem adaptador, erro próprio (nunca genérico) |
| `EroleplaySystemsConfig` | Publica os adapters como beans: registrar sistema novo é publicar um bean |
| `GameSystemController` | Catálogo público dos sistemas em `/roleplay/systems` |
| `DerivedAttribute` | Valor que o sistema CALCULA (modificador, por exemplo); nunca digitado nem gravado |
| `SheetTemplate` / `SheetField` | Modelo de ficha da campanha: campos do sistema e a abertura máxima de cada um |
| `SheetVisibility` | Quem enxerga UM campo: `PRIVATE` < `GAME_MASTER` < `CAMPAIGN` (máximo do modelo) |
| `SheetAudience` | Quem está lendo: dono, mestre ou outro participante — derivado do papel, nunca do corpo |
| `SheetEntry` / `CharacterSheet` | Valor preenchido com sua visibilidade efetiva, e a ficha que valida contra o modelo |
| `SheetService` | Modelo, preenchimento, quadro do grupo, leitura recortada por público e derivados |
| `CharacterSheetController` | API REST em `/roleplay/campaigns/{id}/sheets` |
| `SheetTemplateJpaEntity` / `CharacterSheetJpaEntity` | Persistência (V294), com os valores em JSON `longtext` |
| `DiceExpression` | A gramática do que rolar (`NdF` + constantes), interpretada e sorteada NO SERVIDOR |
| `DiceRoll` | O registro imutável da rolagem: quem, quando, cada dado, soma, rótulo, teto |
| `RollRequest` / `RollRequestStatus` | O pedido do mestre (PENDING → ANSWERED, uma única resposta) |
| `DiceService` | Rolar, pedir, responder, histórico e leitura recortada por público |
| `DiceRollController` | API REST em `/roleplay/campaigns/{id}/rolls` |
| `DiceRollJpaEntity` / `RollRequestJpaEntity` | Persistência (V295), com os dados individuais em JSON `longtext` |
| `ChatChannel` | Os dois canais da mesa: IC (na voz do personagem) e OOC (coordenação) |
| `CampaignMessage` | A mensagem do chat: criada uma vez, sem reescrita; fixação é metadado do mestre |
| `CampaignChatService` | Publicar, histórico recortado por leitor, fixados, fixar/desfixar, presença |
| `CampaignChatController` | API REST em `/roleplay/campaigns/{id}/chat` |
| `CampaignMessageJpaEntity` | Persistência (V296) |
| `CampaignChatChanged` | Evento de "chat mudou", entregue ao stream de mensagens depois do commit |
| `LibrarySheet` | A cópia pública de uma ficha: nome do personagem, sistema de jogo e o recorte aberto à campanha |
| `LibraryService` | Publicar, republicar, despublicar, ler e listar a biblioteca; a autorização é do dono da ficha |
| `LibraryController` | API REST em `/roleplay/library` e `/roleplay/campaigns/{id}/sheets/{sheetId}/publish` |
| `LibrarySheetJpaEntity` | Persistência (V326), com os campos públicos em JSON `longtext` |
| `CampaignAuditTrail` | Os atos de campanha na trilha única do sistema (`audit_logs`), com ação `ROLEPLAY_*` e metadata mínimo |
| `AdminRoleplayController` | Histórico de auditoria da campanha em `/admin/roleplay/campaigns/{id}/history` (exclusivo de administrador) |
| `RoleplayMetricsService` | Agregado do módulo no painel de monitorabilidade (`GET /admin/monitoring/roleplay`), só números — cache de 1 minuto configurável |

Regras que valem sempre:

- A listagem pública devolve apenas campanhas `PUBLIC` e `ACTIVE`, e apenas a apresentação —
  nunca participantes, mesas ou conteúdo interno.
- Só existe um mestre por campanha: ele precisa transferir a mestria antes de sair.
- A decisão de um pedido de entrada é atômica; a segunda decisão devolve
  `REQUEST_ALREADY_DECIDED`.
- A voz da mesa referencia uma chamada P2P nativa (`voiceRoomId`); o módulo não cria
  sala de voz paralela. A voz é estado da mesa como cena e ordem: abrir a sala (ou devolvê-la) é
  ato do mestre; consultar a sala aberta é leitura de participante. Uma chamada encerrada libera
  a abertura de uma nova.
- A rota de voz recebe campanha e mesa no path: a mesa tem de pertencer à campanha informada
  (mesa desconhecida ou de outra campanha é 404) antes de qualquer delegação ao serviço de
  chamadas — o tableId sozinho não decide. A leitura da sala aberta é tolerante (não-participante
  lê vazio); a recusa de entrada é do join, que devolve os parâmetros P2P e reavalia a autorização.
- Os atos de campanha (criação, edição, entrada, pedido, decisão, convite, saída, remoção,
  transferência de mestria, arquivamento, criação de mesa) ficam na trilha única de auditoria do
  sistema (`audit_logs`), com prefixo `ROLEPLAY_*` e a campanha como alvo — não há trilha própria
  do módulo. O metadata carrega identificadores, papéis e mudanças de estado; o conteúdo livre da
  campanha (descrição, ambientação) nunca entra. A leitura do histórico é exclusiva de
  administrador: sem sessão é 401, sessão comum é 403 e campanha desconhecida é 404.
- O painel vê o módulo por números, nunca por conteúdo: o agregado em
  `/admin/monitoring/roleplay` é exclusivo de moderador, cacheado por um minuto e não expõe
  nome, slug, descrição nem id de pessoa — o mesmo recorte de privacidade da trilha.
- A campanha guarda só o IDENTIFICADOR do sistema, nunca as regras. Um sistema sem adaptador
  registrado responde com erro próprio; a família que a campanha grava vem do adaptador, não do
  pedido do cliente.

### Privacidade da ficha

A ficha não é uma coisa só: o nome do personagem a mesa inteira conhece, o histórico o mestre lê e
o segredo que o jogador escreveu não sai dele. Por isso a privacidade é **por campo**, com duas
réguas distintas:

- o **modelo** (`SheetVisibility`) define o máximo que cada campo pode abrir, e quem decide é o
  mestre — o jogador pode fechar mais, nunca abrir além do autorizado;
- a **leitura** (`SheetAudience`) é calculada no serviço a partir de quem é a ficha e do papel de
  quem pede; o público nunca vem do corpo da requisição.

O recorte é aplicado **na resposta**, não na tela: quem lê recebe o objeto já filtrado. A mesma
régua vale na gravação, que devolve a leitura do dono — não existe caminho que devolva um campo que
a leitura esconderia.

| Leitor | Enxerga |
|---|---|
| Dono | A própria ficha inteira, inclusive os campos `PRIVATE` |
| Mestre | `GAME_MASTER` e `CAMPAIGN` de todos; `PRIVATE` de ninguém |
| Outro participante | Só os campos `CAMPAIGN`, e só pelo **quadro** da campanha |
| Jogador pedindo a ficha de outro | `403 FORBIDDEN` |

`PRIVATE` **não é o degrau mais fechado da escada — é a exceção do dono**: nem o mestre lê o
segredo do jogador. Por isso a régua de público é escrita caso a caso, e não por comparação de
ordem.

IDOR e enumeração são barrados na API: a rota de ficha alheia confere o papel antes de buscar o
registro, e o quadro sempre traz o nome do personagem — uma ficha inteiramente fechada não
desaparece da lista, porque sumir revelaria que há algo a esconder.

Preencher exige participar da campanha, e a validação de valor (tipo, limite, opções,
obrigatoriedade, visibilidade) é toda do servidor. Fechar um campo no modelo fecha o que já está
preenchido, sem esperar nova gravação. Trocar o sistema de regras com ficha preenchida é recusado
com `SHEET_SYSTEM_LOCKED`. Derivado nunca é gravado: é recalculado na leitura e só aparece quando o
público também enxerga o campo de origem.

### Integridade da rolagem

O resultado **sempre sai do servidor**: o corpo descreve o que rolar, e o sorteio usa a fonte de
aleatoriedade do próprio servidor (`SecureRandom`). Não existe caminho — rota, corpo ou construtor —
que aceite um resultado pronto. O registro é imutável por desenho: a classe não tem método que
reescreva expressão, dados ou total, a porta de persistência não expõe atualização nem remoção, e a
API não tem rota de edição. Cada dado individual fica gravado (JSON `longtext`), então "2d6+3 deu 9"
é sempre conferível na mesa.

O pedido de rolagem avisa o jogador pela notificação `ROLEPLAY_ROLL_REQUESTED`, pelo mesmo
notificador da campanha — e com a MESMA regra de privacidade das demais notificações: o corpo não
leva expressão nem motivo, só a campanha.

A visibilidade da rolagem é a MESMA régua da ficha (`SheetVisibility`): a rolagem nasce com um teto,
o jogador pode fechar a própria, e o `PRIVATE` continua sendo a exceção do dono — nem o mestre lê.
A resposta a um pedido nunca passa do teto gravado no pedido, e o pedido responde UMA vez: a segunda
resposta é recusada com 409, que é o que impede rolar de novo até dar o número bom.

### O chat da campanha

O chat é a cena e a coordenação da mesa, e vive DENTRO da campanha: quem não participa não lê
nada — nem o canal público. Os canais são dois e a diferença é semântica: em `IC` a pessoa fala
na voz do personagem; em `OOC`, como si mesma. O par (campanha, canal) é o endereço; não há
entidade de canal para configurar.

O aparte privado (`recipientId`) é tri-lateral: remetente, destinatário e mestre leem — o mestre é
da mesa, e a cena não se esconde de quem arbitra o jogo. O recorte é aplicado NA RESPOSTA, por
leitor: na listagem a mensagem alheia simplesmente não entra; na leitura por id a recusa é 404,
porque "não existe para você" é o que não confirma existência.

A mensagem é criada uma vez e não se reescreve (não há PUT nem DELETE). O único estado que muda é
a FIXAÇÃO: decisão do mestre, idempotente nos dois sentidos, que não altera uma vírgula do que
está escrito. Todo aviso de mudança sai pelo evento `campaign` do stream de mensagens — o corpo só
leva o id da campanha; o cliente recarrega pelo endpoint, que autoriza de novo. A presença da mesa
é a lista de participantes cruzada com quem tem stream aberto, e só é respondida a quem passou
pela fronteira da campanha.

### A voz da mesa e o estado vivo

A voz da mesa NÃO tem sala própria: abrir a voz cria (ou devolve) uma chamada P2P nativa com
vínculo `table_id` — a quarta vinculação, ao lado de conversa, grupo e encontro. A mesa guarda o
ID DA CHAMADA, e só o id: os parâmetros P2P de entrada saem apenas pelo `join` das chamadas, que
reavalia a autorização a cada pedido. O público da voz é a campanha — participante
entra; visitante leva 403 nem vê a sala "ao vivo". Quem abre já entra dentro, o grupo não toca
ninguém (`CALL_TABLE_LIVE`, um aviso contado por chamada, mapeado na preferência de grupos), e a
segunda abertura devolve a MESMA chamada — não nasce sala duplicada.

O estado da mesa é o oposto do histórico (chat, rolagens): é VIVO, uma linha por mesa, reescrito
a cada clique. Nele vivem a ordem de fala (teto 20, sem repetição), a vez, a cena visível e os
tokens posicionados em células de grid. Quem manda no estado é o mestre; o jogador tem exatamente
dois poderes: assumir e limpar a própria vez. Token de personagem move o dono; token de cenário
(porta, baú, monstro) só o mestre. Leitura exige participação; escrita de ordem/cena exige
mestria; a matriz de capacidades decide, como em todo o módulo. Toda mudança publica o mesmo
evento `campaign` do chat — os participantes redesenharem a mesa recarregando por GET, que
autoriza de novo.

Contrato completo em [`EROLEPLAY-RFC.md`](EROLEPLAY-RFC.md); estado e próxima tarefa em
[`EROLEPLAY-ROADMAP.md`](EROLEPLAY-ROADMAP.md).
### O atlas do mundo (World Builder)

O mundo da campanha é uma entidade só com cinco naturezas (`WorldKind`): `LOCALE` (local),
`CHARACTER` (NPC), `ITEM` (item), `PLOT` (pista/rumor) e `LORE` (história do mundo). O que muda
por sistema de regras é a FICHA (fase 3), não a lore — por isso o atlas não fala com o registro
de sistemas: título, corpo, tags e, opcionalmente, a ficha de um personagem da MESMA campanha
(o id da ficha nunca sai na API; sai `linkedSheetName`, o nome do personagem).

O mundo é do grupo: qualquer participante registra (`POST_IN_CAMPAIGN`), edita e apaga o que
escreveu; o mestre (`MANAGE_CAMPAIGN`) pode em tudo. Leitura exige participação — o atlas nunca
sai da campanha, e entrada de outra campanha responde 404 ("não existe para você"), não 403.
Persistência V298 (`roleplay_world_entries`), uma linha por entrada, sem FK. Busca por texto é
no serviço, sobre o atlas recente — a coluna de corpo é CLOB e não participa de `lower()` JPQL.

### A biblioteca de personagens (Fase 8)

A biblioteca é o catálogo público do Éroleplay: as fichas que os jogadores QUEREM compartilhar.
O que entra ali não é a ficha, é uma **cópia** — uma estampa do recorte que o dono já abriu à
campanha (`SheetAudience.MEMBER`). Quem publica é o dono da ficha; o mestre não publica a ficha
de outro jogador, e o conteúdo privado por definição continua privado mesmo depois de republicado.

A cópia tem id próprio: a projeção pública não carrega o id da ficha, o da campanha nem o do dono,
então não há como enumerar fichas pelo catálogo. Ficha de terceiro e ficha inexistente devolvem o
mesmo 404. Republicar atualiza a mesma cópia (mesmo id, mesmo dono, mesmo instante de primeira
publicação); despublicar apaga a cópia e nunca toca na ficha — ela continua existindo na campanha.

Persistência V326 (`roleplay_published_sheets`), uma linha por cópia, sem FK. A busca é por nome do
personagem ou pelo sistema de jogo, em JPQL sobre colunas curtas — o corpo da cópia fica em
`longtext` e não participa de `lower()` JPQL.

## 44. Tradução (LibreTranslate)

Tradução de postagens sob demanda para `pt-BR`, `en` e `es`. O idioma da interface vem dos
catálogos do front; o backend traduz apenas conteúdo de post, quando o cliente pede pelo botão
**Traduzir** ou pela preferência **Ativar tradução automática de postagens** (opt-in, desligada
por padrão). O navegador nunca fala com o motor: o backend chama o LibreTranslate da
`enois-node3` atrás de uma rota TLS do Traefik restrita aos IPs dos backends. O código segue
desligado por padrão (`rede.traducao.enabled=false`; `REDE_TRADUCAO_ENABLED=true` e
`LIBRETRANSLATE_URL` para ligar) e os deploys de QA e produção já ligam as duas variáveis.

`POST /feed/posts/{postId}/translations` é rota pública de escrita (sessão opcional para respeitar
visibilidade e bloqueios), limitada por IP. `PostView.language` é derivado na leitura. O cache fica
em `content_translations` (V427) por hash de `content` + `articleBody` e idioma de destino; editar
o post gera nova chave. Blocos de código cercados ou inline, HTML, URLs, menções e marcações são
preservados fora do texto enviado ao motor, e a tradução é recusada se algum trecho protegido não
voltar idêntico. `pageHtml` e citação de repost não são traduzidos nesta versão.

`/me/preferences` ganhou `preferredLocale` (`pt-BR`, `en`, `es` ou nulo = detectar no aparelho) e
`autoTranslatePosts`. Detalhes em [`TRADUCAO.md`](TRADUCAO.md).
