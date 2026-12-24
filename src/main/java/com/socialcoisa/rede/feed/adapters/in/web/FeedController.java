package com.socialcoisa.rede.feed.adapters.in.web;

import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.util.StringUtils;

import com.socialcoisa.rede.feed.application.BulkDeletePostsCommand;
import com.socialcoisa.rede.feed.application.CommentOnPostCommand;
import com.socialcoisa.rede.feed.application.DeletePostCommand;
import com.socialcoisa.rede.feed.application.EditPostCommand;
import com.socialcoisa.rede.feed.application.GetFeedQuery;
import com.socialcoisa.rede.feed.application.GetCommentsQuery;
import com.socialcoisa.rede.feed.application.GetProfilePostsQuery;
import com.socialcoisa.rede.feed.application.PostActionCommand;
import com.socialcoisa.rede.feed.application.PostInteractionService;
import com.socialcoisa.rede.feed.application.PublishPostCommand;
import com.socialcoisa.rede.feed.application.ReactToPostCommand;
import com.socialcoisa.rede.feed.domain.FeedTab;
import com.socialcoisa.rede.feed.application.port.in.BulkDeletePostsUseCase;
import com.socialcoisa.rede.feed.application.port.in.CommentOnPostUseCase;
import com.socialcoisa.rede.feed.application.port.in.DeletePostUseCase;
import com.socialcoisa.rede.feed.application.port.in.EditPostUseCase;
import com.socialcoisa.rede.feed.application.port.in.RestorePostUseCase;
import com.socialcoisa.rede.feed.application.port.in.GetCommentsUseCase;
import com.socialcoisa.rede.feed.application.port.in.GetFeedUseCase;
import com.socialcoisa.rede.feed.application.port.in.GetPostUseCase;
import com.socialcoisa.rede.feed.application.port.in.GetProfilePostsUseCase;
import com.socialcoisa.rede.feed.application.port.out.CommentRepository;
import com.socialcoisa.rede.feed.application.port.in.PublishPostUseCase;
import com.socialcoisa.rede.feed.application.port.in.ReactToPostUseCase;
import com.socialcoisa.rede.feed.application.port.in.SavePostUseCase;
import com.socialcoisa.rede.feed.application.port.in.SharePostUseCase;
import com.socialcoisa.rede.feed.application.PostView;
import com.socialcoisa.rede.feed.application.RepostPostService;
import com.socialcoisa.rede.feed.application.port.out.PostInteractionRepository;
import com.socialcoisa.rede.feed.domain.Post;
import com.socialcoisa.rede.feed.domain.PostId;
import com.socialcoisa.rede.feed.domain.UserId;
import com.socialcoisa.rede.shared.blocks.BlockedUsersReader;
import com.socialcoisa.rede.idempotency.application.CommandResponse;
import com.socialcoisa.rede.idempotency.application.IdempotencyApplicationService;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;
import com.socialcoisa.rede.moderation.application.HoneypotGuard;
import com.socialcoisa.rede.shared.web.CursorCodec;

@RestController
class FeedController {

	private final PublishPostUseCase publishPostUseCase;
	private final GetFeedUseCase getFeedUseCase;
	private final GetPostUseCase getPostUseCase;
	private final GetProfilePostsUseCase getProfilePostsUseCase;
	private final com.socialcoisa.rede.feed.application.port.in.GetDiarioUseCase getDiario;
	private final DeletePostUseCase deletePostUseCase;
	private final EditPostUseCase editPostUseCase;
	private final RestorePostUseCase restorePostUseCase;
	private final BulkDeletePostsUseCase bulkDeletePostsUseCase;
	private final CommentOnPostUseCase commentOnPostUseCase;
	private final GetCommentsUseCase getCommentsUseCase;
	private final ReactToPostUseCase reactToPostUseCase;
	private final SavePostUseCase savePostUseCase;
	private final SharePostUseCase sharePostUseCase;
	private final RepostPostService repostPostService;
	private final IdempotencyApplicationService idempotency;
	private final CurrentUserResolver currentUserResolver;
	private final PostInteractionRepository postInteractionRepository;
	private final CommentRepository commentRepository;
	private final com.socialcoisa.rede.feed.application.port.out.PostRepository postRepository;
	private final CursorCodec cursorCodec;
	private final BlockedUsersReader blockedUsersReader;
	private final Clock clock;
	private final com.socialcoisa.rede.media.application.port.in.ValidateMediaOwnershipUseCase mediaOwnershipValidator;
	private final HoneypotGuard honeypots;
	private final com.socialcoisa.rede.coin.application.CoinService coins;
	private final com.socialcoisa.rede.feed.application.port.out.OutboxEventRepository outboxEventRepository;
	private final com.socialcoisa.rede.feed.application.port.out.FeedSeenMarkerRepository feedSeenMarkers;
	private final com.socialcoisa.rede.feed.application.port.in.VotePollUseCase votePoll;
	private final com.socialcoisa.rede.feed.application.DeleteCommentService deleteComment;
	private final com.socialcoisa.rede.feed.application.ProfilePinService profilePins;
	private final com.socialcoisa.rede.profile.application.port.out.UserProfileRepository userProfileRepository;
	/** Resposta do voto da enquete (PollView): o endpoint devolve o estado da enquete em JSON. */
	private final tools.jackson.databind.ObjectMapper pollJson = new tools.jackson.databind.ObjectMapper();

	FeedController(PublishPostUseCase publishPostUseCase, GetFeedUseCase getFeedUseCase, GetPostUseCase getPostUseCase,
			GetProfilePostsUseCase getProfilePostsUseCase,
			com.socialcoisa.rede.feed.application.port.in.GetDiarioUseCase getDiario,
			DeletePostUseCase deletePostUseCase,
			EditPostUseCase editPostUseCase, RestorePostUseCase restorePostUseCase,
			BulkDeletePostsUseCase bulkDeletePostsUseCase, CommentOnPostUseCase commentOnPostUseCase,
			GetCommentsUseCase getCommentsUseCase, ReactToPostUseCase reactToPostUseCase,
			SavePostUseCase savePostUseCase, SharePostUseCase sharePostUseCase,
			RepostPostService repostPostService,
			IdempotencyApplicationService idempotency, CurrentUserResolver currentUserResolver,
			PostInteractionRepository postInteractionRepository, CommentRepository commentRepository,
			com.socialcoisa.rede.feed.application.port.out.PostRepository postRepository,
			CursorCodec cursorCodec, BlockedUsersReader blockedUsersReader, Clock clock,
			com.socialcoisa.rede.media.application.port.in.ValidateMediaOwnershipUseCase mediaOwnershipValidator,
			HoneypotGuard honeypots,
			com.socialcoisa.rede.feed.application.port.out.OutboxEventRepository outboxEventRepository,
			com.socialcoisa.rede.coin.application.CoinService coins,
			com.socialcoisa.rede.feed.application.port.out.FeedSeenMarkerRepository feedSeenMarkers,
			com.socialcoisa.rede.feed.application.port.in.VotePollUseCase votePoll,
			com.socialcoisa.rede.feed.application.DeleteCommentService deleteComment,
			com.socialcoisa.rede.feed.application.ProfilePinService profilePins,
			com.socialcoisa.rede.profile.application.port.out.UserProfileRepository userProfileRepository) {
		this.profilePins = profilePins;
		this.userProfileRepository = userProfileRepository;
		this.coins = coins;
		this.publishPostUseCase = publishPostUseCase;
		this.getFeedUseCase = getFeedUseCase;
		this.getPostUseCase = getPostUseCase;
		this.getProfilePostsUseCase = getProfilePostsUseCase;
		this.getDiario = getDiario;
		this.deletePostUseCase = deletePostUseCase;
		this.editPostUseCase = editPostUseCase;
		this.restorePostUseCase = restorePostUseCase;
		this.bulkDeletePostsUseCase = bulkDeletePostsUseCase;
		this.commentOnPostUseCase = commentOnPostUseCase;
		this.getCommentsUseCase = getCommentsUseCase;
		this.reactToPostUseCase = reactToPostUseCase;
		this.savePostUseCase = savePostUseCase;
		this.sharePostUseCase = sharePostUseCase;
		this.repostPostService = repostPostService;
		this.idempotency = idempotency;
		this.currentUserResolver = currentUserResolver;
		this.postInteractionRepository = postInteractionRepository;
		this.commentRepository = commentRepository;
		this.postRepository = postRepository;
		this.cursorCodec = cursorCodec;
		this.blockedUsersReader = blockedUsersReader;
		this.clock = clock;
		this.mediaOwnershipValidator = mediaOwnershipValidator;
		this.honeypots = honeypots;
		this.outboxEventRepository = outboxEventRepository;
		this.feedSeenMarkers = feedSeenMarkers;
		this.votePoll = votePoll;
		this.deleteComment = deleteComment;
	}

	/**
	 * O campo-armadilha é do {@code HoneypotGuard}: quem preencheu já foi banido pelo interceptor
	 * de escrita, e a rota só responde o id inexistente no formato do app (a escrita não acontece).
	 */
	@PostMapping("/feed/posts")
	ResponseEntity<String> publish(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@RequestBody PublishPostRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		if (StringUtils.hasText(request.website())) {
			return ResponseEntity.status(201)
				.body("{\"id\":\"post_" + java.util.UUID.randomUUID().toString().replace("-", "") + "\"}");
		}
		// A standalone post a person writes must declare its topic: without one it misses the feed
		// filters and "O que quero ver". Checked here, at the person's entry point, because system
		// publishers (blog, games, legacy scheduled posts) go through the same use case without one.
		if (!StringUtils.hasText(request.communityId())
				&& !StringUtils.hasText(request.topic())) {
			throw new ApiException(400, "TOPIC_REQUIRED", "Escolha o assunto da publicação.");
		}
		// Imagem no meio do texto: todo marcador {{media:id}} precisa referenciar anexo do autor.
		com.socialcoisa.rede.shared.text.InlineMedia.validate(request.content(), request.mediaIds());
		String hash = idempotency.hash(request);
		return idempotency.execute(user.id(), "POST", "/api/feed/posts", idempotencyKey, hash, () -> {
			var published = publishPostUseCase.publish(new PublishPostCommand(user.id(), request.type(), request.content(),
				request.pageHtml(), request.articleBody(), request.tags(), request.mediaIds(), request.communityId(),
				request.mentionedUserIds(), request.topic(), request.channelId(), Boolean.TRUE.equals(request.mediaSpoiler()),
				request.pollOptions(), Boolean.TRUE.equals(request.pollMultipleChoice()), request.pollEndsAt(),
				Boolean.TRUE.equals(request.alsoCorporate())));
			// Presence counts here and not inside PublishPostService: the scheduler also publishes
			// through it, and a scheduled post going live is not the person being here today.
			coins.recordPresence(user.id().value());
			return new CommandResponse(201, published);
		});
	}

	@GetMapping("/feed")
	Object feed(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit,
			@RequestParam(defaultValue = "FOR_YOU") FeedTab tab,
			@RequestParam(required = false) Set<com.socialcoisa.rede.feed.domain.PostType> type,
			@RequestParam(required = false) Boolean resolved) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		Optional<Instant> before = tab == FeedTab.TRENDING ? Optional.empty() : cursorCodec.decode(cursor);
		var page = getFeedUseCase.getFeed(new GetFeedQuery(user.id(), before, limit, tab,
			type == null ? Set.of() : type, resolved, tab == FeedTab.TRENDING
				? com.socialcoisa.rede.feed.application.TrendingCursor.decode(cursor) : null));
		// "Voce esta em dia": only the first page carries the marker (see FeedResponse).
		boolean withMarker = before.isEmpty() && FeedResponse.carriesMarker(tab);
		return FeedResponse.of(page, withMarker ? feedSeenMarkers.lastSeenAt(user.id()).orElse(null) : null);
	}

	/**
	 * Leitura de um post unico. E PUBLICA de proposito: e para onde o link compartilhado aponta, e
	 * exigir sessao aqui fazia o destinatario cair no login (ou ver "post nao encontrado").
	 * A sessao, quando existe, so acrescenta o estado do proprio visitante (reacao) e respeita
	 * bloqueio; sem ela a leitura e anonima.
	 */
	@GetMapping("/feed/posts/{postId}")
	Object post(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String postId) {
		return getPostUseCase.getPost(postId, viewerIdOrNull(sessionToken));
	}

	/** Resolve o visitante quando ha sessao valida e verificada; sem isso devolve null (leitura anonima). */
	private UserId viewerIdOrNull(String sessionToken) {
		try {
			return currentUserResolver.resolve(sessionToken).id();
		}
		catch (RuntimeException exception) {
			return null;
		}
	}

	@GetMapping("/users/{username}/posts")
	Object profilePosts(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken, @PathVariable String username,
			@RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "20") int limit,
			@RequestParam(defaultValue = "ALL") com.socialcoisa.rede.feed.domain.ProfileTab tab) {
		// Leitura publica: sem sessao valida o visitante e NINGUEM (nunca o username do perfil, que
		// virava um "leitor" inventado e desligava o filtro de bloqueio).
		return getProfilePostsUseCase.getProfilePosts(new GetProfilePostsQuery(
			viewerIdOrNull(sessionToken), username, cursorCodec.decode(cursor), limit, tab, cursor == null || cursor.isBlank()));
	}

	/**
	 * O post fixado no topo do perfil (um so, da propria pessoa). Visitante pode ler. Perfil sem
	 * fixado e o estado normal, nao uma falha: responde 204. Como 404 o navegador marcava a leitura
	 * boa como erro no console de todo perfil sem pin.
	 */
	@GetMapping("/users/{username}/pin")
	Object profilePin(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String username) {
		UserId authorId = resolveProfileAuthor(username);
		String postId = profilePins.findPostId(authorId).orElse(null);
		if (postId == null) {
			return ResponseEntity.noContent().build();
		}
		return getPostUseCase.getPost(postId, viewerIdOrNull(sessionToken));
	}

	/** Fixa no proprio perfil: so o dono, e so atas publicacao que o perfil lista. Substitui a anterior. */
	@PostMapping("/users/{username}/pin")
	ResponseEntity<String> pinProfilePost(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String username, @RequestBody ProfilePinRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireOwnProfile(username, user.id());
		if (request == null || request.postId() == null || request.postId().isBlank()) {
			throw new ApiException(400, "BAD_REQUEST", "Informe o post.");
		}
		String hash = idempotency.hash(Map.of("authorId", user.id().value(), "postId", request.postId(), "pin", "v1"));
		return idempotency.execute(user.id(), "POST", "/api/users/{username}/pin", idempotencyKey, hash, () -> {
			profilePins.pin(user.id(), request.postId());
			// O fixado que acabou de entrar no topo: a leitura de um post so nao sabe disso, so o perfil.
			return new CommandResponse(200, getPostUseCase.getPost(request.postId().trim(), user.id()).withPinned(true));
		});
	}

	@DeleteMapping("/users/{username}/pin")
	ResponseEntity<String> unpinProfilePost(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String username) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireOwnProfile(username, user.id());
		String hash = idempotency.hash(Map.of("authorId", user.id().value(), "action", "unpin", "pin", "v1"));
		return idempotency.execute(user.id(), "DELETE", "/api/users/{username}/pin", idempotencyKey, hash, () -> {
			profilePins.unpin(user.id());
			return new CommandResponse(200, Map.of("status", "UNPINNED"));
		});
	}

	private UserId resolveProfileAuthor(String username) {
		return new UserId(userProfileRepository.findByUsername(username)
			.map(com.socialcoisa.rede.profile.domain.UserProfile::id)
			.orElse(username));
	}

	/**
	 * O caminho traz o @ de quem fixa; a sessao e quem manda. O @ da propria conta passa; outro e 403.
	 */
	private void requireOwnProfile(String username, UserId userId) {
		boolean own = userProfileRepository.findById(userId.value())
			.map(profile -> profile.username().equalsIgnoreCase(username))
			.orElse(userId.value().equals(username));
		if (!own) {
			throw new ApiException(403, "FORBIDDEN", "So da para fixar publicacao no proprio perfil.");
		}
	}

	@GetMapping("/users/{username}/replies")
	Object profileReplies(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String username,
			@RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "20") int limit) {
		return getProfilePostsUseCase.getProfileReplies(
			viewerIdOrNull(sessionToken), username, cursorCodec.decode(cursor), limit);
	}

	/**
	 * Diario de atividade do perfil: linha do tempo unificada (publicacoes, reposts e, para o
	 * proprio dono, comentarios). Leitura publica como as demais abas do perfil; o dono e
	 * reconhecido pela sessao pra incluir os comentarios, que continuam privados pra visitantes.
	 */
	@GetMapping("/users/{username}/diario")
	Object profileDiario(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String username,
			@RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "20") int limit) {
		return getDiario.getDiario(
			viewerIdOrNull(sessionToken), username, cursorCodec.decode(cursor), limit);
	}

	@DeleteMapping("/feed/posts/{postId}")
	ResponseEntity<String> delete(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String postId, @RequestParam(required = false) String reason) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		Map<String, String> payload = new LinkedHashMap<>();
		payload.put("postId", postId);
		payload.put("reason", reason == null ? "" : reason);
		String hash = idempotency.hash(payload);
		return idempotency.execute(user.id(), "DELETE", "/api/feed/posts/{postId}", idempotencyKey, hash,
			() -> new CommandResponse(200, deletePostUseCase.delete(new DeletePostCommand(user.id(), new PostId(postId),
				reason))));
	}

	/** Edicao do proprio post (conteudo e tags). A autorizacao e do autor, validada no backend. */
	@PatchMapping("/feed/posts/{postId}")
	ResponseEntity<String> edit(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String postId, @RequestBody EditPostRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("postId", postId);
		payload.put("content", request.content() == null ? "" : request.content());
		// Sem a pagina no hash, duas edicoes diferentes do mesmo post (com a mesma chave de
		// idempotencia) seriam tratadas como a mesma chamada e a segunda nao chegaria a gravar.
		payload.put("pageHtml", request.pageHtml() == null ? "" : request.pageHtml());
		payload.put("articleBody", request.articleBody() == null ? "" : request.articleBody());
		payload.put("tags", request.tags() == null ? List.of() : request.tags());
		payload.put("type", request.type() == null ? "" : request.type());
		payload.put("topic", request.topic() == null ? "" : request.topic());
		// Imagem no meio do texto: a edição não mexe nos anexos (eles continuam os do post),
		// então o marcador precisa referenciar uma mídia que o post JÁ tem.
		com.socialcoisa.rede.shared.text.InlineMedia.validate(request.content(),
			postRepository.findById(new PostId(postId)).map(p -> p.mediaIds()).orElse(java.util.List.of()));
		String hash = idempotency.hash(payload);
		return idempotency.execute(user.id(), "PATCH", "/api/feed/posts/{postId}", idempotencyKey, hash,
			() -> new CommandResponse(200, editPostUseCase.edit(new EditPostCommand(user.id(), new PostId(postId),
				request.content(), request.pageHtml(), request.articleBody(), request.tags(),
				tipoDoPost(request.type()), request.topic()))));
	}

	/** Tipo informado na edicao (nulo = mantem); string desconhecida e 400, nunca 500. */
	private static com.socialcoisa.rede.feed.domain.PostType tipoDoPost(String tipo) {
		if (tipo == null || tipo.isBlank()) {
			return null;
		}
		try {
			return com.socialcoisa.rede.feed.domain.PostType.valueOf(tipo.trim().toUpperCase());
		}
		catch (IllegalArgumentException error) {
			throw new ApiException(400, "TIPO_INVALIDO", "Tipo de publicação desconhecido.");
		}
	}

	/** Desfaz a exclusao do proprio post (o "desfazer" do aviso de exclusao). */
	@PostMapping("/feed/posts/{postId}/restore")
	ResponseEntity<String> restore(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String postId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(Map.of("postId", postId, "op", "restore"));
		return idempotency.execute(user.id(), "POST", "/api/feed/posts/{postId}/restore", idempotencyKey, hash,
			() -> new CommandResponse(200, restorePostUseCase.restore(user.id(), new PostId(postId))));
	}

	@PostMapping("/feed/posts/bulk-delete")
	ResponseEntity<String> bulkDelete(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@RequestBody BulkDeletePostsRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		List<String> normalizedIds = request.postIds() == null ? List.of()
			: request.postIds().stream().filter(id -> id != null && !id.isBlank()).map(String::trim).distinct()
				.sorted(Comparator.naturalOrder()).toList();
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("postIds", normalizedIds);
		payload.put("reason", request.reason() == null ? "" : request.reason());
		String hash = idempotency.hash(payload);
		List<PostId> postIds = normalizedIds.stream().map(PostId::new).toList();
		return idempotency.execute(user.id(), "POST", "/api/feed/posts/bulk-delete", idempotencyKey, hash,
			() -> new CommandResponse(200, bulkDeletePostsUseCase.delete(new BulkDeletePostsCommand(user.id(), postIds,
				request.reason()))));
	}

	@PostMapping("/feed/posts/{postId}/comments")
	ResponseEntity<String> comment(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String postId, @RequestBody CommentOnPostRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireVisible(postId, user.id());
		// Campo-armadilha: o interceptor de escrita já banou e devolveu a resposta falsa; a lista
		// não ensina o bot a diferença.
		if (StringUtils.hasText(request.website())) {
			return ResponseEntity.status(201)
				.body("{\"id\":\"comment_" + java.util.UUID.randomUUID().toString().replace("-", "") + "\"}");
		}
		// Imagem no meio do texto no comentário também (mesmo caminho do post).
		com.socialcoisa.rede.shared.text.InlineMedia.validate(request.content(), request.mediaIds());
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("postId", postId);
		payload.put("parentCommentId", request.parentCommentId() == null ? "" : request.parentCommentId());
		payload.put("content", request.content() == null ? "" : request.content());
		payload.put("mediaIds", request.mediaIds() == null ? List.of() : request.mediaIds());
		payload.put("mediaSpoiler", Boolean.TRUE.equals(request.mediaSpoiler()));
		String hash = idempotency.hash(payload);
		return idempotency.execute(user.id(), "POST", "/api/feed/posts/{postId}/comments", idempotencyKey, hash,
			() -> new CommandResponse(201, commentOnPostUseCase.comment(new CommentOnPostCommand(user.id(),
				new PostId(postId), request.parentCommentId(), request.content(), request.mediaIds(),
				request.mentionedUserIds(), Boolean.TRUE.equals(request.mediaSpoiler())))));
	}

	@GetMapping("/feed/posts/{postId}/comments")
	Object comments(@PathVariable String postId, @RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "20") int limit,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		// Sessao opcional: ela so serve para esconder comentarios de quem o visitante bloqueou.
		UserId viewer = viewerId(sessionToken);
		requireVisible(postId, viewer);
		return getCommentsUseCase.getComments(new GetCommentsQuery(new PostId(postId), cursorCodec.decode(cursor), limit,
			Optional.ofNullable(viewer)));
	}

	/** Guarda comum: a rota so age sobre um post que quem pediu pode ver (canal privado incluso). */
	private void requireVisible(String postId, UserId viewer) {
		getPostUseCase.requireVisible(postId, viewer);
	}

	private com.socialcoisa.rede.feed.domain.UserId viewerId(String sessionToken) {
		try {
			return currentUserResolver.resolve(sessionToken).id();
		}
		catch (RuntimeException exception) {
			return null;
		}
	}

	@PostMapping("/feed/posts/{postId}/reactions")
	ResponseEntity<String> react(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String postId, @RequestBody ReactToPostRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireVisible(postId, user.id());
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("postId", postId);
		payload.put("type", request.type() == null ? "" : request.type());
		String hash = idempotency.hash(payload);
		return idempotency.execute(user.id(), "POST", "/api/feed/posts/{postId}/reactions", idempotencyKey, hash,
			() -> new CommandResponse(200, reactToPostUseCase.react(new ReactToPostCommand(user.id(),
				new PostId(postId), request.type()))));
	}

	@DeleteMapping("/feed/posts/{postId}/reactions")
	ResponseEntity<String> removeReaction(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String postId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireVisible(postId, user.id());
		Map<String, String> payload = Map.of("postId", postId);
		String hash = idempotency.hash(payload);
		return idempotency.execute(user.id(), "DELETE", "/api/feed/posts/{postId}/reactions", idempotencyKey, hash,
			() -> new CommandResponse(200, reactToPostUseCase.removeReaction(new ReactToPostCommand(user.id(),
				new PostId(postId), null))));
	}

	@PostMapping("/feed/posts/{postId}/saves")
	ResponseEntity<String> save(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String postId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireVisible(postId, user.id());
		Map<String, String> payload = Map.of("postId", postId);
		String hash = idempotency.hash(payload);
		return idempotency.execute(user.id(), "POST", "/api/feed/posts/{postId}/saves", idempotencyKey, hash,
			() -> new CommandResponse(200, savePostUseCase.save(new PostActionCommand(user.id(), new PostId(postId)))));
	}

	@DeleteMapping("/feed/posts/{postId}/saves")
	ResponseEntity<String> removeSave(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String postId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireVisible(postId, user.id());
		Map<String, String> payload = Map.of("postId", postId);
		String hash = idempotency.hash(payload);
		return idempotency.execute(user.id(), "DELETE", "/api/feed/posts/{postId}/saves", idempotencyKey, hash,
			() -> new CommandResponse(200, savePostUseCase.removeSave(new PostActionCommand(user.id(),
				new PostId(postId)))));
	}

	/** Quem reagiu: leitura publica (a pagina do post tambem e). O visitante so esconde bloqueados. */
	@GetMapping("/feed/posts/{postId}/reactions")
	Object listReactions(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String postId) {
		UserId viewer = viewerIdOrNull(sessionToken);
		requireVisible(postId, viewer);
		Set<String> hidden = blockedUsersReader.hiddenIdsFor(viewer == null ? null : viewer.value());
		var reactions = postInteractionRepository.findReactionsByPostId(new PostId(postId), null, 50).stream()
			.filter(reaction -> !hidden.contains(reaction.userId()))
			.toList();
		// The list is the latest 50; the counts are exact for the whole post.
		var summary = postInteractionRepository.countReactionsByPostIds(List.of(new PostId(postId)), hidden)
			.getOrDefault(new PostId(postId), Map.of());
		return Map.of("postId", postId, "summary", summary, "reactions", reactions);
	}

	@DeleteMapping("/feed/posts/{postId}/comments/{commentId}")
	ResponseEntity<String> deleteComment(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String postId, @PathVariable String commentId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireVisible(postId, user.id());
		String hash = idempotency.hash(Map.of("commentId", commentId, "postId", postId));
		return idempotency.execute(user.id(), "DELETE", "/api/feed/posts/{postId}/comments/{commentId}", idempotencyKey, hash,
			() -> {
				deleteComment.deleteAsAuthor(user.id(), commentId);
				return new CommandResponse(200, Map.of("status", "COMMENT_DELETED"));
			});
	}

	/** Edicao de comentario proprio: so o autor, com as mesmas regras do comentario novo. */
	/** Fixa um comentário no topo da lista: autor do post ou do próprio comentário. */
	@PostMapping("/feed/posts/{postId}/comments/{commentId}/pin")
	ResponseEntity<String> pinComment(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String postId, @PathVariable String commentId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireVisible(postId, user.id());
		String hash = idempotency.hash(Map.of("commentId", commentId, "postId", postId, "pinned", true));
		return idempotency.execute(user.id(), "POST", "/api/feed/posts/{postId}/comments/{commentId}/pin",
			idempotencyKey, hash, () -> {
				pinCommentFor(user.id(), postId, commentId, true);
				return new CommandResponse(200, Map.of("status", "COMMENT_PINNED", "commentId", commentId));
			});
	}

	/** Desafixa (o comentário volta à ordem normal). */
	@DeleteMapping("/feed/posts/{postId}/comments/{commentId}/pin")
	ResponseEntity<String> unpinComment(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String postId, @PathVariable String commentId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireVisible(postId, user.id());
		String hash = idempotency.hash(Map.of("commentId", commentId, "postId", postId, "pinned", false));
		return idempotency.execute(user.id(), "DELETE", "/api/feed/posts/{postId}/comments/{commentId}/pin",
			idempotencyKey, hash, () -> {
				pinCommentFor(user.id(), postId, commentId, false);
				return new CommandResponse(200, Map.of("status", "COMMENT_UNPINNED", "commentId", commentId));
			});
	}

	private void pinCommentFor(com.socialcoisa.rede.feed.domain.UserId userId, String postId, String commentId,
			boolean pinned) {
		postRepository.findById(new PostId(postId))
			.filter(com.socialcoisa.rede.feed.domain.Post::isActive)
			.orElseThrow(() -> new ApiException(404, "POST_NOT_FOUND", "Post nao encontrado."));
		var comment = commentRepository.findById(commentId)
			.filter(c -> c.postId().value().equals(postId))
			.filter(c -> c.status() == com.socialcoisa.rede.feed.domain.CommentStatus.ACTIVE)
			// Só comentário raiz: fixar uma resposta a esconderia do pai no topo.
			.filter(c -> c.parentCommentId() == null)
			.orElseThrow(() -> new ApiException(404, "COMMENT_NOT_FOUND", "Comentario nao encontrado."));
		boolean postOwner = postRepository.findById(new PostId(postId))
			.map(post -> post.authorId().equals(userId))
			.orElse(false);
		if (!postOwner && !comment.authorId().equals(userId)) {
			throw new ApiException(403, "NOT_AUTHORIZED",
				"So o autor do post ou do comentario pode fixar este comentario.");
		}
		if (pinned) {
			commentRepository.unpinAllByPost(new PostId(postId));
			commentRepository.save(comment.withPinned(true));
		}
		else if (comment.pinned()) {
			commentRepository.save(comment.withPinned(false));
		}
	}

	@PatchMapping("/feed/posts/{postId}/comments/{commentId}")
	ResponseEntity<String> editComment(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String postId, @PathVariable String commentId,
			@RequestBody EditCommentRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireVisible(postId, user.id());
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("commentId", commentId);
		payload.put("content", request.content() == null ? "" : request.content());
		payload.put("mediaIds", request.mediaIds() == null ? List.of() : request.mediaIds());
		String hash = idempotency.hash(payload);
		return idempotency.execute(user.id(), "PATCH", "/api/feed/posts/{postId}/comments/{commentId}",
			idempotencyKey, hash,
			() -> {
				var comment = commentRepository.findById(commentId)
					.orElseThrow(() -> new ApiException(404, "COMMENT_NOT_FOUND", "Comentario nao encontrado."));
				if (!comment.authorId().equals(user.id())) {
					throw new ApiException(403, "NOT_AUTHORIZED", "Voce nao pode editar este comentario.");
				}
				// mediaIds null = "nao mexi na midia"; lista (mesmo vazia) = substitui.
				List<String> mediaIds = request.mediaIds() == null ? comment.mediaIds()
					: normalizeEditMedia(request.mediaIds(), user.id());
				// O teto e o mesmo do comentario novo: editar nao e porta larga para texto que a
				// criacao recusaria.
				String content = PostInteractionService.normalizeCommentText(request.content());
				if (content.isEmpty() && mediaIds.isEmpty()) {
					throw new ApiException(422, "INVALID_COMMENT",
						"O comentario precisa ter de 1 a " + PostInteractionService.MAX_COMMENT_LENGTH
							+ " caracteres.");
				}
				var saved = commentRepository.save(comment.edited(content, mediaIds, clock.instant()));
				return new CommandResponse(200, Map.of("status", "COMMENT_EDITED", "content", saved.content(),
					"mediaIds", saved.mediaIds(), "editedAt", saved.editedAt().toString()));
			});
	}

	@PostMapping("/feed/posts/{postId}/comments/{commentId}/reactions")
	ResponseEntity<String> reactToComment(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String postId, @PathVariable String commentId, @RequestBody ReactToPostRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireVisible(postId, user.id());
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("commentId", commentId);
		payload.put("type", request.type() == null ? "" : request.type());
		String hash = idempotency.hash(payload);
		return idempotency.execute(user.id(), "POST", "/api/feed/posts/{postId}/comments/{commentId}/reactions", idempotencyKey, hash,
			() -> {
				boolean added = postInteractionRepository.addCommentReaction(
					"creact_" + UUID.randomUUID().toString().replace("-", ""),
					commentId, user.id(), request.type(), Instant.now());
				if (added) {
					outboxEventRepository.append("CommentReacted", commentId,
						"{\"commentId\":\"" + commentId + "\",\"postId\":\"" + postId
						+ "\",\"authorId\":\"" + user.id().value() + "\"}");
					coins.recordPresence(user.id().value());
				}
				return new CommandResponse(200, Map.of("status", added ? "REACTED" : "REMOVED"));
			});
	}

	@DeleteMapping("/feed/posts/{postId}/comments/{commentId}/reactions")
	ResponseEntity<String> removeCommentReaction(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String postId, @PathVariable String commentId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireVisible(postId, user.id());
		String hash = idempotency.hash(Map.of("commentId", commentId));
		return idempotency.execute(user.id(), "DELETE", "/api/feed/posts/{postId}/comments/{commentId}/reactions",
			idempotencyKey, hash, () -> new CommandResponse(200, Map.of(
				"status", postInteractionRepository.removeCommentReaction(commentId, user.id()) ? "REMOVED" : "NO_REACTION")));
	}

	/**
	 * Voto da enquete: enquanto ela estiver aberta, a pessoa escolhe e pode trocar a selecao
	 * (a escolha unica substitui; a multipla soma e remove alternativas). Depois do prazo
	 * responde 409 POLL_CLOSED e o resultado fica congelado.
	 */
	@PostMapping("/feed/posts/{postId}/poll/vote")
	ResponseEntity<String> votePoll(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String postId, @RequestBody PollVoteRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireVisible(postId, user.id());
		var poll = votePoll.vote(new PostId(postId), user.id(), request.option(), request.options());
		return ResponseEntity.ok().body(pollJson.writeValueAsString(poll));
	}

	@GetMapping("/feed/posts/{postId}/comments/{commentId}/reactions")
	Object listCommentReactions(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String postId, @PathVariable String commentId) {
		// Mesma leitura pública das reações do post: o post compartilhado abre sem sessão, e quem
		// está bloqueado não aparece na lista nem na contagem.
		UserId viewer = viewerIdOrNull(sessionToken);
		requireVisible(postId, viewer);
		Set<String> hidden = blockedUsersReader.hiddenIdsFor(viewer == null ? null : viewer.value());
		var reactions = postInteractionRepository.findReactionsByCommentId(commentId).stream()
			.filter(reaction -> !hidden.contains(reaction.userId()))
			.toList();
		var summary = reactions.stream()
			.collect(Collectors.groupingBy(PostInteractionRepository.ReactionSummary::type, Collectors.counting()));
		return Map.of("commentId", commentId, "summary", summary, "reactions", reactions);
	}

	@GetMapping("/feed/saved")
	Object savedPosts(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return getFeedUseCase.getSavedFeed(user.id());
	}

	@PostMapping("/feed/posts/{postId}/shares")
	ResponseEntity<String> share(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String postId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireVisible(postId, user.id());
		Map<String, String> payload = Map.of("postId", postId);
		String hash = idempotency.hash(payload);
		return idempotency.execute(user.id(), "POST", "/api/feed/posts/{postId}/shares", idempotencyKey, hash,
			() -> new CommandResponse(200, sharePostUseCase.share(new PostActionCommand(user.id(), new PostId(postId)))));
	}

	/**
	 * Republicar: sem body ou body vazio cria repost puro (ponteiro pro original);
	 * com opiniao cria post novo do repostador citando o original.
	 */
	@PostMapping("/feed/posts/{postId}/repost")
	@org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.CREATED)
	PostView repost(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String postId, @RequestBody(required = false) RepostRequest body) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireVisible(postId, user.id());
		String opinion = body == null ? null : body.opinion();
		String communityId = body == null ? null : body.communityId();
		Post result = repostPostService.repost(user.id().value(), postId, opinion, communityId);
		return PostView.from(result);
	}

	/** Desfaz o repost puro (remove o ponteiro, não o post original). */
	@DeleteMapping("/feed/posts/{postId}/repost")
	ResponseEntity<String> undoRepost(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String postId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireVisible(postId, user.id());
		repostPostService.undoRepost(user.id().value(), postId);
		return ResponseEntity.ok("{\"status\":\"REMOVED\"}");
	}

	record RepostRequest(String opinion, String communityId) {
	}

	record ProfilePinRequest(String postId) {
	}

	/** Ate 4 midias na edicao, do proprio autor (mesma regra do comentario novo). */
	private List<String> normalizeEditMedia(List<String> mediaIds,
			com.socialcoisa.rede.feed.domain.UserId ownerId) {
		List<String> normalized = mediaIds.stream()
			.filter(org.springframework.util.StringUtils::hasText)
			.map(String::trim)
			.distinct()
			.toList();
		if (normalized.size() > 4) {
			throw new ApiException(400, "COMMENT_TOO_MANY_MEDIA", "Comentario aceita no maximo 4 midias.");
		}
		mediaOwnershipValidator.validateOwnedBy(ownerId, normalized);
		return normalized;
	}
}
