package com.socialcoisa.rede.coin.economy.rpa;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** Os sinais de auto-interação e volume artificial do RPA, sem banco. */
class RpaRiskTests {

	private static RpaRisk.Signal signal(String author, List<String> targets, long at, double share) {
		return new RpaRisk.Signal(author, targets, at, share);
	}

	@Test
	void interacaoDaPropriaContaMarcaAutoInteracao() {
		Map<String, RpaRisk.Verdict> verdicts = RpaRisk.evaluate(Map.of("c1",
			signal("u1", List.of("u1", "u2"), 0, 0.1)));
		assertThat(verdicts.get("c1").selfInduced()).isTrue();
		assertThat(verdicts.get("c1").signals()).contains("AUTO_INTERACAO");
	}

	@Test
	void dominioFabricadoMarcaFabricado() {
		Map<String, RpaRisk.Verdict> verdicts = RpaRisk.evaluate(Map.of("c1",
			signal("u1", List.of(), 0, 0.9)));
		assertThat(verdicts.get("c1").selfInduced()).isTrue();
		assertThat(verdicts.get("c1").signals()).contains("DOMINIO_FABRICADO");
	}

	@Test
	void pingPongEntreDuasContasMarcaAmbas() {
		Map<String, RpaRisk.Signal> context = Map.of(
			"a1", signal("alice", List.of("bob"), 1, 0.0),
			"a2", signal("alice", List.of("bob"), 2, 0.0),
			"a3", signal("alice", List.of("bob"), 3, 0.0),
			"b1", signal("bob", List.of("alice"), 1, 0.0),
			"b2", signal("bob", List.of("alice"), 2, 0.0),
			"b3", signal("bob", List.of("alice"), 3, 0.0));
		Map<String, RpaRisk.Verdict> verdicts = RpaRisk.evaluate(context);
		assertThat(verdicts.values()).allMatch(v -> v.signals().contains("PING_PONG"));
		assertThat(verdicts.values()).allMatch(RpaRisk.Verdict::selfInduced);
	}

	@Test
	void contribuicaoNormalNaoTemSinal() {
		Map<String, RpaRisk.Verdict> verdicts = RpaRisk.evaluate(Map.of("p1",
			signal("alice", List.of("bob", "carol"), 10, 0.2)));
		assertThat(verdicts.get("p1").selfInduced()).isFalse();
		assertThat(verdicts.get("p1").signals()).isEmpty();
	}

	@Test
	void volumeEmBlocoNaoBloqueiaMasFicaRegistrado() {
		Map<String, RpaRisk.Signal> context = new java.util.HashMap<>();
		for (int i = 0; i < 8; i++) {
			context.put("c" + i, signal("spammer", List.of(), 100 + i, 0.0));
		}
		Map<String, RpaRisk.Verdict> verdicts = RpaRisk.evaluate(context);
		assertThat(verdicts.values()).anyMatch(v -> v.signals().contains("VOLUME_EM_BLOCO"));
		assertThat(verdicts.values()).noneMatch(RpaRisk.Verdict::selfInduced);
	}
}