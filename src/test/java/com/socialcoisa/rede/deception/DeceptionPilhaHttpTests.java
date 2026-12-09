package com.socialcoisa.rede.deception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;


/**
 * A camada na pilha HTTP de verdade: roteador real, {@code FallbackSurfaceFilter} e a camada na
 * mesma ordem do contêiner. Antes (ordem {@code +5}) o fallback respondia 200 vazio a qualquer
 * caminho fora da superfície, e as lacunas da {@link HoneypotPolicy} nunca apareciam. Aqui se mede
 * o que o cliente recebe: lacuna vira decoy da camada, caminho comum continua com o comportamento
 * de antes, rota real não muda e o painel do operador não vira isca.
 */
@SpringBootTest(properties = {
	"spring.datasource.url=jdbc:h2:mem:deception-pilha;MODE=MariaDB;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
	"rede.deception.enabled=true",
	"rede.deception.atraso-ms=0",
	"rede.deception.rate-limit=10000",
	"rede.deception.max-events=2000",
	"rede.deception.pasta-eventos=target/deception-pilha/eventos"
})
@AutoConfigureMockMvc(print = org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint.NONE)
class DeceptionPilhaHttpTests {

	@Autowired MockMvc mvc;
	@Autowired DeceptionEvents eventos;

	@Test
	void lacunasDeScannerChegamACamadaAntesDoFallback() throws Exception {
		// Caminhos da HoneypotPolicy sem documento no pacote legado, medidos na superfície real do
		// roteador de teste: antes (ordem +5) o fallback respondia 200 vazio primeiro e nenhum
		// deles chegava à camada. As lacunas que casam com rota real do app (/actuator/, /Dockerfile)
		// continuam com o aplicativo, por desenho.
		List<String> lacunas = List.of("/login", "/manage/", "/api/internal/", "/internal/metrics",
			"/config/", "/docs/", "/doc.html", "/oauth/token", "/auth/", "/www.zip", "/site.tar.gz",
			"/prometheus/metrics", "/manage/actuator", "/api/v1/namespaces/", "/docker-compose.yml",
			"/composer.json", "/package.json", "/.git/", "/dev/", "/development/");
		for (int i = 0; i < lacunas.size(); i++) {
			String caminho = lacunas.get(i);
			// Origem própria por caminho: a janela da camada e o bloqueio de varredura não se
			// misturam entre os casos.
			String origem = "10.90.1." + (i + 1);
			MvcResult resposta = mvc.perform(get(caminho).with(pedido -> {
				pedido.setRemoteAddr(origem);
				return pedido;
			})).andReturn();
			assertThat(resposta.getResponse().getStatus()).as(caminho).isEqualTo(200);
			assertThat(resposta.getResponse().getHeader("X-Camada")).as(caminho).isEqualTo("deception");
			assertThat(resposta.getResponse().getContentAsString()).as(caminho).isNotBlank();
		}
		// Cada acesso também vira evento do operador: a cobertura não é só resposta bonita.
		assertThat(eventos.porOrigem("10.90.1.1")).as("evento do /login")
			.anyMatch(evento -> evento.caminho().equals("/login"));
	}

	@Test
	void lacunaComConsultaRegistraAInteracao() throws Exception {
		MvcResult resposta = mvc.perform(get("/login?usuario=ana&senha=teste").with(pedido -> {
			pedido.setRemoteAddr("10.90.7.1");
			return pedido;
		})).andReturn();
		assertThat(resposta.getResponse().getHeader("X-Camada")).isEqualTo("deception");
		assertThat(eventos.porOrigem("10.90.7.1")).as("o acesso da consulta entrou no registro").hasSize(1);
	}

	@Test
	void caminhoComumContinuaComOFallback() throws Exception {
		// Fora da política e sem documento legado: nada de 200 preenchido pela camada.
		MvcResult resposta = mvc.perform(get("/nao-existe-9f2c").with(pedido -> {
			pedido.setRemoteAddr("10.90.2.1");
			return pedido;
		})).andReturn();
		assertThat(resposta.getResponse().getStatus()).isEqualTo(200);
		assertThat(resposta.getResponse().getHeader("X-Camada")).isNull();
		assertThat(resposta.getResponse().getContentAsString()).isEmpty();
	}

	@Test
	void documentoLegadoContinuaPeloFallbackEEventoNaoEEscrito() throws Exception {
		MvcResult resposta = mvc.perform(get("/wp-login.php").with(pedido -> {
			pedido.setRemoteAddr("10.90.3.1");
			return pedido;
		})).andReturn();
		assertThat(resposta.getResponse().getStatus()).isEqualTo(200);
		assertThat(resposta.getResponse().getHeader("X-Camada")).isNull();
		assertThat(resposta.getResponse().getContentAsString()).isNotBlank();
		assertThat(eventos.porOrigem("10.90.3.1")).isEmpty();
	}

	@Test
	void rotasReaisNaoGanhamDecoy() throws Exception {
		MvcResult saude = mvc.perform(get("/actuator/health").with(pedido -> {
			pedido.setRemoteAddr("10.90.4.1");
			return pedido;
		})).andReturn();
		assertThat(saude.getResponse().getHeader("X-Camada")).isNull();

		MvcResult painel = mvc.perform(get("/admin/deception/events").with(pedido -> {
			pedido.setRemoteAddr("10.90.4.2");
			return pedido;
		})).andReturn();
		assertThat(painel.getResponse().getHeader("X-Camada")).as("o painel do operador não é isca")
			.isNull();
		assertThat(painel.getResponse().getStatus()).as("sem sessão, o painel continua recusando").isIn(401, 403);
	}

	@Test
	void escritoEmLacunaNaoChegaAoAplicativo() throws Exception {
		MvcResult resposta = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
			.post("/login").with(pedido -> {
				pedido.setRemoteAddr("10.90.5.1");
				return pedido;
			}).contentType(MediaType.APPLICATION_JSON).content("{\"usuario\":\"x\"}")).andReturn();
		assertThat(resposta.getResponse().getStatus()).isEqualTo(405);
		assertThat(resposta.getResponse().getHeader("X-Camada")).isEqualTo("deception");
	}
}
