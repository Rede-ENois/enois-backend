package com.socialcoisa.rede.mentoring.adapters.out.persistence;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.socialcoisa.rede.calls.application.port.out.MentoringCallLookup;
import com.socialcoisa.rede.mentoring.application.port.out.MentorRepository;
import com.socialcoisa.rede.mentoring.domain.Mentor;
import com.socialcoisa.rede.mentoring.domain.MentorSession;
import com.socialcoisa.rede.mentoring.domain.RoomMode;
import com.socialcoisa.rede.mentoring.domain.SessionStatus;

/**
 * Responde às chamadas quem participa de cada sala de mentoria, lendo o banco a cada pergunta.
 */
@Component
class MentoringCallLookupAdapter implements MentoringCallLookup {

	private final MentorRepository repository;

	MentoringCallLookupAdapter(MentorRepository repository) {
		this.repository = repository;
	}

	@Override
	public Optional<SessionView> findSession(String sessionId) {
		if (sessionId == null || sessionId.isBlank()) {
			return Optional.empty();
		}
		return repository.findSessionById(sessionId).map(session -> {
			Mentor mentor = repository.findById(session.mentorId()).orElse(null);
			String mentorUserId = mentor == null ? null : mentor.userId();
			RoomMode mode = session.roomMode();
			String roomUrl = null;
			if (mode == RoomMode.CUSTOM) {
				roomUrl = session.roomUrl() != null && !session.roomUrl().isBlank()
					? session.roomUrl() : mentor == null ? null : mentor.meetingUrl();
			}
			return new SessionView(session.id(), session.mentorId(), mentorUserId, session.menteeId(),
				mode.name(), session.status().name(), roomUrl);
		});
	}

	@Override
	public Optional<MentorView> findMentor(String mentorId) {
		if (mentorId == null || mentorId.isBlank()) {
			return Optional.empty();
		}
		return repository.findById(mentorId).map(mentor -> new MentorView(mentor.id(), mentor.userId()));
	}

	@Override
	public List<String> mentorRoomAudience(String mentorId) {
		Optional<Mentor> mentor = mentorId == null ? Optional.empty() : repository.findById(mentorId);
		if (mentor.isEmpty()) {
			return List.of();
		}
		Set<String> audience = new LinkedHashSet<>();
		audience.add(mentor.get().userId());
		for (MentorSession session : repository.findSessionsByMentor(mentorId)) {
			if (session.status() == SessionStatus.SCHEDULED) {
				audience.add(session.menteeId());
			}
		}
		return new ArrayList<>(audience);
	}
}
