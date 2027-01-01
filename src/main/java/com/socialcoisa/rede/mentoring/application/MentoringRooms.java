package com.socialcoisa.rede.mentoring.application;

import java.util.Locale;

import org.springframework.stereotype.Component;

import com.socialcoisa.rede.mentoring.domain.Mentor;
import com.socialcoisa.rede.mentoring.domain.RoomMode;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Como a sala de uma sessão de mentoria é resolvida.
 *
 * <p>As salas nativas ({@link RoomMode#ENOIS_SESSION} e {@link RoomMode#ENOIS_PERMANENT}) são
 * chamadas P2P dentro do próprio Énóis: o endereço delas é o id da chamada devolvido pela API de
 * chamadas, não um link externo. Só {@link RoomMode#CUSTOM} tem link próprio do mentor, que é
 * guardado na sessão no agendamento e nunca muda depois.
 */
@Component
public class MentoringRooms {

	/** Link externo de uma sessão (só para {@link RoomMode#CUSTOM}); nulo nas salas nativas. */
	public String sessionRoom(Mentor mentor, String sessionId) {
		if (mentor.roomMode() == RoomMode.CUSTOM) {
			String url = mentor.meetingUrl();
			if (url == null || url.isBlank()) {
				throw new ApiException(400, "MENTOR_ROOM_REQUIRED",
					"O mentor nao tem sala configurada; escolha outra modalidade antes de receber inscricoes.");
			}
			return url.trim();
		}
		return null;
	}

	/** Identificador estável da sala permanente do mentor (nome escolhido ou derivado do id). */
	public String permanentRoom(Mentor mentor) {
		String existing = sanitizeRoom(mentor.roomSlug());
		return existing != null ? existing : "rede-mentor-" + compact(mentor.id());
	}

	/** Identificador da sala por sessão (informativo; a chamada nativa usa o id da sessão). */
	public String ephemeralRoom(String sessionId) {
		return "rede-mentoria-" + compact(sessionId);
	}

	/** true quando a sala é nativa do Énóis (chamada P2P); false para link externo. */
	public boolean isNative(RoomMode mode) {
		return RoomMode.isNative(mode);
	}

	/** Nome da sala vinda de fora (o mentor escolhe): só letras, números e traço. */
	public String sanitizeRoom(String raw) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		String room = raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9-]", "-").replaceAll("-{2,}", "-");
		while (room.startsWith("-")) {
			room = room.substring(1);
		}
		while (room.endsWith("-")) {
			room = room.substring(0, room.length() - 1);
		}
		if (room.length() < 3) {
			throw new ApiException(400, "INVALID_ROOM_NAME",
				"O nome da sala precisa ter pelo menos 3 caracteres (letras, numeros ou traco).");
		}
		if (room.length() > 100) {
			throw new ApiException(400, "INVALID_ROOM_NAME", "O nome da sala aceita ate 100 caracteres.");
		}
		return room;
	}

	/** Sufixo derivado de um id interno: só caracteres seguros, em minúsculas. */
	private String compact(String id) {
		if (id == null) {
			return "";
		}
		String cleaned = id.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
		return cleaned.substring(0, Math.min(64, cleaned.length()));
	}

}
