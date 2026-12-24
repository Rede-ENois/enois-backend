package com.socialcoisa.rede.mentoring.adapters.out.persistence;

import java.time.Instant;

import com.socialcoisa.rede.mentoring.domain.MentorSessionRating;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Linha de {@code mentor_session_ratings}: a chave é a própria sessão (uma avaliação por sessão).
 * Sem chave estrangeira, como as tabelas vizinhas de mentoria: o histórico sobrevive ao perfil
 * apagado.
 */
@Entity
@Table(name = "mentor_session_ratings")
class MentorSessionRatingJpaEntity {

	@Id
	@Column(name = "session_id", nullable = false, length = 255)
	private String sessionId;

	@Column(name = "mentor_id", nullable = false, length = 255)
	private String mentorId;

	@Column(name = "mentee_id", nullable = false, length = 255)
	private String menteeId;

	@Column(nullable = false)
	private int score;

	@Column(length = 1000)
	private String comment;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	protected MentorSessionRatingJpaEntity() {
	}

	static MentorSessionRatingJpaEntity fromDomain(MentorSessionRating rating) {
		MentorSessionRatingJpaEntity e = new MentorSessionRatingJpaEntity();
		e.sessionId = rating.sessionId();
		e.mentorId = rating.mentorId();
		e.menteeId = rating.menteeId();
		e.score = rating.score();
		e.comment = rating.comment();
		e.createdAt = rating.createdAt();
		return e;
	}

	MentorSessionRating toDomain() {
		return MentorSessionRating.restore(sessionId, mentorId, menteeId, score, comment, createdAt);
	}

}
