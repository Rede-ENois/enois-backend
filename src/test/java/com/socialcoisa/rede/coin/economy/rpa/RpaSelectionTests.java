package com.socialcoisa.rede.coin.economy.rpa;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.coin.economy.rpa.RpaSelection.Entry;
import com.socialcoisa.rede.coin.economy.rpa.RpaSelection.Outcome;

/**
 * A regra de seleção do RPA sem banco: orçamento por domínio, redistribuição, preço pelo score,
 * teto por pessoa POR domínio (não há teto universal de três), anti-duplicação e piso de score.
 */
class RpaSelectionTests {

	private static Entry entry(RpaDomain domain, String origin, String user, int score) {
		return new Entry(domain, origin, user, score, "justificativa", "sinais", false);
	}

	private static long spent(Outcome outcome) {
		return outcome.selected().stream().mapToLong(RpaSelection.Decision::amountMf).sum();
	}

	@Test
	void orcamentoFicaDentroDoTotalDoCiclo() {
		RpaParams params = new RpaParams(100_000, 10_000, 40, 3, null);
		List<Entry> entries = new ArrayList<>();
		for (int i = 0; i < 50; i++) {
			entries.add(entry(RpaDomain.PUBLICATIONS, "p" + i, "u" + i, 90));
			entries.add(entry(RpaDomain.COMMENTS, "c" + i, "v" + i, 90));
		}
		Outcome outcome = RpaSelection.select(params, entries);
		assertThat(spent(outcome)).isLessThanOrEqualTo(params.cycleBudgetMf());
		assertThat(outcome.selected()).isNotEmpty();
	}

	@Test
	void tituloValeMaisComMelhorScoreEComMaisConcorrencia() {
		RpaParams params = RpaParams.initial();
		long low = RpaSelection.titlePriceMf(params, RpaDomain.PUBLICATIONS, 40, 1, 1_000_000);
		long high = RpaSelection.titlePriceMf(params, RpaDomain.PUBLICATIONS, 90, 1, 1_000_000);
		assertThat(high).isGreaterThan(low);
		// Mesma qualidade, mas com muita concorrência para o orçamento: título maior (o total não muda).
		long crowded = RpaSelection.titlePriceMf(params, RpaDomain.PUBLICATIONS, 90, 40, 100_000);
		assertThat(crowded).isGreaterThan(high);
		// Nunca passa do que o bolso ainda tem.
		assertThat(crowded).isLessThanOrEqualTo(100_000);
	}

	@Test
	void cadaDominioTemOTetoDaPessoaEDominiosDiferentesNaoSeSobrepem() {
		RpaParams params = new RpaParams(10_000_000, 1_000, 40, 2, null);
		List<Entry> entries = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			entries.add(entry(RpaDomain.PUBLICATIONS, "p" + i, "alice", 80 - i));
		}
		// Dois domínios diferentes: o teto é POR domínio — não há um teto universal de três.
		entries.add(entry(RpaDomain.COMMENTS, "c1", "alice", 70));
		entries.add(entry(RpaDomain.COMMENTS, "c2", "alice", 70));
		Outcome outcome = RpaSelection.select(params, entries);
		long inPublications = outcome.selected().stream()
			.filter(d -> d.entry().domain() == RpaDomain.PUBLICATIONS).count();
		long inComments = outcome.selected().stream()
			.filter(d -> d.entry().domain() == RpaDomain.COMMENTS).count();
		assertThat(inPublications).isEqualTo(2);
		assertThat(inComments).isEqualTo(2);
		assertThat(outcome.rejected()).anyMatch(d -> d.reason().startsWith("RPA_CAP"));
	}

	@Test
	void scoreAbaixoDoPisoNaoPagaMasFicaRegistrado() {
		RpaParams params = RpaParams.initial();
		Outcome outcome = RpaSelection.select(params, List.of(entry(RpaDomain.PUBLICATIONS, "p1", "u1", 10)));
		assertThat(outcome.selected()).isEmpty();
		assertThat(outcome.rejected()).extracting(RpaSelection.Decision::reason)
			.allMatch(r -> r.startsWith("RPA_SCORE"));
	}

	@Test
	void contribuicaoAutoInduzidaNaopaga() {
		RpaParams params = RpaParams.initial();
		Entry self = new Entry(RpaDomain.COMMENTS, "c1", "u1", 90, "", "", true);
		Outcome outcome = RpaSelection.select(params, List.of(self));
		assertThat(outcome.selected()).isEmpty();
		assertThat(outcome.rejected()).singleElement()
			.extracting(RpaSelection.Decision::reason).asString().startsWith("SELF_INDUCED");
	}

	@Test
	void sobraDeUmDominioRedistribuiParaOutro() {
		// Orçamento só para publicações e comentários: comentários não têm candidatos, o orçamento
		// dele fica livre e as publicações que não couberam entram nele.
		RpaParams params = new RpaParams(200_000, 10_000, 40, 5,
			java.util.Map.of(RpaDomain.COMMENTS, new RpaParams.DomainParams(1.0, 1.0, 5)));
		List<Entry> entries = new ArrayList<>();
		for (int i = 0; i < 40; i++) {
			entries.add(entry(RpaDomain.PUBLICATIONS, "p" + i, "u" + i, 95));
		}
		Outcome outcome = RpaSelection.select(params, entries);
		long publicationsBudget = RpaSelection.budgets(params).get(RpaDomain.PUBLICATIONS);
		// Publicações sozinhas não comportam o mesmo tanto: a sobra de comentários (sem candidatos)
		// pagou títulos que não caberiam no orçamento só de publicações.
		assertThat(outcome.domainSpent().get(RpaDomain.COMMENTS)).isGreaterThan(0);
		assertThat(outcome.selected()).extracting(d -> d.entry().domain()).contains(RpaDomain.PUBLICATIONS);
		assertThat(outcome.domainLeft().get(RpaDomain.COMMENTS)).isLessThan(
			RpaSelection.budgets(params).get(RpaDomain.COMMENTS));
		// ...sem nunca passar do total do ciclo; o resto volta à tesouraria.
		assertThat(spent(outcome)).isGreaterThan(publicationsBudget);
		assertThat(spent(outcome)).isLessThanOrEqualTo(params.cycleBudgetMf());
	}

	@Test
	void mesmaContribuicaoNaoEntraDuasVezes() {
		RpaParams params = RpaParams.initial();
		Entry a = entry(RpaDomain.PUBLICATIONS, "mesmo", "u1", 80);
		Outcome outcome = RpaSelection.select(params, List.of(a, a));
		assertThat(outcome.selected()).hasSize(1);
	}

	@Test
	void candidatoUnicoNaoLevaOOrcamentoInteiro() {
		RpaParams params = new RpaParams(200_000, 10_000, 40, 3, null);
		Outcome outcome = RpaSelection.select(params, List.of(entry(RpaDomain.PUBLICATIONS, "p1", "u1", 100)));
		// Sem disputa, o título vale no máximo a base (10 × qualidade 1,5 = 15 faíscas), nunca o
		// orçamento do ciclo inteiro.
		assertThat(outcome.selected()).singleElement()
			.extracting(RpaSelection.Decision::amountMf).isEqualTo(15_000L);
		assertThat(spent(outcome)).isLessThan(params.cycleBudgetMf());
	}

	@Test
	void contaEmMuitosDominiosNoMesmoCicloNaoPagaSemRevisao() {
		RpaParams params = new RpaParams(10_000_000, 1_000, 40, 5, null);
		List<Entry> entries = new ArrayList<>();
		for (RpaDomain domain : RpaDomain.values()) {
			entries.add(entry(domain, "o-" + domain, "spread", 90));
		}
		Outcome outcome = RpaSelection.select(params, entries);
		assertThat(outcome.selected()).isEmpty();
		assertThat(outcome.rejected()).allMatch(d -> d.reason().startsWith("RPA_SPREAD"));
	}

	@Test
	void paramsSobrevivemAoJsonERejeitamValoresInvalidos() {
		tools.jackson.databind.ObjectMapper json = new tools.jackson.databind.ObjectMapper();
		RpaParams initial = RpaParams.initial();
		RpaParams back = RpaParams.fromJson(json, initial.toJson(json));
		assertThat(back.cycleBudgetMf()).isEqualTo(initial.cycleBudgetMf());
		assertThat(back.maxTitlesPerUser(RpaDomain.COMMENTS)).isEqualTo(initial.maxTitlesPerUser(RpaDomain.COMMENTS));
		assertThat(back.maxTitlesPerUser(RpaDomain.COMMENTS)).isNotEqualTo(back.maxTitlesPerUser(
			RpaDomain.PUBLICATIONS));
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> new RpaParams(-1, 1_000, 40, 3, null))
			.isInstanceOf(com.socialcoisa.rede.shared.web.ApiException.class);
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> new RpaParams(1_000, 1_000, 101, 3, null))
			.isInstanceOf(com.socialcoisa.rede.shared.web.ApiException.class);
	}
}