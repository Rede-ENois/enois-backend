package com.socialcoisa.rede.mentoring.adapters.out.persistence;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;

import com.socialcoisa.rede.mentoring.application.port.out.MentorRepository;
import com.socialcoisa.rede.mentoring.domain.Mentor;
import com.socialcoisa.rede.mentoring.domain.MentorAvailability;
import com.socialcoisa.rede.mentoring.domain.MentorSession;
import com.socialcoisa.rede.mentoring.domain.MentorSessionRating;
import com.socialcoisa.rede.mentoring.domain.MentorSlot;
import com.socialcoisa.rede.mentoring.domain.SessionStatus;

@Repository
class MentorPersistenceAdapter implements MentorRepository {

	private final SpringDataMentorJpaRepository springData;
	private final SpringDataMentorSlotJpaRepository slotRepo;
	private final SpringDataMentorSessionJpaRepository sessionRepo;
	private final SpringDataMentorAvailabilityJpaRepository availabilityRepo;
	private final SpringDataMentorSessionRatingJpaRepository ratingRepo;

	MentorPersistenceAdapter(SpringDataMentorJpaRepository springData,
			SpringDataMentorSlotJpaRepository slotRepo,
			SpringDataMentorSessionJpaRepository sessionRepo,
			SpringDataMentorAvailabilityJpaRepository availabilityRepo,
			SpringDataMentorSessionRatingJpaRepository ratingRepo) {
		this.springData = springData;
		this.slotRepo = slotRepo;
		this.sessionRepo = sessionRepo;
		this.availabilityRepo = availabilityRepo;
		this.ratingRepo = ratingRepo;
	}

	@Override
	public void save(Mentor mentor) {
		springData.save(MentorJpaEntity.fromDomain(mentor));
	}

	@Override
	public Optional<Mentor> findById(String id) {
		return springData.findById(id).map(MentorJpaEntity::toDomain);
	}

	@Override
	public Optional<Mentor> findByUserId(String userId) {
		return springData.findByUserId(userId).map(MentorJpaEntity::toDomain);
	}

	@Override
	public List<Mentor> findByIds(Collection<String> mentorIds) {
		if (mentorIds.isEmpty()) {
			return List.of();
		}
		return springData.findByIdIn(mentorIds).stream().map(MentorJpaEntity::toDomain).toList();
	}

	@Override
	public List<Mentor> findAll(String expertise, String query, Instant before, int limit) {
		PageRequest page = PageRequest.of(0, limit);
		List<MentorJpaEntity> entities;
		if (StringUtils.hasText(query)) {
			entities = springData.findByQuery(com.socialcoisa.rede.shared.web.LikePattern.contains(query),
				com.socialcoisa.rede.shared.web.LikePattern.contains(expertise), before, page);
		} else if (StringUtils.hasText(expertise)) {
			entities = springData.findByExpertise(com.socialcoisa.rede.shared.web.LikePattern.contains(expertise), before, page);
		} else {
			entities = springData.findAllBefore(before, page);
		}
		return entities.stream().map(MentorJpaEntity::toDomain).toList();
	}

	@Override
	public void saveSlot(MentorSlot slot) {
		slotRepo.save(MentorSlotJpaEntity.fromDomain(slot));
	}

	@Override
	public boolean bookSlotIfFree(String slotId) {
		return slotRepo.bookIfFree(slotId) == 1;
	}

	@Override
	public List<MentorSlot> findSlotsByMentor(String mentorId) {
		return slotRepo.findByMentorIdOrderByStartsAtAsc(mentorId).stream()
			.map(MentorSlotJpaEntity::toDomain)
			.toList();
	}

	@Override
	public Optional<MentorSlot> findSlotById(String slotId) {
		return slotRepo.findById(slotId).map(MentorSlotJpaEntity::toDomain);
	}

	@Override
	public List<MentorSlot> findSlotsByIds(Collection<String> slotIds) {
		if (slotIds.isEmpty()) {
			return List.of();
		}
		return slotRepo.findByIdIn(slotIds).stream().map(MentorSlotJpaEntity::toDomain).toList();
	}

	@Override
	public void deleteSlot(String slotId) {
		slotRepo.deleteById(slotId);
	}

	@Override
	public void saveSession(MentorSession session) {
		sessionRepo.save(MentorSessionJpaEntity.fromDomain(session));
	}

	@Override
	public List<MentorSession> findSessionsByMentor(String mentorId) {
		return sessionRepo.findByMentorIdOrderByCreatedAtDesc(mentorId).stream()
			.map(MentorSessionJpaEntity::toDomain)
			.toList();
	}

	@Override
	public List<MentorSession> findSessionsByMentee(String menteeId) {
		return sessionRepo.findByMenteeIdOrderByCreatedAtDesc(menteeId).stream()
			.map(MentorSessionJpaEntity::toDomain)
			.toList();
	}

	@Override
	public Optional<MentorSession> findSessionById(String sessionId) {
		return sessionRepo.findById(sessionId).map(MentorSessionJpaEntity::toDomain);
	}

	@Override
	public Optional<MentorSessionRating> findRatingBySessionId(String sessionId) {
		return ratingRepo.findById(sessionId).map(MentorSessionRatingJpaEntity::toDomain);
	}

	@Override
	public List<MentorSessionRating> findRatingsBySessionIds(Collection<String> sessionIds) {
		if (sessionIds.isEmpty()) {
			return List.of();
		}
		return ratingRepo.findBySessionIdIn(sessionIds).stream()
			.map(MentorSessionRatingJpaEntity::toDomain)
			.toList();
	}

	@Override
	public void saveRating(MentorSessionRating rating) {
		ratingRepo.save(MentorSessionRatingJpaEntity.fromDomain(rating));
	}

	@Override
	public Double averageRatingOf(String mentorId) {
		return ratingRepo.averageScore(mentorId);
	}

	@Override
	public long ratingCountOf(String mentorId) {
		return ratingRepo.scoreCount(mentorId);
	}

	@Override
	public List<MentorSession> findScheduledSessions() {
		return sessionRepo.findByStatus(SessionStatus.SCHEDULED).stream()
			.map(MentorSessionJpaEntity::toDomain)
			.toList();
	}

	@Override
	public List<MentorSession> findUnsettledPaidSessions() {
		return sessionRepo.findByPriceSparksIsNotNullAndSettledAtIsNull().stream()
			.map(MentorSessionJpaEntity::toDomain)
			.toList();
	}

	@Override
	public void delete(String mentorId) {
		springData.deleteById(mentorId);
	}

	@Override
	public List<MentorAvailability> findAvailabilitiesByMentor(String mentorId) {
		return availabilityRepo.findByMentorIdOrderByDayOfWeekAscTimeOfDayAsc(mentorId).stream()
			.map(MentorAvailabilityJpaEntity::toDomain)
			.toList();
	}

	@Override
	public void saveAvailability(MentorAvailability availability) {
		availabilityRepo.save(MentorAvailabilityJpaEntity.fromDomain(availability));
	}

	@Override
	public void deleteAvailabilitiesByMentor(String mentorId) {
		availabilityRepo.deleteByMentorId(mentorId);
	}
}
