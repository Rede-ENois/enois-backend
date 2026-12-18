package com.socialcoisa.rede.jobs.adapters.out.persistence;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import com.socialcoisa.rede.jobs.application.port.out.SalarySurveyRepository;
import com.socialcoisa.rede.jobs.domain.SalarySurveyAnswer;

@Component
class SalarySurveyPersistenceAdapter implements SalarySurveyRepository {

	private final SpringDataSalarySurveyJpaRepository repository;

	SalarySurveyPersistenceAdapter(SpringDataSalarySurveyJpaRepository repository) {
		this.repository = repository;
	}

	@Override
	public SalarySurveyAnswer save(SalarySurveyAnswer answer) {
		return repository.save(SalarySurveyJpaEntity.fromDomain(answer)).toDomain();
	}

	@Override
	public Optional<SalarySurveyAnswer> findByUser(String userId) {
		return repository.findById(userId).map(SalarySurveyJpaEntity::toDomain);
	}

	@Override
	public long count() {
		return repository.count();
	}

	@Override
	public List<SalarySurveyAnswer> byReferenceBetween(LocalDate from, LocalDate to) {
		return repository.findByReferenceAtBetween(from, to).stream().map(SalarySurveyJpaEntity::toDomain).toList();
	}

	@Override
	public List<SalarySurveyAnswer> recent(int limit) {
		return repository.findByOrderByUpdatedAtDesc(PageRequest.of(0, limit)).stream()
			.map(SalarySurveyJpaEntity::toDomain).toList();
	}
}
