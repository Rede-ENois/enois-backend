package com.socialcoisa.rede.calls.adapters.out.persistence;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.socialcoisa.rede.calls.domain.CallParticipantState;

interface SpringDataCallParticipantJpaRepository extends JpaRepository<CallParticipantJpaEntity, String> {

	Optional<CallParticipantJpaEntity> findByCallIdAndUserId(String callId, String userId);

	List<CallParticipantJpaEntity> findByCallId(String callId);

	List<CallParticipantJpaEntity> findByCallIdAndJoinedAtIsNotNullOrderByJoinedAtAsc(String callId);

	/**
	 * Presentes na sala em ordem determinística (entrada mais antiga primeiro; empate pelo userId).
	 * O primeiro é o host lógico da chamada; quando ele sai, o próximo assume sem negociação.
	 */
	List<CallParticipantJpaEntity> findByCallIdAndStateOrderByJoinedAtAscUserIdAsc(String callId,
			CallParticipantState state);

	long countByCallIdAndState(String callId, CallParticipantState state);

	long countByCallIdAndStateAndUserIdNot(String callId, CallParticipantState state, String excludedUserId);

	long countByCallIdAndStateAndUserIdIn(String callId, CallParticipantState state, Collection<String> userIds);

	long countByCallIdAndStateAndLastSeenAtAfter(String callId, CallParticipantState state, Instant after);

	/**
	 * Presença ativa que já foi pingada depois de entrar: é a prova de que o cliente desta sala
	 * sabe mandar sinal de vida. Comparação campo a campo ({@code lastSeenAt > joinedAt}) porque
	 * derivada não compara duas colunas; linha nunca pingada tem os dois iguais (ou nulos).
	 */
	@Query("select count(p) > 0 from CallParticipantJpaEntity p "
			+ "where p.callId = :callId and p.state = :state and p.lastSeenAt > p.joinedAt")
	boolean existsPingedByCallIdAndState(@Param("callId") String callId, @Param("state") CallParticipantState state);

	/** Sinal de vida: só quem segue na sala conta — ping de quem já saiu não reabre nada. */
	@Modifying(clearAutomatically = true)
	@Query("UPDATE CallParticipantJpaEntity p SET p.lastSeenAt = :now "
			+ "WHERE p.callId = :callId AND p.userId = :userId AND p.state = :state")
	int markSeen(@Param("callId") String callId, @Param("userId") String userId,
			@Param("state") CallParticipantState state, @Param("now") Instant now);

	/**
	 * Entrar (ou sair) só muda a linha se ela ainda estiver em {@code from}. Devolve quantas linhas
	 * casaram: zero quer dizer que outra requisição já fez a mesma coisa, e o chamador decide o que
	 * responder sem contar duas vezes.
	 */
	@Modifying(clearAutomatically = true)
	@Query("UPDATE CallParticipantJpaEntity p SET p.state = :to, p.joinedAt = :joinedAt, p.leftAt = :leftAt, "
			+ "p.lastSeenAt = :now WHERE p.callId = :callId AND p.userId = :userId AND p.state = :from")
	int advance(@Param("callId") String callId, @Param("userId") String userId,
			@Param("from") CallParticipantState from, @Param("to") CallParticipantState to,
			@Param("joinedAt") Instant joinedAt, @Param("leftAt") Instant leftAt, @Param("now") Instant now);

	/** Mesma troca de {@link #advance}, mas preserva o horário em que a pessoa entrou pela primeira vez. */
	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("UPDATE CallParticipantJpaEntity p SET p.state = :to, p.joinedAt = COALESCE(p.joinedAt, :now), "
			+ "p.leftAt = NULL, p.lastSeenAt = :now "
			+ "WHERE p.callId = :callId AND p.userId = :userId AND p.state = :from")
	int advanceKeepingJoin(@Param("callId") String callId, @Param("userId") String userId,
			@Param("from") CallParticipantState from, @Param("to") CallParticipantState to,
			@Param("now") Instant now);

	/**
	 * Entrada numa sala aberta, onde não existe lista de convidados: cria a linha na primeira vez e,
	 * se ela já existir, só a coloca em JOINED preservando o primeiro horário de entrada. Um
	 * comando só, para duas abas ao mesmo tempo não brigarem pela chave única.
	 */
	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query(value = "INSERT INTO call_participants (id, call_id, user_id, state, invited_at, joined_at, "
			+ "left_at, last_seen_at) VALUES (:id, :callId, :userId, 'JOINED', :now, :now, NULL, :now) "
			+ "ON DUPLICATE KEY UPDATE state = 'JOINED', joined_at = COALESCE(joined_at, :now), "
			+ "left_at = NULL, last_seen_at = :now", nativeQuery = true)
	int upsertJoined(@Param("id") String id, @Param("callId") String callId, @Param("userId") String userId,
			@Param("now") Instant now);

	@Modifying(clearAutomatically = true)
	@Query("UPDATE CallParticipantJpaEntity p SET p.state = :to, p.leftAt = :now, p.lastSeenAt = :now "
			+ "WHERE p.callId = :callId AND p.state = :from")
	int settle(@Param("callId") String callId, @Param("from") CallParticipantState from,
			@Param("to") CallParticipantState to, @Param("now") Instant now);

	@Modifying(clearAutomatically = true)
	@Query("UPDATE CallParticipantJpaEntity p SET p.state = :to, p.leftAt = :now, p.lastSeenAt = :now "
			+ "WHERE p.callId = :callId AND p.state = :from")
	int settleAllPresent(@Param("callId") String callId, @Param("from") CallParticipantState from,
			@Param("to") CallParticipantState to, @Param("now") Instant now);
}
