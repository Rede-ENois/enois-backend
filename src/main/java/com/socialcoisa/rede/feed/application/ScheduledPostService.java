package com.socialcoisa.rede.feed.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import com.socialcoisa.rede.blog.application.port.in.ScheduleBlogPostUseCase;
import com.socialcoisa.rede.blog.domain.BlogPostFormat;
import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.feed.application.port.out.ScheduledPostRepository;
import com.socialcoisa.rede.feed.domain.PostType;
import com.socialcoisa.rede.feed.domain.ScheduledPost;
import com.socialcoisa.rede.feed.domain.UserId;
import com.socialcoisa.rede.feed.application.port.in.PublishPostUseCase;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Agendamento de publicações. O post agendado NÃO é publicado em estado invisível: ele fica numa
 * tabela separada e só vira post de verdade quando o worker chama o MESMO caso de uso do composer
 * — então todas as regras (conteúdo, antiflood, conta restrita, notificações, menções) valem no
 * momento em que ele entra no ar, e uma recusa fica visível para o autor em `lastError`.
 */
@Service
public class ScheduledPostService {

	private static final Logger LOG = LoggerFactory.getLogger(ScheduledPostService.class);

	/** Margem mínima: tempo de o usuário perceber que agendou errado. */
	public static final Duration MIN_AHEAD = Duration.ofMinutes(1);
	public static final Duration MAX_AHEAD = Duration.ofDays(365);
	/** Depois de 3 recusas o item para de ser tentado (o autor decide o que fazer). */
	private static final int MAX_ATTEMPTS = 3;
	private static final int MAX_PENDING = 50;
	/** Marca na linha do blog de que o autor desligou o aviso a quem segue. */
	private static final String SEM_AVISO = "SEM_AVISO";

	private final ScheduledPostRepository repository;
	private final PublishPostUseCase publishPost;
	private final Clock clock;
	private final TransactionTemplate itemTransaction;

	private final CoinService coins;
	/** O que vence da fila: o que é do blog vira post de lá (ponteiro, inscritos, e-mail). */
	private final ScheduleBlogPostUseCase blogPosts;

	public ScheduledPostService(ScheduledPostRepository repository, PublishPostUseCase publishPost, Clock clock,
			CoinService coins, PlatformTransactionManager transactionManager, ScheduleBlogPostUseCase blogPosts) {
		this.coins = coins;
		this.blogPosts = blogPosts;
		this.repository = repository;
		this.publishPost = publishPost;
		this.clock = clock;
		this.itemTransaction = new TransactionTemplate(transactionManager);
	}

	public record ScheduleCommand(PostType type, String content, String pageHtml, String articleBody,
			List<String> tags, List<String> mediaIds, List<String> mentionedUserIds, String communityId,
			String topic, List<String> pollOptions, Instant scheduledAt) {
	}

	/**
	 * Post de blog agendado: título no alias de tipo do feed, corpo no de artigo e o formato na
	 * "enquete" (um valor só) — a linha continua sendo uma só, na mesma fila do agendamento.
	 */
	public record BlogScheduleCommand(String title, String body, BlogPostFormat format, boolean avisarInscritos,
			Instant scheduledAt) {
	}

	/** Post do blog na tela: ainda na fila, sem ponteiro nem aviso a quem segue até a hora marcada. */
	public record ScheduledBlogPost(String id, String title, Instant scheduledAt, String lastError,
			int attempts) {
	}

	@Transactional
	public ScheduledBlogPost scheduleBlog(String userId, BlogScheduleCommand command, ScheduleBlogPostUseCase subject) {
		Instant scheduledAt = janela(command.scheduledAt());
		String titulo = subject.validate(userId, command.title(), command.body(), command.format());
		Instant now = clock.instant();
		garantirEspacoNaFila(userId);
		BlogPostFormat format = command.format() == null ? BlogPostFormat.MARKDOWN : command.format();
		// O "avisar quem segue" só deixa rastro quando está desligado, no último lugar da coluna.
		List<String> rastro = new ArrayList<>();
		rastro.add(format.name());
		if (!command.avisarInscritos()) {
			rastro.add(SEM_AVISO);
		}
		ScheduledPost post = new ScheduledPost(newId(), userId, PostType.BLOG, titulo, null, command.body(),
			List.of(), List.of(), List.of(), null, null, rastro, scheduledAt, now, null, 0);
		ScheduledPost saved = repository.save(post);
		coins.recordPresence(userId);
		return scheduledBlog(saved);
	}

	@Transactional(readOnly = true)
	public List<ScheduledBlogPost> listBlog(String userId) {
		return repository.findByUser(userId).stream()
			.filter(item -> item.type() == PostType.BLOG)
			.map(ScheduledPostService::scheduledBlog)
			.toList();
	}

	private static ScheduledBlogPost scheduledBlog(ScheduledPost post) {
		return new ScheduledBlogPost(post.id(), post.content() == null ? "" : post.content(), post.scheduledAt(),
			post.lastError(), post.attempts());
	}

	@Transactional
	public ScheduledPost schedule(String userId, ScheduleCommand command) {
		if (command.type() == null) {
			throw throwInvalid("TIPO_OBRIGATORIO", "Escolha o tipo da publicação.");
		}
		PostType type = command.type();
		Instant scheduledAt = janela(command.scheduledAt());
		Instant now = clock.instant();
		// Mesma régua mínima do composer: cada tipo precisa do seu conteúdo (as demais
		// validações — tamanho, antiflood, mídia — rodam na publicação, pelo caso de uso).
		boolean temConteudo = switch (type) {
			case PAGE -> StringUtils.hasText(command.pageHtml());
			case ARTICLE -> StringUtils.hasText(command.content()) && StringUtils.hasText(command.articleBody());
			default -> StringUtils.hasText(command.content());
		};
		if (!temConteudo) {
			throw throwInvalid("CONTEUDO_OBRIGATORIO", "O post agendado não tem conteúdo.");
		}
		// A enquete é o caso em que conteúdo sem alternativas é um post que falharia na hora
		// marcada: as mesmas regras da publicação direta valem aqui, para o erro aparecer agora.
		List<String> pollOptions = type == PostType.POLL ? pollOptions(command.pollOptions()) : List.of();
		List<ScheduledPost> pendentes = garantirEspacoNaFila(userId);
		// Flood pelo agendamento (issue da fila de suporte): dois agendados do mesmo autor para o
		// mesmo minuto com o mesmo conteúdo publicariam em sequência no mesmo tick do worker — a
		// janela de duplicados da publicação direta não cobre porque publica tudo de uma vez.
		// Recusa na marcação, com o motivo visível na hora, como as demais regras daqui.
		if (StringUtils.hasText(command.content())) {
			String conteudo = command.content().strip().toLowerCase().replaceAll("\\s+", " ");
			String minuto = String.valueOf(scheduledAt.getEpochSecond() / 60);
			boolean repetido = pendentes.stream()
				.anyMatch(item -> item.scheduledAt().getEpochSecond() / 60 == Long.parseLong(minuto)
					&& item.content() != null
					&& item.content().strip().toLowerCase().replaceAll("\\s+", " ").equals(conteudo));
			if (repetido) {
				throw new ApiException(409, "SCHEDULED_DUPLICATE_CONTENT",
					"Você já tem um post agendado com este conteúdo para este horário.");
			}
		}
		// Mesma regra da publicação direta, aplicada cedo para o erro aparecer no agendamento:
		// post de comunidade herda o assunto dela; post avulso declara um da taxonomia (obrigatório).
		String topic;
		if (StringUtils.hasText(command.communityId()) && StringUtils.hasText(command.topic())) {
			throw throwInvalid("TOPIC_FROM_COMMUNITY", "Post em comunidade herda o assunto dela.");
		}
		if (StringUtils.hasText(command.topic())) {
			String declared = command.topic().trim().toUpperCase(java.util.Locale.ROOT);
			if (!com.socialcoisa.rede.preferences.domain.ContentTaxonomy.TOPIC_SET.contains(declared)) {
				throw throwInvalid("INVALID_TOPIC", "Assunto inválido: escolha um da lista.");
			}
			topic = declared;
		} else if (StringUtils.hasText(command.communityId())) {
			topic = null;
		} else {
			throw throwInvalid("TOPIC_REQUIRED", "Escolha o assunto da publicação.");
		}
		ScheduledPost post = new ScheduledPost(newId(), userId, type, command.content(), command.pageHtml(),
			command.articleBody(), command.tags() == null ? List.of() : command.tags(),
			command.mediaIds() == null ? List.of() : command.mediaIds(),
			command.mentionedUserIds() == null ? List.of() : command.mentionedUserIds(), command.communityId(),
			topic, pollOptions, scheduledAt, now, null, 0);
		ScheduledPost saved = repository.save(post);
		// Scheduling is the person's action today; the later automatic publication is not presence.
		coins.recordPresence(userId);
		return saved;
	}

	@Transactional(readOnly = true)
	public List<ScheduledPost> list(String userId) {
		return repository.findByUser(userId);
	}

	@Transactional
	public void cancel(String userId, String id) {
		ScheduledPost post = repository.findById(id)
			.orElseThrow(() -> new ApiException(404, "SCHEDULED_POST_NOT_FOUND", "Post agendado não encontrado."));
		if (!post.userId().equals(userId)) {
			throw new ApiException(403, "NOT_OWNER", "Este post agendado não é seu.");
		}
		repository.delete(id);
	}

	/**
	 * Publica o que venceu. Cada item tem o seu próprio try: uma recusa não pode travar a fila
	 * dos demais. O retorno é quantos entraram no ar nesta rodada.
	 *
	 * O lote não tem transação: cada item é bloqueado e publicado na própria transação, para que
	 * uma recusa não desfaça os demais.
	 */
	public int publishDue() {
		Instant now = clock.instant();
		List<ScheduledPost> due = repository.findDue(now, MAX_ATTEMPTS, 20);
		int published = 0;
		for (ScheduledPost post : due) {
			try {
				// As menções valem no momento da PUBLICAÇÃO: quem foi marcado é avisado quando o
				// post entra no ar, não quando ele foi agendado.
				// Enquete agendada nasce simples (sem multipla escolha nem prazo): a extensao da
				// enquete e configurada na hora da criacao direta, nao no agendamento.
				Boolean entrou = itemTransaction.execute(status -> {
					ScheduledPost atual = repository.findByIdForUpdate(post.id()).orElse(null);
					if (atual == null || atual.scheduledAt().isAfter(now) || atual.attempts() >= MAX_ATTEMPTS) {
						return false;
					}
					if (chegouDoBlog(atual)) {
						// A hora marcada neste tick (na prática igual à do agendamento): o worker só
						// pega o que já venceu, e a recusa por tentativas repetiria a do agendamento.
						blogPosts.publishScheduled(atual.userId(), atual.content(), atual.articleBody(),
							formatoDoBlog(atual), notificarInscritos(atual), now);
					}
					else {
						publishPost.publish(new PublishPostCommand(new UserId(atual.userId()), atual.type(),
							atual.content(), atual.pageHtml(), atual.articleBody(), atual.tags(), atual.mediaIds(),
							atual.communityId(), atual.mentionedUserIds(), atual.topic(), null, false,
							atual.pollOptions(), false, null));
					}
					repository.delete(atual.id());
					return true;
				});
				if (Boolean.TRUE.equals(entrou)) {
					published++;
				}
			}
			catch (RuntimeException error) {
				String motivo = error instanceof ApiException api && StringUtils.hasText(api.getMessage())
					? api.getMessage()
					: "Não foi possível publicar no horário marcado.";
				String limitado = motivo.length() > 500 ? motivo.substring(0, 500) : motivo;
				itemTransaction.executeWithoutResult(status -> repository.findByIdForUpdate(post.id())
					.filter(atual -> !atual.scheduledAt().isAfter(now) && atual.attempts() < MAX_ATTEMPTS)
					.ifPresent(atual -> {
						repository.save(atual.failed(limitado));
						LOG.warn("Post agendado {} recusado na publicação (tentativa {}): {}", atual.id(),
							atual.attempts() + 1, limitado);
					}));
			}
		}
		return published;
	}

	/**
	 * Alternativas da enquete, normalizadas. Mesmas regras e mesmos limites da publicação direta
	 * ({@link PublishPostService}); as alternativas vazias contam, porque hoje não há como
	 * preencher uma alternativa vazia na tela.
	 */
	private List<String> pollOptions(List<String> options) {
		List<String> raw = options == null ? List.of()
			: options.stream().map(value -> value == null ? "" : value.trim()).toList();
		if (raw.size() < PublishPostService.MIN_POLL_OPTIONS) {
			throw throwInvalid("POLL_TOO_FEW_OPTIONS",
				"Enquete precisa de pelo menos " + PublishPostService.MIN_POLL_OPTIONS + " alternativas.");
		}
		if (raw.size() > PublishPostService.MAX_POLL_OPTIONS) {
			throw throwInvalid("POLL_TOO_MANY_OPTIONS",
				"Enquete aceita no maximo " + PublishPostService.MAX_POLL_OPTIONS + " alternativas.");
		}
		if (raw.stream().anyMatch(option -> !StringUtils.hasText(option))) {
			throw throwInvalid("POLL_EMPTY_OPTION", "Toda alternativa da enquete precisa de texto.");
		}
		if (raw.stream().anyMatch(option -> option.length() > PublishPostService.MAX_POLL_OPTION_LENGTH)) {
			throw throwInvalid("POLL_OPTION_TOO_LONG",
				"Cada alternativa aceita no maximo " + PublishPostService.MAX_POLL_OPTION_LENGTH + " caracteres.");
		}
		if (raw.stream().map(option -> option.toLowerCase(java.util.Locale.ROOT)).distinct().count() != raw.size()) {
			throw throwInvalid("POLL_DUPLICATE_OPTION", "As alternativas da enquete nao podem se repetir.");
		}
		return raw;
	}

	private String newId() {
		return "sched_" + UUID.randomUUID().toString().replace("-", "");
	}

	private static boolean chegouDoBlog(ScheduledPost post) {
		return post.type() == PostType.BLOG;
	}

	private static BlogPostFormat formatoDoBlog(ScheduledPost post) {
		return post.pollOptions().stream()
			.map(BlogPostFormat::valueOf)
			.findFirst()
			.orElse(BlogPostFormat.MARKDOWN);
	}

	/** "Avisar quem segue" ligado é o padrão; desligado é o único valor que a fila guarda. */
	private static boolean notificarInscritos(ScheduledPost post) {
		return !post.pollOptions().contains(SEM_AVISO);
	}

	/** Horário exigido entre 1 minuto e 1 ano à frente, com o motivo visível no agendamento. */
	private Instant janela(Instant scheduledAt) {
		Instant now = clock.instant();
		if (scheduledAt == null) {
			throw throwInvalid("DATA_OBRIGATORIA", "Escolha a data e a hora da publicação.");
		}
		if (scheduledAt.isBefore(now.plus(MIN_AHEAD))) {
			throw throwInvalid("DATA_NO_PASSADO", "Escolha um horário pelo menos 1 minuto à frente.");
		}
		if (scheduledAt.isAfter(now.plus(MAX_AHEAD))) {
			throw throwInvalid("DATA_MUITO_DISTANTE", "O agendamento vai até 1 ano à frente.");
		}
		return scheduledAt;
	}

	/** O teto conta o que está na fila: posts do feed e do blog dividem a mesma fila. */
	private List<ScheduledPost> garantirEspacoNaFila(String userId) {
		List<ScheduledPost> pendentes = repository.findByUser(userId);
		if (pendentes.size() >= MAX_PENDING) {
			throw new ApiException(409, "TOO_MANY_SCHEDULED",
				"Você já tem " + MAX_PENDING + " posts agendados. Cancele algum para criar outro.");
		}
		return pendentes;
	}

	private ApiException throwInvalid(String code, String message) {
		return new ApiException(400, code, message);
	}
}
