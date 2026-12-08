package com.socialcoisa.rede.coin.economy.rpa;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Microprojetos: a ENTREGA concluída. Who recebe é quem fez, não quem pediu: a proposta
 * selecionada do projeto é do profissional. Projeto sem proposta selecionada (criado e não
 * entregue) não tem o que recompensar.
 */
@Component
@Transactional(readOnly = true)
class MicroProjectEvaluator implements RpaDomainEvaluator {

	private final JdbcTemplate jdbc;

	MicroProjectEvaluator(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public RpaDomain domain() {
		return RpaDomain.MICROPROJECTS;
	}

	@Override
	public List<Contribution> evaluate(RpaWindow window) {
		List<Map<String, Object>> rows = jdbc.queryForList("select p.id, p.title, p.selected_proposal_id, "
			+ "pr.user_id from micro_projects p join micro_project_proposals pr "
			+ "on pr.id = p.selected_proposal_id where p.status = 'COMPLETED' "
			+ "and p.updated_at >= ? and p.updated_at < ?", window.fromTimestamp(),
			window.toTimestamp());
		List<Contribution> out = new ArrayList<>();
		for (Map<String, Object> row : rows) {
			String author = (String) row.get("user_id");
			if (author == null) {
				continue;
			}
			String title = row.get("title") instanceof String s ? s : "";
			int score = title.length() >= 40 ? 75 : 65;
			out.add(new Contribution((String) row.get("id"), author, score,
				"Microprojeto entregue e concluído.", "title_len=" + title.length(), false));
		}
		return out;
	}
}