package com.socialcoisa.rede.deception;

import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Configuração da camada de deception. A lista de decoys é central: rota nova entra aqui (e no
 * `application.properties`, ou no perfil de cada ambiente) e o filtro passa a servi-la.
 *
 * <p>Tudo é desligado por padrão em teste: os testes de rota existentes não devem tocar em
 * decoys, e um ambiente que não configurou nada continua respondendo 404 para caminho comum.</p>
 *
 * @param enabled liga a camada; desligada, o comportamento é o de antes (404 do roteador/fallback)
 * @param basePath prefixo dos decoys modernos (`/deception/admin`, `/deception/api/...`)
 * @param legacyDecoys caminhos "legados" (procurados por scanners: `/wp-admin`, `/.env`, ...)
 * @param traps catálogo de payloads de LLM trap, por família
 * @param trapFamily família ativa; vazio = nenhuma (respostas apenas simulam o recurso)
 * @param rateLimit janela em que uma origem pode bater em decoys antes de receber 429
 * @param rateLimitJanela tamanho da janela do rate limit
 * @param maxBodyBytes teto do corpo guardado por evento (nunca o corpo inteiro além disto)
 * @param retention quanto tempo os eventos ficam na memória/arquivo (aplicada ao ler no boot)
 * @param maxEvents teto de eventos retidos (memória e arquivo)
 * @param pastaEventos pasta do arquivo de eventos (`<pasta>/eventos.jsonl`)
 * @param carregaNoBoot lê o arquivo e retoma a cadeia no start (desligado só em teste)
 */
@org.springframework.boot.context.properties.ConfigurationProperties("rede.deception")
public record DeceptionSettings(
		@DefaultValue("false") boolean enabled,
		@DefaultValue("/deception") String basePath,
		@DefaultValue List<String> legacyDecoys,
		@DefaultValue Map<String, String> traps,
		@DefaultValue("") String trapFamily,
		@DefaultValue("20") int rateLimit,
		@DefaultValue("PT1M") Duration rateLimitJanela,
		@DefaultValue("2048") int maxBodyBytes,
		@DefaultValue("120") int atrasoMs,
		@DefaultValue("P7D") Duration retention,
		@DefaultValue("5000") int maxEvents,
		@DefaultValue("data/deception") String pastaEventos,
		@DefaultValue("true") boolean carregaNoBoot) {

	public DeceptionSettings {
		legacyDecoys = legacyDecoys == null ? List.of() : List.copyOf(legacyDecoys);
		traps = traps == null ? Map.of() : new LinkedHashMap<>(traps);
		basePath = normaliza(basePath);
		pastaEventos = pastaEventos == null || pastaEventos.isBlank() ? "data/deception" : pastaEventos.trim();
	}

	/** O arquivo dos eventos: `<pasta-eventos>/eventos.jsonl`. */
	public Path diretorio() {
		return Path.of(pastaEventos, "eventos.jsonl");
	}

	/** Família de trap configurada para esta rota, ou null quando não há trap ativo. */
	public PayloadPrompt trap() {
		if (trapFamily == null || trapFamily.isBlank()) {
			return null;
		}
		String payload = traps.get(trapFamily);
		return payload == null ? null : new PayloadPrompt(trapFamily, payload);
	}

	private static String normaliza(String value) {
		if (value == null || value.isBlank() || value.equals("/")) {
			return "";
		}
		String limpo = value.trim();
		if (!limpo.startsWith("/")) {
			limpo = "/" + limpo;
		}
		return limpo.endsWith("/") ? limpo.substring(0, limpo.length() - 1) : limpo;
	}
}