package com.socialcoisa.rede.feed.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.socialcoisa.rede.shared.web.SiteDomains;

/**
 * Os arquivos do KofScript na origem de conteudo. A checagem que importa aqui e de FATO: o
 * interpretador servido bate com o hash do pacote, o CSP do quadro saiu do proprio arquivo com o
 * ambiente resolvido, e nada de placeholder escapa para a rua.
 */
class KofAssetsControllerTests {

	private static KofAssetsController controller() throws Exception {
		return new KofAssetsController(new SiteDomains("enois.ia.br,isweee.com"), "");
	}

	@Test
	void quadroSaiComCspDoProprioArquivoEAncestorsDoSite() throws Exception {
		var resposta = controller().quadro();
		String csp = resposta.getHeaders().getFirst("Content-Security-Policy");
		String html = new String(resposta.getBody(), StandardCharsets.UTF_8);

		assertThat(csp).isNotBlank();
		// Duas fontes inline, cada uma com o proprio hash: a ponte (fixa o token do pai) e o modulo
		// (roda a pagina do autor); `blob:` e so o interpretador, que so o pai entrega.
		assertThat(csp).contains("script-src 'sha256-").contains(" blob: 'sha256-");
		assertThat(csp).contains("connect-src 'none'");
		assertThat(csp).contains("frame-ancestors https://enois.ia.br https://*.enois.ia.br "
			+ "https://isweee.com https://*.isweee.com");
		// O documento traz a mesma politica no <meta> (fonte unica) e o hash ja preenchido no build.
		assertThat(KofAssetsController.cspDoDocumento(html)).isEqualTo(csp);
		assertThat(html).doesNotContain(KofAssetsController.ANCESTORS_PLACEHOLDER);
		assertThat(html).doesNotContain("__KOF_SHA256_SCRIPT__");
	}

	@Test
	void ancestorsLocaisSubstituemOSiteQuandoConfigurados() throws Exception {
		// A troca é só de servidor (rede.kof.frame-ancestors): o documento continua com a política
		// completa e sem placeholder, e a lista derivada do site não aparece.
		var local = new KofAssetsController(new SiteDomains("enois.ia.br"), "http://localhost:5173");
		String csp = local.quadro().getHeaders().getFirst("Content-Security-Policy");
		assertThat(csp).contains("frame-ancestors http://localhost:5173");
		assertThat(csp).doesNotContain("enois.ia.br");
		assertThat(csp).contains("script-src 'sha256-").contains(" blob: 'sha256-")
			.contains("connect-src 'none'");
	}

	@Test
	void cadaScriptInlineDoQuadroTemOProprioHashNoCsp() throws Exception {
		// O CSP so deixa rodar o texto que casa com um hash: os dois scripts inline do documento (a
		// ponte e o modulo) precisam ter, cada um, o seu. Se so um casar, o navegador descarta o outro
		// e o quadro fica mudo — falha silenciosa, por isso o teste e pelo conteudo servido.
		var resposta = controller().quadro();
		String csp = resposta.getHeaders().getFirst("Content-Security-Policy");
		String html = new String(resposta.getBody(), StandardCharsets.UTF_8);
		// So as tags de abertura: o texto de cada bloco vai ate o primeiro `</script>` depois dela,
		// que e o que o navegador hasheia (o corpo da ponte tem `</script>` escrito em comentario).
		for (String abertura : List.of("\n    <script>", "<script type=\"module\">")) {
			int inicio = html.indexOf(abertura);
			int fim = html.indexOf("</script>", inicio + abertura.length());
			assertThat(inicio).as("bloco %s presente", abertura).isGreaterThanOrEqualTo(0);
			String texto = html.substring(inicio + abertura.length(), fim);
			String hash = java.util.Base64.getEncoder()
				.encodeToString(MessageDigest.getInstance("SHA-256").digest(texto.getBytes(StandardCharsets.UTF_8)));
			assertThat(csp).as("hash do bloco %s", abertura).contains("'sha256-" + hash + "'");
		}
	}

	@Test
	void interpretadorBateComOHashRegistrado() throws Exception {
		byte[] runtime = controller().runtime().getBody();
		String pacote = new String(controller().pacote().getBody(), StandardCharsets.UTF_8);
		String esperado = (String) new ObjectMapper().readValue(pacote, java.util.Map.class)
			.get("sha256Runtime");

		assertThat(hexSha256(runtime)).isEqualTo(esperado);
	}

	@Test
	void osDoisArquivosPublicosSaoBuscaveisPeloAppSemCredencial() throws Exception {
		assertThat(controller().runtime().getHeaders().getFirst("Access-Control-Allow-Origin"))
			.isEqualTo("*");
		assertThat(controller().pacote().getHeaders().getFirst("Access-Control-Allow-Origin"))
			.isEqualTo("*");
		// O quadro em si NAO e fetch: entra por iframe (navegacao). Nada de CORS nele.
		assertThat(controller().quadro().getHeaders().getFirst("Access-Control-Allow-Origin"))
			.isNull();
	}

	private static String hexSha256(byte[] dados) throws Exception {
		byte[] resumo = MessageDigest.getInstance("SHA-256").digest(dados);
		StringBuilder hex = new StringBuilder(64);
		for (byte b : resumo) {
			hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
		}
		return hex.toString();
	}
}
