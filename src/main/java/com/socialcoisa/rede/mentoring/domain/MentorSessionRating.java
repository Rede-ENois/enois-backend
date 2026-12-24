package com.socialcoisa.rede.mentoring.domain;

import java.time.Instant;

/**
 * Avaliação de uma sessão de mentoria pelo mentorado, depois que ela aconteceu.
 *
 * <p>Uma por sessão: quem avaliou não avalia de novo (para mudar a nota é preciso outra sessão).
 * A nota vai de 1 a 5; o comentário é opcional. O mentor não avalia nem enxerga a avaliação —
 * ela só entra na média pública do perfil de mentor.
 */
public class MentorSessionRating {

	public static final int MIN_SCORE = 1;
	public static final int MAX_SCORE = 5;
	public static final int MAX_COMMENT = 1000;

	private final String sessionId;
	private final String mentorId;
	private final String menteeId;
	private final int score;
	private final String comment;
	private final Instant createdAt;

	private MentorSessionRating(String sessionId, String mentorId, String menteeId, int score, String comment,
			Instant createdAt) {
		this.sessionId = sessionId;
		this.mentorId = mentorId;
		this.menteeId = menteeId;
		this.score = score;
		this.comment = comment;
		this.createdAt = createdAt;
	}

	public static MentorSessionRating create(String sessionId, String mentorId, String menteeId, int score,
			String comment, Instant now) {
		if (score < MIN_SCORE || score > MAX_SCORE) {
			throw new com.socialcoisa.rede.shared.web.ApiException(400, "INVALID_RATING_SCORE",
				"A nota da sessao precisa ser de 1 a 5.");
		}
		String clean = comment == null || comment.isBlank() ? null : comment.trim();
		if (clean != null && clean.length() > MAX_COMMENT) {
			throw new com.socialcoisa.rede.shared.web.ApiException(400, "RATING_COMMENT_TOO_LONG",
				"O comentario da avaliacao pode ter no maximo 1000 caracteres.");
		}
		return new MentorSessionRating(sessionId, mentorId, menteeId, score, clean, now);
	}

	public static MentorSessionRating restore(String sessionId, String mentorId, String menteeId, int score,
			String comment, Instant createdAt) {
		return new MentorSessionRating(sessionId, mentorId, menteeId, score, comment, createdAt);
	}

	public String sessionId() { return sessionId; }

	public String mentorId() { return mentorId; }

	public String menteeId() { return menteeId; }

	public int score() { return score; }

	public String comment() { return comment; }

	public Instant createdAt() { return createdAt; }

}
