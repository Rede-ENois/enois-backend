package com.socialcoisa.rede.mentoring.adapters.in.web;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.idempotency.application.CommandResponse;
import com.socialcoisa.rede.idempotency.application.IdempotencyApplicationService;
import com.socialcoisa.rede.mentoring.application.MentorService;
import com.socialcoisa.rede.mentoring.application.MentoringRoomAuthorization;
import com.socialcoisa.rede.mentoring.domain.Mentor;
import com.socialcoisa.rede.mentoring.domain.MentorAvailability;
import com.socialcoisa.rede.mentoring.domain.MentorSession;
import com.socialcoisa.rede.mentoring.domain.MentorSessionRating;
import com.socialcoisa.rede.mentoring.domain.MentorSlot;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.profile.domain.UserProfile;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;
import com.socialcoisa.rede.shared.web.CursorCodec;
import com.socialcoisa.rede.shared.web.PageResponse;
import com.socialcoisa.rede.shared.web.StatusResponse;

@RestController
@RequestMapping("/mentors")
class MentoringContractController {

	private final IdempotencyApplicationService idempotency;
	private final CurrentUserResolver currentUserResolver;
	private final MentorService mentorService;
	private final CursorCodec cursorCodec;
	private final UserProfileRepository profiles;
	private final MentoringRoomAuthorization roomAccess;

	MentoringContractController(IdempotencyApplicationService idempotency, CurrentUserResolver currentUserResolver,
			MentorService mentorService, CursorCodec cursorCodec, UserProfileRepository profiles,
			MentoringRoomAuthorization roomAccess) {
		this.idempotency = idempotency;
		this.currentUserResolver = currentUserResolver;
		this.mentorService = mentorService;
		this.cursorCodec = cursorCodec;
		this.profiles = profiles;
		this.roomAccess = roomAccess;
	}

	@GetMapping
	PageResponse<MentorView> mentors(@RequestParam(required = false) String expertise,
			@RequestParam(required = false) String query,
			@RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
		Instant before = cursorCodec.decode(cursor).orElse(null);
		List<Mentor> mentors = mentorService.list(expertise, query, before, limit);
		// Um round-trip de perfis para a pagina inteira, nunca um por card.
		Map<String, UserProfile> owners = profiles.findAllByIds(mentors.stream().map(Mentor::userId).distinct().toList())
			.stream()
			.collect(java.util.stream.Collectors.toMap(UserProfile::id, p -> p, (a, b) -> a));
		var items = mentors.stream()
			.map(m -> mentorView(m, owners.get(m.userId())))
			.toList();
		String nextCursor = mentors.size() == limit
			? cursorCodec.encode(mentors.get(mentors.size() - 1).createdAt()) : null;
		return new PageResponse<>(items, nextCursor);
	}

	@GetMapping("/{mentorId}")
	MentorView mentor(@PathVariable String mentorId) {
		return mentorView(mentorService.getById(mentorId));
	}

	@GetMapping("/{mentorId}/slots")
	PageResponse<MentorSlotView> slots(@PathVariable String mentorId) {
		List<MentorSlot> slots = mentorService.getSlots(mentorId);
		var items = slots.stream()
			.map(s -> new MentorSlotView(s.id(),
				s.startsAt() != null ? s.startsAt().toString() : null,
				s.endsAt() != null ? s.endsAt().toString() : null,
				s.available()))
			.toList();
		return new PageResponse<>(items, null);
	}

	@PostMapping
	ResponseEntity<String> create(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@RequestBody CreateMentorRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(request);
		return idempotency.execute(user.id(), "POST", "/api/mentors", idempotencyKey, hash,
			() -> {
				Mentor m = mentorService.create(user.id().value(), request.expertise(), request.price(),
					request.banner(), request.meetingUrl(), request.sparksPrice(), roomMode(request), request.roomSlug());
				return new CommandResponse(201, mentorView(m));
			});
	}

	@PatchMapping("/{mentorId}")
	ResponseEntity<String> update(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String mentorId, @RequestBody CreateMentorRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(Map.of("mentorId", mentorId, "request", request));
		return idempotency.execute(user.id(), "PATCH", "/api/mentors/{mentorId}", idempotencyKey, hash,
			() -> {
				Mentor m = mentorService.update(mentorId, request.expertise(), request.price(), request.banner(),
					request.meetingUrl(), request.sparksPrice(), roomMode(request), request.roomSlug(),
					user.id().value());
				return new CommandResponse(200, mentorView(m));
			});
	}

	@DeleteMapping("/{mentorId}")
	ResponseEntity<String> delete(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String mentorId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(Map.of("mentorId", mentorId));
		return idempotency.execute(user.id(), "DELETE", "/api/mentors/{mentorId}", idempotencyKey, hash,
			() -> {
				mentorService.delete(mentorId, user.id().value());
				return new CommandResponse(200, new StatusResponse(mentorId, "DELETED"));
			});
	}

	@PostMapping("/{mentorId}/slots")
	ResponseEntity<String> createSlot(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String mentorId, @RequestBody CreateSlotRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(Map.of("mentorId", mentorId, "request", request));
		return idempotency.execute(user.id(), "POST", "/api/mentors/{mentorId}/slots", idempotencyKey, hash,
			() -> {
				MentorSlot slot = mentorService.createSlot(mentorId, user.id().value(),
					request.startsAt(), request.endsAt());
				return new CommandResponse(201, new MentorSlotView(slot.id(),
					slot.startsAt() != null ? slot.startsAt().toString() : null,
					slot.endsAt() != null ? slot.endsAt().toString() : null,
					slot.available()));
			});
	}

	@PostMapping("/{mentorId}/sessions")
	ResponseEntity<String> session(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String mentorId, @RequestBody MentorSessionRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(Map.of("mentorId", mentorId, "request", request));
		return idempotency.execute(user.id(), "POST", "/api/mentors/{mentorId}/sessions", idempotencyKey, hash,
			() -> {
				MentorSession session = mentorService.scheduleSession(mentorId, user.id().value(),
					request.slotId(), request.message());
				return new CommandResponse(201, new StatusResponse(session.id(), "SCHEDULED"));
			});
	}

	/**
	 * Vitrine publica do mentor. O link da sala NAO entra aqui: ele e privado e so o dono o recebe
	 * por {@code GET /mentors/{id}/room}. Quem agenda recebe a sala da propria sessao.
	 * Nome, username, avatar e headline ja valem junto: o card nao precisa bater em
	 * {@code /users/by-id}, que e private e devolvia 401 para visitante.
	 */
	record MentorView(String id, String userId, List<String> expertise, double rating, int sessions, String price,
			String banner, Long sparksPrice, String roomMode, String nextSlot, String name, String username,
			String avatar, String headline) {
	}

	/** Inscrições recebidas (agenda do mentor): quem marcou, quando e o recado. Só o dono. */
	@GetMapping("/{mentorId}/sessions")
	List<MenteeSessionView> sessions(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String mentorId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		List<MentorSession> sessions = mentorService.sessionsOf(mentorId, user.id().value());
		Map<String, UserProfile> mentees = new HashMap<>();
		profiles.findAllByIds(sessions.stream().map(MentorSession::menteeId).distinct().toList())
			.forEach(profile -> mentees.put(profile.id(), profile));
		List<MenteeSessionView> views = new ArrayList<>();
		Map<String, MentorSlot> slots = new HashMap<>();
		mentorService.getSlots(mentorId).forEach(slot -> slots.put(slot.id(), slot));
		Mentor mentor = mentorService.getById(mentorId);
		for (MentorSession session : sessions) {
			MentorSlot slot = session.slotId() == null ? null : slots.get(session.slotId());
			UserProfile mentee = mentees.get(session.menteeId());
			views.add(new MenteeSessionView(session.id(), session.menteeId(),
				mentee != null ? mentee.username() : null, mentee != null ? mentee.name() : null,
				mentee != null ? mentee.avatar() : null, session.slotId(),
				slot != null && slot.startsAt() != null ? slot.startsAt().toString() : null,
				slot != null && slot.endsAt() != null ? slot.endsAt().toString() : null,
				session.message(), session.status().name(), session.priceSparks(),
				// O mentor desta agenda já está carregado: sem a sobrecarga, cada linha consultava
				// o mesmo mentor de novo só para montar a sala.
				mentorService.roomUrlFor(session, mentor), session.roomMode().name(),
				session.createdAt().toString()));
		}
		views.sort((first, second) -> {
			if (first.startsAt() == null && second.startsAt() == null) return 0;
			if (first.startsAt() == null) return 1;
			if (second.startsAt() == null) return -1;
			return second.startsAt().compareTo(first.startsAt());
		});
		return views;
	}

	@GetMapping("/{mentorId}/availability")
	List<AvailabilityView> availability(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String mentorId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return toAvailabilityViews(mentorService.availabilitiesOf(mentorId, user.id().value()));
	}

	@PutMapping("/{mentorId}/availability")
	ResponseEntity<String> saveAvailability(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String mentorId, @RequestBody AvailabilityRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(Map.of("mentorId", mentorId, "request", request));
		return idempotency.execute(user.id(), "PUT", "/api/mentors/{mentorId}/availability", idempotencyKey, hash,
			() -> {
				List<MentorService.AvailabilityRule> rules = request == null || request.items() == null
					? List.of()
					: request.items().stream()
						.map(item -> new MentorService.AvailabilityRule(item.dayOfWeek(),
							item.times() == null ? List.of() : item.times()))
						.toList();
				List<MentorAvailability> saved = mentorService.saveAvailability(mentorId, user.id().value(), rules);
				return new CommandResponse(200, toAvailabilityViews(saved));
			});
	}

	private List<AvailabilityView> toAvailabilityViews(List<MentorAvailability> rules) {
		Map<Integer, List<String>> byDay = new java.util.TreeMap<>();
		for (MentorAvailability rule : rules) {
			byDay.computeIfAbsent(rule.dayOfWeek(), key -> new ArrayList<>()).add(rule.timeOfDay());
		}
		return byDay.entrySet().stream()
			.map(entry -> new AvailabilityView(entry.getKey(), List.copyOf(entry.getValue())))
			.toList();
	}

	record AvailabilityRequest(List<AvailabilityItem> items) {
	}

	record AvailabilityItem(int dayOfWeek, List<String> times) {
	}

	record AvailabilityView(int dayOfWeek, List<String> times) {
	}

	record MenteeSessionView(String id, String menteeId, String menteeUsername, String menteeName, String menteeAvatar,
			String slotId, String startsAt, String endsAt, String message, String status, Long priceSparks,
			String roomUrl, String roomMode, String createdAt) {
	}

	@org.springframework.web.bind.annotation.DeleteMapping("/{mentorId}/slots/{slotId}")
	ResponseEntity<Void> deleteSlot(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String mentorId, @PathVariable String slotId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		mentorService.deleteSlot(mentorId, slotId, user.id().value());
		return ResponseEntity.noContent().build();
	}

	/** Minhas sessões como mentorado: o que eu agendei, por quanto e em que pé está. */
	@GetMapping("/sessions/mine")
	List<MySessionView> mySessions(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		List<MentorSession> sessions = mentorService.sessionsByMentee(user.id().value());
		// Uma consulta por LOTE, não por sessão: antes cada linha buscava o mentor, o horário e o
		// mentor outra vez (dentro do endereço da sala) — três SELECTs por sessão na tela.
		Map<String, Mentor> mentors = mentorService
			.mentorsByIds(sessions.stream().map(MentorSession::mentorId).distinct().toList());
		Map<String, UserProfile> owners = new HashMap<>();
		profiles.findAllByIds(mentors.values().stream().map(Mentor::userId).distinct().toList())
			.forEach(profile -> owners.put(profile.id(), profile));
		Map<String, MentorSlot> slots = mentorService.slotsByIds(sessions.stream()
			.map(MentorSession::slotId).filter(Objects::nonNull).distinct().toList());
		Map<String, MentorSessionRating> ratings = mentorService.ratingsBySessionIds(
			sessions.stream().map(MentorSession::id).toList());
		List<MySessionView> views = new ArrayList<>();
		for (MentorSession session : sessions) {
			Mentor mentor = mentors.get(session.mentorId());
			UserProfile owner = mentor == null ? null : owners.get(mentor.userId());
			MentorSlot slot = session.slotId() == null ? null : slots.get(session.slotId());
			MentorSessionRating rating = ratings.get(session.id());
			views.add(new MySessionView(session.id(), session.mentorId(),
				owner != null ? owner.username() : null, owner != null ? owner.name() : null,
				owner != null ? owner.avatar() : null,
				slot != null && slot.startsAt() != null ? slot.startsAt().toString() : null,
				slot != null && slot.endsAt() != null ? slot.endsAt().toString() : null,
				session.message(), session.status().name(), session.priceSparks(),
				mentorService.roomUrlFor(session, mentor), session.roomMode().name(),
				session.createdAt().toString(),
				rating == null ? null : rating.score(),
				rating == null ? null : rating.createdAt().toString(),
				rating == null ? null : rating.comment()));
		}
		return views;
	}

	/**
	 * Avaliação da sessão: só quem agendou, só depois de concluída, uma vez. A nota vai para a
	 * média do mentor; o comentário é opcional.
	 */
	@PostMapping("/sessions/{sessionId}/rating")
	ResponseEntity<String> rateSession(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String sessionId, @RequestBody RatingRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(Map.of("sessionId", sessionId, "request", request));
		return idempotency.execute(user.id(), "POST", "/api/mentors/sessions/{sessionId}/rating", idempotencyKey,
			hash, () -> {
				MentorSessionRating rating = mentorService.rateSession(sessionId, user.id().value(),
					request == null ? 0 : request.score(), request == null ? null : request.comment());
				return new CommandResponse(201, new RatingView(rating.sessionId(), rating.score(),
					rating.comment(), rating.createdAt().toString()));
			});
	}

	/** O mentor confirma a sessão: o valor retido vai para ele, menos a taxa da plataforma. */
	@PostMapping("/{mentorId}/sessions/{sessionId}/complete")
	ResponseEntity<String> completeSession(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String mentorId, @PathVariable String sessionId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(Map.of("mentorId", mentorId, "sessionId", sessionId));
		return idempotency.execute(user.id(), "POST", "/api/mentors/{mentorId}/sessions/{sessionId}/complete",
			idempotencyKey, hash, () -> {
				mentorService.completeSession(mentorId, sessionId, user.id().value());
				return new CommandResponse(200, new StatusResponse(sessionId, "COMPLETED"));
			});
	}

	/** Cancelamento: o valor retido volta integral para quem pagou. */
	@PostMapping("/{mentorId}/sessions/{sessionId}/cancel")
	ResponseEntity<String> cancelSession(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String mentorId, @PathVariable String sessionId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(Map.of("mentorId", mentorId, "sessionId", sessionId));
		return idempotency.execute(user.id(), "POST", "/api/mentors/{mentorId}/sessions/{sessionId}/cancel",
			idempotencyKey, hash, () -> {
				mentorService.cancelSession(mentorId, sessionId, user.id().value());
				return new CommandResponse(200, new StatusResponse(sessionId, "CANCELLED"));
			});
	}

	record MentorSlotView(String id, String startsAt, String endsAt, boolean available) {
	}

	/** Entrada na sala: {@code jwt} nulo quando a sala é externa (o link já é a entrada). */
	record SessionJoinView(String sessionId, String roomUrl, String jwt, long tokenTtlSeconds) {
	}

	record MySessionView(String id, String mentorId, String mentorUsername, String mentorName, String mentorAvatar,
			String startsAt, String endsAt, String message, String status, Long priceSparks, String roomUrl,
			String roomMode, String createdAt, Integer rating, String ratedAt, String ratingComment) {
	}

	record RatingRequest(Integer score, String comment) {
	}

	record RatingView(String sessionId, int score, String comment, String createdAt) {
	}

	record MentorSessionRequest(String slotId, String message) {
	}

	record CreateMentorRequest(List<String> expertise, String price, String banner, String meetingUrl,
			Long sparksPrice, String roomMode, String roomSlug) {
	}

	/** Sala fixa do mentor: só o dono vê — o link permanente não vai para a vitrine pública. */
	record MentorRoomView(String roomMode, String roomUrl, String meetingUrl, String roomSlug) {
	}

	@GetMapping("/{mentorId}/room")
	MentorRoomView room(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String mentorId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		Mentor mentor = mentorService.ownMentor(mentorId, user.id().value());
		return new MentorRoomView(mentor.roomMode().name(), mentorService.mentorRoomUrl(mentor), mentor.meetingUrl(),
			mentorService.mentorRoomSlug(mentor));
	}

	/**
	 * Entrada na sala da sessão: só quem participa. Sala do Epapo vem com token curto, emitido
	 * depois de o servidor de reunião confirmar a autorização; sala própria do mentor vem só com o
	 * link, porque o link externo já é a entrada.
	 */
	@PostMapping("/{mentorId}/sessions/{sessionId}/join")
	SessionJoinView join(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String mentorId, @PathVariable String sessionId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		MentoringRoomAuthorization.MentoringAccess access = roomAccess.join(sessionId, user.id().value());
		return new SessionJoinView(access.sessionId(), access.roomUrl(), access.jwt(), access.tokenTtlSeconds());
	}

	/**
	 * O modo vem como texto da tela. Ausente (tela antiga ou integração que não manda o campo) fica
	 * {@code null}: o serviço deduz pelo link informado, para não trocar a sala de quem já tinha uma
	 * configurada. Valor desconhecido cai no padrão (sala do Epapo por sessão).
	 */
	private static com.socialcoisa.rede.mentoring.domain.RoomMode roomMode(CreateMentorRequest request) {
		if (request == null || request.roomMode() == null || request.roomMode().isBlank()) {
			return null;
		}
		return com.socialcoisa.rede.mentoring.domain.RoomMode.fromStored(request.roomMode());
	}

	private MentorView mentorView(Mentor m) {
		return mentorView(m, profiles.findById(m.userId()).orElse(null));
	}

	private MentorView mentorView(Mentor m, UserProfile owner) {
		return new MentorView(m.id(), m.userId(), m.expertise(), mentorService.publicRatingOf(m), m.sessionsCount(),
			m.price(),
			m.banner(), m.sparksPrice(), m.roomMode().name(), mentorService.nextAvailableSlot(m.id()),
			owner == null ? null : owner.name(), owner == null ? null : owner.username(),
			owner == null ? null : owner.avatar(), owner == null ? null : owner.headline());
	}

	record CreateSlotRequest(Instant startsAt, Instant endsAt) {
	}

}
