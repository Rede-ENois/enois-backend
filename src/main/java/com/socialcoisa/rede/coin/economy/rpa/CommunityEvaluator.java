package com.socialcoisa.rede.coin.economy.rpa;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Comunidades: uma comunidade vale pela GENTE que entra nela (membros além do criador),
 * ponderada pela descrição e pelo assunto preenchidos. Vale o que fica, não o que foi criado
 * hoje e abandonado amanhã. O criador é quem recebe.
 */
@Component
@Transactional(readOnly = true)
class CommunityEvaluator implements RpaDomainEvaluator {

	private final JdbcTemplate jdbc;

	CommunityEvaluator(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public RpaDomain domain() {
		return RpaDomain.COMMUNITIES;
	}

	@Override
	public List<Contribution> evaluate(RpaWindow window) {
		List<Map<String, Object>> rows = jdbc.queryForList("select c.id, c.created_by, c.description, c.topic, "
			+ "c.created_at, (select count(*) from community_members m where m.community_id = c.id "
			+ "and m.user_id <> c.created_by) as others from communities c where c.created_at >= ? and c.created_at < ?",
			window.fromTimestamp(), window.toTimestamp());
		List<Contribution> out = new ArrayList<>();
		for (Map<String, Object> row : rows) {
			String creator = (String) row.get("created_by");
			if (creator == null) {
				continue;
			}
			int others = number(row.get("others"));
			String description = row.get("description") instanceof String s ? s : "";
			boolean hasTopic = row.get("topic") instanceof String t && !t.isBlank();
			int people = Math.min(70, 10 * others);
			int quality = (description.length() >= 60 ? 15 : description.length() >= 20 ? 8 : 0) + (hasTopic ? 15 : 0);
			int score = Math.min(100, people + quality);
			String signals = "members_excluding_creator=" + others + ",desc_len=" + description.length()
				+ ",topic=" + hasTopic;
			out.add(new Contribution((String) row.get("id"), creator, score,
				"Comunidade que reuniu " + others + " pessoa(s) além do criador.", signals, false));
		}
		return out;
	}

	private static int number(Object value) {
		return value instanceof Number n ? n.intValue() : 0;
	}
}