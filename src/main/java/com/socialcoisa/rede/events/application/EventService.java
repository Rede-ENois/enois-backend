package com.socialcoisa.rede.events.application;

import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.socialcoisa.rede.calendar.application.CalendarSourceService;
import com.socialcoisa.rede.calendar.domain.CalendarKind;
import com.socialcoisa.rede.calendar.domain.CalendarScope;
import com.socialcoisa.rede.events.application.port.out.EventRepository;
import com.socialcoisa.rede.events.domain.Event;
import com.socialcoisa.rede.events.domain.EventAttendee;
import com.socialcoisa.rede.events.domain.EventRecurrence;
import com.socialcoisa.rede.shared.application.CacheConfig;
import com.socialcoisa.rede.shared.application.CacheInvalidator;
import com.socialcoisa.rede.shared.geo.CityState;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.TextFieldLimit;

@Service
public class EventService {

	private static final Logger LOG = LoggerFactory.getLogger(EventService.class);

	/** Folga antes de apagar as presencas: da tempo de quem clicou no evento no fim do dia. */
	private static final java.time.Duration SANITIZE_GRACE = java.time.Duration.ofHours(24);

	/** Depois de sanitizado, o evento ainda fica visivel por este tempo antes do expurgo final. */
	private static final java.time.Duration RETENTION = java.time.Duration.ofDays(365);

	/** Prefixo da origem na agenda: a presenca confirmada ocupa uma entrada com este tipo. */
	static final String CALENDAR_SOURCE = "EVENT";

	/** O evento nao guarda hora de fim; na agenda ele ocupa esta duracao a partir do comeco. */
	private static final java.time.Duration DEFAULT_EVENT_DURATION = java.time.Duration.ofHours(1);

	private final EventRepository repository;
	private final com.socialcoisa.rede.shared.sanctions.SanctionGateReader sanctionGate;
	private final com.socialcoisa.rede.shared.security.SuspiciousText suspiciousText;
	private final Clock clock;
	private final CacheInvalidator cacheInvalidator;
	private final CalendarSourceService calendar;
	private final com.socialcoisa.rede.notifications.application.NotificationService notifications;

	public EventService(EventRepository repository,
			com.socialcoisa.rede.shared.sanctions.SanctionGateReader sanctionGate,
			com.socialcoisa.rede.shared.security.SuspiciousText suspiciousText, Clock clock,
			CacheInvalidator cacheInvalidator, CalendarSourceService calendar,
			com.socialcoisa.rede.notifications.application.NotificationService notifications) {
		this.repository = repository;
		this.sanctionGate = sanctionGate;
		this.suspiciousText = suspiciousText;
		this.clock = clock;
		this.cacheInvalidator = cacheInvalidator;
		this.calendar = calendar;
		this.notifications = notifications;
	}

	@Transactional
	public Event update(String eventId, String title, String date, String time, String format, String host,
			String cover, String streamUrl, String location, Boolean tamoJunto, String city, String state,
			String userId) {
		Event event = getById(eventId);
		if (!event.createdBy().equals(userId)) {
			throw new ApiException(403, "NOT_EVENT_OWNER", "Este evento nao e seu.");
		}
		String previousDate = event.date();
		String previousTime = event.time();
		TextFieldLimit.check("EVENT_FIELD_TOO_LONG", "titulo", title, 255);
		TextFieldLimit.check("EVENT_FIELD_TOO_LONG", "local", location, 255);
		TextFieldLimit.check("EVENT_FIELD_TOO_LONG", "host", host, 255);
		TextFieldLimit.check("EVENT_FIELD_TOO_LONG", "formato", format, 32);
		TextFieldLimit.check("EVENT_FIELD_TOO_LONG", "transmissao", streamUrl, 500);
		event.applyUpdate(title, date, time, format, host, cover, httpsOrNull(streamUrl), location, clock.instant());
		requireRealisticSchedule(event);
		CityState place = CityState.of(city, state);
		if (place != null && "ONLINE".equalsIgnoreCase(format == null ? "" : format.trim())) {
			throw new ApiException(400, "EVENT_CITY_NOT_IN_PERSON",
				"Cidade e estado so valem para evento presencial ou hibrido.");
		}
		event.placeAt(place);
		// Ausente na requisicao = nao mexer: um cliente antigo (ou a edicao de outro campo) nao pode
		// apagar a escolha de quem criou.
		if (tamoJunto != null) {
			event.changeTamoJunto(tamoJunto);
		}
		// Serie continua precisa de horario fixo mesmo depois da edicao de data.
		if (event.recurrence() != EventRecurrence.NONE) {
			requireScheduledTime(event);
		}
		repository.save(event);
		// Quem ja confirmou presenca acompanha a edicao: o compromisso na agenda e o mesmo evento,
		// e deixar o horario antigo la seria pior do que nao ter agenda nenhuma.
		syncCalendarForAttendees(event);
		// A data que mudou sem aviso e a que faz quem ia aparecer no dia errado — o relato do
		// suporte. So avisa quando o quando do evento mudou; edicao de capa nao notifica ninguem.
		if (!previousDate.equals(event.date()) || !previousTime.equals(event.time())) {
			notifyAttendees(event, "Evento remarcado",
				"A data mudou para " + event.date() + (event.time() == null ? "." : " às " + event.time() + "."));
		}
		cacheInvalidator.afterCommit(CacheConfig.EVENTS);
		return event;
	}

	@Transactional
	public Event create(String title, String date, String time, String format, String host, String cover,
			String streamUrl, String location, String recurrence, boolean tamoJunto, String city, String state,
			String userId) {
		// Os mesmos tetos das colunas (`events.title varchar(255)`...): sem esta checagem o banco
		// recusava a gravacao com "Data too long" e a pessoa recebia 409 "Operacao conflita com o
		// estado atual dos dados" — que nao diz qual campo passou do limite.
		TextFieldLimit.check("EVENT_FIELD_TOO_LONG", "titulo", title, 255);
		TextFieldLimit.check("EVENT_FIELD_TOO_LONG", "local", location, 255);
		TextFieldLimit.check("EVENT_FIELD_TOO_LONG", "host", host, 255);
		TextFieldLimit.check("EVENT_FIELD_TOO_LONG", "formato", format, 32);
		TextFieldLimit.check("EVENT_FIELD_TOO_LONG", "transmissao", streamUrl, 500);
		String id = "event_" + UUID.randomUUID().toString().replace("-", "");
		Event event = Event.create(id, title, date, time, format, host, cover, httpsOrNull(streamUrl), location,
			userId, clock.instant());
		requireRealisticSchedule(event);
		CityState place = CityState.of(city, state);
		if (place != null && "ONLINE".equalsIgnoreCase(format == null ? "" : format.trim())) {
			throw new ApiException(400, "EVENT_CITY_NOT_IN_PERSON",
				"Cidade e estado so valem para evento presencial ou hibrido.");
		}
		event.placeAt(place);
		event.changeTamoJunto(tamoJunto);
		EventRecurrence parsed = parseRecurrence(recurrence);
		if (parsed != EventRecurrence.NONE) {
			requireScheduledTime(event);
			event.changeRecurrence(parsed, id);
		}
		repository.save(event);
		cacheInvalidator.afterCommit(CacheConfig.EVENTS);
		return event;
	}

	/**
	 * Liga, troca ou desliga a recorrencia. So quem criou o evento decide: o ritual e dele.
	 *
	 * A recorrencia vale para a serie inteira — desligar em qualquer ocorrencia para a serie, e o
	 * agendador nao cria a proxima.
	 */
	@Transactional
	public Event changeRecurrence(String eventId, String recurrence, String userId) {
		Event event = getById(eventId);
		if (!event.createdBy().equals(userId)) {
			throw new ApiException(403, "NOT_EVENT_OWNER", "Este evento nao e seu.");
		}
		EventRecurrence parsed = parseRecurrence(recurrence);
		if (parsed != EventRecurrence.NONE) {
			requireScheduledTime(event);
		}
		String seriesId = event.seriesId() != null ? event.seriesId() : (parsed == EventRecurrence.NONE ? null : event.id());
		event.changeRecurrence(parsed, seriesId);
		repository.save(event);
		if (seriesId != null) {
			repository.updateSeriesRecurrence(seriesId, parsed);
		}
		cacheInvalidator.afterCommit(CacheConfig.EVENTS);
		return event;
	}

	private static EventRecurrence parseRecurrence(String raw) {
		if (!StringUtils.hasText(raw)) {
			return EventRecurrence.NONE;
		}
		try {
			return EventRecurrence.valueOf(raw.trim().toUpperCase(Locale.ROOT));
		}
		catch (IllegalArgumentException invalid) {
			throw new ApiException(400, "INVALID_RECURRENCE",
				"Recorrencia invalida. Use NONE, WEEKLY, BIWEEKLY ou MONTHLY.");
		}
	}

	/** Um ritual repete num horario fixo: sem hora legivel nao da para marcar a proxima. */
	private static void requireScheduledTime(Event event) {
		if (!event.hasScheduledTime()) {
			throw new ApiException(400, "INVALID_EVENT_TIME",
				"Evento recorrente precisa de horario no formato HH:MM.");
		}
	}

	/**
	 * A data precisa ser legivel e cair numa janela que existe na vida real.
	 *
	 * Sem isto o banco aceitava "220122-12-12": o evento entrava como valido, ficava no topo da
	 * lista para sempre (a ordem e por data) e a faxina nunca o alcancava, porque ele "ainda nao
	 * aconteceu". A janela e generosa de proposito — dois anos para tras (registro do que passou) e
	 * cinco para frente (planejamento de verdade) —, e o que ela barra e o que nao e data.
	 */
	private void requireRealisticSchedule(Event event) {
		if (event.expiresAt().isEmpty()) {
			throw new ApiException(400, "INVALID_EVENT_DATE",
				"Data do evento invalida. Use AAAA-MM-DD ou DD/MM/AAAA.");
		}
		if (event.hasAbsurdSchedule(clock.instant())) {
			throw new ApiException(400, "INVALID_EVENT_DATE",
				"Data fora do periodo aceito: no maximo 5 anos para frente e 2 anos para tras.");
		}
	}

	/** Apaga o evento. So o dono ou um administrador — e a faxina de presencas vai junto. */
	@Transactional
	public void delete(String eventId, String userId, boolean admin) {
		Event event = repository.findById(eventId)
			.orElseThrow(() -> new ApiException(404, "EVENT_NOT_FOUND", "Evento nao encontrado."));
		if (!admin && !event.createdBy().equals(userId)) {
			throw new ApiException(403, "NOT_EVENT_OWNER", "Este evento nao e seu.");
		}
		// O cancelamento avisa antes de apagar as presencas: depois do deleteAttendees nao ha lista
		// de quem ia, e quem confirmou presenca e exatamente quem precisa saber que o compromisso
		// caiu (a agenda sincronizada sumiria sem explicacao).
		notifyAttendees(event, "Evento cancelado",
			"Quem criou o evento cancelou ele. A entrada saiu da sua agenda.");
		// Ocorrencia removida (pelo dono ou pela moderacao) encerra a serie: sem isto a ocorrencia
		// anterior voltaria a ser a mais recente e recriaria a data que acabou de sair.
		if (event.seriesId() != null) {
			repository.updateSeriesRecurrence(event.seriesId(), EventRecurrence.NONE);
		}
		// O evento deixou de existir: a entrada derivada dele sai da agenda de quem ia. Diferente do
		// cancelamento de um compromisso, nao ha o que "publicar" — o evento nao foi desmarcado, sumiu.
		removeCalendarForAttendees(eventId);
		repository.deleteAttendees(eventId);
		repository.deleteById(eventId);
		cacheInvalidator.afterCommit(CacheConfig.EVENTS);
	}

	/** Avisa quem confirmou presenca sobre remarcacao ou cancelamento (a lista some no delete). */
	private void notifyAttendees(Event event, String title, String body) {
		for (String attendeeId : repository.findAttendeeIds(event.id())) {
			if (attendeeId.equals(event.createdBy())) {
				continue;
			}
			notifications.create(attendeeId, "EVENT", event.createdBy(), title, body,
				"/eventos?evento=" + event.id(), "Ver evento");
		}
	}

	/**
	 * Link de transmissao so entra por https.
	 *
	 * O campo e texto livre e volta no evento como link: sem esta checagem, um `javascript:` gravado
	 * aqui sairia como link clicavel para quem abre a lista.
	 */
	private String httpsOrNull(String url) {
		if (!StringUtils.hasText(url)) {
			return null;
		}
		String trimmed = url.trim();
		if (!trimmed.toLowerCase(Locale.ROOT).startsWith("https://")) {
			throw new ApiException(400, "INVALID_STREAM_URL", "O link da transmissao precisa comecar com https://.");
		}
		return trimmed;
	}

	@Transactional
	public void attend(String eventId, String userId) {
		Event event = repository.findById(eventId)
			.orElseThrow(() -> new ApiException(404, "EVENT_NOT_FOUND", "Evento nao encontrado."));
		if (hasEnded(event)) {
			throw new ApiException(400, "EVENT_FINISHED", "Este evento ja aconteceu.");
		}
		if (repository.isAttending(eventId, userId)) {
			throw new ApiException(409, "ALREADY_ATTENDING", "Voce ja confirmou presenca.");
		}
		repository.saveAttendee(EventAttendee.attend(eventId, userId, clock.instant()));
		// Confirmar presenca e o que poe o evento na agenda de quem vai; o organizador nao ganha a
		// entrada so por ter criado o evento.
		syncCalendar(event, userId);
		// O total de presencas aparece em cada card da lista.
		cacheInvalidator.afterCommit(CacheConfig.EVENTS);
		// userId ja vem do MDC (CurrentUserResolver); nao repetir em addKeyValue — structured log rejeita.
		LOG.atInfo()
			.addKeyValue("eventId", eventId)
			.addKeyValue("action", "ATTENDING")
			.log("event_attendance eventId={} userId={} action=ATTENDING", eventId, userId);
	}

	@Transactional
	public void cancelAttendance(String eventId, String userId) {
		if (!repository.isAttending(eventId, userId)) {
			throw new ApiException(404, "NOT_ATTENDING", "Voce nao esta inscrito neste evento.");
		}
		repository.removeAttendee(eventId, userId);
		// Sair do evento remove o compromisso: a pessoa nao desmarcou um compromisso dela, so deixou
		// de ir a um evento que continua existindo. Confirmar de novo recria a entrada.
		calendar.delete(userId, CALENDAR_SOURCE, eventId);
		cacheInvalidator.afterCommit(CacheConfig.EVENTS);
		LOG.atInfo()
			.addKeyValue("eventId", eventId)
			.addKeyValue("action", "NOT_ATTENDING")
			.log("event_attendance eventId={} userId={} action=NOT_ATTENDING", eventId, userId);
	}

	/**
	 * Lista eventos. Por padrao so os que ainda vao acontecer (ou estao acontecendo): evento vencido
	 * sai da vitrine. `includePast` existe para historico/administracao.
	 *
	 * O cursor sai da pagina que veio do banco: filtrar depois de paginar sem isso faria a lista
	 * achar que acabou.
	 *
	 * A vitrine e a mesma para todo mundo: entra no cache e sai dele quando um evento e criado,
	 * editado, apagado ou quando alguem confirma presenca.
	 */
	@Cacheable(cacheNames = CacheConfig.EVENTS,
		key = "#format + '|' + #city + '|' + #state + '|' + #before + '|' + #limit + '|' + #includePast + '|' + #recurringOnly",
		sync = true)
	public EventPage list(String format, String city, String state, java.time.Instant before, int limit,
			boolean includePast, boolean recurringOnly) {
		// Teto da listagem: o limit ia direto ao PageRequest e ?limit=100000 carregava o catalogo.
		limit = Math.clamp(limit, 1, 100);
		// Filtro por lugar (so encontros presenciais/hibridos): `state` sozinho filtra a UF; `city`
		// exige `state`. A cidade compara sem acento e sem caixa.
		String uf = null;
		String cityKey = null;
		if (StringUtils.hasText(city)) {
			CityState place = CityState.of(city, state);
			uf = place.state();
			cityKey = place.cityKey();
		} else if (StringUtils.hasText(state)) {
			uf = CityState.requireState(state);
		}
		List<Event> fetched = repository.findAll(format, uf, cityKey, before, recurringOnly, limit);
		List<Event> visible = includePast ? fetched : fetched.stream().filter(event -> !hasEnded(event)).toList();
		// Evento de conta banida sai da vitrine (o conteúdo dela já está sendo limpo). Em lote: uma
		// consulta por página, não uma por evento.
		Set<String> bannedCreators = visible.isEmpty() ? Set.of()
			: sanctionGate.bannedAmong(visible.stream().map(Event::createdBy)
				.filter(java.util.Objects::nonNull).collect(Collectors.toSet()));
		visible = visible.stream()
			.filter(event -> !bannedCreators.contains(event.createdBy()))
			.filter(event -> !suspiciousText.matches(event.title(), event.host()))
			.toList();
		return new EventPage(visible, fetched);
	}

	/** O evento ja terminou (usado na listagem e no selo "encerrado"). */
	public boolean hasEnded(Event event) {
		return event.isExpired(clock.instant(), java.time.Duration.ZERO);
	}

	/** Pode apagar as presencas: terminou e ja passou a folga. */
	public boolean isReadyForSanitization(Event event) {
		return event.isExpired(clock.instant(), SANITIZE_GRACE);
	}

	/**
	 * Sanitiza os eventos vencidos: guarda o total de presencas, apaga o vinculo com cada pessoa e
	 * marca o evento. Idempotente — rodar de novo nao muda nada.
	 *
	 * Apos a retencao, o evento sanitizado e apagado por inteiro (o historico ja foi agregado).
	 *
	 * @return quantos eventos foram sanitizados e quantos foram expurgados
	 */
	@Transactional
	public SanitizationResult sanitizeExpired() {
		java.time.Instant now = clock.instant();
		int sanitized = 0;
		for (Event event : repository.findNotSanitized()) {
			if (!isReadyForSanitization(event)) {
				continue;
			}
			int attendees = repository.countAttendees(event.id());
			// A contribuição de quem foi não pode evaporar junto com a PII: antes de apagar o
			// vínculo com cada pessoa, a CONTAGEM por usuário é preservada (sem dado pessoal).
			for (String userId : repository.findAttendeeIds(event.id())) {
				repository.addAttendanceToTotal(userId);
			}
			// A presenca some junto com a PII; o compromisso derivado dela nao pode ficar orfao na
			// agenda de quem foi.
			removeCalendarForAttendees(event.id());
			repository.deleteAttendees(event.id());
			event.markSanitized(attendees, now);
			repository.save(event);
			sanitized++;
		}

		int purged = 0;
		for (Event event : repository.findSanitizedBefore(now.minus(RETENTION))) {
			repository.deleteAttendees(event.id());
			repository.deleteById(event.id());
			purged++;
		}
		return new SanitizationResult(sanitized, purged);
	}

	public record SanitizationResult(int sanitized, int purged) {
	}

	/** Itens visiveis + a pagina como veio do banco (o cursor sai dela, nao do filtro). */
	public record EventPage(List<Event> items, List<Event> fetched) {
	}

	public Event getById(String id) {
		return repository.findById(id)
			.orElseThrow(() -> new ApiException(404, "EVENT_NOT_FOUND", "Evento nao encontrado."));
	}

	public int countAttendees(String eventId) {
		return repository.countAttendees(eventId);
	}

	/** Presencas da pagina inteira, numa consulta. */
	public java.util.Map<String, Integer> countAttendeesByEventIds(java.util.Collection<String> eventIds) {
		return repository.countAttendeesByEventIds(eventIds);
	}

	/** Events among {@code eventIds} where the user confirmed attendance (one query). */
	public java.util.Set<String> attendingEventIds(String userId, java.util.List<String> eventIds) {
		return repository.findAttendingEventIds(userId, eventIds);
	}

	/**
	 * Poe o evento na agenda de quem confirmou presenca, pela porta de origem (D12): a entrada e
	 * derivada do evento, e o dono e quem vai — nao quem criou.
	 *
	 * <p>Evento sem data legivel nao entra: a agenda trabalha com instantes, e inventar um horario
	 * seria pior do que a pessoa nao ver o compromisso. O evento continua na vitrine normalmente.
	 */
	private void syncCalendar(Event event, String userId) {
		java.time.Instant start = event.startsAt().orElse(null);
		java.time.Instant end = event.expiresAt().orElse(null);
		if (start == null || end == null) {
			return;
		}
		// O evento guarda só o começo. Sem hora de fim, o compromisso ocupa uma hora — duração zero
		// não existe na agenda (a constraint exige fim depois do início) e "o dia inteiro" mentiria
		// sobre um encontro que tem hora marcada.
		if (!end.isAfter(start)) {
			end = start.plus(DEFAULT_EVENT_DURATION);
		}
		calendar.upsert(new CalendarSourceService.UpsertInput(userId, CALENDAR_SOURCE, event.id(),
			CalendarScope.SOCIAL, CalendarKind.EVENT, event.title(), event.location(), start, end,
			Event.NETWORK_ZONE.getId()));
	}

	/** Edicao do evento chega a agenda de todo mundo que ja confirmou presenca. */
	private void syncCalendarForAttendees(Event event) {
		for (String userId : repository.findAttendeeIds(event.id())) {
			syncCalendar(event, userId);
		}
	}

	/** Remove a entrada derivada do evento da agenda de cada pessoa que estava indo. */
	private void removeCalendarForAttendees(String eventId) {
		for (String userId : repository.findAttendeeIds(eventId)) {
			calendar.delete(userId, CALENDAR_SOURCE, eventId);
		}
	}

}
