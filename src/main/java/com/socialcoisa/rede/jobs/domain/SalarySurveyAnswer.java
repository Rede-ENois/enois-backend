package com.socialcoisa.rede.jobs.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;

/**
 * Uma pessoa, um cargo: a resposta da régua de cargos e salários (#1402). A linha é a resposta
 * ATUAL — quem troca de cargo, de faixa ou de salário responde de novo e a anterior é substituída,
 * porque o relatório mede o mercado de hoje. O histórico fica no {@code updatedAt}.
 *
 * <p>O salário é guardado em mF (milésimos de faísca), como o resto da economia; a API fala em
 * faíscas por mês.
 */
public record SalarySurveyAnswer(String userId, String role, String level, long salaryMf,
		LocalDate referenceAt, Instant createdAt, Instant updatedAt) {

	public static final int MAX_ROLE_CHARS = 120;
	/** Um salário mensal fora desta faixa é engano de digitação, não dado. */
	public static final long MAX_SALARY_MF = 1_000_000_000L * 1000L;

	public static SalarySurveyAnswer submit(String userId, String role, String level, long salaryMf,
			LocalDate referenceAt, Instant now, Instant createdAt) {
		return new SalarySurveyAnswer(userId, role, level, salaryMf, referenceAt, createdAt, now);
	}

	/** Normaliza o código da senioridade; nulo quando não é um dos quatro. */
	public static String levelCode(String raw) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		String code = raw.trim().toUpperCase(Locale.ROOT);
		return JobTaxonomy.LEVELS.contains(code) ? code : null;
	}
}
