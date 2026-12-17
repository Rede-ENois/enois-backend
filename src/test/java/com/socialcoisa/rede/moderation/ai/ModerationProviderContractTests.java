package com.socialcoisa.rede.moderation.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.ObjectMapper;

/**
 * O contrato do provedor de LLM (API compativel OpenAI) sem rede de verdade: um servidor local
 * recebe o corpo e devolve o veredito. O que importa aqui e o que SAI para o provedor.
 */
class ModerationProviderContractTests {

	private static final ObjectMapper JSON = new ObjectMapper();

	private HttpServer provedor;
	private final AtomicReference<String> corpoRecebido = new AtomicReference<>();
	private final AtomicReference<String> autorizacao = new AtomicReference<>();
	private final AtomicInteger codigosForcados = new AtomicInteger();

	@BeforeEach
	void startFakeProvider() throws IOException {
		provedor = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		provedor.createContext("/v1/chat/completions", exchange -> {
			corpoRecebido.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			if (codigosForcados.getAndDecrement() > 0) {
				// 503 "Overloaded" do roteador: o pedido nao foi processado.
				byte[] recusa = "{\"message\":\"router policy class default queue max_wait_ms limit reached\"}"
					.getBytes(StandardCharsets.UTF_8);
				exchange.sendResponseHeaders(503, recusa.length);
				try (var out = exchange.getResponseBody()) {
					out.write(recusa);
				}
				return;
			}
			autorizacao.set(exchange.getRequestHeaders().getFirst("Authorization"));
			String content = "{\\\"acao\\\":\\\"HUMAN_REVIEW\\\"}";
			byte[] body = ("{\"choices\":[{\"message\":{\"content\":\"" + content + "\"}}]}")
				.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, body.length);
			try (var out = exchange.getResponseBody()) {
				out.write(body);
			}
		});
		provedor.start();
	}

	@AfterEach
	void stopFakeProvider() {
		provedor.stop(0);
	}

	private ModerationAiService servico(String modelo, String esforco, double temperatura) {
		return servico(modelo, esforco, 0, temperatura);
	}

	private ModerationAiService servico(String modelo, String esforco, int maxTokens, double temperatura) {
		String base = "http://127.0.0.1:" + provedor.getAddress().getPort() + "/v1";
		return new ModerationAiService(null, (tipo, id) -> Optional.empty(), (tipo, id, limite) -> List.of(),
			null, base, "chave-teste", modelo, esforco, maxTokens, temperatura, JSON);
	}

	@Test
	void comEsforcoDeRaciocinioATemperaturaNaoVaiNoCorpo() {
		// O provedor recusa temperature e reasoning_effort juntos (422): com esforco, so o esforco.
		assertThat(servico("moonshotai/kimi-k3.1-pro", "low", 0.1)
			.complete("instrucao", "conteudo", List.of())).isPresent();

		var corpo = JSON.readTree(corpoRecebido.get());
		assertThat(corpo.path("reasoning_effort").asString()).isEqualTo("low");
		assertThat(corpo.has("temperature")).isFalse();
		assertThat(autorizacao.get()).isEqualTo("Bearer chave-teste");
	}

	@Test
	void semEsforcoOAvisoDeRaciocinioSomeEAConfiguracaoVale() {
		// Provedor sem raciocinio: a temperatura configurada entra e o campo do NVIDIA nao aparece.
		assertThat(servico("modelo-sem-raciocinio", "", 0.1).complete("instrucao", "conteudo", List.of()))
			.isPresent();

		var corpo = JSON.readTree(corpoRecebido.get());
		assertThat(corpo.has("reasoning_effort")).isFalse();
		assertThat(corpo.path("temperature").asDouble()).isEqualTo(0.1);
	}

	@Test
	void oOrcamentoDeSaidaVaiNoCorpoDoProvedorDaNvidia() {
		// O modelo raciocina antes de escrever o JSON: sem max_tokens o padrao do provedor trunca a
		// resposta no meio do raciocinio e a classificacao cai em "sem palpite", em silencio.
		assertThat(servico("moonshotai/kimi-k3.1-pro", "low", 16384, 0.1)
			.complete("instrucao", "conteudo", List.of())).isPresent();

		var corpo = JSON.readTree(corpoRecebido.get());
		assertThat(corpo.path("max_tokens").asInt()).isEqualTo(16384);
		assertThat(corpo.path("reasoning_effort").asString()).isEqualTo("low");
		assertThat(corpo.has("temperature")).isFalse();
	}

	@Test
	void semOrcamentoConfiguradoOCampoNaoVai() {
		// Zero = nao mandar: o campo so existe se alguem configurar (provedor sem raciocinio).
		servico("modelo-sem-raciocinio", "", 0, 0.1).complete("instrucao", "conteudo", List.of());

		assertThat(JSON.readTree(corpoRecebido.get()).has("max_tokens")).isFalse();
	}

	@Test
	void o503DaFilaDoProvedorTemUmaNovaTentativa() {
		// Medido no provedor real: sob carga ele devolve 503 "Overloaded" sem processar o pedido.
		// Sem repetir, o veredito simplesmente sumia. A segunda tentativa entrega a resposta.
		codigosForcados.set(1);

		assertThat(servico("moonshotai/kimi-k3.1-pro", "low", 16384, 0.1)
			.complete("instrucao", "conteudo", List.of())).isPresent();
		assertThat(codigosForcados.get()).isNegative();
	}

	@Test
	void oModeloConfiguradoEVaiNoCorpo() {
		servico("moonshotai/kimi-k3.1-pro", "low", 0.1).complete("instrucao", "conteudo", List.of());

		assertThat(JSON.readTree(corpoRecebido.get()).path("model").asString())
			.isEqualTo("moonshotai/kimi-k3.1-pro");
	}

	@Test
	void aImagemVaiEmDetalheAltoPorqueAProvaEAPROPriaImagem() {
		// Nudez nao se decide pelo texto do post: minimo/auto reduz a imagem a poucos tokens.
		servico("moonshotai/kimi-k3.1-pro", "low", 0.1)
			.complete("instrucao", "conteudo", List.of(new byte[] { 1, 2, 3 }));

		var partes = JSON.readTree(corpoRecebido.get()).path("messages").path(1).path("content");
		var imagem = partes.path(1).path("image_url");
		assertThat(imagem.path("url").asString()).startsWith("data:image/jpeg;base64,");
		assertThat(imagem.path("detail").asString()).isEqualTo("high");
	}
}
