package com.socialcoisa.rede.deception;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * A configuração da camada para os testes de unidade: ligada, sem atraso, arquivos na pasta do
 * teste e sem caminhos legados extras (os do pacote embutido continuam valendo).
 */
final class DeceptionConfigurationTestSupport {

	private DeceptionConfigurationTestSupport() {
	}

	static DeceptionSettings settings(Path pasta) {
		return new DeceptionSettings(true, "/deception", List.of(), Map.of(), "", 100, Duration.ofMinutes(1), 2048,
			0, Duration.ofDays(7), 5000, pasta.toString(), false, pasta.resolve("cofre").toString(),
			List.of(), List.of(), List.of(), 1.0, 200, true, pasta.resolve("experimentos").toString(),
			"http://localhost:11434", "");
	}
}