package com.socialcoisa.rede.notifications.adapters.in.web;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.corporate.application.CorporateProfileService;
import com.socialcoisa.rede.corporate.domain.CorporateProfile;
import com.socialcoisa.rede.idempotency.application.CommandResponse;
import com.socialcoisa.rede.idempotency.application.IdempotencyApplicationService;
import com.socialcoisa.rede.notifications.application.NotificationPlaces;
import com.socialcoisa.rede.notifications.application.NotificationService;
import com.socialcoisa.rede.notifications.domain.Notification;
import com.socialcoisa.rede.notifications.domain.NotificationContext;
import com.socialcoisa.rede.notifications.domain.NotificationListFilter;
import com.socialcoisa.rede.notifications.domain.NotificationModule;
import com.socialcoisa.rede.notifications.domain.NotificationPlace;
import com.socialcoisa.rede.notifications.domain.UnreadFirstCursor;
import com.socialcoisa.rede.profile.application.NameStyleView;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.profile.domain.UserProfile;
import com.socialcoisa.rede.shared.blocks.BlockedUsersReader;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;
import com.socialcoisa.rede.shared.web.CursorCodec;
import com.socialcoisa.rede.shared.web.PageResponse;
import com.socialcoisa.rede.shared.web.StatusResponse;

@RestController
@RequestMapping("/notifications")
class NotificationContractController {

	/** Teto de avisos por página: a lista carrega aos poucos, como o feed e as mensagens. */
	private static final int MAX_PAGE_SIZE = 20;

	private final IdempotencyApplicationService idempotency;
	private final CurrentUserResolver currentUserResolver;
	private final NotificationService notificationService;
	private final CursorCodec cursorCodec;
	private final UserProfileRepository userProfileRepository;
	private final BlockedUsersReader blockedUsersReader;
	private final CorporateProfileService corporateProfiles;
	private final NotificationPlaces places;

	NotificationContractController(IdempotencyApplicationService idempotency, CurrentUserResolver currentUserResolver,
			NotificationService notificationService, CursorCodec cursorCodec,
			UserProfileRepository userProfileRepository, BlockedUsersReader blockedUsersReader,
			CorporateProfileService corporateProfiles, NotificationPlaces places) {
		this.corporateProfiles = corporateProfiles;
		this.places = places;
		this.idempotency = idempotency;
		this.currentUserResolver = currentUserResolver;
		this.notificationService = notificationService;
		this.cursorCodec = cursorCodec;
		this.userProfileRepository = userProfileRepository;
		this.blockedUsersReader = blockedUsersReader;
	}

	/**
	 * {@code unreadFirst=true} entrega os nao lidos antes dos lidos (issue #1147, aba Novas do
	 * painel); sem ele a ordem e a de chegada, como sempre foi. {@code read=true|false} filtra o
	 * estado de leitura na consulta e {@code excludeKind=A,B} tira os tipos da pagina (issue #1230);
	 * sem eles a resposta e a de antes.
	 */
	@GetMapping
	PageResponse<NotificationView> notifications(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit,
			@RequestParam(required = false) String context, @RequestParam(required = false) Boolean unreadFirst,
			@RequestParam(required = false) Boolean read, @RequestParam(required = false) String excludeKind) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		// Teto de página: sem ele, `limit` vinha do cliente sem limite nenhum e uma aba aberta
		// pedia a lista inteira de uma vez. A lista carrega aos poucos, como o feed e as mensagens.
		limit = Math.clamp(limit, 1, MAX_PAGE_SIZE);
		boolean unreadFirstMode = Boolean.TRUE.equals(unreadFirst);
		// Modo dos não lidos: pagina pela chave do último aviso entregue; no modo de sempre, pelo
		// instante da última linha.
		UnreadFirstCursor unreadFirstCursor = unreadFirstMode ? unreadFirstCursor(cursor) : null;
		Instant before = unreadFirstMode ? null : cursorCodec.decode(cursor).orElse(null);
		// Bloqueio: notificacao de quem foi bloqueado (ou de quem bloqueou) nao aparece mais.
		Set<String> hidden = blockedUsersReader.hiddenIdsFor(user.id().value());
		// O cursor sai da pagina LIDA, antes do filtro de bloqueio: senao a pagina que perde itens
		// para o filtro parecia a ultima e as notificacoes seguintes ficavam inalcancaveis.
		// Filtro de leitura e de tipo na CONSULTA (issue #1230): a pagina pede menos e volta cheia do
		// que o cliente mostra, em vez de o cliente buscar paginas para jogar fora. Na ordem com os
		// nao lidos primeiro, o filtro roda sobre a pagina que ja veio nessa ordem.
		NotificationListFilter filter = NotificationListFilter.of(read, parseKinds(excludeKind));
		List<Notification> page = unreadFirstMode
			? notificationService.listUnreadFirst(user.id().value(), unreadFirstCursor, parseContext(context), limit)
				.stream().filter(filter::matches).toList()
			: notificationService.list(user.id().value(), before, filter, parseContext(context), limit);
		List<Notification> notifications = page.stream()
			.filter(n -> n.actorId() == null || !hidden.contains(n.actorId()))
			.toList();
		Map<String, UserProfile> profiles = resolveActors(notifications);
		Map<String, CorporateProfile> professionals = professionalActors(notifications);
		Map<String, NotificationPlaces.Resolved> targets = places.resolve(
			notifications.stream().map(Notification::href).collect(Collectors.toSet()));
		var items = notifications.stream()
			.map(n -> {
				NotificationContext notificationContext = NotificationContext.of(n.kind());
				// Aviso de trabalho mostra QUEM agiu pela identidade profissional (recrutador, contratante).
				CorporateProfile pro = notificationContext == NotificationContext.PROFESSIONAL
					&& n.actorId() != null ? professionals.get(n.actorId()) : null;
				// Ator nulo (acolhida anônima em desabafo) não tem perfil a resolver; os mapas
				// imutáveis recusam chave nula.
				UserProfile p = n.actorId() == null ? null : profiles.get(n.actorId());
				NotificationPlaces.Resolved target = targets.get(n.href());
				return new NotificationView(n.id(), n.kind(), notificationContext.name(),
					NotificationModule.of(n.kind()).name(), n.actorId(),
					pro != null ? pro.name() : p != null ? p.name() : null,
					pro != null ? pro.username() : p != null ? p.username() : null,
					pro != null ? (pro.avatar() == null ? "" : pro.avatar()) : p != null ? p.avatar() : null,
					pro != null ? "CORPORATE" : "SOCIAL",
					pro == null && p != null ? NameStyleView.from(p) : null,
					n.title(), n.body(), n.preview(),
					n.createdAt() != null ? n.createdAt().toString() : null,
					n.isRead(), n.href(), n.ctaLabel(), n.actorCount(), target.place(),
					target.eventDate() != null ? target.eventDate().toString() : null);
			})
			.toList();
		// O cursor é a última linha LIDA do banco, então o filtro de bloqueio não repete nem pula a
		// linha seguinte: no modo dos não lidos, a chave dela; no de sempre, o instante, como antes.
		Notification last = page.isEmpty() ? null : page.get(page.size() - 1);
		String nextCursor = page.size() < limit ? null
			: unreadFirstMode ? encodeUnreadFirst(UnreadFirstCursor.after(last))
				: cursorCodec.encode(last.createdAt());
		return new PageResponse<>(items, nextCursor);
	}

	/**
	 * Unread notifications per interface area, for the menu indicators: same session, context
	 * filter and blocked-actor rule as the list. An area clears when its notifications are read.
	 */
	@GetMapping("/unread-summary")
	NotificationService.UnreadSummary unreadSummary(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(required = false) String context) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		var summary = notificationService.unreadSummary(user.id().value(), parseContext(context),
			blockedUsersReader.hiddenIdsFor(user.id().value()));
		// O aviso de publicação em comunidade favorita aponta para a lista de comunidades: o
		// indicador da comunidade favorita precisa dele para não acender só o total (#1282).
		return new NotificationService.UnreadSummary(summary.total(), summary.byModule(),
			places.unreadByCommunity(summary, user.id().value()), summary.byGroup(), summary.eventsToday());
	}

	private Map<String, CorporateProfile> professionalActors(List<Notification> notifications) {
		Set<String> actorIds = notifications.stream()
			.filter(n -> NotificationContext.of(n.kind()) == NotificationContext.PROFESSIONAL)
			.map(Notification::actorId)
			.filter(Objects::nonNull)
			.collect(Collectors.toSet());
		return corporateProfiles.activeByUserIds(actorIds);
	}

	/** Seção que a lista não conhece é cursor inválido, como qualquer outro lixo. */
	private UnreadFirstCursor unreadFirstCursor(String cursor) {
		return cursorCodec.decodeSectionedPage(cursor)
			.map(decoded -> UnreadFirstCursor.ofSection(decoded.section(), decoded.instant(), decoded.tieBreak())
				.orElseThrow(() -> new ApiException(400, "INVALID_CURSOR", "Cursor invalido.")))
			.orElse(null);
	}

	private String encodeUnreadFirst(UnreadFirstCursor cursor) {
		return cursorCodec.encodeSectionedPage(cursor.section(), cursor.createdAt(), cursor.id());
	}

	/** {@code excludeKind=A,B}: espacos aparados, vazios descartados; vazio equivale a ausente. */
	private static List<String> parseKinds(String value) {
		return NotificationListFilter.parseKinds(value);
	}

	/** Blank keeps every context (older clients); otherwise SOCIAL or PROFESSIONAL. */
	private static NotificationContext parseContext(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		String normalized = value.trim().toUpperCase(java.util.Locale.ROOT);
		if (!"SOCIAL".equals(normalized) && !"PROFESSIONAL".equals(normalized)) {
			throw new ApiException(400, "INVALID_CONTEXT", "Contexto invalido: use SOCIAL ou PROFESSIONAL.");
		}
		return NotificationContext.valueOf(normalized);
	}

	private Map<String, UserProfile> resolveActors(List<Notification> notifications) {
		Set<String> actorIds = notifications.stream()
			.map(Notification::actorId)
			.filter(Objects::nonNull)
			.collect(Collectors.toSet());
		if (actorIds.isEmpty()) return Map.of();
		return userProfileRepository.findAllByIds(actorIds).stream()
			.collect(Collectors.toMap(UserProfile::id, Function.identity()));
	}

	/**
	 * {@code module} is the interface area of the kind ({@link NotificationModule}); {@code place} the
	 * community or group it came from and {@code eventDate} ("YYYY-MM-DD") the day of the event it is
	 * about, both resolved from the href and null when there is none.
	 */
	record NotificationView(String id, String kind, String context, String module, String actorId, String actorName,
			String actorUsername, String actorAvatar, String actorIdentity, NameStyleView actorStyle, String title,
			String body, String preview, String createdAt, boolean read, String href, String ctaLabel, int actorCount,
			NotificationPlace place, String eventDate) {
	}

	@PostMapping("/{notificationId}/read")
	ResponseEntity<String> read(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String notificationId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(Map.of("notificationId", notificationId));
		return idempotency.execute(user.id(), "POST", "/api/notifications/{notificationId}/read", idempotencyKey, hash,
			() -> {
				notificationService.markRead(notificationId, user.id().value());
				return new CommandResponse(200, new StatusResponse(notificationId, "READ"));
			});
	}

	@PostMapping("/read-all")
	ResponseEntity<String> readAll(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(Map.of("userId", user.id().value()));
		return idempotency.execute(user.id(), "POST", "/api/notifications/read-all", idempotencyKey, hash,
			() -> {
				notificationService.markAllRead(user.id().value());
				return new CommandResponse(200, new StatusResponse(user.id().value(), "ALL_READ"));
			});
	}

}
