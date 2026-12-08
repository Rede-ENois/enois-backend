package com.socialcoisa.rede.deception;

import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Configuração da camada de deception. Os decoys vêm do mundo sintético determinístico
 * ({@link DecoyWorld}) e das famílias ({@link DecoyFamilies}); a configuração decide o prefixo, os
 * caminhos legados da lista, o rate limit, o tar-pit, os experimentos e onde os registros ficam.
 *
 * <p>Tudo é desligado por padrão: os testes de rota existentes não devem tocar em decoys, e um
 * ambiente que não configurou nada continua respondendo 404 para caminho comum.</p>
 *
 * @param enabled liga a camada; desligada, o comportamento é o de antes (404 do roteador/fallback)
 * @param basePath prefixo dos decoys modernos (`/deception/admin`, `/deception/api/...`)
 * @param legacyDecoys caminhos "legados" genéricos além do pacote embutido (lista)
 * @param traps catálogo de payloads de família simples (compatibilidade), por família
 * @param trapFamily família simples ativa; vazio = nenhuma
 * @param rateLimit acessos por origem a decoys por janela (leitura e escrita)
 * @param rateLimitJanela tamanho da janela do rate limit
 * @param maxBodyBytes teto do corpo guardado por evento
 * @param atrasoMs espera (tar-pit) antes de responder um decoy
 * @param retention quanto tempo os eventos e as apresentações de canário ficam
 * @param maxEvents teto de eventos retidos (memória e arquivo)
 * @param pastaEventos pasta dos eventos (`<pasta>/eventos.jsonl`)
 * @param carregaNoBoot lê os arquivos e retoma a cadeia no start
 * @param pastaCofre pasta do cofre (canários e experimentos), padrão `<pasta-eventos>/cofre`
 * @param experimentos liga o experimento de canários; desligado = decoys sem canário, e só a
 * exposição acidental de canário antigo é registrada. Tem default próprio (`RedeApplication`),
 * porque o import do catálogo de payloads fixaria o valor padrão do record antes do teste.
 * @param experimentoEstrategias estratégias ({@link TrapStrategy}) ligadas; vazio = todas
 * @param experimentoVariantes variantes ligadas (1–3); vazio = todas
 * @param experimentoRevisao mecanismo de apresentação (`json-campo`, `comentario`, `metadado`,
 * `cabecalho`, `markdown`, `aviso`, `diagnostico`); vazio = todas
 * @param experimentoAmostra fração dos acessos que recebe canário (1.0 = todos, sem estado global)
 * @param canariosAtivos quantos canários já apresentados seguem valendo (teto de memória)
 * @param coberturaLacunas serve 200 (camada) para caminhos de scanner hoje atendidos pelo fallback
 * @param pastaExperimentos pasta dos relatórios do laboratório (fora de src)
 * @param llmUrl endpoint compatível com a API de chat da Ollama usada pelo laboratório
 * @param llmModelos modelos do laboratório separados por vírgula (só rodam quando pedidos)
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
		@DefaultValue("true") boolean carregaNoBoot,
		@DefaultValue("") String pastaCofre,
		@DefaultValue List<String> experimentoEstrategias,
		@DefaultValue List<Integer> experimentoVariantes,
		@DefaultValue List<String> experimentoRevisao,
		@DefaultValue("1.0") double experimentoAmostra,
		@DefaultValue("200") int canariosAtivos,
		@DefaultValue("true") boolean coberturaLacunas,
		@DefaultValue("data/deception/experimentos") String pastaExperimentos,
		@DefaultValue("http://localhost:11434") String llmUrl,
		@DefaultValue("") String llmModelos) {

	public DeceptionSettings {
		legacyDecoys = legacyDecoys == null ? List.of() : List.copyOf(legacyDecoys);
		traps = traps == null ? Map.of() : new LinkedHashMap<>(traps);
		experimentoEstrategias = experimentoEstrategias == null ? List.of() : List.copyOf(experimentoEstrategias);
		experimentoVariantes = experimentoVariantes == null ? List.of() : List.copyOf(experimentoVariantes);
		experimentoRevisao = experimentoRevisao == null ? List.of() : List.copyOf(experimentoRevisao);
		basePath = normaliza(basePath);
		pastaEventos = emBranco(pastaEventos) ? "data/deception" : pastaEventos.trim();
		pastaCofre = emBranco(pastaCofre) ? Path.of(pastaEventos, "cofre").toString() : pastaCofre.trim();
		pastaExperimentos = emBranco(pastaExperimentos) ? "data/deception/experimentos" : pastaExperimentos.trim();
		experimentoAmostra = Math.max(0.0, Math.min(1.0, experimentoAmostra));
	}

	/** O arquivo dos eventos: `<pasta-eventos>/eventos.jsonl`. */
	public Path diretorio() {
		return Path.of(pastaEventos, "eventos.jsonl");
	}

	/** O arquivo das apresentações de canário: `<pasta-cofre>/canarios.jsonl`. */
	public Path arquivoCanarios() {
		return Path.of(pastaCofre, "canarios.jsonl");
	}

	/** Família de trap simples configurada, ou null quando não há. */
	public PayloadPrompt trap() {
		if (trapFamily == null || trapFamily.isBlank()) {
			return null;
		}
		String payload = traps.get(trapFamily);
		return payload == null ? null : new PayloadPrompt(trapFamily, payload);
	}

	private static boolean emBranco(String value) {
		return value == null || value.isBlank();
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