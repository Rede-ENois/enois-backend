package com.socialcoisa.rede.mentoring.application.port.out;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import com.socialcoisa.rede.mentoring.domain.Mentor;
import com.socialcoisa.rede.mentoring.domain.MentorAvailability;
import com.socialcoisa.rede.mentoring.domain.MentorSession;
import com.socialcoisa.rede.mentoring.domain.MentorSessionRating;
import com.socialcoisa.rede.mentoring.domain.MentorSlot;

public interface MentorRepository {

	void save(Mentor mentor);

	Optional<Mentor> findById(String id);

	Optional<Mentor> findByUserId(String userId);

	/** Mentores de várias sessões numa consulta só; ids desconhecidos simplesmente não voltam. */
	List<Mentor> findByIds(Collection<String> mentorIds);

	List<Mentor> findAll(String expertise, String query, java.time.Instant before, int limit);

	void saveSlot(MentorSlot slot);

	/**
	 * Reserva o horário só se ele ainda estiver livre e devolve se o UPDATE o alcançou. É o
	 * árbitro da corrida entre duas inscrições no mesmo horário: o banco decide, não a leitura.
	 */
	boolean bookSlotIfFree(String slotId);

	List<MentorSlot> findSlotsByMentor(String mentorId);

	Optional<MentorSlot> findSlotById(String slotId);

	/** Horários de várias sessões numa consulta só; ids desconhecidos simplesmente não voltam. */
	List<MentorSlot> findSlotsByIds(Collection<String> slotIds);

	void deleteSlot(String slotId);

	void saveSession(MentorSession session);

	List<MentorSession> findSessionsByMentor(String mentorId);

	/** Sessões que EU marquei como mentorado (agenda de quem contrata). */
	List<MentorSession> findSessionsByMentee(String menteeId);

	Optional<MentorSession> findSessionById(String sessionId);

	/** Avaliação da sessão, quando já existe (uma por sessão). */
	Optional<MentorSessionRating> findRatingBySessionId(String sessionId);

	/** Avaliações de várias sessões numa consulta só (a lista de sessões do mentorado). */
	List<MentorSessionRating> findRatingsBySessionIds(Collection<String> sessionIds);

	void saveRating(MentorSessionRating rating);

	/** Nota média do mentor (soma das notas / quantas avaliações); null quando ninguém avaliou. */
	Double averageRatingOf(String mentorId);

	long ratingCountOf(String mentorId);

	/** Sessões ainda agendadas (qualquer preço) — o relógio conclui as que já terminaram. */
	List<MentorSession> findScheduledSessions();

	/** Sessões pagas com dinheiro ainda no escrow — a liberação automática cuida delas. */
	List<MentorSession> findUnsettledPaidSessions();

	void delete(String mentorId);

	List<MentorAvailability> findAvailabilitiesByMentor(String mentorId);

	void saveAvailability(MentorAvailability availability);

	void deleteAvailabilitiesByMentor(String mentorId);
}
