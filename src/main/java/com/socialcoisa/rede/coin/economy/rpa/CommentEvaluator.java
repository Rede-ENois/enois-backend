package com.socialcoisa.rede.coin.economy.rpa;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Comentários: vale quem conversa (resposta a outra pessoa, comentário com conteúdo), não quem
 * espalha "primeiro". O score soma TEXTO (tamanho útil), RESPOSTA (comentar em resposta é
 * conversa) e RECIPROCIDADE (o post é do autor e ele respondeu de volta? conversa de verdade).
 * Quando um post tem os comentários quase todos da mesma pessoa, o domínio é fabricado e o
 * título não é pago ({@link RpaRisk}). Curtidas em comentário não entram.
 */
@Component
@Transactional(readOnly = true)
class CommentEvaluator implements RpaDomainEvaluator {

	private final JdbcTemplate jdbc;

	CommentEvaluator(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public RpaDomain domain() {
		return RpaDomain.COMMENTS;
	}

	@Override
	public List<Contribution> evaluate(RpaWindow window) {
		List<Map<String, Object>> rows = jdbc.queryForList("select c.id, c.author_id, c.post_id, c.parent_comment_id, "
			+ "(select pc.author_id from comments pc where pc.id = c.parent_comment_id) as parent_author, "
			+ "length(c.content) as len, c.created_at, "
			+ "(select count(distinct o.author_id) from comments o where o.post_id = c.post_id "
			+ "and o.author_id <> c.author_id) as others, "
			+ "(select count(*) from comments s where s.post_id = c.post_id) as post_comments, "
			+ "(select count(*) from comments s where s.post_id = c.post_id and s.author_id = c.author_id) as mine "
			+ "from comments c join posts p on p.id = c.post_id where p.status = 'ACTIVE' "
			+ "and c.created_at >= ? and c.created_at < ?", window.fromTimestamp(),
			window.toTimestamp());
		List<Contribution> out = new ArrayList<>();
		for (Map<String, Object> row : rows) {
			String author = (String) row.get("author_id");
			if (author == null) {
				continue;
			}
			int len = number(row.get("len"));
			int postComments = Math.max(1, number(row.get("post_comments")));
			int mine = number(row.get("mine"));
			double share = mine / (double) postComments;
			int text = len < 15 ? 0 : len < 60 ? 20 : len < 160 ? 35 : 45;
			int reply = row.get("parent_comment_id") != null ? 15 : 0;
			int reciprocity = postComments > 1 && share <= 0.5 ? 20 : 0;
			int others = number(row.get("others"));
			int engagement = Math.min(30, 15 * others);
			int score = Math.min(100, text + reply + reciprocity + engagement);
			String signals = "len=" + len + ",reply=" + (reply > 0) + ",others=" + others + ",share=" + String.format(
				java.util.Locale.ROOT, "%.2f", share);
			RpaDomainEvaluator.Signal context = new RpaDomainEvaluator.Signal(author, (String) row.get("parent_author"),
				PublicationEvaluator.epoch(row.get("created_at")));
			out.add(new Contribution((String) row.get("id"), author, score,
				"Comentário com conteúdo" + (reply > 0 ? " e resposta a outra pessoa" : "")
					+ (others > 0 ? " que gerou conversa" : "") + ".", signals, false, context));
		}
		return out;
	}

	private static int number(Object value) {
		return value instanceof Number n ? n.intValue() : 0;
	}
}