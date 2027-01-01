package com.socialcoisa.rede.calls.adapters.out.persistence;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.calls.application.port.out.CallRepository;
import com.socialcoisa.rede.calls.domain.CallParticipant;
import com.socialcoisa.rede.calls.domain.CallParticipantState;
import com.socialcoisa.rede.calls.domain.CallSession;
import com.socialcoisa.rede.calls.domain.CallState;

@Repository
class CallPersistenceAdapter implements CallRepository {

	private static final Logger LOG = LoggerFactory.getLogger(CallPersistenceAdapter.class);

	private static final Collection<CallState> OPEN = List.of(CallState.INITIATING, CallState.RINGING,
		CallState.CONNECTING, CallState.ACTIVE);

	private final SpringDataCallSessionJpaRepository calls;
	private final SpringDataCallParticipantJpaRepository participants;

	CallPersistenceAdapter(SpringDataCallSessionJpaRepository calls,
			SpringDataCallParticipantJpaRepository participants) {
		this.calls = calls;
		this.participants = participants;
	}

	@Override
	@Transactional
	public void create(CallSession call, Collection<String> invitedUserIds, Instant now) {
		calls.saveAndFlush(CallSessionJpaEntity.from(call));
		for (String userId : invitedUserIds) {
			save(new CallParticipant("call_participant_" + java.util.UUID.randomUUID().toString().replace("-", ""),
				call.id(), userId, CallParticipantState.INVITED, now, null, null, null));
		}
		participants.flush();
	}

	@Override
	@Transactional
	public boolean persist(CallSession call, CallState from) {
		return calls.advance(call.id(), from, call.state(), call.lastActivityAt(), call.answeredAt(), call.endedAt(),
			call.endedBy(), call.endReason(), call.expiresAt()) == 1;
	}

	@Override
	public Optional<CallSession> findById(String callId) {
		return calls.findById(callId).map(CallSessionJpaEntity::toDomain);
	}

	@Override
	public Optional<CallSession> findByRoomId(String roomId) {
		return calls.findByRoomId(roomId).map(CallSessionJpaEntity::toDomain);
	}

	@Override
	public Optional<CallSession> findOpenByConversation(String conversationId) {
		return calls.findByConversationIdAndStateIn(conversationId, OPEN).stream()
			.min(java.util.Comparator.comparing(CallSessionJpaEntity::createdAt))
			.map(CallSessionJpaEntity::toDomain);
	}

	@Override
	public Optional<CallSession> findOpenByGroup(String groupId) {
		return earliest(calls.findGroupWideOpen(groupId, OPEN));
	}

	@Override
	public Optional<CallSession> findOpenByTopic(String groupId, String topicId) {
		return earliest(calls.findByGroupIdAndTopicIdAndStateIn(groupId, topicId, OPEN));
	}

	@Override
	public Optional<CallSession> findOpenByEvent(String eventId) {
		return earliest(calls.findOpenByEvent(eventId, OPEN));
	}

	@Override
	public Optional<CallSession> findOpenByTable(String tableId) {
		return earliest(calls.findOpenByTable(tableId, OPEN));
	}

	@Override
	public Optional<CallSession> findOpenByMentoringSession(String sessionId) {
		return earliest(calls.findOpenByMentoringSession(sessionId, OPEN));
	}

	@Override
	public Optional<CallSession> findOpenByMentoringMentor(String mentorId) {
		return earliest(calls.findOpenByMentoringMentor(mentorId, OPEN));
	}

	private static Optional<CallSession> earliest(List<CallSessionJpaEntity> open) {
		return open.stream()
			.min(java.util.Comparator.comparing(CallSessionJpaEntity::createdAt))
			.map(CallSessionJpaEntity::toDomain);
	}

	@Override
	@Transactional
	public boolean extend(CallSession call, CallState state) {
		return calls.extend(call.id(), state, call.expiresAt(), call.lastActivityAt()) == 1;
	}

	@Override
	public List<CallSession> findOpenByParticipant(String userId) {
		return calls.openWithParticipant(userId, OPEN).stream().map(CallSessionJpaEntity::toDomain).toList();
	}

	@Override
	public List<String> participantsWhoJoined(String callId) {
		return participants.findByCallIdAndJoinedAtIsNotNullOrderByJoinedAtAsc(callId).stream()
			.map(CallParticipantJpaEntity::userId)
			.toList();
	}

	@Override
	public List<CallParticipant> presentParticipants(String callId) {
		return participants
			.findByCallIdAndStateOrderByJoinedAtAscUserIdAsc(callId, CallParticipantState.JOINED)
			.stream()
			.map(CallParticipantJpaEntity::toDomain)
			.toList();
	}

	@Override
	public List<String> recipientsOf(String callId) {
		return participants.findByCallId(callId).stream().map(CallParticipantJpaEntity::userId).toList();
	}

	@Override
	public CallParticipantState participantState(String callId, String userId) {
		return participants.findByCallIdAndUserId(callId, userId).map(CallParticipantJpaEntity::state).orElse(null);
	}

	@Override
	public List<CallParticipantState> participantStates(String callId) {
		return participants.findByCallId(callId).stream().map(CallParticipantJpaEntity::state).toList();
	}

	@Override
	public int countPresentExcluding(String callId, String excludedUserId) {
		if (excludedUserId == null) {
			return (int) participants.countByCallIdAndState(callId, CallParticipantState.JOINED);
		}
		return (int) participants.countByCallIdAndStateAndUserIdNot(callId, CallParticipantState.JOINED,
			excludedUserId);
	}

	@Override
	public int countPresentSince(String callId, Instant since) {
		return (int) participants.countByCallIdAndStateAndLastSeenAtAfter(callId, CallParticipantState.JOINED, since);
	}

	@Override
	public boolean hasPingedPresence(String callId) {
		return participants.existsPingedByCallIdAndState(callId, CallParticipantState.JOINED);
	}

	@Override
	@Transactional
	public boolean seen(String callId, String userId, Instant now) {
		return participants.markSeen(callId, userId, CallParticipantState.JOINED, now) == 1;
	}

	@Override
	public int countPresentAmong(String callId, Collection<String> userIds) {
		if (userIds == null || userIds.isEmpty()) {
			return 0;
		}
		return (int) participants.countByCallIdAndStateAndUserIdIn(callId, CallParticipantState.JOINED, userIds);
	}

	@Override
	@Transactional
	public boolean join(String callId, String userId, Instant now) {
		// Atender já entra; entrar de novo depois de sair mantém o primeiro horário de entrada.
		return participants.advanceKeepingJoin(callId, userId, CallParticipantState.INVITED,
			CallParticipantState.JOINED, now) == 1
			|| participants.advanceKeepingJoin(callId, userId, CallParticipantState.LEFT,
				CallParticipantState.JOINED, now) == 1;
	}

	@Override
	@Transactional
	public boolean joinOpenRoom(String callId, String userId, Instant now) {
		// Sala sem lista de convidados (encontro): a linha nasce na entrada. O upsert resolve a
		// corrida entre duas abas na própria chave única (chamada, pessoa) — sem erro e sem duplicar.
		return participants.upsertJoined("call_participant_" + java.util.UUID.randomUUID().toString().replace("-", ""),
			callId, userId, now) >= 1;
	}

	@Override
	@Transactional
	public boolean leave(String callId, String userId, Instant now) {
		return participants.advance(callId, userId, CallParticipantState.JOINED, CallParticipantState.LEFT,
			null, now, now) == 1;
	}

	@Override
	@Transactional
	public boolean decide(String callId, String userId, CallParticipantState next, Instant now) {
		// Atender é entrar: a linha guarda o horário da entrada, que é o que diz quem esteve na sala.
		Instant joinedAt = next == CallParticipantState.JOINED ? now : null;
		return participants.advance(callId, userId, CallParticipantState.INVITED, next, joinedAt, now, now) == 1;
	}

	@Override
	@Transactional
	public void settleInvites(String callId, CallParticipantState next, Instant now) {
		participants.settle(callId, CallParticipantState.INVITED, next, now);
	}

	@Override
	@Transactional
	public void abandon(CallSession call, CallState from, Instant now, String reason) {
		participants.settleAllPresent(call.id(), CallParticipantState.JOINED, CallParticipantState.LEFT, now);
		calls.advance(call.id(), from, call.state(), now, call.answeredAt(), call.endedAt(), call.endedBy(),
			reason, call.expiresAt());
	}

	@Override
	public List<CallSession> findExpired(Instant now, int limit) {
		return calls.expired(OPEN, now, PageRequest.of(0, limit)).stream()
			.map(CallSessionJpaEntity::toDomain)
			.toList();
	}

	@Override
	public void logEntry(String callId, String userId, boolean granted, String reason) {
		// Log operacional sem dado pessoal: id da chamada, quem, permitido/negado e o motivo do código.
		LOG.info("call-entry call={} user={} granted={} reason={}", callId, userId, granted, reason);
	}

	private void save(CallParticipant participant) {
		participants.save(CallParticipantJpaEntity.from(participant));
	}
}
