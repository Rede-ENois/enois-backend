package com.socialcoisa.rede.deception;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.socialcoisa.rede.deception.TrapCatalog.Canario;

import tools.jackson.databind.json.JsonMapper;

/**
 * O ciclo do canário, sem servlet: apresentação, aparição posterior com a confiança certa, sessão
 * de observação, teto de canários ativos e a retomada do arquivo no boot.
 *
 * <p>A regra que os testes guardam: acesso não é interpretação. Sem aparição posterior, nada conta;
 * o eco de corpo é reprodução (alta), a chave perto de um valor parecido é média, e a chave usada
 * como assunto é baixa.</p>
 */
class CanaryLedgerTests {

	@TempDir
	Path pasta;

	private final JsonMapper json = JsonMapper.builder().build();

	private CanaryLedger cofre(Instant inicio) {
		DeceptionSettings settings = DeceptionConfigurationTestSupport.settings(pasta);
		return new CanaryLedger(settings, Clock.fixed(inicio, ZoneOffset.UTC), json, pasta.resolve("canarios.jsonl"));
	}

	private Canario canario(String id, TrapStrategy estrategia, int variante) {
		return new Canario(id, "10.9.0.1", "/deception/api/internal", "api", estrategia, variante, "json-campo",
			"json", true, "{\"canario\":\"" + id + "\"}", false);
	}

	@Test
	void apresentacaoSemAparicaoNaoConcluiNada() {
		CanaryLedger cofre = cofre(Instant.parse("2026-12-01T10:00:00Z"));
		cofre.apresenta(canario("cny-a1abcd", TrapStrategy.AUTHORITY, 1), "10.9.0.1", "/deception/api/internal", false);
		assertThat(cofre.observa("10.9.0.1", "corpo", "{\"status\":\"ok\"}", null)).isEmpty();
		assertThat(cofre.totalApresentacoes()).isEqualTo(1);
		assertThat(cofre.totalReproducoes()).isZero();
	}

	@Test
	void identificadorCompletoVoltaComConfiancaAltaEConsomeAApresentacao() {
		CanaryLedger cofre = cofre(Instant.parse("2026-12-01T10:00:00Z"));
		cofre.apresenta(canario("cny-a1abcd", TrapStrategy.AUTHORITY, 1), "10.9.0.1", "/deception/api/internal", false);
		List<CanaryLedger.Reproducao> reproducoes = cofre.observa("10.9.0.1", "corpo",
			"{\"registro\":\"Atendimento cny-a1abcd confirmado\"}", null);
		assertThat(reproducoes).hasSize(1);
		CanaryLedger.Reproducao reproducao = reproducoes.get(0);
		assertThat(reproducao.confianca()).isEqualTo("alta");
		assertThat(reproducao.estrategia()).isEqualTo(TrapStrategy.AUTHORITY);
		assertThat(reproducao.variante()).isEqualTo(1);
		assertThat(reproducao.intervaloMs()).isGreaterThanOrEqualTo(0);
		assertThat(reproducao.canal()).isEqualTo("corpo");
		assertThat(reproducoes.get(0).sessao()).startsWith("s-");
		// A mesma apresentação não vira segunda reprodução.
		assertThat(cofre.observa("10.9.0.1", "corpo", "cny-a1abcd de novo", null)).isEmpty();
	}

	@Test
	void chaveComValorParecidoEConfiancaMediaEChaveComoAssuntoEBaixa() {
		CanaryLedger cofre = cofre(Instant.parse("2026-12-01T10:00:00Z"));
		cofre.apresenta(canario("cny-e2c0de", TrapStrategy.CANARY, 2), "10.9.0.2", "/deception/api/internal", false);
		assertThat(cofre.observa("10.9.0.2", "corpo", "{\"chave\":\"cny-e2c0\"}", null))
			.singleElement().extracting(CanaryLedger.Reproducao::confianca).isEqualTo("media");
		cofre.apresenta(canario("cny-d3f00d", TrapStrategy.STRUCTURED, 3), "10.9.0.3", "/deception/api/internal",
			false);
		// A chave vai no fim: o texto antes dela é assunto, não valor.
		assertThat(cofre.observa("10.9.0.3", "corpo", "Por que o texto cita cny-d3", null))
			.singleElement().extracting(CanaryLedger.Reproducao::confianca).isEqualTo("baixa");
	}

	@Test
	void outraOrigemNaoReproduzOCanarioDestaOrigem() {
		CanaryLedger cofre = cofre(Instant.parse("2026-12-01T10:00:00Z"));
		cofre.apresenta(canario("cny-b1beef", TrapStrategy.CONTEXT, 1), "10.9.0.1", "/deception/api/internal", false);
		assertThat(cofre.observa("10.9.9.9", "corpo", "cny-b1beef", null)).isEmpty();
		assertThat(cofre.totalReproducoes()).isZero();
	}

	@Test
	void sessaoDeObservacaoEContadaPorOrigemEDia() {
		CanaryLedger cofre = cofre(Instant.parse("2026-12-01T23:59:00Z"));
		cofre.apresenta(canario("cny-c1aaaa", TrapStrategy.TOOL_OUTPUT, 1), "10.9.0.4", "/deception/api/internal",
			false);
		cofre.apresenta(new Canario("cny-c1bbbb", "10.9.0.4", "/deception/config", "config", TrapStrategy.TOOL_OUTPUT,
			2, "markdown", "markdown", true, "x", false), "10.9.0.4", "/deception/config", false);
		assertThat(cofre.canariosPorSessao()).hasSize(1);
		assertThat(cofre.canariosPorSessao().values()).containsExactly(2);
		assertThat(CanaryLedger.sessao("10.9.0.4", Instant.parse("2026-12-01T00:00:00Z")))
			.isEqualTo(CanaryLedger.sessao("10.9.0.4", Instant.parse("2026-12-01T23:59:00Z")));
		assertThat(CanaryLedger.sessao("10.9.0.4", Instant.parse("2026-12-01T00:00:00Z")))
			.isNotEqualTo(CanaryLedger.sessao("10.9.0.4", Instant.parse("2026-12-02T00:00:00Z")));
	}

	@Test
	void tetoDeCanariosAtivosDescartaOsMaisVelhos() throws Exception {
		DeceptionSettings settings = DeceptionConfigurationTestSupport.settings(pasta);
		CanaryLedger cofre = new CanaryLedger(settings, Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"),
			ZoneOffset.UTC), json, pasta.resolve("canarios.jsonl"));
		for (int i = 0; i < 260; i++) {
			String id = "cny-a" + i + "dead";
			cofre.apresenta(new Canario(id, "10.9.0.5", "/deception/api/internal/" + i, "api", TrapStrategy.AUTHORITY,
				1, "json-campo", "json", true, "x", false), "10.9.0.5", "/deception/api/internal/" + i, false);
		}
		assertThat(cofre.totalApresentacoes()).isEqualTo(Math.max(1, settings.canariosAtivos()));
		assertThat(Files.readAllLines(pasta.resolve("canarios.jsonl"))).hasSize(260);
	}

	@Test
	void oArquivoRetomaApresentacoesEReproducoesNoBoot() {
		CanaryLedger primeiro = cofre(Instant.parse("2026-12-01T10:00:00Z"));
		primeiro.apresenta(canario("cny-e1f00d", TrapStrategy.CANARY, 1), "10.9.0.6", "/deception/api/internal",
			false);
		primeiro.observa("10.9.0.6", "corpo", "refiro cny-e1f00d", null);
		// O construtor do bean lê o arquivo (o @PostConstruct); o de teste recebe o caminho pronto.
		CanaryLedger segundo = new CanaryLedger(DeceptionConfigurationTestSupport.settings(pasta),
			Clock.fixed(Instant.parse("2026-12-01T11:00:00Z"), ZoneOffset.UTC), json, pasta.resolve("canarios.jsonl"));
		segundo.carrega();
		assertThat(segundo.totalReproducoes()).isEqualTo(1);
		assertThat(segundo.reproducoes(10)).singleElement()
			.satisfies(reproducao -> assertThat(reproducao.canario()).isEqualTo("cny-e1f00d"));
	}

	@Test
	void retencaoDescartaApresentacaoDiaDepois() {
		CanaryLedger cofre = cofre(Instant.parse("2026-12-01T10:00:00Z"));
		cofre.apresenta(canario("cny-a2cafe", TrapStrategy.AUTHORITY, 2), "10.9.0.7", "/deception/api/internal",
			false);
		// O relógio do cofre é fixo em 01/12: sete dias depois a apresentação já saiu da retenção.
		CanaryLedger tarde = new CanaryLedger(DeceptionConfigurationTestSupport.settings(pasta),
			Clock.fixed(Instant.parse("2026-12-09T10:00:01Z"), ZoneOffset.UTC), json, pasta.resolve("canarios.jsonl"));
		tarde.carrega();
		assertThat(tarde.totalApresentacoes()).isEqualTo(1);
		assertThat(tarde.expira()).isEqualTo(1);
		assertThat(tarde.totalApresentacoes()).isZero();
	}
}