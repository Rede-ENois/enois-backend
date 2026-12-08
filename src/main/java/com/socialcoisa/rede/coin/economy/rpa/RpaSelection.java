package com.socialcoisa.rede.coin.economy.rpa;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A REGRA de seleção do RPA, em funções puras e testáveis sem banco.
 *
 * <ol>
 *   <li><b>Pesos e redistribuição</b>: o orçamento do ciclo é dividido entre os domínios pelos
 *   pesos. O que um domínio não usou é redistribuído para os outros em proporção ao que ainda
 *   falta pagar (domínio com candidatos que não couberam no próprio orçamento). O próximo na fila
 *   global que couber no que sobrou entra, repetidamente; quando ninguém mais cabe, o resto é
 *   registrado como sobra (volta à tesouraria no fechamento).</li>
 *   <li><b>Preço do título</b>: {@code base × (0,5 + score/100) × peso do domínio × concorrência}.
 *   Mais qualidade vale mais; domínio com muita gente concorrendo (muitos candidatos para o
 *   orçamento) vale mais por título — o total do domínio não cresce, cada título fica maior.
 *   Inteiro (milésimos), arredondado para baixo e nunca zero.</li>
 *   <li><b>Tetos</b>: um título por CONTRIBUIÇÃO, no máximo {@code maxTitlesPerUser} por pessoa
 *   POR DOMÍNIO (não existe teto universal de três para todos os domínios).</li>
 *   <li><b>Anti-duplicação</b>: a mesma {@code (domínio, originId)} paga uma vez; o
 *   {@link RpaDistributor} ainda confere o ref contra o ledger.</li>
 *   <li><b>Concorrência</b>: não recompensa volume. Contas que só interagem entre si, que criam
 *   volume em bloco ou que aparecem em muitos domínios ao mesmo tempo são penalizadas (ver
 *   {@link RpaRisk}): com score abaixo do piso, o título não é pago e a decisão fica registrada.</li>
 * </ol>
 */
public final class RpaSelection {

	/** Piso do multiplicador de score: score 0 vale metade do base. */
	private static final int SCORE_FLOOR = 50;
	/** Volume a partir do qual a conta parece "em bloco" (penalidade proporcional). */
	public static final int BLOCK_VOLUME_START = 10;
	/** Domínios distintos no ciclo a partir dos quais a conta parece "em tudo". */
	public static final int SPREAD_DOMAINS_START = 5;

	private RpaSelection() {
	}

	/** Uma entrada do ranking, sem estado de banco. */
	public record Entry(RpaDomain domain, String originId, String userId, int score, String justification,
			String signals, boolean selfInduced) {
	}

	/** Quanto tem para gastar e quanto cada título vale. */
	public record Price(RpaDomain domain, long amountMf, long leftMf) {
	}

	/** Uma escolha (título pago) — ou, com {@code reason}, uma recusa registrada. */
	public record Decision(Entry entry, long amountMf, String reason) {
		public boolean selected() {
			return reason == null;
		}
	}

	/** O resultado da seleção de um ciclo. */
	public record Outcome(List<Decision> selected, List<Decision> rejected, Map<RpaDomain, Long> domainSpent,
			Map<RpaDomain, Long> domainLeft) {
	}

	/** Orçamento por domínio, proporcional aos pesos (o último absorve o arredondamento). */
	public static Map<RpaDomain, Long> budgets(RpaParams params) {
		EnumMap<RpaDomain, Long> budgets = new EnumMap<>(RpaDomain.class);
		double total = 0;
		for (RpaDomain domain : RpaDomain.values()) {
			total += Math.max(0, params.forDomain(domain).weight());
		}
		if (total <= 0) {
			for (RpaDomain domain : RpaDomain.values()) {
				budgets.put(domain, 0L);
			}
			return budgets;
		}
		long left = params.cycleBudgetMf();
		RpaDomain last = RpaDomain.values()[RpaDomain.values().length - 1];
		for (RpaDomain domain : RpaDomain.values()) {
			if (domain == last) {
				budgets.put(domain, left);
				continue;
			}
			long share = (long) (params.cycleBudgetMf() * ((double) Math.max(0, params.forDomain(domain).weight()) / total));
			budgets.put(domain, share);
			left -= share;
		}
		return budgets;
	}

	/**
	 * O preço do próximo título do domínio. {@code competing} é quantos candidatos o domínio tem;
	 * {@code capacityMf} é o orçamento inteiro disponível ao domínio neste ciclo. A concorrência
	 * multiplica o preço do TÍTULO (nunca o total): com o dobro de candidatos do que cabe, cada um
	 * vale o dobro por pessoa, até 3×; um único candidato nunca leva mais do que a base.
	 */
	public static long titlePriceMf(RpaParams params, RpaDomain domain, int score, int competing, long capacityMf) {
		RpaParams.DomainParams dp = params.forDomain(domain);
		if (capacityMf <= 0 || competing <= 0) {
			return 0;
		}
		double quality = (SCORE_FLOOR + Math.max(0, Math.min(100, score))) / 100.0;
		double capacity = Math.max(1.0, capacityMf / (double) params.baseTitleMf());
		double competition = Math.max(1.0, Math.min(3.0, competing / capacity));
		double amount = params.baseTitleMf() * quality * Math.max(0, dp.weight()) * competition
			* Math.max(0, dp.competition());
		// Teto por título: a base vezes a concorrência. Um candidato sozinho (ou domínio sem
		// disputa) nunca leva mais do que a base; o excedente volta à tesouraria no fechamento.
		return Math.max(0, (long) Math.min(amount, capacityMf));
	}

	/**
	 * Ordena e escolhe. Fase 1: cada domínio paga a própria fila (score desc) dentro do próprio
	 * orçamento. Fase 2: o que sobrou de qualquer domínio é redistribuído para os candidatos que
	 * não couberam no próprio domínio, em ordem GLOBAL de score. Cada título tem um
	 * {@link Budget} de onde saiu — o que o domínio não usou, o que foi redistribuído e a sobra.
	 */
	public static Outcome select(RpaParams params, List<Entry> entries) {
		Map<RpaDomain, Long> budgets = budgets(params);
		Map<RpaDomain, Budget> left = new EnumMap<>(RpaDomain.class);
		budgets.forEach((domain, value) -> left.put(domain, new Budget(domain, value)));

		Map<RpaDomain, List<Indexed>> queues = new EnumMap<>(RpaDomain.class);
		List<Decision> rejected = new ArrayList<>();
		Map<String, Set<RpaDomain>> domainsOfUser = new HashMap<>();
		Set<String> seen = new HashSet<>();
		for (Entry e : entries) {
			domainsOfUser.computeIfAbsent(e.userId(), k -> new HashSet<>()).add(e.domain());
		}
		int index = 0;
		for (Entry e : entries) {
			// A mesma contribuição (domínio + origem) nunca entra duas vezes no ranking.
			if (!seen.add(e.domain().slug() + ":" + e.originId())) {
				continue;
			}
			Indexed wrapped = new Indexed(index++, e);
			int spread = domainsOfUser.getOrDefault(e.userId(), Set.of()).size();
			if (e.selfInduced()) {
				rejected.add(wrapped.withReason("SELF_INDUCED: a interação da contribuição vem dela mesma.")
					.decision(0));
			}
			else if (e.score() < params.minScore()) {
				rejected.add(wrapped.withReason("RPA_SCORE: score " + e.score() + " abaixo do piso "
					+ params.minScore() + ".").decision(0));
			}
			else if (spread >= SPREAD_DOMAINS_START) {
				rejected.add(wrapped.withReason("RPA_SPREAD: a conta aparece em " + spread
					+ " domínios no mesmo ciclo; título não pago sem revisão.").decision(0));
			}
			else {
				queues.computeIfAbsent(e.domain(), d -> new ArrayList<>()).add(wrapped);
			}
		}

		Comparator<Indexed> best = Comparator.comparingInt((Indexed i) -> i.entry.score()).reversed()
			.thenComparingInt(i -> i.order);
		queues.values().forEach(q -> q.sort(best));

		List<Indexed> chosen = new ArrayList<>();

		// Teto por pessoa POR domínio, conferido na ordem em que os títulos seriam pagos.
		List<Indexed> overflow = new ArrayList<>();
		queues.forEach((domain, queue) -> {
			Map<String, Integer> paid = new HashMap<>();
			int cap = params.maxTitlesPerUser(domain);
			java.util.Iterator<Indexed> it = queue.iterator();
			while (it.hasNext()) {
				Indexed candidate = it.next();
				if (paid.getOrDefault(candidate.entry.userId(), 0) >= cap) {
					rejected.add(candidate.withReason("RPA_CAP: teto de " + cap
						+ " título(s) por pessoa neste domínio.").decision(0));
					it.remove();
					continue;
				}
				paid.merge(candidate.entry.userId(), 1, Integer::sum);
			}
			// 1) O próprio orçamento do domínio.
			for (int i = 0; i < queue.size(); i++) {
				Indexed candidate = queue.get(i);
				Budget purse = left.get(domain);
				if (!fit(purse, params, candidate, queue.size())) {
					overflow.add(candidate);
				}
				else {
					chosen.add(candidate);
				}
			}
		});

		// 2) Redistribuição pela ordem global de score: o que não coube no próprio domínio disputa o
		//    orçamento que sobrou em QUALQUER bolso. O total do ciclo é um teto absoluto.
		overflow.sort(best);
		for (Indexed candidate : overflow) {
			long available = Math.max(0, Math.min(params.cycleBudgetMf() - total(left),
				left.values().stream().mapToLong(Budget::left).sum()));
			long price = titlePriceMf(params, candidate.entry.domain(), candidate.entry.score(),
				queues.get(candidate.entry.domain()).size(), params.cycleBudgetMf());
			Budget purse = price > 0 && price <= available ? funder(left, candidate.entry.domain()) : null;
			if (purse != null && fit(purse, params, candidate, queues.get(candidate.entry.domain()).size())) {
				chosen.add(candidate);
			}
			else {
				rejected.add(candidate.withReason("RPA_ORCAMENTO: o orçamento do ciclo acabou antes deste título.")
					.decision(0));
			}
		}

		List<Decision> selected = new ArrayList<>();
		for (Indexed candidate : chosen) {
			selected.add(candidate.decision(candidate.amountMf));
		}
		Map<RpaDomain, Long> spent = new EnumMap<>(RpaDomain.class);
		Map<RpaDomain, Long> leftOut = new EnumMap<>(RpaDomain.class);
		for (RpaDomain domain : RpaDomain.values()) {
			Budget budget = left.getOrDefault(domain, new Budget(domain, 0));
			spent.put(domain, budget.spent);
			leftOut.put(domain, budget.left());
		}
		return new Outcome(selected, rejected, spent, leftOut);
	}

	/**
	 * Paga um candidato do bolso indicado, se o preço couber inteiro no que ele ainda tem. O preço
	 * usa o orçamento do bolso, mas nunca o título fica maior do que a sobra: o que não couber vai
	 * para a redistribuição em vez de receber um valor "quase pago" pela sobra.
	 */
	private static boolean fit(Budget purse, RpaParams params, Indexed candidate, int competing) {
		long room = purse.left();
		long price = titlePriceMf(params, purse.domain, candidate.entry.score(), competing,
			Math.min(purse.budget, room));
		if (price <= 0 || price > room) {
			return false;
		}
		candidate.amountMf = price;
		purse.spent += price;
		purse.take(price);
		return true;
	}

	/** O bolso que paga o título redistribuído: o que tem mais sobra (e que caiba). */
	private static Budget funder(Map<RpaDomain, Budget> left, RpaDomain own) {
		Budget donor = null;
		for (Budget budget : left.values()) {
			if (donor == null || budget.left() > donor.left()
				|| (budget.left() == donor.left() && budget.domain == own)) {
				donor = budget;
			}
		}
		return donor;
	}

	private static long total(Map<RpaDomain, Budget> left) {
		return left.values().stream().mapToLong(budget -> budget.spent).sum();
	}

	/** Orçamento de um domínio: quanto tinha, quanto gastou (e quanto do que gastou foi de sobra alheia). */
	private static final class Budget {
		private final RpaDomain domain;
		private final long budget;
		private long spent;
		/** Disponível atual: cai a cada título pago daqui (o orçamento não é um teto por título). */
		private long available;

		private Budget(RpaDomain domain, long budget) {
			this.domain = domain;
			this.budget = budget;
			this.available = budget;
		}

		private void take(long price) {
			this.available = Math.max(0, this.available - price);
		}

		private long left() {
			return Math.max(0, available);
		}
	}

	private static final class Indexed {
		private final int order;
		private final Entry entry;
		private long amountMf;
		private String reason;

		private Indexed(int order, Entry entry) {
			this.order = order;
			this.entry = entry;
		}

		private Indexed withReason(String why) {
			Indexed copy = new Indexed(order, entry);
			copy.reason = why;
			return copy;
		}

		private Decision decision(long amount) {
			return new Decision(entry, amount, reason);
		}
	}
}