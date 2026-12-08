package com.socialcoisa.rede.coin.economy.rpa;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moderação: quem revisou denúncias no período. Paga pelo TRABALHO de revisar (cada denúncia
 * revisada), mas com trava anti-volume: quem foi punido no próprio período não recebe pela
 * moderação; e o criador da denúncia não é o moderador (quem revisou é quem decidiu).
 */
@Component
@Transactional(readOnly = true)
class ModerationEvaluator implements RpaDomainEvaluator {

	private final JdbcTemplate jdbc;

	ModerationEvaluator(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public RpaDomain domain() {
		return RpaDomain.MODERATION;
	}

	@Override
	public List<Contribution> evaluate(RpaWindow window) {
		List<Map<String, Object>> rows = jdbc.queryForList("select r.reviewed_by as reviewer, count(*) as reviewed, "
			+ "max(r.reviewed_at) as last_review from reports r where r.reviewed_by is not null "
			+ "and r.reviewed_at >= ? and r.reviewed_at < ? group by r.reviewed_by", window.fromTimestamp(),
			window.toTimestamp());
		List<Contribution> out = new ArrayList<>();
		for (Map<String, Object> row : rows) {
			String reviewer = (String) row.get("reviewer");
			int reviewed = number(row.get("reviewed"));
			if (reviewer == null || reviewed <= 0) {
				continue;
			}
			Integer sanctioned = jdbc.queryForObject("select count(*) from user_sanctions where user_id = ? "
				+ "and status = 'ACTIVE' and created_at >= ? and created_at < ?", Integer.class, reviewer,
				window.fromTimestamp(), window.toTimestamp());
			int score = sanctioned != null && sanctioned > 0 ? 0 : Math.min(100, 20 + 10 * reviewed);
			String signals = "reviewed=" + reviewed + ",sanctioned_in_period=" + (sanctioned != null && sanctioned > 0);
			out.add(new Contribution("mod-" + reviewer + "-" + window.from(), reviewer, score,
				"Revisou " + reviewed + " denúncia(s) no período.", signals, false));
		}
		return out;
	}

	private static int number(Object value) {
		return value instanceof Number n ? n.intValue() : 0;
	}
}