package com.socialcoisa.rede.coin.economy.rpa;

import java.time.Instant;
import java.util.List;

/**
 * Um avaliador de domínio do RPA. Adicionar uma categoria de recompensa é adicionar um
 * {@code @Component} deste tipo (mais uma constante em {@link RpaDomain}): o núcleo
 * ({@link RpaDistributor}) não conhece nenhum domínio em particular.
 *
 * <p>O avaliador só LÊ o sistema existente e registra candidatos; quem paga, emite e limita é o
 * núcleo. Nenhum avaliador tem ledger próprio — a emissão é sempre a reserva do RPA no ledger.</p>
 */
public interface RpaDomainEvaluator {

	RpaDomain domain();

	/**
	 * As contribuições que se encerraram em {@code [from, to)}. O {@code originId} é a chave
	 * natural da contribuição (o post, o comentário...) e vira parte do ref do título, então a
	 * mesma contribuição nunca é paga duas vezes, nem em ciclos diferentes.
	 */
	List<Contribution> evaluate(RpaWindow window);

	/** O período de um ciclo em cálculo: {@code [from, to)}. */
	record RpaWindow(Instant from, Instant to) {
		public java.sql.Timestamp fromTimestamp() {
			return java.sql.Timestamp.from(from);
		}

		public java.sql.Timestamp toTimestamp() {
			return java.sql.Timestamp.from(to);
		}
	}

	/**
	 * Contexto de risco de uma contribuição (preenchido dentro de um domínio, quando há).
	 *
	 * @param interactedAuthors PESSOAS (autores) com quem a contribuição conversou — usado só
	 * para o ping-pong (as duas contas só conversam entre si)
	 */
	record Signal(String authorId, List<String> interactedAuthors, long createdAtEpochSecond,
			double sameAuthorShare) {
		Signal() {
			this(null, List.of(), 0L, 0.0);
		}

		/** Contribuição cujo único contexto é o autor e o horário. */
		Signal(String authorId, String interactedAuthor, long createdAtEpochSecond) {
			this(authorId, interactedAuthor == null ? List.of() : List.of(interactedAuthor), createdAtEpochSecond,
				0.0);
		}
	}

	/**
	 * Uma contribuição candidata a título. {@code signals} é legível e guardado na decisão
	 * (auditoria: por que aquilo foi visto).
	 *
	 * @param authorId quem receberia o título
	 * @param score 0–100, calculado pelo avaliador sobre qualidade (nunca sobre curtidas/views)
	 * @param selfInduced a contribuição forja interação (ping-pong, conta própria...) — paga nada e
	 * fica registrada como recusada
	 * @param occurredAt quando a contribuição aconteceu. Uma pessoa conta como "outra" só quando a
	 * interação dela veio DEPOIS da contribuição: como o ciclo lê o banco no fim, isso basta para
	 * excluir o próprio autor de "outra pessoa" sem depender de horário artificial do fixture.
	 */
	record Contribution(String originId, String authorId, int score, String justification, String signals,
			boolean selfInduced, Signal context, Instant occurredAt) {

		public Contribution(String originId, String authorId, int score, String justification, String signals,
				boolean selfInduced, Signal context) {
			this(originId, authorId, score, justification, signals, selfInduced, context,
				Instant.ofEpochSecond(context == null ? 0L : context.createdAtEpochSecond()));
		}

		public Contribution(String originId, String authorId, int score, String justification, String signals,
				boolean selfInduced) {
			this(originId, authorId, score, justification, signals, selfInduced,
				new Signal(authorId, List.of(), 0L, 0.0));
		}

		/** Contexto de risco vazio (o autor não declarou interações nem horário). */
		public Signal signal() {
			return new Signal(authorId, List.of(), 0L, 0.0);
		}

		public Contribution {
			if (originId == null || originId.isBlank()) {
				throw new IllegalArgumentException("originId obrigatório");
			}
			if (score < 0 || score > 100) {
				throw new IllegalArgumentException("score fora de 0..100");
			}
			signals = signals == null ? "" : signals.length() > 1000 ? signals.substring(0, 1000) : signals;
			justification = justification == null ? "" :
				justification.length() > 1000 ? justification.substring(0, 1000) : justification;
		}
	}
}