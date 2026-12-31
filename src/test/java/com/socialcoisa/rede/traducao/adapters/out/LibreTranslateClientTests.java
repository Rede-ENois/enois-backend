package com.socialcoisa.rede.traducao.adapters.out;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.shared.web.ApiException;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Tag("critico")
class LibreTranslateClientTests {

	private HttpServer server;

	@AfterEach
	void stopServer() {
		if (server != null) {
			server.stop(0);
		}
	}

	private String startServer(int status, String responseBody, AtomicReference<String> captured) throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/translate", exchange -> {
			captured.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			byte[] body = responseBody.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(status, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.start();
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	@Test
	void desligadoPorPadraoNaoChamaNada() {
		LibreTranslateClient client = new LibreTranslateClient(new ObjectMapper(), false, "http://127.0.0.1:1", "", 5);
		assertThat(client.available()).isFalse();
		assertThatThrownBy(() -> client.translate("oi", "pt-BR", "en"))
			.isInstanceOf(ApiException.class)
			.satisfies(error -> {
				ApiException api = (ApiException) error;
				assertThat(api.status()).isEqualTo(503);
				assertThat(api.code()).isEqualTo("TRANSLATION_UNAVAILABLE");
			});
	}

	@Test
	void enviaContratoDoLibreTranslateEConverteOsCodigos() throws Exception {
		AtomicReference<String> captured = new AtomicReference<>();
		String baseUrl = startServer(200, "{\"translatedText\":\"Hello world\"}", captured);
		LibreTranslateClient client = new LibreTranslateClient(new ObjectMapper(), true, baseUrl, "chave", 5);

		String translated = client.translate("Olá mundo", "pt-BR", "en");

		assertThat(translated).isEqualTo("Hello world");
		JsonNode sent = new ObjectMapper().readTree(captured.get());
		assertThat(sent.path("q").asString()).isEqualTo("Olá mundo");
		assertThat(sent.path("source").asString()).isEqualTo("pt");
		assertThat(sent.path("target").asString()).isEqualTo("en");
		assertThat(sent.path("format").asString()).isEqualTo("text");
		assertThat(sent.path("api_key").asString()).isEqualTo("chave");
	}

	@Test
	void origemIndeterminadaUsaDeteccaoAutomatica() throws Exception {
		AtomicReference<String> captured = new AtomicReference<>();
		String baseUrl = startServer(200, "{\"translatedText\":\"Oi\"}", captured);
		LibreTranslateClient client = new LibreTranslateClient(new ObjectMapper(), true, baseUrl, "", 5);

		client.translate("Hello", "und", "pt-BR");

		JsonNode sent = new ObjectMapper().readTree(captured.get());
		assertThat(sent.path("source").asString()).isEqualTo("auto");
		assertThat(sent.path("target").asString()).isEqualTo("pt");
		assertThat(sent.has("api_key")).isFalse();
	}

	@Test
	void erroDoMotorVira502SemVazarCorpo() throws Exception {
		AtomicReference<String> captured = new AtomicReference<>();
		String baseUrl = startServer(500, "segredo interno", captured);
		LibreTranslateClient client = new LibreTranslateClient(new ObjectMapper(), true, baseUrl, "", 5);

		assertThatThrownBy(() -> client.translate("oi", "pt-BR", "en"))
			.isInstanceOf(ApiException.class)
			.satisfies(error -> {
				ApiException api = (ApiException) error;
				assertThat(api.status()).isEqualTo(502);
				assertThat(api.code()).isEqualTo("TRANSLATION_FAILED");
				assertThat(api.getMessage()).doesNotContain("segredo");
			});
	}

	@Test
	void respostaVaziaTambemVira502() throws Exception {
		AtomicReference<String> captured = new AtomicReference<>();
		String baseUrl = startServer(200, "{\"translatedText\":\"\"}", captured);
		LibreTranslateClient client = new LibreTranslateClient(new ObjectMapper(), true, baseUrl, "", 5);

		assertThatThrownBy(() -> client.translate("oi", "pt-BR", "en"))
			.isInstanceOf(ApiException.class)
			.satisfies(error -> assertThat(((ApiException) error).status()).isEqualTo(502));
	}
}
