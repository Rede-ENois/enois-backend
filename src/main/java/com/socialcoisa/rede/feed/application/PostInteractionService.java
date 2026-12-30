package com.socialcoisa.rede.feed.application;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Set;

import com.socialcoisa.rede.feed.application.port.in.CommentOnPostUseCase;
import com.socialcoisa.rede.feed.application.port.in.GetCommentsUseCase;
import com.socialcoisa.rede.feed.application.port.in.ReactToPostUseCase;
import com.socialcoisa.rede.feed.application.port.in.SavePostUseCase;
import com.socialcoisa.rede.feed.application.port.in.SharePostUseCase;
import com.socialcoisa.rede.feed.application.port.out.CommentRepository;
import com.socialcoisa.rede.feed.application.port.out.OutboxEventRepository;
import com.socialcoisa.rede.feed.application.port.out.PostInteractionRepository;
import com.socialcoisa.rede.feed.application.port.out.PostRepository;
import com.socialcoisa.rede.feed.domain.Comment;
import com.socialcoisa.rede.feed.domain.CommentStatus;
import com.socialcoisa.rede.feed.domain.Post;
import com.socialcoisa.rede.feed.domain.PostCounter;
import com.socialcoisa.rede.feed.domain.PostId;
import com.socialcoisa.rede.feed.domain.PostStatus;
import com.socialcoisa.rede.notifications.application.NotificationService;
import com.socialcoisa.rede.profile.application.ContributorTagView;
import com.socialcoisa.rede.profile.application.NameStyleView;
import com.socialcoisa.rede.profile.domain.UserProfile;
import com.socialcoisa.rede.shared.blocks.BlockedUsersReader;
import com.socialcoisa.rede.shared.security.BehavioralTimingGuard;
import com.socialcoisa.rede.shared.security.NewAccountCooldown;
import com.socialcoisa.rede.shared.text.PlainText;
import com.socialcoisa.rede.shared.security.ContentDuplicationGuard;
import com.socialcoisa.rede.shared.security.UserRateLimiter;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CursorCodec;

@Service
public class PostInteractionService implements CommentOnPostUseCase, GetCommentsUseCase, ReactToPostUseCase,
		SavePostUseCase, SharePostUseCase {

	private static final Instant DEFAULT_BEFORE = Instant.parse("9999-12-31T23:59:59Z");
	/** Rotulo exibido quando o perfil do autor foi removido ou banido (issue 1021). */
	private static final String AUTOR_REMOVIDO = "Usuário";

	private final PostRepository postRepository;
	private final CommentRepository commentRepository;
	private final PostInteractionRepository postInteractionRepository;
	private final OutboxEventRepository outboxEventRepository;
	private final CursorCodec cursorCodec;
	private final Clock clock;
	private final NotificationService notificationService;
	private final com.socialcoisa.rede.profile.application.port.out.UserProfileRepository userProfileRepository;
	private final com.socialcoisa.rede.contributions.application.port.out.UserSealRepository userSeals;
	private final BlockedUsersReader blockedUsersReader;
	private final com.socialcoisa.rede.media.application.port.in.ValidateMediaOwnershipUseCase validateMediaOwnership;
	private final com.socialcoisa.rede.media.application.port.in.GetMediaSummariesUseCase mediaSummaries;
	private final com.socialcoisa.rede.shared.sanctions.SanctionGate sanctionGate;
	private final com.socialcoisa.rede.shared.sanctions.SanctionGateReader sanctionGateReader;
	private final com.socialcoisa.rede.shared.risk.RiskEngine riskEngine;
	private final com.socialcoisa.rede.shared.age.AgeGate agePolicy;
	private final com.socialcoisa.rede.identity.application.port.out.IdentityVerificationRepository identityVerifications;
	private final com.socialcoisa.rede.coin.application.CoinService coins;
	private final com.socialcoisa.rede.doacoes.application.port.out.DoacaoRepository doacoes;
	private final NewAccountCooldown newAccountCooldown;
	private final com.socialcoisa.rede.shared.birthday.DiaDoNascimento aniversarios;
	/**
	 * Nome de exibição de conta banida (issue #1021): o comentário fica, a identidade não.
	 * Mesma convenção do feed (GetFeedService#BANNED_DISPLAY_NAME).
	 */
	static final String BANNED_DISPLAY_NAME = "Usuário";

	/** Teto do texto do comentario, igual na criacao e na edicao. */
	public static final int MAX_COMMENT_LENGTH = 800;

	/** Rate limit por usuário e dedup de conteúdo (PR #28). */
	private final UserRateLimiter userRateLimiter;
	private final ContentDuplicationGuard duplicationGuard;
	/** Detecção comportamental de automação (PR #36). */
	private final BehavioralTimingGuard behavioralTimingGuard;

	public PostInteractionService(PostRepository postRepository, CommentRepository commentRepository,
			PostInteractionRepository postInteractionRepository, OutboxEventRepository outboxEventRepository,
			CursorCodec cursorCodec, Clock clock,
			NotificationService notificationService,
			com.socialcoisa.rede.profile.application.port.out.UserProfileRepository userProfileRepository,
			com.socialcoisa.rede.contributions.application.port.out.UserSealRepository userSeals,
			BlockedUsersReader blockedUsersReader,
			com.socialcoisa.rede.media.application.port.in.ValidateMediaOwnershipUseCase validateMediaOwnership,
			com.socialcoisa.rede.shared.sanctions.SanctionGate sanctionGate,
			com.socialcoisa.rede.shared.sanctions.SanctionGateReader sanctionGateReader,
			com.socialcoisa.rede.shared.risk.RiskEngine riskEngine,
			com.socialcoisa.rede.coin.application.CoinService coins,
			com.socialcoisa.rede.doacoes.application.port.out.DoacaoRepository doacoes,
			NewAccountCooldown newAccountCooldown,
			UserRateLimiter userRateLimiter,
			ContentDuplicationGuard duplicationGuard,
			BehavioralTimingGuard behavioralTimingGuard,
			com.socialcoisa.rede.shared.age.AgeGate agePolicy,
			com.socialcoisa.rede.identity.application.port.out.IdentityVerificationRepository identityVerifications,
			com.socialcoisa.rede.media.application.port.in.GetMediaSummariesUseCase mediaSummaries) {
		this.postRepository = postRepository;
		this.commentRepository = commentRepository;
		this.postInteractionRepository = postInteractionRepository;
		this.outboxEventRepository = outboxEventRepository;
		this.cursorCodec = cursorCodec;
		this.clock = clock;
		this.notificationService = notificationService;
		this.userProfileRepository = userProfileRepository;
		this.userSeals = userSeals;
		this.blockedUsersReader = blockedUsersReader;
		this.validateMediaOwnership = validateMediaOwnership;
		this.mediaSummaries = mediaSummaries;
		this.sanctionGate = sanctionGate;
		this.sanctionGateReader = sanctionGateReader;
		this.riskEngine = riskEngine;
		this.agePolicy = agePolicy;
		this.identityVerifications = identityVerifications;
		this.coins = coins;
		this.doacoes = doacoes;
		this.newAccountCooldown = newAccountCooldown;
		this.aniversarios = new com.socialcoisa.rede.shared.birthday.DiaDoNascimento(userProfileRepository, clock);
		this.userRateLimiter = userRateLimiter;
		this.duplicationGuard = duplicationGuard;
		this.behavioralTimingGuard = behavioralTimingGuard;
	}

	@Override
	@Transactional
	public CommentView comment(CommentOnPostCommand command) {
		// ECA Digital: sem data de nascimento declarada, nao comenta (tela de regularizacao).
		agePolicy.requireCanWrite(command.authorId().value());
		sanctionGate.requireNotRestricted(command.authorId().value());
		newAccountCooldown.require(command.authorId().value());
		userRateLimiter.require(command.authorId().value(), UserRateLimiter.CREATE_COMMENT);
		behavioralTimingGuard.record(command.authorId().value());
		Post post = lockActivePost(command.postId());
		List<String> mediaIds = normalizeCommentMedia(command.mediaIds(), command.authorId());
		String content = normalizeContent(command.content(), !mediaIds.isEmpty());
		String parentCommentId = normalizeParentComment(command.parentCommentId(), post.id());
		String[] campos = ContextoDuplicacaoFeed.comentario(post.id(), parentCommentId, mediaIds,
			mediaSummaries.visibleByIds(mediaIds).keySet());
		riskEngine.assess(command.authorId().value(), "comment", content, campos);
		duplicationGuard.require(command.authorId().value(), content, campos);
		Comment comment = Comment.create(newId("comment"), post.id(), command.authorId(), parentCommentId, content,
			mediaIds, command.mediaSpoiler(), clock.instant());
		Comment saved = commentRepository.save(comment);
		postRepository.adjustCounter(post.id(), PostCounter.COMMENTS, 1);
		outboxEventRepository.append("PostCommented", post.id().value(), "{\"postId\":\"" + post.id().value()
			+ "\",\"commentId\":\"" + saved.id() + "\",\"authorId\":\"" + command.authorId().value() + "\"}");
		notifyCommentReply(parentCommentId, post, command.authorId().value());
		notifyMentions(command.mentionedUserIds(), command.authorId().value(), post.id().value());
		coins.recordPresence(command.authorId().value());
		var profile = userProfileRepository.findById(command.authorId().value()).orElse(null);
		String authorDisplayName = profile != null ? profile.displayWithNickname() : AUTOR_REMOVIDO;
		return CommentView.from(saved,
			authorDisplayName,
			profile != null ? profile.username() : null,
			profile != null ? profile.avatar() : null,
			profile != null ? profile.allBadges() : java.util.List.of())
			.withAvatarFrame(profile != null ? profile.avatarFrame() : null)
			.withAuthorStyle(NameStyleView.from(profile))
			.withContributor(userSeals.hasActiveSeal(command.authorId().value())
				? ContributorTagView.from(profile) : null)
			.withAuthorHumanityVerified(identityVerifications.isVerified(command.authorId().value()))
			.withAuthorApoiador(doacoes.confirmedUserIds(Set.of(command.authorId().value()))
				.contains(command.authorId().value()))
			.withAuthorBirthdayToday(aniversarios.fazAniversarioHoje(profile.id()));
	}

	/**
	 * Resposta a um comentario: quem escreveu o comentario-pai precisa ser avisado. Antes so o autor
	 * do POST era notificado (via outbox), entao quem era respondido nunca ficava sabendo. Pular o
	 * proprio autor da resposta e o autor do post (que ja recebe NEW_COMMENT) evita avisos duplicados.
	 */
	private void notifyCommentReply(String parentCommentId, Post post, String actorId) {
		if (parentCommentId == null) return;
		String parentAuthorId = commentRepository.findById(parentCommentId)
			.map(comment -> comment.authorId().value())
			.orElse(null);
		if (parentAuthorId == null) return;
		if (parentAuthorId.equals(actorId)) return;
		if (parentAuthorId.equals(post.authorId().value())) return;
		var actor = userProfileRepository.findById(actorId).orElse(null);
		String actorName = actor != null && actor.displayWithNickname() != null ? actor.displayWithNickname() : AUTOR_REMOVIDO;
		notificationService.create(parentAuthorId, "NEW_REPLY", actorId, "Nova resposta",
			actorName + " respondeu ao seu comentario.", "/api/feed/posts/" + post.id().value(), "Ver");
	}

	private void notifyMentions(List<String> mentionedUserIds, String actorId, String postId) {
		if (mentionedUserIds == null) return;
		for (String mentionedId : mentionedUserIds.stream().filter(StringUtils::hasText).map(String::trim).distinct().toList()) {
			if (mentionedId.equals(actorId)) continue;
			if (userProfileRepository.findById(mentionedId).isEmpty()) continue;
			notificationService.create(mentionedId, "MENTION", actorId,
				"Menção em comentário",
				"Você foi mencionado em um comentário.",
				"/api/feed/posts/" + postId, "Ver");
		}
	}

	@Override
	@Transactional(readOnly = true)
	public CommentsPage getComments(GetCommentsQuery query) {
		int limit = normalizeLimit(query.limit());
		Instant before = query.before().orElse(DEFAULT_BEFORE);
		String acceptedCommentId = activePost(query.postId()).acceptedCommentId();
		Set<String> hidden = query.viewerId()
			.map(viewer -> blockedUsersReader.hiddenIdsFor(viewer.value()))
			.orElse(Set.of());
		// O fixado vem no TOPO da primeira pagina e sai da paginacao normal (sem duplicar).
		var pinned = query.before().isEmpty() ? commentRepository.findPinnedByPost(query.postId())
			: java.util.Optional.<com.socialcoisa.rede.feed.domain.Comment>empty();
		var fetched = commentRepository.findActiveByPostExcludingPinned(query.postId(), before, limit);
		var allComments = new java.util.ArrayList<com.socialcoisa.rede.feed.domain.Comment>();
		pinned.ifPresent(allComments::add);
		allComments.addAll(fetched);
		Set<String> commentAuthorIds = allComments.stream()
			.map(c -> c.authorId().value())
			.filter(id -> !hidden.contains(id))
			.collect(java.util.stream.Collectors.toSet());
		Set<String> contributorIds = userSeals.findActiveUserIds(commentAuthorIds);
		Set<String> humanityVerified = identityVerifications.verifiedAmong(commentAuthorIds);
		Set<String> apoiadores = doacoes.confirmedUserIds(commentAuthorIds);
		// One query for the page's authors instead of one per comment.
		var authors = userProfileRepository.findAllByIds(commentAuthorIds).stream()
			.collect(java.util.stream.Collectors.toMap(UserProfile::id, java.util.function.Function.identity()));
		// Banido vira "Usuário" (issue #1021): o comentário continua — sumir deixava o fio
		// desconexo — mas sem nome, @, avatar nem badges. Uma consulta por página.
		Set<String> bannedAuthors = sanctionGateReader.bannedAmong(commentAuthorIds);
		Set<String> aniversariantes = aniversarios.aniversariantes(commentAuthorIds);
		var comments = allComments.stream()
			.filter(c -> !hidden.contains(c.authorId().value()))
			.map(c -> {
				var p = authors.get(c.authorId().value());
								boolean hiddenAuthor = bannedAuthors.contains(c.authorId().value()) || p == null;
								return CommentView.from(c,
									hiddenAuthor ? BANNED_DISPLAY_NAME : p.displayWithNickname(),
									hiddenAuthor ? null : p.username(),
									hiddenAuthor ? null : p.avatar(),
									hiddenAuthor ? java.util.List.of() : p.allBadges())
									.withAvatarFrame(hiddenAuthor ? null : p.avatarFrame())
									.withAuthorStyle(hiddenAuthor ? null : NameStyleView.from(p))
									.withContributor(!hiddenAuthor && contributorIds.contains(c.authorId().value())
											? ContributorTagView.from(p) : null)
									.withAuthorHumanityVerified(!hiddenAuthor && humanityVerified.contains(c.authorId().value()))
									.withAuthorApoiador(!hiddenAuthor && apoiadores.contains(c.authorId().value()))
									.withAuthorBirthdayToday(!hiddenAuthor && aniversariantes.contains(c.authorId().value()))
					.withAccepted(c.id().equals(acceptedCommentId));
			})
			.toList();
		// Reacao do proprio leitor: sem isso o front nao sabe que ele ja reagiu e a reacao
		// "desaparece" ao recarregar a pagina.
		var reactions = query.viewerId()
			.map(viewer -> postInteractionRepository.findCommentReactionsByUser(viewer,
				comments.stream().map(CommentView::id).toList()))
			.orElse(java.util.Map.of());
		var reactionSummaries = postInteractionRepository.countCommentReactionsByType(
			comments.stream().map(CommentView::id).toList(), hidden);
		var withReactions = comments.stream()
			.map(cv -> {
				var r = reactions.containsKey(cv.id()) ? cv.withCurrentUserReaction(reactions.get(cv.id())) : cv;
				var summary = reactionSummaries.getOrDefault(r.id(), java.util.Map.of());
				int total = summary.values().stream().mapToInt(Long::intValue).sum();
				return r.withReactionCount(total).withReactionSummary(summary);
			})
			.toList();
		// Cursor pela pagina do banco: comentario escondido nao pode encerrar a paginacao.
		String nextCursor = fetched.size() == limit
			? cursorCodec.encode(fetched.get(fetched.size() - 1).createdAt()) : null;
		return new CommentsPage(withReactions, nextCursor);
	}

	@Override
	@Transactional
	public PostActionResult react(ReactToPostCommand command) {
		if (command.type() == null) {
			throw new ApiException(400, "INVALID_REACTION_TYPE", "Tipo de reacao obrigatorio.");
		}
		Post post = lockActivePost(command.postId());
		var outcome = postInteractionRepository.addReaction(newId("reaction"), post.id(), command.userId(),
			command.type(), clock.instant());
		// Trocar o tipo da reacao (REPLACED) NAO mexe no total: a pessoa ja estava contada. Antes,
		// qualquer gravacao incrementava, e a contagem subia quando o usuario so mudava de reacao.
		switch (outcome) {
			case ADDED -> {
				postRepository.adjustCounter(post.id(), PostCounter.REACTIONS, 1);
				outboxEventRepository.append("PostReacted", post.id().value(), "{\"postId\":\"" + post.id().value()
					+ "\",\"authorId\":\"" + command.userId().value() + "\"}");
				coins.recordPresence(command.userId().value());
			}
			case REMOVED -> {
				postRepository.adjustCounter(post.id(), PostCounter.REACTIONS, -1);
				outboxEventRepository.append("PostReactionRemoved", post.id().value(),
					"{\"postId\":\"" + post.id().value() + "\"}");
			}
			case REPLACED -> {
				// nada a fazer no contador
			}
		}
		String status = switch (outcome) {
			case ADDED -> "REACTED";
			case REPLACED -> "REACTION_CHANGED";
			case REMOVED -> "REACTION_REMOVED";
		};
		return new PostActionResult(post.id().value(), status, postRepository.counters(post.id()));
	}

	@Override
	@Transactional
	public PostActionResult removeReaction(ReactToPostCommand command) {
		Post post = lockActivePost(command.postId());
		boolean removed = postInteractionRepository.removeReaction(post.id(), command.userId());
		if (removed) {
			postRepository.adjustCounter(post.id(), PostCounter.REACTIONS, -1);
			outboxEventRepository.append("PostReactionRemoved", post.id().value(), "{\"postId\":\"" + post.id().value()
				+ "\"}");
		}
		return new PostActionResult(post.id().value(), removed ? "REACTION_REMOVED" : "REACTION_NOT_FOUND",
			postRepository.counters(post.id()));
	}

	@Override
	@Transactional
	public PostActionResult save(PostActionCommand command) {
		Post post = lockActivePost(command.postId());
		boolean added = postInteractionRepository.addSave(newId("saved_post"), post.id(), command.userId(),
			clock.instant());
		if (added) {
			postRepository.adjustCounter(post.id(), PostCounter.SAVES, 1);
			outboxEventRepository.append("PostSaved", post.id().value(), "{\"postId\":\"" + post.id().value() + "\"}");
		}
		return new PostActionResult(post.id().value(), added ? "SAVED" : "ALREADY_SAVED",
			postRepository.counters(post.id()));
	}

	@Override
	@Transactional
	public PostActionResult removeSave(PostActionCommand command) {
		Post post = lockActivePost(command.postId());
		boolean removed = postInteractionRepository.removeSave(post.id(), command.userId());
		if (removed) {
			postRepository.adjustCounter(post.id(), PostCounter.SAVES, -1);
			outboxEventRepository.append("PostSaveRemoved", post.id().value(), "{\"postId\":\"" + post.id().value()
				+ "\"}");
		}
		return new PostActionResult(post.id().value(), removed ? "SAVE_REMOVED" : "SAVE_NOT_FOUND",
			postRepository.counters(post.id()));
	}

	@Override
	@Transactional
	public PostActionResult share(PostActionCommand command) {
		Post post = lockActivePost(command.postId());
		boolean added = postInteractionRepository.addShare(newId("post_share"), post.id(), command.userId(),
			clock.instant());
		if (added) {
			postRepository.adjustCounter(post.id(), PostCounter.SHARES, 1);
			outboxEventRepository.append("PostShared", post.id().value(), "{\"postId\":\"" + post.id().value() + "\"}");
		}
		return new PostActionResult(post.id().value(), added ? "SHARED" : "ALREADY_SHARED",
			postRepository.counters(post.id()));
	}

	/**
	 * The active post, with its row locked until the transaction ends. Every interaction that moves a
	 * counter starts here, before writing its own row: see PostRepository#lockForUpdate for why the
	 * order matters. Under the lock, the interaction tables of this post only change by this
	 * transaction, so reading "did this person already react/save?" and then writing is safe.
	 */
	private Post lockActivePost(PostId postId) {
		if (postRepository.lockForUpdate(postId).filter(status -> status == PostStatus.ACTIVE).isEmpty()) {
			throw new ApiException(404, "POST_NOT_FOUND", "Post nao encontrado.");
		}
		return activePost(postId);
	}

	private Post activePost(PostId postId) {
		Post post = postRepository.findById(postId)
			.orElseThrow(() -> new ApiException(404, "POST_NOT_FOUND", "Post nao encontrado."));
		if (!post.isActive()) {
			throw new ApiException(404, "POST_NOT_FOUND", "Post nao encontrado.");
		}
		return post;
	}

	private String normalizeContent(String content, boolean hasMedia) {
		if (!StringUtils.hasText(content)) {
			// Comentario so de midia (imagem/GIF) e valido; texto vazio sem midia nao.
			if (hasMedia) {
				return "";
			}
			throw new ApiException(400, "INVALID_COMMENT_CONTENT", "Conteudo obrigatorio.");
		}
		return normalizeCommentText(content);
	}

	/**
	 * Texto do comentario ja com a defesa de entrada. Devolve vazio quando so ha midia; quem chama a
	 * edicao decide se vazio ainda e valido (com midia) ou nao (sem).
	 */
	public static String normalizeCommentText(String content) {
		// Mesma defesa do post (ver PlainText): comentario tambem e porta de entrada de texto.
		String normalized = PlainText.defuse(content == null ? "" : content.trim());
		if (normalized.length() > MAX_COMMENT_LENGTH) {
			throw new ApiException(400, "COMMENT_TOO_LONG",
				"Comentario deve ter no maximo " + MAX_COMMENT_LENGTH + " caracteres.");
		}
		return normalized;
	}

	/** Ate 4 midias, do proprio autor — a mesma regra de posse da publicacao de posts. */
	private List<String> normalizeCommentMedia(List<String> mediaIds,
			com.socialcoisa.rede.feed.domain.UserId authorId) {
		if (mediaIds == null) {
			return List.of();
		}
		List<String> normalized = mediaIds.stream()
			.filter(StringUtils::hasText)
			.map(String::trim)
			.distinct()
			.toList();
		if (normalized.isEmpty()) {
			return List.of();
		}
		if (normalized.size() > 4) {
			throw new ApiException(400, "COMMENT_TOO_MANY_MEDIA", "Comentario aceita no maximo 4 midias.");
		}
		validateMediaOwnership.validateOwnedBy(authorId, normalized);
		return normalized;
	}

	private String normalizeParentComment(String parentCommentId, PostId postId) {
		if (!StringUtils.hasText(parentCommentId)) {
			return null;
		}
		Comment parent = commentRepository.findById(parentCommentId.trim())
			.orElseThrow(() -> new ApiException(404, "PARENT_COMMENT_NOT_FOUND", "Comentario pai nao encontrado."));
		if (!parent.postId().equals(postId) || parent.status() != CommentStatus.ACTIVE) {
			throw new ApiException(404, "PARENT_COMMENT_NOT_FOUND", "Comentario pai nao encontrado.");
		}
		return parent.id();
	}

	private int normalizeLimit(int limit) {
		if (limit < 1) {
			return 20;
		}
		return Math.min(limit, 50);
	}

	private String newId(String prefix) {
		return prefix + "_" + UUID.randomUUID().toString().replace("-", "");
	}
}
