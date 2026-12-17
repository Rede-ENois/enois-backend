package com.socialcoisa.rede.jobs.adapters.out.persistence;

import java.time.Instant;
import java.time.LocalDate;

import com.socialcoisa.rede.jobs.domain.SalarySurveyAnswer;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "salary_survey_answers")
class SalarySurveyJpaEntity {

	@Id
	@Column(name = "user_id", length = 255)
	private String userId;

	@Column(nullable = false, length = 120)
	private String role;

	@Column(nullable = false, length = 16)
	private String level;

	@Column(name = "salary_mf", nullable = false)
	private long salaryMf;

	@Column(name = "reference_at", nullable = false)
	private LocalDate referenceAt;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	protected SalarySurveyJpaEntity() {
	}

	static SalarySurveyJpaEntity fromDomain(SalarySurveyAnswer answer) {
		SalarySurveyJpaEntity e = new SalarySurveyJpaEntity();
		e.userId = answer.userId();
		e.role = answer.role();
		e.level = answer.level();
		e.salaryMf = answer.salaryMf();
		e.referenceAt = answer.referenceAt();
		e.createdAt = answer.createdAt();
		e.updatedAt = answer.updatedAt();
		return e;
	}

	SalarySurveyAnswer toDomain() {
		return new SalarySurveyAnswer(userId, role, level, salaryMf, referenceAt, createdAt, updatedAt);
	}
}
