package com.socialcoisa.rede.calls.application.port.out;

import java.util.List;
import java.util.Optional;

/**
 * Leitura do módulo de mentoria usada pelas chamadas nativas.
 *
 * <p>As chamadas não guardam cópia de sessão nem de mentor: a cada entrada perguntam aqui quem
 * participa, se a sessão ainda está aberta e qual é a modalidade da sala. Assim cancelar ou
 * concluir uma sessão nega a entrada na hora, sem estado duplicado.
 */
public interface MentoringCallLookup {

	/** Sessão de mentoria pelo id; vazio quando não existe. */
	Optional<SessionView> findSession(String sessionId);

	/** Perfil de mentor pelo id; vazio quando o perfil foi apagado. */
	Optional<MentorView> findMentor(String mentorId);

	/** Quem pode estar na sala permanente do mentor: o mentor e os mentorados com sessão agendada. */
	List<String> mentorRoomAudience(String mentorId);

	/** true quando a pessoa pode entrar na sala permanente do mentor. */
	default boolean canUseMentorRoom(String mentorId, String userId) {
		return mentorRoomAudience(mentorId).contains(userId);
	}

	/** Visão mínima de uma sessão para as chamadas. */
	record SessionView(String id, String mentorId, String mentorUserId, String menteeId, String roomMode,
			String status, String roomUrl) {

		public boolean scheduled() {
			return "SCHEDULED".equals(status);
		}

		public boolean nativeRoom() {
			return "ENOIS_SESSION".equals(roomMode) || "ENOIS_PERMANENT".equals(roomMode);
		}

		public boolean permanentRoom() {
			return "ENOIS_PERMANENT".equals(roomMode);
		}

		public boolean externalRoom() {
			return "CUSTOM".equals(roomMode);
		}
	}

	/** Visão mínima do perfil de mentor. */
	record MentorView(String id, String userId) {
	}
}
