package com.socialcoisa.rede.suggestions.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.suggestions.application.port.out.SuggestionIssueGateway;
import com.socialcoisa.rede.suggestions.application.port.out.SuggestionRepository;
import com.socialcoisa.rede.suggestions.domain.Suggestion;
import com.socialcoisa.rede.suggestions.domain.SuggestionStatus;
import com.socialcoisa.rede.suggestions.domain.SuggestionTarget;

/**
 * Sugestões da comunidade. Entram como pendentes; só um moderador aprova, e só então o texto vira
 * issue num repositório público. A issue leva o título e o texto da sugestão e mais nada: nome,
 * e-mail e id de quem sugeriu ficam fora, por construção ({@link #issueBody}).
 */
@Service
public class SuggestionService {

	private static final int MAX_TITLE = 120;
	private static final int MIN_TITLE = 5;
	private static final int MAX_BODY = 4000;
	private static final int MIN_BODY = 20;
	private static final int MAX_PER_DAY = 5;

	/**
	 * Teto do formulário de issue do GitHub, que recebe título e corpo juntos. Medido sobre o texto que
	 * o link carrega ({@link #issueTitle} + {@link #issueBody}), não sobre o texto cru.
	 */
	static final int MAX_TICKET_TEXT = 3_000;

	/** Breaks mentions and references so the public issue neither pings people nor links elsewhere. */
	private static final String ZERO_WIDTH_SPACE = "\u200B";

	private final SuggestionRepository repository;
	private final SuggestionIssueGateway gateway;
	private final Clock clock;

	public SuggestionService(SuggestionRepository repository, SuggestionIssueGateway gateway, Clock clock) {
		this.repository = repository;
		this.gateway = gateway;
		this.clock = clock;
	}

	public Suggestion submit(String userId, SuggestionTarget target, String title, String body) {
		String cleanTitle = title == null ? "" : title.trim().replaceAll("\\s+", " ");
		String cleanBody = body == null ? "" : body.trim();
		if (target == null) {
			throw new ApiException(400, "INVALID_SUGGESTION", "Escolha onde a sugestão se aplica.");
		}
		if (cleanTitle.length() < MIN_TITLE || cleanTitle.length() > MAX_TITLE) {
			throw new ApiException(400, "INVALID_SUGGESTION", "O título deve ter entre 5 e 120 caracteres.");
		}
		if (cleanBody.length() < MIN_BODY || cleanBody.length() > MAX_BODY) {
			throw new ApiException(400, "INVALID_SUGGESTION", "Descreva a ideia com 20 a 4000 caracteres.");
		}
		Suggestion suggestion = Suggestion.create("sugg_" + UUID.randomUUID().toString().replace("-", ""), userId,
			target, cleanTitle, cleanBody, clock.instant());
		if (!target.publico() && ticketTextLength(suggestion) > MAX_TICKET_TEXT) {
			throw new ApiException(400, "INVALID_SUGGESTION", "Para o suporte, resuma em até " + MAX_TICKET_TEXT
				+ " caracteres (título, descrição e a assinatura que a issue leva juntos).");
		}
		if (!repository.insertWithinLimit(suggestion, clock.instant().minus(Duration.ofDays(1)), MAX_PER_DAY)) {
			throw new ApiException(429, "TOO_MANY_SUGGESTIONS",
				"Você já enviou várias sugestões nas últimas 24h. Tente de novo amanhã.");
		}
		return suggestion;
	}

	public List<Suggestion> list(SuggestionStatus status, int limit) {
		return repository.findFiltered(status, limit < 1 ? 30 : Math.min(limit, 100));
	}

	public List<Suggestion> mine(String userId, int limit) {
		return repository.findByUserId(userId, limit < 1 ? 20 : Math.min(limit, 100));
	}

	/**
	 * Aprova e publica. A decisão é reivindicada de forma atômica ANTES de falar com o GitHub, então
	 * duas aprovações simultâneas nunca abrem duas issues; se o GitHub falhar, a sugestão volta
	 * para a fila. A publicação é idempotente: a issue leva o id da sugestão e, se uma tentativa
	 * anterior chegou a abrir a issue sem confirmar (timeout), a nova aprovação reaproveita aquela.
	 */
	public Suggestion approve(String id, String moderatorId) {
		Review review = claim(id, moderatorId);
		var issue = gateway.publish(review.suggestion().target(), review.suggestion().id(),
			issueTitle(review.suggestion()), issueBody(review.suggestion()), review.suggestion().publishAttemptedAt());
		if (issue.isEmpty()) {
			repository.transition(id, SuggestionStatus.PUBLISHED, SuggestionStatus.PENDING, null, null);
			throw new ApiException(502, "GITHUB_UNAVAILABLE",
				"Não foi possível abrir a issue agora. A sugestão continua pendente.");
		}
		return repository.save(find(id).withIssue(issue.get().number(), issue.get().url()));
	}

	/**
	 * Aprova sem publicar pela API e devolve o endereço da tela de issue nova com o texto preenchido:
	 * o moderador abre com o próprio login (o suporte é privado e não tem token de serviço). Quem não
	 * publica pela API continua precisando que o repositório de destino exista.
	 */
	public Prefilled approvePrefilled(String id, String moderatorId) {
		Suggestion suggestion = find(id);
		if (suggestion.target().publico()) {
			throw new ApiException(400, "SUGGESTION_NOT_PRIVATE",
				"Este destino publica pela API: use a aprovação normal.");
		}
		String url = gateway.prefilledIssueUrl(suggestion.target(), issueTitle(suggestion), issueBody(suggestion))
			.orElseThrow(() -> new ApiException(503, "SUGGESTIONS_GITHUB_DISABLED",
				"O repositório de destino desta sugestão ainda não foi configurado."));
		Review review = claim(suggestion, moderatorId, true);
		return new Prefilled(repository.save(find(id)), url);
	}

	/** Mesmas condições do link: o destino precisa de repositório configurado, e a tela precisa existir. */
	private Review claim(String id, String moderatorId) {
		Suggestion suggestion = find(id);
		if (suggestion.target().publico()) {
			switch (gateway.availability(suggestion.target())) {
				case TOKEN_MISSING -> throw new ApiException(503, "SUGGESTIONS_GITHUB_TOKEN_MISSING",
					"O token do GitHub das sugestões não foi configurado neste ambiente.");
				case REPOSITORY_MISSING -> throw new ApiException(503, "SUGGESTIONS_GITHUB_DISABLED",
					"O repositório de destino desta sugestão ainda não foi configurado.");
				case READY -> {
				}
			}
		}
		else if (!gateway.hasRepository(suggestion.target())) {
			throw new ApiException(503, "SUGGESTIONS_GITHUB_DISABLED",
				"O repositório de destino desta sugestão ainda não foi configurado.");
		}
		return claim(suggestion, moderatorId, false);
	}

	/**
	 * {@code handedOff} é a aprovação pela tela: o status é PUBLISHED (a fila não devolve a sugestão)
	 * e {@code handedOffAt} grava que o texto foi para o formulário do moderador, sem link de issue.
	 */
	private Review claim(Suggestion suggestion, String moderatorId, boolean handedOff) {
		Instant now = clock.instant();
		if (!repository.claimForPublishing(suggestion.id(), moderatorId, now, handedOff ? now : null)) {
			throw new ApiException(409, "SUGGESTION_ALREADY_REVIEWED", "Esta sugestão já foi analisada.");
		}
		return new Review(suggestion);
	}

	/** Resultado da aprovação pela tela: a sugestão já revisada e o endereço pré-preenchido. */
	public record Prefilled(Suggestion suggestion, String issueUrl) {
	}

	private record Review(Suggestion suggestion) {
	}

	public Suggestion reject(String id, String moderatorId) {
		find(id);
		if (!repository.transition(id, SuggestionStatus.PENDING, SuggestionStatus.REJECTED, moderatorId,
				clock.instant())) {
			throw new ApiException(409, "SUGGESTION_ALREADY_REVIEWED", "Esta sugestão já foi analisada.");
		}
		return find(id);
	}

	private Suggestion find(String id) {
		return repository.findById(id)
			.orElseThrow(() -> new ApiException(404, "SUGGESTION_NOT_FOUND", "Sugestão não encontrada."));
	}

	static String issueTitle(Suggestion suggestion) {
		return neutralizeMentions(suggestion.title());
	}

	/** Só texto da sugestão: autor, e-mail e id internos nunca entram aqui. */
	static String issueBody(Suggestion suggestion) {
		String text = neutralizeMentions(suggestion.body());
		return text + "\n\n---\n_Sugestão enviada de forma anônima pela comunidade do Enois._";
	}

	/** O que o formulário do GitHub recebe: título e corpo juntos, já com o que o link acrescenta. */
	static int ticketTextLength(Suggestion suggestion) {
		return issueTitle(suggestion).length() + issueBody(suggestion).length();
	}

	/**
	 * Keeps the public issue inert: GitHub turns {@code @user} into a notification and
	 * {@code #12}, {@code GH-12}, {@code owner/repo#12} or an issue URL into a cross-reference shown on
	 * the other issue. A zero-width space after the trigger (the approach already used for mentions)
	 * keeps the text readable while GitHub no longer recognises any of them.
	 */
	static String neutralizeMentions(String text) {
		if (!StringUtils.hasText(text)) {
			return "";
		}
		return text.replace("@", "@" + ZERO_WIDTH_SPACE)
			.replaceAll("(?i)(#|\\bGH-)(?=\\d)", "$1" + ZERO_WIDTH_SPACE)
			.replaceAll("(?i)github\\.com", "github" + ZERO_WIDTH_SPACE + ".com");
	}
}
