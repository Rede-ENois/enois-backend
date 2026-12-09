package com.socialcoisa.rede.coin.economy.rpa;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Sinais de auto-interação e de volume artificial sobre as contribuições de um ciclo, em funções
 * puras. O avaliador descreve cada contribuição (autoria, alvos que ela interagiu, horário); aqui
 * se decide o que parece fabricado.
 *
 * <ul>
 *   <li><b>Ping-pong</b>: autor e alvo de uma contribuição são, entre si, os autores de pelo menos
 *   {@link #PING_PONG_EDGES} contribuições no ciclo (só interagem um com o outro).</li>
 *   <li><b>Auto-interação</b>: a contribuição conversa com a própria conta (comentário do autor
 *   no próprio post, resposta a si mesmo).</li>
 *   <li><b>Volume em bloco</b>: mais de {@link #BLOCK_WINDOW_COUNT} contribuições da mesma pessoa em
 *   {@link #BLOCK_WINDOW_SECONDS} segundos.</li>
 *   <li><b>Domínio fabricado</b>: a maioria das contribuições que compõem um título vem de uma única
 *   conta (ex.: comentários de um post todos da mesma pessoa).</li>
 * </ul>
 *
 * <p>Nada aqui bloqueia conta: a contribuição fica registrada como recusada e o admin revisa.</p>
 */
public final class RpaRisk {

	public static final int PING_PONG_EDGES = 3;
	public static final int BLOCK_WINDOW_COUNT = 6;
	public static final long BLOCK_WINDOW_SECONDS = 600;

	private RpaRisk() {
	}

	/**
	 * O que o avaliador precisa dizer sobre cada contribuição para o contexto de risco.
	 *
	 * @param authorId autoria
	 * @param interactedAuthors PESSOAS com quem a contribuição conversou (quem comentou/responder
	 * no post que ela publicou, a quem o comentário respondeu). Reagir não entra: reação é outra
	 * pessoa, não a mesma — só conta "a mesma pessoa sem parar".
	 * @param createdAt quando a contribuição aconteceu (para o volume em bloco)
	 * @param sameAuthorShare fração 0..1 das contribuições que COMPÕEM o título vindas do autor
	 */
	public record Signal(String authorId, List<String> interactedAuthors, long createdAtEpochSecond,
			double sameAuthorShare) {
		public Signal {
			interactedAuthors = interactedAuthors == null ? List.of() : List.copyOf(interactedAuthors);
		}
	}

	/** O resultado: um sinal legível por contribuição (vazio = nada suspeito). */
	public record Verdict(String authorId, boolean selfInduced, String signals) {
	}

	/** PENALIDADE aplicada ao score quando o domínio é fabricado (mesmo autor compõe o título). */
	public static final int FABRICATED_SCORE = 20;

	/** Avalia todas as contribuições de um ciclo. */
	public static Map<String, Verdict> evaluate(Map<String, Signal> byOrigin) {
		Map<String, Map<String, Integer>> edges = new HashMap<>();
		for (Signal s : byOrigin.values()) {
			for (String target : s.interactedAuthors()) {
				if (target.equals(s.authorId())) {
					continue;
				}
				edges.computeIfAbsent(s.authorId(), k -> new HashMap<>()).merge(target, 1, Integer::sum);
			}
		}
		Map<String, List<Long>> times = new HashMap<>();
		byOrigin.values().forEach(s -> times.computeIfAbsent(s.authorId(), k -> new ArrayList<>())
			.add(s.createdAtEpochSecond()));
		times.values().forEach(list -> list.sort(Long::compareTo));

		Map<String, Verdict> verdicts = new HashMap<>();
		byOrigin.forEach((origin, signal) -> {
			List<String> flags = new ArrayList<>();
			boolean selfInduced = false;
			boolean self = signal.interactedAuthors().contains(signal.authorId()) || signal.sameAuthorShare() >= 0.8;
			if (signal.interactedAuthors().contains(signal.authorId())) {
				flags.add("AUTO_INTERACAO");
				selfInduced = true;
			}
			if (signal.sameAuthorShare() >= 0.8) {
				flags.add("DOMINIO_FABRICADO");
				selfInduced = true;
			}
			if (pingPong(edges, signal.authorId(), signal.interactedAuthors())) {
				flags.add("PING_PONG");
				selfInduced = true;
			}
			if (inBlock(times.get(signal.authorId()), signal.createdAtEpochSecond())) {
				flags.add("VOLUME_EM_BLOCO");
			}
			verdicts.put(origin, new Verdict(signal.authorId(), selfInduced, String.join(",", flags)));
		});
		return verdicts;
	}

	private static boolean pingPong(Map<String, Map<String, Integer>> edges, String author, List<String> targets) {
		for (String target : targets) {
			int there = edges.getOrDefault(author, Map.of()).getOrDefault(target, 0);
			int back = edges.getOrDefault(target, Map.of()).getOrDefault(author, 0);
			if (there >= PING_PONG_EDGES && back >= PING_PONG_EDGES) {
				return true;
			}
		}
		return false;
	}

	private static boolean inBlock(List<Long> sorted, long moment) {
		if (sorted == null || sorted.size() < BLOCK_WINDOW_COUNT) {
			return false;
		}
		int from = 0;
		for (int to = 0; to < sorted.size(); to++) {
			while (sorted.get(to) - sorted.get(from) > BLOCK_WINDOW_SECONDS) {
				from++;
			}
			if (to - from + 1 >= BLOCK_WINDOW_COUNT && sorted.get(to) == moment) {
				return true;
			}
		}
		return false;
	}
}