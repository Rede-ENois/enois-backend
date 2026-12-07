package com.socialcoisa.rede.coin.economy.rpa;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Perguntas: a pergunta que ENCONTROU resposta. Um post do tipo pergunta (dúvida/desafio) com
 * resposta aceita vale conforme as respostas que recebeu (o autor pagou "com perguntar bem") e a
 * pergunta nunca vale o próprio comentário aceito (quem respondeu já recebeu o bônus de ajuda).
 */
@Component
@Transactional(readOnly = true)
class QuestionEvaluator implements RpaDomainEvaluator {

	private final JdbcTemplate jdbc;

	QuestionEvaluator(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public RpaDomain domain() {
		return RpaDomain.QUESTIONS;
	}

	@Override
	public List<Contribution> evaluate(RpaWindow window) {
		List<Map<String, Object>> rows = jdbc.queryForList("select p.id, p.author_id, p.comments, p.content, p.created_at "
			+ "from posts p where p.status = 'ACTIVE' and p.deleted_at is null and p.accepted_comment_id is not null "
			+ "and p.resolved_at >= ? and p.resolved_at < ?", window.fromTimestamp(),
			window.toTimestamp());
		List<Contribution> out = new ArrayList<>();
		for (Map<String, Object> row : rows) {
			String author = (String) row.get("author_id");
			if (author == null) {
				continue;
			}
			int comments = number(row.get("comments"));
			String content = row.get("content") instanceof String s ? s : "";
			int clarity = content.length() >= 120 ? 20 : content.length() >= 40 ? 10 : 0;
			int score = Math.min(100, Math.min(60, 15 * comments) + clarity);
			String signals = "comments=" + comments + ",len=" + content.length();
			out.add(new Contribution((String) row.get("id"), author, score,
				"Pergunta que recebeu resposta e foi resolvida (" + comments + " respostas).", signals, false));
		}
		return out;
	}

	private static int number(Object value) {
		return value instanceof Number n ? n.intValue() : 0;
	}
}