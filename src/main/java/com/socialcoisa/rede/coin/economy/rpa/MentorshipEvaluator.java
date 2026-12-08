package com.socialcoisa.rede.coin.economy.rpa;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Mentorias: a sessão REALIZADA (COMPLETED), não a agendada e abandonada. O mentor recebe: é ele
 * quem doou a hora. Sessões grátis e pagas contam igual — o RPA não dobra a remuneração da hora.
 */
@Component
@Transactional(readOnly = true)
class MentorshipEvaluator implements RpaDomainEvaluator {

	private final JdbcTemplate jdbc;

	MentorshipEvaluator(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public RpaDomain domain() {
		return RpaDomain.MENTORSHIPS;
	}

	@Override
	public List<Contribution> evaluate(RpaWindow window) {
		List<Map<String, Object>> rows = jdbc.queryForList("select s.id, s.mentor_id from mentor_sessions s "
			+ "where s.status = 'COMPLETED' and s.settled_at >= ? and s.settled_at < ?",
			window.fromTimestamp(), window.toTimestamp());
		List<Contribution> out = new ArrayList<>();
		for (Map<String, Object> row : rows) {
			String mentor = (String) row.get("mentor_id");
			if (mentor == null) {
				continue;
			}
			out.add(new Contribution((String) row.get("id"), mentor, 80, "Sessão de mentoria realizada.",
				"status=COMPLETED", false));
		}
		return out;
	}
}