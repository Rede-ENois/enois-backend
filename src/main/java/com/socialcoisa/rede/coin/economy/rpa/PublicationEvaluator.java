package com.socialcoisa.rede.coin.economy.rpa;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Publicações: um post vale o que ele fez as pessoas FAZEREM (comentários de outras pessoas,
 * respostas, salvar) — nunca o que acumulou em curtidas ou visualizações. O score é a soma de
 * pontos de ENGAGEMENT (comentários e respostas) e de PROFUNDIDADE (tamanho útil, tipo do post),
 * limitado a 100. Nada de likes/views.
 */
@Component
@Transactional(readOnly = true)
class PublicationEvaluator implements RpaDomainEvaluator {

	private static final int MAX_ENGAGEMENT = 60;
	private static final int MAX_DEPTH = 40;

	private final JdbcTemplate jdbc;

	PublicationEvaluator(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public RpaDomain domain() {
		return RpaDomain.PUBLICATIONS;
	}

	@Override
	public List<Contribution> evaluate(RpaWindow window) {
		List<Map<String, Object>> rows = jdbc.queryForList("select p.id, p.author_id, p.type, p.comments, "
			+ "coalesce(length(p.content), 0) as text_len, "
			+ "(select count(*) from comments c where c.post_id = p.id and c.author_id <> p.author_id "
			+ "and c.created_at > p.created_at) as commenters, "
			+ "(select count(distinct c.author_id) from comments c where c.post_id = p.id "
			+ "and c.author_id <> p.author_id and c.created_at > p.created_at) as other_commenters, "
			+ "(select count(*) from comments c where c.post_id = p.id and c.author_id = p.author_id "
			+ "and c.created_at > p.created_at) as own_comments, "
			+ "(select count(*) from reactions r where r.post_id = p.id and r.user_id <> p.author_id "
			+ "and r.created_at > p.created_at) as others_reacted, "
			+ "p.created_at from posts p where p.status = 'ACTIVE' and p.deleted_at is null "
			+ "and p.created_at >= ? and p.created_at < ?", window.fromTimestamp(),
			window.toTimestamp());
		List<Contribution> out = new ArrayList<>();
		for (Map<String, Object> row : rows) {
			String author = (String) row.get("author_id");
			if (author == null) {
				continue;
			}
			int comments = number(row.get("comments"));
			int otherCommenters = number(row.get("other_commenters"));
			int textLen = number(row.get("text_len"));
			int othersReacted = number(row.get("others_reacted"));
			// Conversa (pessoas reais) é a maior parte; reagir é sinal fraco — nada de views. Quem
			// postou e respondeu a si mesmo não soma "conversa": um comentário dele vale pouco.
			int ownComments = number(row.get("own_comments"));
			int engagement = Math.min(MAX_ENGAGEMENT, 20 * otherCommenters + 5 * ownComments
				+ Math.min(10, othersReacted));
			int depth = textLen < 80 ? 0 : textLen < 240 ? 10 : textLen < 600 ? 20 : 30;
			if ("ARTICLE".equals(row.get("type")) || "PAGE".equals(row.get("type"))) {
				depth += 10;
			}
			int score = Math.min(100, engagement + depth);
			String signals = "commenters=" + otherCommenters + ",reactions=" + othersReacted + ",comments="
				+ comments + ",len=" + textLen + ",type=" + row.get("type");
			Object createdAt = row.get("created_at");
			RpaDomainEvaluator.Signal context = new RpaDomainEvaluator.Signal(author,
				commenters((String) row.get("id")), epoch(createdAt), 0.0);
			out.add(new Contribution((String) row.get("id"), author, score,
				"Publicação que gerou conversa e conteúdo de verdade (" + otherCommenters + " pessoas comentaram).",
				signals, false, context, java.time.Instant.ofEpochSecond(epoch(createdAt))));
		}
		return out;
	}

	/** Quem comentou o post — as pessoas com quem o autor conversou (sinal de auto-interação). */
	private List<String> commenters(String postId) {
		return jdbc.queryForList("select distinct author_id from comments where post_id = ?", String.class, postId);
	}

	static long epoch(Object timestamp) {
		if (timestamp instanceof java.sql.Timestamp t) {
			return t.toInstant().getEpochSecond();
		}
		if (timestamp instanceof java.time.Instant i) {
			return i.getEpochSecond();
		}
		return 0L;
	}

	private static int number(Object value) {
		return value instanceof Number n ? n.intValue() : 0;
	}

}