package com.socialcoisa.rede.feed.application;

import java.time.Clock;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.socialcoisa.rede.feed.application.port.in.PublishPostUseCase;
import com.socialcoisa.rede.feed.application.port.out.ArticleRepository;
import com.socialcoisa.rede.feed.application.port.out.IdGenerator;
import com.socialcoisa.rede.feed.application.port.out.PostCommunityReader;
import com.socialcoisa.rede.feed.application.port.out.OutboxEventRepository;
import com.socialcoisa.rede.feed.application.port.out.PostRepository;
import com.socialcoisa.rede.feed.domain.AuthorIdentity;
import com.socialcoisa.rede.feed.domain.Post;
import com.socialcoisa.rede.feed.domain.PostType;
import com.socialcoisa.rede.media.application.port.in.ValidateMediaOwnershipUseCase;
import com.socialcoisa.rede.notifications.application.NotificationService;
import com.socialcoisa.rede.profile.application.ContributorTagView;
import com.socialcoisa.rede.profile.application.NameStyleView;
import com.socialcoisa.rede.profile.domain.UserProfile;
import com.socialcoisa.rede.shared.html.SafeHtml;
import com.socialcoisa.rede.shared.text.PlainText;
import com.socialcoisa.rede.shared.security.BehavioralTimingGuard;
import com.socialcoisa.rede.shared.security.ContentDuplicationGuard;
import com.socialcoisa.rede.shared.security.NewAccountCooldown;
import com.socialcoisa.rede.shared.security.UserRateLimiter;
import com.socialcoisa.rede.shared.web.ApiException;

@Service
public class PublishPostService implements PublishPostUseCase {

	/** Teto do texto do artigo — maior que o do post (1.200) porque artigo e outro formato. */
	static final int MAX_ARTICLE_BODY = 10_000;

	/** Enquete: de 2 a 6 alternativas, cada uma curta (cabe no cartao sem virar paragrafo). */
	static final int MIN_POLL_OPTIONS = 2;
	static final int MAX_POLL_OPTIONS = 6;
	static final int MAX_POLL_OPTION_LENGTH = 120;
	/** Teto do prazo da enquete: nada de enquete eterna ocupando espaco no feed. */
	static final int MAX_POLL_DEADLINE_DAYS = 30;

	private final PostRepository postRepository;
	private final ArticleRepository articleRepository;
	private final IdGenerator idGenerator;
	private final Clock clock;
	private final FeedDistributionService feedDistributionService;
	private final OutboxEventRepository outboxEventRepository;
	private final ValidateMediaOwnershipUseCase validateMediaOwnershipUseCase;
	private final NotificationService notificationService;
	private final com.socialcoisa.rede.profile.application.port.out.UserProfileRepository userProfileRepository;
	private final com.socialcoisa.rede.contributions.application.port.out.UserSealRepository userSeals;
	private final com.socialcoisa.rede.shared.sanctions.SanctionGate sanctionGate;
	private final com.socialcoisa.rede.shared.risk.RiskEngine riskEngine;
	private final com.socialcoisa.rede.shared.age.AgeGate agePolicy;
	private final PostCommunityReader postCommunityReader;
	private final com.socialcoisa.rede.feed.application.port.out.CommunityChannelReader communityChannelReader;
	private final com.socialcoisa.rede.corporate.application.port.out.CorporateProfileRepository corporateProfiles;
	/** Avisa quem escuta fora daqui (automod de spam), DEPOIS do commit. */
	private final org.springframework.context.ApplicationEventPublisher events;
	/** Cooldown de conta nova (PR #29): segura o flood inicial sem punir quem já tem história. */
	private final NewAccountCooldown newAccountCooldown;
	/** Rate limit por usuário e dedup de conteúdo (PR #28). */
	private final UserRateLimiter userRateLimiter;
	private final ContentDuplicationGuard duplicationGuard;
	/** Detecção comportamental de automação (PR #36). */
	private final BehavioralTimingGuard behavioralTimingGuard;
	private final com.socialcoisa.rede.feed.application.port.out.PollRepository polls;
	private final com.socialcoisa.rede.media.application.port.in.GetMediaSummariesUseCase mediaSummaries;

	public PublishPostService(PostRepository postRepository, ArticleRepository articleRepository,
			IdGenerator idGenerator, Clock clock,
			FeedDistributionService feedDistributionService, OutboxEventRepository outboxEventRepository,
			ValidateMediaOwnershipUseCase validateMediaOwnershipUseCase,
			NotificationService notificationService,
			com.socialcoisa.rede.profile.application.port.out.UserProfileRepository userProfileRepository,
			com.socialcoisa.rede.contributions.application.port.out.UserSealRepository userSeals,
			com.socialcoisa.rede.shared.sanctions.SanctionGate sanctionGate,
			com.socialcoisa.rede.shared.risk.RiskEngine riskEngine,
			com.socialcoisa.rede.shared.age.AgeGate agePolicy,
			PostCommunityReader postCommunityReader,
			com.socialcoisa.rede.feed.application.port.out.CommunityChannelReader communityChannelReader,
			com.socialcoisa.rede.corporate.application.port.out.CorporateProfileRepository corporateProfiles,
			org.springframework.context.ApplicationEventPublisher events,
			NewAccountCooldown newAccountCooldown,
			UserRateLimiter userRateLimiter,
			ContentDuplicationGuard duplicationGuard,
			BehavioralTimingGuard behavioralTimingGuard,
			com.socialcoisa.rede.feed.application.port.out.PollRepository polls,
			com.socialcoisa.rede.media.application.port.in.GetMediaSummariesUseCase mediaSummaries) {
		this.mediaSummaries = mediaSummaries;
		this.postRepository = postRepository;
		this.articleRepository = articleRepository;
		this.idGenerator = idGenerator;
		this.clock = clock;
		this.feedDistributionService = feedDistributionService;
		this.outboxEventRepository = outboxEventRepository;
		this.validateMediaOwnershipUseCase = validateMediaOwnershipUseCase;
		this.notificationService = notificationService;
		this.userProfileRepository = userProfileRepository;
		this.userSeals = userSeals;
		this.sanctionGate = sanctionGate;
		this.riskEngine = riskEngine;
		this.agePolicy = agePolicy;
		this.postCommunityReader = postCommunityReader;
		this.communityChannelReader = communityChannelReader;
		this.corporateProfiles = corporateProfiles;
		this.events = events;
		this.newAccountCooldown = newAccountCooldown;
		this.userRateLimiter = userRateLimiter;
		this.duplicationGuard = duplicationGuard;
		this.behavioralTimingGuard = behavioralTimingGuard;
		this.polls = polls;
	}

	@Override
	@Transactional
	public PostView publish(PublishPostCommand command) {
		// ECA Digital: sem data de nascimento declarada, nenhuma publicacao sai (tela de regularizacao).
		agePolicy.requireCanWrite(command.authorId().value());
		sanctionGate.requireNotRestricted(command.authorId().value());
		newAccountCooldown.require(command.authorId().value());
		userRateLimiter.require(command.authorId().value(), UserRateLimiter.CREATE_POST);
		behavioralTimingGuard.record(command.authorId().value());
		validate(command);
		List<String> tags = command.tags() == null ? List.of() : command.tags().stream()
			.filter(StringUtils::hasText)
			.map(String::trim)
			.distinct()
			.toList();
		List<String> mediaIds = command.mediaIds() == null ? List.of() : command.mediaIds().stream()
			.filter(StringUtils::hasText)
			.map(String::trim)
			.distinct()
			.toList();
		validateMediaOwnershipUseCase.validateOwnedBy(command.authorId(), mediaIds);
		String communityId = StringUtils.hasText(command.communityId()) ? command.communityId().trim() : null;
		// Regra do plano: BUSINESS assina o feed corporativo — não nasce dentro de comunidade
		// (a tabela de separação de feeds vale no backend, não só na tela).
		AuthorIdentity authorIdentity = command.type() == PostType.BUSINESS
			? requireActiveCorporateProfile(command.authorId().value())
			: AuthorIdentity.SOCIAL;
		boolean mirrorCorporate = command.alsoCorporate() && command.type() != PostType.BUSINESS;
		if ((command.type() == PostType.BUSINESS || mirrorCorporate) && communityId != null) {
			throw new ApiException(400, "BUSINESS_NOT_IN_COMMUNITY",
				"Publicação corporativa não vai para comunidades. Publique no seu feed corporativo.");
		}
		if (mirrorCorporate) {
			requireActiveCorporateProfile(command.authorId().value());
			int businessLimit = com.socialcoisa.rede.feed.domain.PostContentLimits.of(PostType.BUSINESS);
			if (command.content() != null && command.content().trim().length() > businessLimit) {
				throw new ApiException(400, "CONTENT_TOO_LONG",
					"Publicação no feed corporativo aceita no maximo " + businessLimit + " caracteres.");
			}
		}
		String topic;
		PostCommunityReader.CommunityRef community = null;
		if (communityId != null) {
			// Publicar numa comunidade e escrever no feed dela: sem ser membro, qualquer pessoa
			// logada colocaria post na vitrine dos outros (e o post nao aparece para quem participa).
			community = postCommunityReader.byIds(List.of(communityId), command.authorId().value()).get(communityId);
			if (community == null) {
				throw new ApiException(404, "COMMUNITY_NOT_FOUND", "Comunidade nao encontrada.");
			}
			if (!community.joined()) {
				throw new ApiException(403, "NOT_A_MEMBER", "Entre na comunidade para publicar nela.");
			}
			// Com canal, quem responde pelo assunto é a regra do canal (mensagem mais precisa).
			if (!StringUtils.hasText(command.channelId()) && StringUtils.hasText(command.topic())) {
				throw new ApiException(400, "TOPIC_FROM_COMMUNITY",
					"Post em comunidade herda o assunto dela — o compositor não escolhe assunto aqui.");
			}
		}
		// Canal privado: só existe dentro de comunidade e o TEMA vem do canal (o compositor não
		// escolhe assunto). O acesso continua sendo o da comunidade; o post não entra em feed.
		String channelId = StringUtils.hasText(command.channelId()) ? command.channelId().trim() : null;
		String channelTopic = null;
		if (channelId != null) {
			if (communityId == null) {
				throw new ApiException(400, "CHANNEL_REQUIRES_COMMUNITY",
					"Canal só existe dentro de uma comunidade.");
			}
			if (StringUtils.hasText(command.topic())) {
				throw new ApiException(400, "TOPIC_FROM_CHANNEL",
					"Post de canal herda o tema do canal — o compositor não escolhe assunto aqui.");
			}
			var channel = communityChannelReader.byId(channelId)
				.orElseThrow(() -> new ApiException(404, "CHANNEL_NOT_FOUND", "Canal não encontrado."));
			if (!channel.communityId().equals(communityId)) {
				throw new ApiException(404, "CHANNEL_NOT_FOUND", "Canal não encontrado nesta comunidade.");
			}
			channelTopic = channel.topic();
		}
		// Classificação REAL do assunto: em comunidade, o tópico é o DELA (declarado por ela).
		// Post avulso nasce com o assunto que o AUTOR declarou no compositor (opcional, validado
		// contra a taxonomia). Sem assunto, sem classificação — nunca é bloqueado por preferência.
		if (channelId != null) {
			topic = channelTopic != null ? channelTopic : community.topic();
		} else if (community != null) {
			topic = community.topic();
		} else if (StringUtils.hasText(command.topic())) {
			String declared = command.topic().trim().toUpperCase(java.util.Locale.ROOT);
			if (!com.socialcoisa.rede.preferences.domain.ContentTaxonomy.TOPIC_SET.contains(declared)) {
				throw new ApiException(400, "INVALID_TOPIC", "Assunto inválido: escolha um da lista.");
			}
			topic = declared;
		} else {
			topic = null;
		}
		Post post = Post.publish(idGenerator.newPostId(), command.authorId(), command.type(), textOf(command),
			pageHtml(command), tags, mediaIds, communityId, topic, channelId, clock.instant(), authorIdentity,
			command.mediaSpoiler());
		String articleBody = articleBody(command);
		List<String> alternativas = pollOptions(command);
		var midiasVisiveis = mediaSummaries.visibleByIds(mediaIds);
		String[] contexto = ContextoDuplicacaoFeed.publicacao(post, articleBody, alternativas,
			midiasVisiveis.keySet());
		riskEngine.assess(command.authorId().value(), "publish", post.content(), contexto);
		duplicationGuard.require(command.authorId().value(), post.content(), contexto);
		Post saved = postRepository.save(post);
		if (articleBody != null) {
			// Corpo do artigo em tabela propria: nao pesa na linha que o feed le e nao viaja na
			// listagem (ver PostView.from). Mesma transacao do post: ou nasce inteiro, ou nao nasce.
			articleRepository.save(saved.id(), articleBody, clock.instant());
		}
		if (saved.type() == PostType.POLL) {
			// Alternativas em tabela propria, na mesma transacao: enquete sem alternativa nao existe.
			// As alternativas saem de `alternativas` (calculadas uma vez e usadas no contexto da
			// deduplicação) e a configuração vem da `qa`.
			polls.saveOptions(saved.id(), alternativas);
			// Configuracao (multipla escolha e prazo) na mesma transacao das alternativas.
			polls.saveConfig(saved.id(),
				new com.socialcoisa.rede.feed.domain.PollConfig(Boolean.TRUE.equals(command.pollMultipleChoice()),
					command.pollEndsAt()));
		}
		feedDistributionService.distribute(saved);
		outboxEventRepository.append("PostPublished", saved.id().value(), "{\"postId\":\"" + saved.id().value() + "\"}");
		avisoDeComunidadeFavorita(saved);
		// O automod de spam roda fora desta transação (listener AFTER_COMMIT + executor): flood,
		// repetição e posts muito curtos passam pela IA sem depender de denúncia.
		events.publishEvent(new PostPublishedEvent(saved.id().value(), saved.authorId().value()));
		notifyMentions(command.mentionedUserIds(), command.authorId().value(), saved.id().value(), "post");
		if (mirrorCorporate && StringUtils.hasText(saved.content())) {
			Post corporateCopy = Post.publish(idGenerator.newPostId(), command.authorId(), PostType.BUSINESS,
				saved.content(), null, tags, mediaIds, null, topic, null, clock.instant(), AuthorIdentity.CORPORATE,
				command.mediaSpoiler());
			Post savedCorporate = postRepository.save(corporateCopy);
			feedDistributionService.distribute(savedCorporate);
			outboxEventRepository.append("PostPublished", savedCorporate.id().value(),
				"{\"postId\":\"" + savedCorporate.id().value() + "\"}");
			events.publishEvent(new PostPublishedEvent(savedCorporate.id().value(), savedCorporate.authorId().value()));
		}
		UserProfile author = userProfileRepository.findById(command.authorId().value()).orElse(null);
		return withAuthor(saved, author).withMedia(midiasVisiveis);
	}

	/**
	 * Publicação em comunidade avisa quem a favoritou e ligou o opt-in (#1282). Só a publicação
	 * ORIGINAL gera o aviso: cópia no feed corporativo não pertence a comunidade nenhuma e o post de
	 * canal é privado. O worker lê o post e descarta o que não existe mais ou deixou a comunidade.
	 */
	void avisoDeComunidadeFavorita(Post post) {
		if (post.communityId() == null || post.channelId() != null) return;
		outboxEventRepository.append("FavoriteCommunityPostPublished", post.id().value(),
			"{\"afterUserId\":\"\",\"postId\":\"" + post.id().value() + "\"}");
	}

	private PostView withAuthor(Post saved, UserProfile author) {
		if (author != null) {
			return PostView.from(saved, author.username(), author.name(), author.avatar(), author.allBadges())
				.withAvatarFrame(author.avatarFrame())
				.withAuthorStyle(saved.authorIdentity() == AuthorIdentity.SOCIAL ? NameStyleView.from(author) : null)
				.withContributor(saved.authorIdentity() == AuthorIdentity.SOCIAL && userSeals.hasActiveSeal(author.id())
					? ContributorTagView.from(author) : null);
		}
		return PostView.from(saved);
	}

	/**
	 * Uma publicação BUSINESS exige um perfil profissional ATIVO pertencente à mesma conta que
	 * está publicando — o perfil é resolvido pelo backend a partir da sessão, nunca aceito do
	 * payload do navegador.
	 */
	private AuthorIdentity requireActiveCorporateProfile(String authorId) {
		return corporateProfiles.findByUserId(authorId)
			.filter(com.socialcoisa.rede.corporate.domain.CorporateProfile::active)
			.map(p -> AuthorIdentity.CORPORATE)
			.orElseThrow(() -> new ApiException(403, "NO_ACTIVE_CORPORATE_PROFILE",
				"Você precisa de um perfil profissional ativo para publicar no feed corporativo."));
	}

	private void notifyMentions(List<String> mentionedUserIds, String actorId, String postId, String kind) {		if (mentionedUserIds == null) return;
		for (String mentionedId : mentionedUserIds.stream().filter(StringUtils::hasText).map(String::trim).distinct().toList()) {
			if (mentionedId.equals(actorId)) continue;
			if (userProfileRepository.findById(mentionedId).isEmpty()) continue;
			String title = "Menção em " + ("post".equals(kind) ? "publicação" : "comentário");
			String href = "/api/feed/posts/" + postId;
			notificationService.create(mentionedId, "MENTION", actorId, title,
				"Você foi mencionado em um " + ("post".equals(kind) ? "publicação" : "comentário") + ".",
				href, "Ver");
		}
	}

	/**
	 * Texto do post. Num post comum ele e obrigatorio; num post de pagina e opcional, porque pagina
	 * e uma coisa OU outra: o HTML e o conteudo, e o texto (quando vem) e so um titulo acima dele.
	 * A coluna e `not null`, entao a ausencia vira string vazia — nunca nulo.
	 */
	private String textOf(PublishPostCommand command) {
		if (command.type() == PostType.PAGE) {
			return StringUtils.hasText(command.content()) ? command.content().trim() : "";
		}
		// Texto do post passa pela defesa contra texto patologico (ver PlainText): limite de tamanho
		// nao impede bidi/zero-width/repeticoes gigantes dentro do limite.
		return PlainText.defuse(command.content().trim());
	}

	/**
	 * Corpo do artigo: so existe em ARTICLE (nos outros tipos o campo e ignorado, para nao virar
	 * lixo guardado), e o limite e maior que o do post justamente porque artigo e outra coisa.
	 * `posts.content` continua sendo o titulo/resumo que aparece no card.
	 */
	private String articleBody(PublishPostCommand command) {
		if (command.type() != PostType.ARTICLE) {
			return null;
		}
		return validateArticleBody(command.articleBody());
	}

	/** Regra do texto do artigo, compartilhada com a edicao (mesmo limite, mesma mensagem). */
	static String validateArticleBody(String raw) {
		if (!StringUtils.hasText(raw)) {
			throw new ApiException(400, "INVALID_ARTICLE_BODY", "Artigo precisa do texto do artigo.");
		}
		String body = raw.trim();
		if (body.length() > MAX_ARTICLE_BODY) {
			throw new ApiException(400, "ARTICLE_BODY_TOO_LONG",
				"Texto do artigo deve ter no maximo " + MAX_ARTICLE_BODY + " caracteres.");
		}
		return body;
	}

	/**
	 * Pagina so existe em posts do tipo PAGE; nos outros o HTML e ignorado (nao vira lixo guardado).
	 */
	private String pageHtml(PublishPostCommand command) {
		if (command.type() != PostType.PAGE) {
			return null;
		}
		return SafeHtml.requirePageHtml(command.pageHtml());
	}

	private void validate(PublishPostCommand command) {
		if (command.type() == null) {
			throw new ApiException(400, "INVALID_POST_TYPE", "Tipo de post obrigatorio.");
		}
		// Post de pagina e uma coisa OU outra: o HTML e obrigatorio e o texto nao (ver textOf).
		if (command.type() != PostType.PAGE && !StringUtils.hasText(command.content())) {
			throw new ApiException(400, "INVALID_CONTENT", "Conteudo obrigatorio.");
		}
		int limite = com.socialcoisa.rede.feed.domain.PostContentLimits.of(command.type());
		if (command.content() != null && command.content().trim().length() > limite) {
			throw new ApiException(400, "CONTENT_TOO_LONG",
				"Este tipo de post aceita no maximo " + limite + " caracteres.");
		}
		if (command.tags() != null && command.tags().stream().filter(StringUtils::hasText).distinct().count() > 5) {
			throw new ApiException(400, "TOO_MANY_TAGS", "Post deve ter no maximo 5 tags.");
		}
		if (command.mediaIds() != null && command.mediaIds().stream().filter(StringUtils::hasText).distinct().count() > 5) {
			throw new ApiException(400, "TOO_MANY_MEDIA", "Post deve ter no maximo 5 midias.");
		}
		// Enquete: o titulo e o content (400, ver PostContentLimits) e as alternativas sao o voto.
		// Fora de POLL as alternativas sao ignoradas — nunca ficam guardadas como lixo.
		if (command.type() == PostType.POLL) {
			pollOptions(command);
			pollPrazo(command);
		}
	}

	/** Prazo da enquete: precisa ser futuro e de no maximo 30 dias (veja MAX_POLL_DEADLINE_DAYS). */
	private void pollPrazo(PublishPostCommand command) {
		if (command.pollEndsAt() == null) {
			return;
		}
		java.time.Instant agora = clock.instant();
		if (!command.pollEndsAt().isAfter(agora)) {
			throw new ApiException(400, "POLL_DEADLINE_IN_PAST", "O prazo da enquete precisa ser no futuro.");
		}
		if (command.pollEndsAt().isAfter(agora.plusSeconds(MAX_POLL_DEADLINE_DAYS * 24L * 3600L))) {
			throw new ApiException(400, "POLL_DEADLINE_TOO_FAR",
				"O prazo da enquete pode ser de no maximo " + MAX_POLL_DEADLINE_DAYS + " dias.");
		}
	}

	/** Alternativas da enquete, normalizadas; fora de POLL devolve vazio (o campo e ignorado). */
	private List<String> pollOptions(PublishPostCommand command) {
		if (command.type() != PostType.POLL) {
			return List.of();
		}
		List<String> raw = command.pollOptions() == null ? List.of() : command.pollOptions().stream()
			.map(value -> value == null ? "" : PlainText.defuse(value.trim()))
			.toList();
		if (raw.size() < MIN_POLL_OPTIONS) {
			throw new ApiException(400, "POLL_TOO_FEW_OPTIONS",
				"Enquete precisa de pelo menos " + MIN_POLL_OPTIONS + " alternativas.");
		}
		if (raw.size() > MAX_POLL_OPTIONS) {
			throw new ApiException(400, "POLL_TOO_MANY_OPTIONS",
				"Enquete aceita no maximo " + MAX_POLL_OPTIONS + " alternativas.");
		}
		if (raw.stream().anyMatch(option -> !StringUtils.hasText(option))) {
			throw new ApiException(400, "POLL_EMPTY_OPTION", "Toda alternativa da enquete precisa de texto.");
		}
		if (raw.stream().anyMatch(option -> option.length() > MAX_POLL_OPTION_LENGTH)) {
			throw new ApiException(400, "POLL_OPTION_TOO_LONG",
				"Cada alternativa aceita no maximo " + MAX_POLL_OPTION_LENGTH + " caracteres.");
		}
		if (raw.stream().map(option -> option.toLowerCase(java.util.Locale.ROOT)).distinct().count() != raw.size()) {
			throw new ApiException(400, "POLL_DUPLICATE_OPTION", "As alternativas da enquete nao podem se repetir.");
		}
		return raw;
	}
}
