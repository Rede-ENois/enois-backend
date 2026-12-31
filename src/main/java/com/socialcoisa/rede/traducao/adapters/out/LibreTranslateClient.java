package com.socialcoisa.rede.traducao.adapters.out;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.traducao.application.TranslationEngine;
import com.socialcoisa.rede.traducao.domain.LanguageDetector;
import com.socialcoisa.rede.traducao.domain.Languages;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Cliente do LibreTranslate self-hosted (Argos/OpenNMT, AGPL-3.0) na rede interna.
 *
 * A chamada é feita pelo backend, nunca pelo navegador: assim nenhum texto do usuário vai para um
 * widget de terceiro e o endereço do motor não fica exposto. Desligado por padrão
 * ({@code rede.traducao.enabled=false}) — sem instância configurada a rota responde 503 e o front
 * mostra o aviso de indisponibilidade no lugar da tradução.
 */
@Component
public class LibreTranslateClient implements TranslationEngine {

	private static final Logger LOG = LoggerFactory.getLogger(LibreTranslateClient.class);

	private final ObjectMapper objectMapper;
	private final boolean enabled;
	private final String baseUrl;
	private final String apiKey;
	private final int timeoutSeconds;
	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

	public LibreTranslateClient(ObjectMapper objectMapper,
			@Value("${rede.traducao.enabled:false}") boolean enabled,
			@Value("${rede.traducao.base-url:http://libretranslate:5000}") String baseUrl,
			@Value("${rede.traducao.api-key:}") String apiKey,
			@Value("${rede.traducao.timeout-seconds:20}") int timeoutSeconds) {
		this.objectMapper = objectMapper;
		this.enabled = enabled;
		String trimmed = baseUrl == null ? "" : baseUrl.trim();
		this.baseUrl = trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
		this.apiKey = apiKey == null ? "" : apiKey.trim();
		this.timeoutSeconds = Math.max(1, timeoutSeconds);
	}

	@Override
	public boolean available() {
		return enabled && StringUtils.hasText(baseUrl);
	}

	@Override
	public String translate(String text, String sourceLanguage, String targetLanguage) {
		if (!available()) {
			throw new ApiException(503, "TRANSLATION_UNAVAILABLE",
				"A tradução de postagens não está habilitada neste ambiente.");
		}
		String target = Languages.toLibre(Languages.normalizeTarget(targetLanguage));
		String source = LanguageDetector.UNDETERMINED.equals(sourceLanguage) || !StringUtils.hasText(sourceLanguage)
			? "auto" : Languages.toLibre(Languages.normalizeTarget(sourceLanguage));
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("q", text);
		payload.put("source", source);
		payload.put("target", target);
		payload.put("format", "text");
		if (StringUtils.hasText(apiKey)) {
			payload.put("api_key", apiKey);
		}
		try {
			String body = objectMapper.writeValueAsString(payload);
			HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/translate"))
				.timeout(Duration.ofSeconds(timeoutSeconds))
				.header("Content-Type", "application/json")
				.header("Accept", "application/json")
				.header("User-Agent", "enois-traducao/1.0")
				.POST(HttpRequest.BodyPublishers.ofString(body))
				.build();
			HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() / 100 != 2) {
				LOG.warn("LibreTranslate respondeu {}", response.statusCode());
				throw new ApiException(502, "TRANSLATION_FAILED",
					"Não foi possível traduzir este post agora. Tente de novo em instantes.");
			}
			JsonNode root = objectMapper.readTree(response.body());
			JsonNode translated = root.path("translatedText");
			if (!translated.isString() || translated.asString().isBlank()) {
				LOG.warn("LibreTranslate devolveu resposta sem translatedText");
				throw new ApiException(502, "TRANSLATION_FAILED",
					"Não foi possível traduzir este post agora. Tente de novo em instantes.");
			}
			return translated.asString();
		}
		catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new ApiException(503, "TRANSLATION_UNAVAILABLE",
				"A tradução de postagens não está disponível neste momento.");
		}
		catch (ApiException failure) {
			throw failure;
		}
		catch (Exception failure) {
			LOG.warn("Falha ao chamar o LibreTranslate: {}", failure.getClass().getSimpleName());
			throw new ApiException(502, "TRANSLATION_FAILED",
				"Não foi possível traduzir este post agora. Tente de novo em instantes.");
		}
	}
}
