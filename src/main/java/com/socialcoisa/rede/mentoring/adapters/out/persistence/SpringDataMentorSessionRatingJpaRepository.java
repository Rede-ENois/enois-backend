package com.socialcoisa.rede.mentoring.adapters.out.persistence;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataMentorSessionRatingJpaRepository
	extends JpaRepository<MentorSessionRatingJpaEntity, String> {

	List<MentorSessionRatingJpaEntity> findBySessionIdIn(Collection<String> sessionIds);

	List<MentorSessionRatingJpaEntity> findByMentorId(String mentorId);

	@Query("select avg(r.score) from MentorSessionRatingJpaEntity r where r.mentorId = :mentorId")
	Double averageScore(@Param("mentorId") String mentorId);

	@Query("select count(r) from MentorSessionRatingJpaEntity r where r.mentorId = :mentorId")
	long scoreCount(@Param("mentorId") String mentorId);

}
