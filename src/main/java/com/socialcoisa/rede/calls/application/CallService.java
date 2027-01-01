package com.socialcoisa.rede.calls.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.calls.application.port.out.CallRepository;
import com.socialcoisa.rede.calls.application.port.out.MentoringCallLookup;
import com.socialcoisa.rede.calls.domain.CallKind;
import com.socialcoisa.rede.calls.domain.CallModality;
import com.socialcoisa.rede.calls.domain.CallParticipant;
import com.socialcoisa.rede.calls.domain.CallParticipantState;
import com.socialcoisa.rede.calls.domain.CallSession;
import com.socialcoisa.rede.calls.domain.CallState;
import com.socialcoisa.rede.groups.domain.GroupTopic;
import com.socialcoisa.rede.groups.domain.GroupTopicStatus;
import com.socialcoisa.rede.messaging.application.ConversationReachPolicy;
import com.socialcoisa.rede.notifications.application.NotificationService;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.shared.age.AgeGate;
import com.socialcoisa.rede.shared.sanctions.SanctionGate;
import com.socialcoisa.rede.shared.security.UserRateLimiter;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Chamadas de áudio e vídeo, 1:1 e "Tamo junto" (grupo).
 *
 * <p>O servidor é quem decide: quem pode começar, quem pode entrar, em que estado a chamada está
 * e por quanto tempo. O cliente só pede e recebe o resultado; nenhuma regra é inferida na tela.
 * Transições concorrentes são condicionais no banco, então dois cliques simultâneos não deixam a
 * chamada em dois estados nem contam a mesma pessoa duas vezes.
 *
 * <p>Regras de produto embutidas aqui:
 * <ul>
 * <li>1:1 toca ({@link CallState#RINGING}) com prazo curto e vira "não atendida" sozinha.</li>
 * <li>Grupo "Tamo junto" NÃO toca ninguém: nasce "ao vivo" com quem abriu já dentro e some um
 * minuto depois de a última pessoa sair (a tolerância é o que deixa recarregar a página).</li>
 * <li>Cada tópico do grupo tem a própria sala de vídeo "Tamo junto"; a sala geral é outra.</li>
 * <li>Sair do grupo não encerra a chamada para os outros; no 1:1 sair encerra.</li>
 * <li>A presença na sala tem sinal de vida: quem está dentro pinga, e quem para de pingar deixa de
 * contar — fechar a aba sem desligar não sustenta a sala para sempre.</li>
 * <li>A mídia é P2P entre os navegadores; o servidor só decide estado, presença e sinalização.
 * O host lógico é o primeiro participante presente (ordem de entrada, depois id) e a saída dele
 * passa o posto ao próximo sem renegociar mídia.</li>
 * </ul>
 */
@Service
public class CallService {

	/**
	 * Janela do sinal de vida: o front pinga a cada minuto, e duas batidas perdidas seguidas ainda
	 * contam como gente presente. Passou da janela sem ping nenhum, a presença é fantasma.
	 */
	private static final Duration PRESENCE_FRESH_WINDOW = Duration.ofMinutes(2);

	private final CallRepository calls;
	private final CallAudience audience;
	private final TopicLookup topics;
	private final EventLookup eventLookup;
	private final com.socialcoisa.rede.calls.application.port.out.TableCallLookup tables;
	private final MentoringCallLookup mentoring;
	private final ConversationReachPolicy reach;
	private final CallMediaSettings media;
	private final NotificationService notifications;
	private final UserProfileRepository profiles;
	private final UserRateLimiter rateLimiter;
	private final AgeGate ageGate;
	private final SanctionGate sanctionGate;
	private final ApplicationEventPublisher events;
	private final Clock clock;

	public CallService(CallRepository calls, CallAudience audience, TopicLookup topics, EventLookup eventLookup,
			com.socialcoisa.rede.calls.application.port.out.TableCallLookup tables, MentoringCallLookup mentoring,
			ConversationReachPolicy reach, CallMediaSettings media, NotificationService notifications,
			UserProfileRepository profiles, UserRateLimiter rateLimiter, AgeGate ageGate, SanctionGate sanctionGate,
			ApplicationEventPublisher events, Clock clock) {
		this.calls = calls;
		this.audience = audience;
		this.topics = topics;
		this.eventLookup = eventLookup;
		this.tables = tables;
		this.mentoring = mentoring;
		this.reach = reach;
		this.media = media;
		this.notifications = notifications;
		this.profiles = profiles;
		this.rateLimiter = rateLimiter;
		this.ageGate = ageGate;
		this.sanctionGate = sanctionGate;
		this.events = events;
		this.clock = clock;
	}

	// ------------------------------------------------------------------ começar

	@Transactional
	public CallView startDirect(String conversationId, String actorId, CallKind kind) {
		ageGate.requireCanWrite(actorId);
		sanctionGate.requireNotRestricted(actorId);
		if (!audience.isParticipant(conversationId, actorId)) {
			throw new ApiException(403, "NOT_PARTICIPANT", "Voce nao participa desta conversa.");
		}
		List<String> participants = audience.participantsOf(conversationId);
		if (participants.size() != 2) {
			throw new ApiException(409, "NOT_A_DIRECT_CONVERSATION",
				"Esta conversa tem mais de duas pessoas: use a chamada do grupo.");
		}
		requireDirectReach(conversationId, actorId);
		rateLimiter.require(actorId, UserRateLimiter.START_CALL);
		Instant now = clock.instant();
		// A chamada existente do vínculo é devolvida em vez de criar outra: repetir o pedido (dois
		// cliques, retry de rede) leva para a mesma chamada.
		Optional<CallSession> open = calls.findOpenByConversation(conversationId);
		if (open.isPresent()) {
			return existing(open.get(), actorId);
		}
		List<String> audienceIds = participants.stream().filter(id -> !id.equals(actorId)).toList();
		CallSession call = CallSession.start(newId("call"), kind, CallModality.DIRECT, conversationId, null,
			actorId, newRoomId(), displayName(actorId), now);
		calls.create(call, participants, now);
		notifyIncoming(call, actorId, audienceIds);
		publish(call, participants);
		return view(call, actorId, null);
	}

	/** Sala geral do grupo. */
	@Transactional
	public CallView startGroup(String groupId, String actorId, CallKind kind) {
		return startGroup(groupId, null, actorId, kind);
	}

	/**
	 * Abre (ou devolve) o "Tamo junto" do grupo — da sala geral quando {@code topicId} é nulo, do
	 * tópico quando vem o id. Cada sala é independente: abrir a de um tópico não mexe na geral nem
	 * nas dos outros tópicos.
	 *
	 * <p>Quem abre já entra: a sala nasce com essa pessoa dentro. O token de entrada continua saindo
	 * só pelo {@link #join}, que reconfere o vínculo — aqui a entrada é a mesma regra, aplicada no
	 * servidor, e não uma marcação de "convidado".
	 */
	@Transactional
	public CallView startGroup(String groupId, String topicId, String actorId, CallKind kind) {
		ageGate.requireCanWrite(actorId);
		sanctionGate.requireNotRestricted(actorId);
		if (audience.roleIn(groupId, actorId) == null) {
			throw new ApiException(403, "NOT_GROUP_MEMBER", "Voce nao e membro deste grupo.");
		}
		if (topicId != null) {
			requireOpenTopic(groupId, topicId);
		}
		rateLimiter.require(actorId, UserRateLimiter.START_CALL);
		Instant now = clock.instant();
		List<String> members = audience.groupMembers(groupId);
		Optional<CallSession> open = topicId != null ? calls.findOpenByTopic(groupId, topicId)
			: calls.findOpenByGroup(groupId);
		if (open.isPresent()) {
			// Quem abre a sala que já existe entra nela; só olhar o estado não põe ninguém dentro.
			enter(open.get(), actorId);
			return view(open.get(), actorId, null);
		}
		CallSession call = CallSession.start(newId("call"), kind, CallModality.GROUP, null, groupId, topicId,
			actorId, newRoomId(), displayName(actorId), now);
		calls.create(call, members, now);
		enter(call, actorId);
		// Nada de toque em grupo: só o aviso "o grupo está ao vivo", uma vez por chamada.
		notifyGroupLive(call, actorId, members);
		publish(call, members);
		return view(call, actorId, null);
	}

	/**
	 * Abre (ou devolve) o "Tamo junto" do encontro. Mesma regra do grupo — nasce "ao vivo" com quem
	 * abriu já dentro, sem toque — mas a sala é do evento, e não de um grupo: quem tem sessão e chega
	 * com o id do evento pode entrar. É o desejo da pessoa que criou o encontro e de quem vai aparecer:
	 * abrir a sala é chamar quem estava pensando em ir.
	 *
	 * <p>O aviso "está ao vivo" vai para quem criou o evento e para quem confirmou presença — a
	 * entrada continua livre.
	 */
	@Transactional
	public CallView startEvent(String eventId, String actorId, CallKind kind) {
		ageGate.requireCanWrite(actorId);
		sanctionGate.requireNotRestricted(actorId);
		// A sala e escolha do evento: sem a caixinha ligada, nao ha "Tamo junto" para abrir.
		eventLookup.requireTamoJunto(eventId);
		rateLimiter.require(actorId, UserRateLimiter.START_CALL);
		Instant now = clock.instant();
		List<String> interested = eventLookup.interestedIn(eventId);
		Optional<CallSession> open = calls.findOpenByEvent(eventId);
		if (open.isPresent()) {
			enter(open.get(), actorId);
			return view(open.get(), actorId, null);
		}
		CallSession call = CallSession.forEvent(newId("call"), kind, eventId, actorId, newRoomId(),
			displayName(actorId), now);
		calls.create(call, interested, now);
		enter(call, actorId);
		notifyEventLive(call, actorId, interested);
		publish(call, interested);
		return view(call, actorId, null);
	}

	/**
	 * Abre (ou devolve) a sala de voz da mesa do Éroleplay. Mesma mecânica do "Tamo junto": nasce
	 * "ao vivo" com quem abriu já dentro, sem toque — a mesa é convocada, não chamada. Quem entra
	 * precisa participar da campanha da mesa, e a conferência é refeita a cada entrada.
	 */
	@Transactional
	public CallView startTable(String tableId, String actorId, CallKind kind) {
		ageGate.requireCanWrite(actorId);
		sanctionGate.requireNotRestricted(actorId);
		tables.requireMemberOfCampaign(tableId, actorId);
		List<String> members = tables.campaignMembersOf(tableId);
		rateLimiter.require(actorId, UserRateLimiter.START_CALL);
		Instant now = clock.instant();
		Optional<CallSession> open = calls.findOpenByTable(tableId);
		if (open.isPresent()) {
			enter(open.get(), actorId);
			return view(open.get(), actorId, null);
		}
		CallSession call = CallSession.forTable(newId("call"), kind, tableId, actorId, newRoomId(),
			displayName(actorId), now);
		calls.create(call, members, now);
		enter(call, actorId);
		notifyTableLive(call, actorId, members);
		publish(call, members);
		return view(call, actorId, null);
	}

	/** Sala "Tamo junto" aberta da mesa do Éroleplay, se houver — é o "ao vivo" da mesa. */
	@Transactional(readOnly = true)
	public Optional<CallView> openOfTable(String tableId, String actorId) {
		return calls.findOpenByTable(tableId)
			.filter(call -> {
				try {
					tables.requireMemberOfCampaign(tableId, actorId);
					return true;
				}
				catch (ApiException denied) {
					return false;
				}
			})
			.map(call -> view(call, actorId, null));
	}

	// ------------------------------------------------------------------ responder (1:1)

	@Transactional
	public CallView answer(String callId, String actorId) {
		ageGate.requireCanWrite(actorId);
		sanctionGate.requireNotRestricted(actorId);
		CallSession call = requireCall(callId, actorId);
		if (call.modality() != CallModality.DIRECT) {
			throw new ApiException(409, "NOT_A_DIRECT_CALL", "Chamadas de grupo sao atendidas entrando na sala.");
		}
		if (call.initiatorId().equals(actorId)) {
			throw new ApiException(403, "NOT_CALL_RECEIVER", "So quem foi chamado pode atender.");
		}
		requireDirectReach(call, actorId);
		if (call.state() == CallState.DECLINED) {
			throw new ApiException(409, "CALL_DECLINED", "A chamada ja foi recusada.");
		}
		if (call.state() == CallState.MISSED) {
			throw new ApiException(409, "CALL_MISSED", "A chamada nao foi atendida a tempo.");
		}
		if (call.state() == CallState.CANCELLED) {
			throw new ApiException(409, "CALL_CANCELLED", "Quem ligou desistiu da chamada.");
		}
		Instant now = clock.instant();
		CallState from = call.state();
		call.moveTo(CallState.CONNECTING, now, null);
		// Atendida, a chamada ganha a janela de abandono: a tolerância de sala vazia é só do grupo.
		call.extendTo(now, CallSession.ABANDON_TIMEOUT);
		if (!calls.persist(call, from)) {
			// Outra aba/ação decidiu primeiro: relê e responde o estado real, sem fingir sucesso.
			CallSession current = requireCall(callId, actorId);
			if (current.state().allowsJoin()) {
				return view(current, actorId, null);
			}
			throw new ApiException(409, "CALL_STATE_CONFLICT", "A chamada mudou de estado.");
		}
		calls.decide(callId, actorId, CallParticipantState.JOINED, now);
		calls.join(callId, actorId, now);
		publish(call, audienceOf(call));
		return view(call, actorId, null);
	}

	@Transactional
	public CallView decline(String callId, String actorId) {
		CallSession call = requireCall(callId, actorId);
		if (call.initiatorId().equals(actorId)) {
			return cancel(callId, actorId);
		}
		if (call.state().isTerminal()) {
			// Recusar duas vezes (aba repetindo o evento) devolve o mesmo resultado.
			return view(call, actorId, null);
		}
		if (!call.state().allowsJoin() && call.state() != CallState.RINGING) {
			throw new ApiException(409, "CALL_STATE_CONFLICT", "A chamada nao esta tocando.");
		}
		Instant now = clock.instant();
		CallState from = call.state();
		call.closeBy(actorId, CallState.DECLINED, now, "DECLINED");
		if (!calls.persist(call, from)) {
			return view(requireCall(callId, actorId), actorId, null);
		}
		calls.decide(callId, actorId, CallParticipantState.DECLINED, now);
		calls.settleInvites(callId, CallParticipantState.MISSED, now);
		notifyEnded(call, actorId);
		publish(call, audienceOf(call));
		return view(call, actorId, null);
	}

	@Transactional
	public CallView cancel(String callId, String actorId) {
		CallSession call = requireCall(callId, actorId);
		if (call.state().isTerminal()) {
			// Quem cancelou repetiu o pedido: o resultado é o mesmo, sem erro.
			return view(call, actorId, null);
		}
		if (!call.initiatorId().equals(actorId)) {
			throw new ApiException(403, "NOT_CALL_INITIATOR", "So quem ligou pode cancelar a chamada.");
		}
		Instant now = clock.instant();
		CallState from = call.state();
		call.closeBy(actorId, CallState.CANCELLED, now, "CANCELLED");
		if (!calls.persist(call, from)) {
			return view(requireCall(callId, actorId), actorId, null);
		}
		calls.settleInvites(callId, CallParticipantState.MISSED, now);
		publish(call, audienceOf(call));
		return view(call, actorId, null);
	}

	// ------------------------------------------------------------------ sala

	/**
	 * Autoriza a entrada na sala e devolve os parâmetros P2P: servidores ICE (STUN/TURN efêmero),
	 * intervalo de polling da sinalização, roster atual e quem é o host lógico agora.
	 *
	 * <p>A mídia não passa por aqui: o backend só troca os sinais SDP/ICE entre os participantes.
	 * Entrar grava a presença (idempotente) e, no primeiro participante, o estado vira ACTIVE.
	 */
	@Transactional
	public JoinView join(String callId, String actorId) {
		CallSession call = requireCall(callId, actorId);
		enter(call, actorId);
		return joinView(call, actorId);
	}

	/**
	 * Entrada numa sala de mentoria. {@code ENOIS_SESSION} cria/reaproveita a chamada da sessão;
	 * {@code ENOIS_PERMANENT} reaproveita a sala fixa do mentor; {@code CUSTOM} devolve só o link
	 * externo do mentor, sem chamada P2P.
	 */
	@Transactional
	public MentoringJoinView joinMentoring(String mentorId, String sessionId, String actorId) {
		MentoringCallLookup.SessionView session = mentoring.findSession(sessionId)
			.orElseThrow(() -> new ApiException(404, "SESSION_NOT_FOUND", "Sessao de mentoria nao encontrada."));
		if (mentorId != null && !session.mentorId().equals(mentorId)) {
			throw new ApiException(404, "SESSION_NOT_FOUND", "Sessao de mentoria nao encontrada.");
		}
		if (!actorId.equals(session.mentorUserId()) && !actorId.equals(session.menteeId())) {
			throw new ApiException(403, "FORBIDDEN", "Voce nao participa desta sessao de mentoria.");
		}
		if (!session.scheduled()) {
			if ("CANCELLED".equals(session.status())) {
				throw new ApiException(409, "SESSION_CANCELLED", "Esta sessao foi cancelada.");
			}
			throw new ApiException(409, "SESSION_COMPLETED", "Esta sessao ja foi concluida.");
		}
		if (session.externalRoom()) {
			if (session.roomUrl() == null || session.roomUrl().isBlank()) {
				throw new ApiException(404, "MENTOR_ROOM_NOT_FOUND", "Sala da sessao nao encontrada.");
			}
			ageGate.requireCanWrite(actorId);
			sanctionGate.requireNotRestricted(actorId);
			return new MentoringJoinView(session.id(), session.roomMode(), session.roomUrl(), null);
		}
		if (!session.nativeRoom()) {
			throw new ApiException(409, "MENTOR_ROOM_UNAVAILABLE", "Sala da sessao indisponivel.");
		}
		Instant now = clock.instant();
		CallSession call;
		if (session.permanentRoom()) {
			call = calls.findOpenByMentoringMentor(session.mentorId()).orElseGet(() -> {
				CallSession created = CallSession.forMentoringRoom(newId("call"), CallKind.VIDEO, session.mentorId(),
					actorId, newRoomId(), displayName(actorId), now);
				calls.create(created, List.of(), now);
				return created;
			});
		}
		else {
			call = calls.findOpenByMentoringSession(session.id()).orElseGet(() -> {
				CallSession created = CallSession.forMentoringSession(newId("call"), CallKind.VIDEO, session.id(),
					actorId, newRoomId(), displayName(actorId), now);
				calls.create(created, List.of(), now);
				return created;
			});
		}
		enter(call, actorId);
		return new MentoringJoinView(session.id(), session.roomMode(), null, joinView(call, actorId));
	}

	/** Vínculo + estado + registro da entrada da sala. */
	private void enter(CallSession call, String actorId) {
		try {
			// ECA Digital: entrar em chamada (1:1, grupo ou sala aberta) é escrita. Menor sem a
			// autorização do responsável não entra; a recusa é registrada como qualquer outra.
			ageGate.requireCanWrite(actorId);
			sanctionGate.requireNotRestricted(actorId);
			audience.requireCanJoin(call, actorId);
			requireDirectReach(call, actorId);
		}
		catch (ApiException denied) {
			calls.logEntry(call.id(), actorId, false, denied.code());
			throw denied;
		}
		if (!call.state().allowsJoin()) {
			calls.logEntry(call.id(), actorId, false, call.state().name());
			throw new ApiException(409, terminalCode(call.state()), terminalMessage(call.state()));
		}
		Instant now = clock.instant();
		CallState from = call.state();
		// Entrar duas vezes (recarregou a página, retry da rede) é a mesma entrada, não um segundo
		// participante: join é condicional e o que importa é que a pessoa esteja dentro.
		if (call.eventId() != null || call.mentoringSessionId() != null || call.mentoringMentorId() != null) {
			// Sala aberta (encontro/mentoria) não tem lista de convidados: a presença nasce na entrada.
			calls.joinOpenRoom(call.id(), actorId, now);
		}
		else {
			calls.join(call.id(), actorId, now);
		}
		call.extendTo(now, CallSession.ABANDON_TIMEOUT);
		if (from == CallState.CONNECTING) {
			call.moveTo(CallState.ACTIVE, now, null);
		}
		calls.persist(call, from);
		calls.logEntry(call.id(), actorId, true, call.state().name());
		publish(call, audienceOf(call));
	}

	@Transactional
	public CallView presence(String callId, String actorId) {
		CallSession call = requireCall(callId, actorId);
		if (call.state().isOpen() && calls.seen(callId, actorId, clock.instant())) {
			Instant now = clock.instant();
			CallState from = call.state();
			call.touch(now, CallSession.ABANDON_TIMEOUT);
			calls.persist(call, from);
		}
		return view(call, actorId, null);
	}

	@Transactional
	public CallView leave(String callId, String actorId) {
		CallSession call = requireCall(callId, actorId);
		Instant now = clock.instant();
		if (call.state().isTerminal()) {
			calls.leave(callId, actorId, now);
			return view(call, actorId, null);
		}
		if (call.modality() == CallModality.DIRECT) {
			endOpenCall(call, actorId, "LEFT");
			return view(call, actorId, null);
		}
		if (!calls.leave(callId, actorId, now)) {
			// Quem não estava na sala não muda nada (nem estende o prazo de uma sala vazia).
			return view(call, actorId, null);
		}
		if (calls.countPresentExcluding(callId, null) == 0) {
			// Sala vazia não fecha na hora: o prazo vira a tolerância e quem caiu ou recarregou volta.
			holdEmpty(call, now);
		}
		publish(call, audienceOf(call));
		return view(call, actorId, null);
	}

	@Transactional
	public CallView end(String callId, String actorId) {
		CallSession call = requireCall(callId, actorId);
		if (call.state().isTerminal()) {
			// Encerrar de novo (outra aba, retry) devolve o mesmo resultado sem erro na tela.
			calls.leave(callId, actorId, clock.instant());
			return view(call, actorId, null);
		}
		// Encerrar para todos exige estar na sala; no 1:1 o iniciador pode desistir antes de entrar.
		boolean inRoom = calls.participantState(callId, actorId) == CallParticipantState.JOINED;
		boolean initiatorDirect = call.modality() == CallModality.DIRECT && call.initiatorId().equals(actorId);
		if (!inRoom && !initiatorDirect) {
			throw new ApiException(403, "CALL_PARTICIPANT_NOT_IN_ROOM",
				"Entre na chamada para encerrar para todos.");
		}
		endOpenCall(call, actorId, "ENDED");
		return view(call, actorId, null);
	}

	/**
	 * Falha de conexão declarada pelo cliente (a tela perdeu a mídia): a pessoa sai da sala em vez
	 * de ficar pendurada como se estivesse dentro. No 1:1 — ou num grupo que ficou sem ninguém —
	 * a chamada termina com falha explícita; num grupo ainda com gente, só quem caiu sai.
	 */
	@Transactional
	public CallView fail(String callId, String actorId) {
		CallSession call = requireCall(callId, actorId);
		Instant now = clock.instant();
		if (call.state().isTerminal()) {
			calls.leave(callId, actorId, now);
			return view(call, actorId, null);
		}
		if (call.modality() == CallModality.GROUP) {
			if (!calls.leave(callId, actorId, now)) {
				return view(call, actorId, null);
			}
			if (calls.countPresentExcluding(callId, null) > 0) {
				publish(call, audienceOf(call));
				return view(call, actorId, null);
			}
			// Mesma tolerância da saída normal: uma queda de rede não apaga a sala do tópico.
			holdEmpty(call, now);
			publish(call, audienceOf(call));
			return view(call, actorId, null);
		}
		CallState from = call.state();
		call.closeBy(actorId, CallState.FAILED, now, "CONNECTION_LOST");
		if (!calls.persist(call, from)) {
			return view(requireCall(callId, actorId), actorId, null);
		}
		calls.settleInvites(callId, CallParticipantState.MISSED, now);
		publish(call, audienceOf(call));
		return view(call, actorId, null);
	}

	// ------------------------------------------------------------------ leitura

	@Transactional(readOnly = true)
	public CallView get(String callId, String actorId) {
		return view(requireCall(callId, actorId), actorId, null);
	}

	/**
	 * O que esta pessoa tem aberto agora. É o que permite voltar de outra página para a chamada em
	 * andamento e mostrar "Tamo junto" ao vivo na conversa e no grupo.
	 */
	@Transactional(readOnly = true)
	public List<CallView> openFor(String actorId) {
		List<CallView> open = new ArrayList<>();
		for (CallSession call : calls.findOpenByParticipant(actorId)) {
			if (isAudience(call, actorId)) {
				open.add(view(call, actorId, null));
			}
		}
		return open;
	}

	/** Chamada aberta da sala geral do vínculo, se quem pergunta pode vê-la. */
	@Transactional(readOnly = true)
	public Optional<CallView> openOf(String conversationId, String groupId, String actorId) {
		return openOf(conversationId, groupId, null, actorId);
	}

	/**
	 * Chamada aberta de um vínculo — da conversa, da sala geral do grupo, ou da sala de um tópico
	 * quando {@code topicId} vem preenchido.
	 */
	@Transactional(readOnly = true)
	public Optional<CallView> openOf(String conversationId, String groupId, String topicId, String actorId) {
		Optional<CallSession> open;
		if (conversationId != null) {
			open = calls.findOpenByConversation(conversationId);
		}
		else if (groupId != null && topicId != null) {
			open = audience.roleIn(groupId, actorId) == null ? Optional.empty()
				: calls.findOpenByTopic(groupId, topicId);
		}
		else if (groupId != null) {
			open = calls.findOpenByGroup(groupId);
		}
		else {
			open = Optional.empty();
		}
		return open.filter(call -> isAudience(call, actorId)).map(call -> view(call, actorId, null));
	}

	/** Sala "Tamo junto" aberta do encontro, se houver. O evento é conferido antes de olhar a sala. */
	@Transactional(readOnly = true)
	public Optional<CallView> openOfEvent(String eventId, String actorId) {
		eventLookup.requireExists(eventId);
		return calls.findOpenByEvent(eventId)
			.filter(call -> isAudience(call, actorId))
			.map(call -> view(call, actorId, null));
	}

	// ------------------------------------------------------------------ worker

	/** Fecha o que venceu (1:1 sem resposta, grupo vazio, sessão abandonada). Idempotente. */
	@Transactional
	public int expire(List<CallSession> expired, Instant now) {
		int closed = 0;
		for (CallSession call : expired) {
			CallState from = call.state();
			// Grupo com gente dentro não fecha por prazo: o abandono é quando o SINAL DE VIDA parou,
			// não quando a sala nasceu. Sem isto, uma sala viva seria derrubada uma hora depois de
			// abrir. Presença sem ping recente é fantasma — aba fechada sem desligar, entrada cujo
			// token falhou — e sala só de fantasma fecha como vazia. Guarda de rolagem: sala cujo
			// front nunca pingou (cliente antigo, sem a rota nova) mantém o critério antigo, em que
			// presença conta como gente; nenhuma chamada viva é derrubada por prazo na transição.
			if (from == CallState.ACTIVE && call.modality() == CallModality.GROUP) {
				if (calls.countPresentExcluding(call.id(), null) > 0
						&& (!calls.hasPingedPresence(call.id())
							|| calls.countPresentSince(call.id(), now.minus(PRESENCE_FRESH_WINDOW)) > 0)) {
					continue;
				}
				if (!call.expire(now, "NO_CONNECTION")) {
					continue;
				}
			}
			else if (!call.expire(now, from == CallState.CONNECTING ? "NO_CONNECTION" : "TIMEOUT")) {
				continue;
			}
			if (from == CallState.ACTIVE) {
				calls.abandon(call, from, now, call.endReason());
			}
			else if (!calls.persist(call, from)) {
				continue;
			}
			if (call.modality() == CallModality.DIRECT) {
				closeInvites(call, now);
				notifyMissed(call);
			}
			publish(call, audienceOf(call));
			closed++;
		}
		return closed;
	}

	// ------------------------------------------------------------------ interno

	/**
	 * Sala de grupo que ficou sem ninguém: mantém aberta pela tolerância, com o prazo contado a
	 * partir de agora. A condição é o estado lido: se outra pessoa entrou no meio, a transição não
	 * grava e a sala segue como está.
	 */
	private void holdEmpty(CallSession call, Instant now) {
		call.drained(now);
		calls.extend(call, call.state());
	}

	/** Bloqueio, conta banida e proteção de menor valem também para entrar ou abrir chamada 1:1. */
	private void requireDirectReach(String conversationId, String actorId) {
		if (conversationId == null) {
			return;
		}
		for (String other : audience.participantsOf(conversationId)) {
			if (!other.equals(actorId)) {
				reach.requireMayOpenPair("DIRECT", actorId, other);
			}
		}
	}

	private void requireDirectReach(CallSession call, String actorId) {
		if (call.modality() == CallModality.DIRECT) {
			requireDirectReach(call.conversationId(), actorId);
		}
	}

	private void requireOpenTopic(String groupId, String topicId) {
		GroupTopic topic = topics.requireIn(groupId, topicId);
		if (topic.status() != GroupTopicStatus.OPEN) {
			throw new ApiException(409, "TOPIC_ARCHIVED", "Este topico esta arquivado.");
		}
	}

	private void endOpenCall(CallSession call, String actorId, String reason) {
		Instant now = clock.instant();
		CallState from = call.state();
		call.closeBy(actorId, from == CallState.CONNECTING ? CallState.FAILED : CallState.ENDED, now, reason);
		if (!calls.persist(call, from)) {
			return;
		}
		calls.settleInvites(call.id(), CallParticipantState.MISSED, now);
		notifyEnded(call, actorId);
		publish(call, audienceOf(call));
	}

	private void closeInvites(CallSession call, Instant now) {
		calls.settleInvites(call.id(), CallParticipantState.MISSED, now);
	}

	private CallView existing(CallSession call, String actorId) {
		if (!isAudience(call, actorId)) {
			throw new ApiException(403, "NOT_PARTICIPANT", "Chamada sem vinculo com voce.");
		}
		return view(call, actorId, null);
	}

	private boolean isAudience(CallSession call, String actorId) {
		return audience.canAccess(call, actorId);
	}

	private CallSession requireCall(String callId, String actorId) {
		CallSession call = calls.findById(callId)
			.orElseThrow(() -> new ApiException(404, "CALL_NOT_FOUND", "Chamada nao encontrada ou expirada."));
		audience.requireMember(call, actorId);
		return call;
	}

	private String displayName(String userId) {
		return profiles.findById(userId).map(profile -> profile.displayName()).orElse("Alguem");
	}

	private List<String> audienceOf(CallSession call) {
		return audience.allAudience(call);
	}

	private void publish(CallSession call, List<String> userIds) {
		events.publishEvent(new CallChanged(call.id(), call.conversationId(), call.groupId(), call.eventId(),
			call.tableId(), call.mentoringSessionId(), call.mentoringMentorId(), hostOf(call), call.state().name(),
			userIds));
	}

	private void notifyIncoming(CallSession call, String actorId, List<String> recipients) {
		String title = switch (call.kind()) {
			case AUDIO -> "Chamada de audio";
			case VIDEO -> "Chamada de video";
		};
		String body = call.displayName() + " esta ligando para voce.";
		for (String userId : recipients) {
			notifications.create(userId, "CALL_INCOMING", actorId, title, body, callHref(call.id()), "Atender");
		}
	}

	private void notifyGroupLive(CallSession call, String actorId, List<String> members) {
		String body = call.topicId() == null ? "🔴 O grupo esta ao vivo! Entre na chamada quando quiser."
			: "🔴 Tamo junto do topico " + topics.requireIn(call.groupId(), call.topicId()).name()
				+ " ao vivo! Entre na chamada quando quiser.";
		for (String userId : members) {
			if (userId.equals(actorId)) {
				continue;
			}
			// Uma notificação por chamada (a chave é a própria chamada): não repete a cada entrada.
			notifications.createCounted(userId, "CALL_GROUP_LIVE", "call_live:" + call.id(), actorId,
				"Tamo junto ao vivo", body, count -> body, callHref(call.id()), "Entrar");
		}
	}

	private void notifyEventLive(CallSession call, String actorId, List<String> interested) {
		String body = "🔴 O encontro esta ao vivo! Entre na chamada quando quiser.";
		for (String userId : interested) {
			if (userId.equals(actorId)) {
				continue;
			}
			notifications.createCounted(userId, "CALL_EVENT_LIVE", "call_live:" + call.id(), actorId,
				"Tamo junto ao vivo", body, count -> body, callHref(call.id()), "Entrar");
		}
	}

	private void notifyTableLive(CallSession call, String actorId, List<String> members) {
		String body = "🔴 A mesa esta ao vivo! Entre na voz quando quiser.";
		for (String userId : members) {
			if (userId.equals(actorId)) {
				continue;
			}
			// Uma notificação por chamada (a chave é a própria chamada): não repete a cada entrada.
			notifications.createCounted(userId, "CALL_TABLE_LIVE", "call_live:" + call.id(), actorId,
				"Mesa ao vivo", body, count -> body, callHref(call.id()), "Entrar");
		}
	}

	private void notifyMissed(CallSession call) {
		if (call.state() != CallState.MISSED) {
			return;
		}
		for (String userId : audienceOf(call)) {
			CallParticipantState state = calls.participantState(call.id(), userId);
			if (state == CallParticipantState.MISSED) {
				notifications.create(userId, "CALL_MISSED", call.initiatorId(), "Chamada perdida",
					"Voce perdeu uma chamada de " + call.displayName() + ".", callHref(call.id()), "Ligar de volta");
			}
		}
	}

	private void notifyEnded(CallSession call, String actorId) {
		if (call.state() != CallState.ENDED && call.state() != CallState.DECLINED) {
			return;
		}
		// Quem foi para esta chamada, lido das linhas da própria chamada. Perguntar de novo "quem é
		// do grupo" alcançaria gente que entrou depois de a chamada começar — e avisar quem nunca
		// foi chamado é justamente o vazamento que este caminho não pode ter.
		List<String> recipients = calls.recipientsOf(call.id());
		for (String userId : recipients) {
			if (userId.equals(actorId)) {
				continue;
			}
			notifications.create(userId, "CALL_ENDED", actorId, "Chamada encerrada",
				"A chamada de " + call.displayName() + " foi encerrada.",
				call.conversationId() != null ? "/api/conversations/" + call.conversationId() : callHref(call.id()),
				"Ver conversa");
		}
	}

	static String callHref(String callId) {
		return "/call/" + callId;
	}

	private CallView view(CallSession call, String actorId, Integer participantCount) {
		int present = participantCount != null ? participantCount : calls.countPresentExcluding(call.id(), null);
		return new CallView(call.id(), call.kind(), call.modality(), call.conversationId(), call.groupId(),
			call.topicId(), call.eventId(), call.tableId(), call.initiatorId(), hostOf(call), call.displayName(),
			call.state(), call.createdAt(), call.answeredAt(), call.endedAt(), call.endReason(), call.expiresAt(),
			present, call.initiatorId().equals(actorId), calls.participantState(call.id(), actorId));
	}

	/** Host lógico: primeiro participante JOINED na ordem de entrada (joinedAt, userId). */
	private String hostOf(CallSession call) {
		List<CallParticipant> present = calls.presentParticipants(call.id());
		return present.isEmpty() ? call.initiatorId() : present.get(0).userId();
	}

	private List<RosterEntry> rosterOf(CallSession call) {
		List<CallParticipant> present = calls.presentParticipants(call.id());
		String host = present.isEmpty() ? call.initiatorId() : present.get(0).userId();
		List<RosterEntry> roster = new ArrayList<>(present.size());
		for (CallParticipant participant : present) {
			roster.add(new RosterEntry(participant.userId(), displayName(participant.userId()),
				participant.userId().equals(host), participant.userId().equals(call.initiatorId()),
				participant.joinedAt()));
		}
		return roster;
	}

	private JoinView joinView(CallSession call, String actorId) {
		Instant now = clock.instant();
		List<RosterEntry> roster = rosterOf(call);
		String host = roster.isEmpty() ? hostOf(call) : roster.get(0).userId();
		return new JoinView(call.id(), call.kind(), call.modality(), call.roomId(), host,
			media.iceServers(actorId, now), media.signalPollIntervalMs(), media.signalTtlSeconds(), roster,
			view(call, actorId, null));
	}

	/** Roster atual da chamada (só para quem participa do vínculo). */
	@Transactional(readOnly = true)
	public RosterView roster(String callId, String actorId) {
		CallSession call = requireCall(callId, actorId);
		return new RosterView(call.id(), hostOf(call), rosterOf(call));
	}

	private static String newId(String prefix) {
		return prefix + "_" + UUID.randomUUID().toString().replace("-", "");
	}

	/** Sala aleatória: adivinhar o @ de alguém não dá acesso a nada. */
	private static String newRoomId() {
		return UUID.randomUUID().toString().replace("-", "");
	}

	private static String terminalCode(CallState state) {
		return switch (state) {
			case DECLINED -> "CALL_DECLINED";
			case MISSED -> "CALL_MISSED";
			case CANCELLED -> "CALL_CANCELLED";
			case ENDED -> "CALL_ENDED";
			case FAILED -> "CALL_FAILED";
			default -> "CALL_STATE_CONFLICT";
		};
	}

	private static String terminalMessage(CallState state) {
		return switch (state) {
			case DECLINED -> "A chamada foi recusada.";
			case MISSED -> "A chamada nao foi atendida a tempo.";
			case CANCELLED -> "A chamada foi cancelada.";
			case ENDED -> "A chamada ja terminou.";
			case FAILED -> "A chamada falhou.";
			default -> "A chamada nao aceita novas entradas agora.";
		};
	}

	/** Visão da chamada para uma pessoa. */
	public record CallView(String id, CallKind kind, CallModality modality, String conversationId, String groupId,
			String topicId, String eventId, String tableId, String initiatorId, String hostUserId,
			String displayName, CallState state, Instant createdAt, Instant answeredAt, Instant endedAt,
			String endReason, Instant expiresAt, int participantCount, boolean isInitiator,
			CallParticipantState myState) {
	}

	/** Parâmetros de entrada na chamada P2P: media nunca passa pelo backend, só a sinalização. */
	public record JoinView(String callId, CallKind kind, CallModality modality, String roomId, String hostUserId,
			List<CallMediaSettings.IceServer> iceServers, long signalPollIntervalMs, int signalTtlSeconds,
			List<RosterEntry> roster, CallView call) {
	}

	/** Entrada numa sala de mentoria: chamada nativa P2P ou link externo (CUSTOM). */
	public record MentoringJoinView(String sessionId, String roomMode, String roomUrl, JoinView call) {
	}

	/** Participante presente na sala, com o posto de host lógico calculado pelo servidor. */
	public record RosterEntry(String userId, String displayName, boolean host, boolean initiator, Instant joinedAt) {
	}

	/** Roster atual e host lógico da chamada. */
	public record RosterView(String callId, String hostUserId, List<RosterEntry> participants) {
	}

	static Duration ringTimeout() {
		return CallSession.RING_TIMEOUT;
	}
}
