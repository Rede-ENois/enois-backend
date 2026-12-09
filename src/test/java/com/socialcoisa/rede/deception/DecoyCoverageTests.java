package com.socialcoisa.rede.deception;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.socialcoisa.rede.shared.web.LegacyLookup;
import com.socialcoisa.rede.shared.web.RotaDoAplicativo;

/**
 * A cobertura de lacunas: só caminho fora da superfície do roteador, fora do pacote legado e que
 * casa com uma família de scanner vira decoy. Rota real nunca é sobrescrita, caminho comum segue
 * sem resposta da camada, e a resposta do mesmo caminho é sempre a mesma.
 */
class DecoyCoverageTests {

	/**
	 * A superfície de teste: a rota do aplicativo e, como no boot real, os decoys de base-path
	 * (o controlador de admin responde 401 para eles).
	 */
	private final RotaDoAplicativo superficie = caminho -> caminho.startsWith("/api/nossa-rota")
			|| caminho.startsWith("/deception/");

	private final DeceptionSettings settings = DeceptionConfigurationTestSupport.settings(
		java.nio.file.Path.of("target", "deception-coverage-test"));

	private final DeceptionFilter filtro = filtro(16, superficie);

	private DeceptionFilter filtro(int rateLimit, RotaDoAplicativo rota) {
		DeceptionSettings comLimite = new DeceptionSettings(settings.enabled(), settings.basePath(),
			settings.legacyDecoys(), settings.traps(), settings.trapFamily(), rateLimit, settings.rateLimitJanela(),
			settings.maxBodyBytes(), 0, settings.retention(), settings.maxEvents(), settings.pastaEventos(),
			false, settings.pastaCofre(), settings.experimentoEstrategias(), settings.experimentoVariantes(),
			settings.experimentoRevisao(), settings.experimentoAmostra(), settings.canariosAtivos(),
			settings.coberturaLacunas(), settings.pastaExperimentos(), settings.llmUrl(), settings.llmModelos());
		DeceptionEvents eventos = new DeceptionEvents(comLimite, Clock.systemUTC(),
			tools.jackson.databind.json.JsonMapper.builder().build());
		tools.jackson.databind.ObjectMapper json = tools.jackson.databind.json.JsonMapper.builder().build();
		DecoyWorld mundo = new DecoyWorld(Clock.systemUTC().instant());
		DecoyFamilies familias = new DecoyFamilies(mundo);
		return new DeceptionFilter(comLimite, eventos,
			new CanaryLedger(comLimite, Clock.systemUTC(), json, java.nio.file.Path.of(comLimite.pastaCofre(),
				"canarios.jsonl")),
			familias, new TrapCatalog(mundo, comLimite), mundo, rota, null, null, null, null, false);
	}


	private static String tirandoVolatil(String corpo) {
		return corpo.replaceAll("req-[0-9a-f]{16}", "req-").replaceAll("cny-[a-z0-9]+", "cny-");
	}

	private MockHttpServletResponse pede(String caminho, String origem) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", caminho);
		request.setRemoteAddr(origem);
		request.addHeader("User-Agent", "Mozilla/5.0");
		filtro.limpaJanela(origem);
		MockHttpServletResponse resposta = new MockHttpServletResponse();
		filtro.doFilter(request, resposta, new MockFilterChain());
		return resposta;
	}

	@Test
	void caminhoDeScannerForaDoRoteadorRecebeDecoyClassificado() throws Exception {
		for (String caminho : java.util.List.of("/actuator/env", "/dev/debug")) {
			// Origem própria por caminho: a janela de rate limit é por origem.
			MockHttpServletResponse resposta = pede(caminho, "10.30.1." + caminho.hashCode() % 200 + 1);
			assertThat(resposta.getStatus()).as(caminho).isEqualTo(200);
			assertThat(resposta.getHeader("X-Camada")).as(caminho).isEqualTo("deception");
			assertThat(resposta.getContentAsString()).as(caminho).isNotBlank().doesNotContain("Acesso restrito");
			assertThat(HoneypotPolicy.familia(caminho)).as(caminho).isNotNull();
		}
	}

	@Test
	void caminhoComumForaDoRoteadorNaoMudaDeComportamento() throws Exception {
		MockHttpServletResponse resposta = pede("/api/nada-aqui-1234", "10.30.0.2");
		assertThat(resposta.getStatus()).isEqualTo(200);
		assertThat(resposta.getContentAsString()).isEmpty();
		assertThat(resposta.getHeader("X-Camada")).isNull();
	}

	@Test
	void rotaRealNaoEArvoreDeDecoyNemQuandoElaNaoExiste() throws Exception {
		MockHttpServletResponse resposta = pede("/api/nossa-rota/painel", "10.30.0.3");
		assertThat(resposta.getStatus()).isEqualTo(200);
		assertThat(resposta.getContentAsString()).isEmpty();
		assertThat(resposta.getHeader("X-Camada")).isNull();
	}

	@Test
	void caminhoDoPacoteLegadoContinuaComOFallback() {
		// O pacote legado responde por conta própria: a camada não o reescreve (nem a família de
		// scanner /server-info, que o pacote já documenta).
		assertThat(LegacyLookup.temDocumento("/server-info")).isTrue();
		assertThat(LegacyLookup.temDocumento("/.git/config")).isTrue();
		assertThat(LegacyLookup.temDocumento("/.env.bak")).isTrue();
		assertThat(LegacyLookup.temDocumento("/actuator/env")).isFalse();
		assertThat(filtro.classifica("/server-info", "10.30.0.4").decoy()).isNull();
		assertThat(filtro.classifica("/.git/config", "10.30.0.4").decoy()).isNull();
		assertThat(filtro.classifica("/.env.bak", "10.30.0.4").decoy()).isNull();
	}

	@Test
	void lacunaQueOPacoteJaDocumentaContinuaComOPacote() throws Exception {
		// O scanner procura estes; o pacote legado responde primeiro e a camada não reescreve o corpo.
		for (String caminho : java.util.List.of("/.git/config", "/.env.bak", "/server-info")) {
			assertThat(LegacyLookup.temDocumento(caminho)).as(caminho).isTrue();
			MockHttpServletResponse resposta = pede(caminho, "10.30.2." + Math.abs(caminho.hashCode() % 200) + 1);
			assertThat(resposta.getHeader("X-Camada")).as(caminho).isNull();
		}
	}

	@Test
	void aMesmaLacunaRespondeSempreOMesmoDecoy() throws Exception {
		String corpo1 = pede("/actuator/env", "10.30.0.5").getContentAsString();
		String corpo2 = pede("/actuator/env", "10.30.0.5").getContentAsString();
		// A requisição (req-) e o canário do experimento são novos a cada resposta; o resto é o mesmo.
		assertThat(tirandoVolatil(corpo1)).isEqualTo(tirandoVolatil(corpo2));
		// Origem diferente: outra organização, mesma forma.
		assertThat(tirandoVolatil(pede("/actuator/env", "10.30.0.6").getContentAsString()))
			.isNotEqualTo(tirandoVolatil(corpo1));
	}

	@Test
	void coberturaDesligadaDeixaALacunaParaOCaminhoDeAntes() throws Exception {
		DeceptionSettings semCobertura = new DeceptionSettings(settings.enabled(), settings.basePath(),
			settings.legacyDecoys(), settings.traps(), settings.trapFamily(), 16, settings.rateLimitJanela(),
			settings.maxBodyBytes(), 0, settings.retention(), settings.maxEvents(), settings.pastaEventos(), false,
			settings.pastaCofre(), settings.experimentoEstrategias(), settings.experimentoVariantes(),
			settings.experimentoRevisao(), settings.experimentoAmostra(), settings.canariosAtivos(), false,
			settings.pastaExperimentos(), settings.llmUrl(), settings.llmModelos());
		DecoyWorld mundo = new DecoyWorld(Clock.systemUTC().instant());
		var json = tools.jackson.databind.json.JsonMapper.builder().build();
		DeceptionFilter semLacunas = new DeceptionFilter(semCobertura,
			new DeceptionEvents(semCobertura, Clock.systemUTC(), json),
			new CanaryLedger(semCobertura, Clock.systemUTC(), json, java.nio.file.Path.of("target",
				"deception-coverage-test", "cofre", "canarios.jsonl")),
			new DecoyFamilies(mundo), new TrapCatalog(mundo, semCobertura), mundo, superficie, null, null, null, null,
			false);
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/env");
		request.setRemoteAddr("10.30.0.7");
		MockHttpServletResponse resposta = new MockHttpServletResponse();
		semLacunas.doFilter(request, resposta, new MockFilterChain());
		assertThat(resposta.getContentAsString()).isEmpty();
		assertThat(resposta.getHeader("X-Camada")).isNull();
	}

	@Test
	void portaDoRateLimitCobreAsLacunas() throws Exception {
		DeceptionFilter apertado = filtro(3, superficie);
		int limitados = 0;
		for (int i = 0; i < 6; i++) {
			MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/env");
			request.setRemoteAddr("10.30.0.8");
			MockHttpServletResponse resposta = new MockHttpServletResponse();
			apertado.doFilter(request, resposta, new MockFilterChain());
			if (resposta.getStatus() == 429) {
				limitados++;
			}
		}
		assertThat(limitados).isGreaterThanOrEqualTo(3);
	}
}