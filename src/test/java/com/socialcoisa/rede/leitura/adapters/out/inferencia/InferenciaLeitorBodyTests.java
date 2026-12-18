package com.socialcoisa.rede.leitura.adapters.out.inferencia;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** O leitor de intenção usa o mesmo provedor da moderação: o corpo precisa seguir o mesmo contrato. */
class InferenciaLeitorBodyTests {

	@Test
	void comEsforcoDeRaciocinioATemperaturaSaiDoCorpo() {
		// temperature + reasoning_effort juntos sao recusados com 422 pelo provedor.
		var corpo = InferenciaLeitor.body("moonshotai/kimi-k3.1-pro", "s", "u", "low");

		assertThat(corpo).containsEntry("reasoning_effort", "low").doesNotContainKey("temperature");
		assertThat(corpo).containsEntry("model", "moonshotai/kimi-k3.1-pro");
	}

	@Test
	void oOrcamentoDeSaidaAcompanhaORaciocinio() {
		assertThat(InferenciaLeitor.body("moonshotai/kimi-k3.1-pro", "s", "u", "low", 16384))
			.containsEntry("max_tokens", 16384).containsEntry("reasoning_effort", "low");
	}

	@Test
	void semEsforcoATemperaturaZeroContinuaDeterministica() {
		var corpo = InferenciaLeitor.body("qualquer", "s", "u", "");

		assertThat(corpo).containsEntry("temperature", 0.0).doesNotContainKey("reasoning_effort");
	}
}
