package com.socialcoisa.rede.jobs.adapters.out.persistence;

import java.time.LocalDate;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

interface SpringDataSalarySurveyJpaRepository extends JpaRepository<SalarySurveyJpaEntity, String> {

	List<SalarySurveyJpaEntity> findByReferenceAtBetween(LocalDate from, LocalDate to);

	List<SalarySurveyJpaEntity> findByOrderByUpdatedAtDesc(Pageable pageable);
}
