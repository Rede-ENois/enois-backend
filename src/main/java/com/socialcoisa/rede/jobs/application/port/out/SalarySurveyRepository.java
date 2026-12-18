package com.socialcoisa.rede.jobs.application.port.out;

import java.util.List;
import java.util.Optional;

import com.socialcoisa.rede.jobs.domain.SalarySurveyAnswer;

public interface SalarySurveyRepository {

	SalarySurveyAnswer save(SalarySurveyAnswer answer);

	Optional<SalarySurveyAnswer> findByUser(String userId);

	long count();

	/** A distribuição de um mês: todas as respostas cuja data de referência cai no período. */
	List<SalarySurveyAnswer> byReferenceBetween(java.time.LocalDate from, java.time.LocalDate to);

	/** As respostas mais recentes, para a listagem do relatório. */
	List<SalarySurveyAnswer> recent(int limit);
}
