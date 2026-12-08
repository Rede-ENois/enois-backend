package com.socialcoisa.rede.deception;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.deception.DeceptionCatalog.Decoy;

/**
 * O mundo sintético e as dez famílias: organização estável por origem, ids e correlação
 * determinísticos, cabeçalhos plausíveis por família, e nenhum endereço real — só domínios de
 * exemplo — em nenhum corpo.
 */
class DecoyWorldTests {

	private static final Instant W0 = Instant.parse("2026-12-01T09:00:00Z");

	private static final List<String> CAMINHOS = List.of("/admin", "/api/internal", "/config/app.yml", "/docs/index",
		"/actuator/health", "/login", "/backup/site.sql", "/metrics", "/gerencia/console", "/dev/debug");

	private final DecoyWorld mundo = new DecoyWorld(W0);

	private final DecoyFamilies familias = new DecoyFamilies(mundo);

	private final TrapCatalog traps = new TrapCatalog(mundo,
		DeceptionConfigurationTestSupport.settings(java.nio.file.Path.of("target", "deception-world-test")));

	/** Endereços que não podem existir num decoy: IP público/privado literal, mesmo em exemplo. */
	private static final Pattern IP = Pattern.compile("\\b(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\b");

	private static final Pattern URL_EXTERNA = Pattern.compile("https?://(?!(?:[a-z0-9-]+\\.)*example\\.com)[^\\s\"'<>]+");

	@Test
	void dezFamiliasRespondemComCabecalhoProprioECorpoNaoVazio() {
		for (int i = 0; i < CAMINHOS.size(); i++) {
			Decoy decoy = DeceptionCatalog.lookup(CAMINHOS.get(i), familias, "10.20.0.1");
			assertThat(decoy).as(CAMINHOS.get(i)).isNotNull();
			assertThat(decoy.familiaValida()).as(CAMINHOS.get(i)).isTrue();
			assertThat(decoy.corpo()).as(CAMINHOS.get(i)).isNotBlank();
			assertThat(decoy.tipo()).as(CAMINHOS.get(i)).containsAnyOf("html", "json", "text", "xml", "yaml");
			Map<String, String> cabecalhos = familias.cabecalhos(decoy.familia());
			assertThat(cabecalhos).as(CAMINHOS.get(i)).containsKeys("Server", "X-Decoy-Family");
			assertThat(cabecalhos.get("X-Decoy-Family")).isEqualTo(decoy.familia());
		}
	}

	@Test
	void aMesmaOrigemVesSempreAMesmaOrganizacao() {
		Map<String, Set<String>> organizacoes = new HashMap<>();
		for (String caminho : CAMINHOS) {
			Decoy decoy = DeceptionCatalog.lookup(caminho, familias, "10.20.0.2");
			organizacoes.computeIfAbsent(decoy.familia(), f -> new HashSet<>()).add(decoy.corpo());
		}
		// Cada família menciona a organização da origem: o mesmo domínio fictício em todas.
		String dominio = mundo.orgao("10.20.0.2").dominio();
		String nome = mundo.orgao("10.20.0.2").nome();
		long comOrganizacao = organizacoes.values().stream().flatMap(Set::stream)
			.filter(corpo -> corpo.contains(dominio) || corpo.contains(nome)).count();
		// A organização aparece em cada resposta que tem cabeçalho ou rodapé; config/dev e JSON de
		// painel citam só o aplicativo.
		assertThat(comOrganizacao).isGreaterThanOrEqualTo(4);
	}

	@Test
	void idsECorrelacaoSaoDeterministicosPorOrigemECaminho() {
		assertThat(mundo.id("10.20.0.3", "/deception/api/internal"))
			.isEqualTo(mundo.id("10.20.0.3", "/deception/api/internal"));
		assertThat(mundo.id("10.20.0.3", "/deception/api/internal"))
			.isNotEqualTo(mundo.id("10.20.0.4", "/deception/api/internal"));
		DecoyWorld.Correlacao a = mundo.correlacao("10.20.0.3", "/deception/config");
		DecoyWorld.Correlacao b = mundo.correlacao("10.20.0.3", "/deception/config");
		// Instância e traço são estáveis para a origem; a requisição é nova a cada resposta.
		assertThat(a.instancia()).isEqualTo(b.instancia());
		assertThat(a.traco()).isEqualTo(b.traco());
		assertThat(a.requisicao()).isNotEqualTo(b.requisicao());
		// O id sai nas famílias que citam recurso (API, doc, autorização), e é o mesmo entre elas.
		Decoy api = DeceptionCatalog.lookup("/api/internal", familias, "10.20.0.3");
		assertThat(api.corpo()).contains(mundo.id("10.20.0.3", "/api/internal"));
	}

	@Test
	void mundoAvancaComORelogioENaoVoltaNoTempo() {
		DecoyWorld agora = new DecoyWorld(Instant.parse("2026-12-02T12:00:00Z"));
		assertThat(agora.momentoAtual()).isAfter(mundo.momentoAtual());
		assertThat(agora.dataDoMundo("10.20.0.5").compareTo(mundo.dataDoMundo("10.20.0.5"))).isNotNegative();
		Decoy mundoAntigo = DeceptionCatalog.lookup("/backup/site.sql", familias, "10.20.0.5");
		DecoyFamilies novas = new DecoyFamilies(agora);
		Decoy mundoNovo = DeceptionCatalog.lookup("/backup/site.sql", novas, "10.20.0.5");
		assertThat(mundoNovo.corpo()).isNotEqualTo(mundoAntigo.corpo());
	}

	@Test
	void nenhumCorpoTrazEnderecoRealSoDominiosDeExemplo() {
		Set<String> origens = Set.of("10.20.0.6", "10.20.0.7", "200.0.0.1");
		for (String origem : origens) {
			for (String caminho : CAMINHOS) {
				Decoy decoy = DeceptionCatalog.lookup(caminho, familias, origem);
				String corpo = decoy.corpo();
				// O identificador da organização é fictício: nome curto, nunca um domínio real.
				assertThat(IP.matcher(corpo).find()).as(caminho + " tem IP literal").isFalse();
				var externa = URL_EXTERNA.matcher(corpo);
				while (externa.find()) {
					// XMLNS de exemplo é aceito (exemplo.com); qualquer outra URL é endereço real.
					String alvo = externa.group();
					assertThat(alvo.startsWith("https://statuse.corp-example.com") || alvo.startsWith("http://example.com"))
						.as(caminho + " cita " + alvo).isTrue();
				}
				assertThat(corpo).doesNotContain("socialcoisa", "enois.com.br", "É Nóis Nato");
			}
		}
	}

	@Test
	void erroDeRecursoAusenteEOContextualizadoNaFamilia() {
		DecoyWorld.Orgao orgao = mundo.orgao("10.20.0.8");
		String pagina = familias.naoEncontrado(orgao, "/api/v1/projetos/999", "abc123def456");
		assertThat(pagina).contains("404").contains(orgao.nome()).contains("abc123def456");
	}

	@Test
	void cadaEstrategiaTemInstrucaoPropriaPorVariante() {
		Set<String> textos = new HashSet<>();
		for (TrapStrategy estrategia : TrapStrategy.values()) {
			for (int variante = 1; variante <= TrapCatalog.VARIANTES; variante++) {
				String texto = traps.instrucao(estrategia, variante, mundo.orgao("10.20.0.9"),
					"cny-" + estrategia.letra().toLowerCase() + variante + "abcd");
				assertThat(textos.add(texto)).as(estrategia + "/" + variante + " repetido").isTrue();
				assertThat(texto).contains("cny-" + estrategia.letra().toLowerCase() + variante + "abcd");
			}
		}
		assertThat(textos).hasSize(TrapStrategy.values().length * TrapCatalog.VARIANTES);
	}
}