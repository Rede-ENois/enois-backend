package com.socialcoisa.rede.apiv1.origins;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.junit.jupiter.api.Tag;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Preflight responde sempre — inclusive de origem não cadastrada e em caminho que não existe.
 *
 * <p>O OPTIONS não executa nada nem devolve dado; a operação real continua barrada pelo gate de
 * origem. Recusar o preflight não protege nada e só troca a recusa por uma falha de CORS no
 * navegador, que aparece para a pessoa como "sem conexão" numa ação que nunca chegou ao servidor.</p>
 *
 * <p>A exceção é admin/moderação, que só aceitam a origem explícita do app: ali o preflight segue
 * a mesma regra do portão (ver {@link #adminPreflightOutsideTheAppOriginIsRefused()}).</p>
 */
@Tag("critico")
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
	"rede.origins.enforce=true",
	"rede.cors.allowed-origins=https://enois.ia.br",
	// O perfil de QA permite subdominio de curinga: e nele que a lista de credencial e a do portao
	// divergem, e o preflight de admin precisa seguir a do portao.
	"rede.origins.trusted=https://*.b7cloud.tech",
	"rede.origins.wildcards-allowed=true"
})
class OptionsAlwaysAllowedTests {

	@Autowired
	private MockMvc mockMvc;

	@Test
	void unknownOriginGetsPreflightAnswered() throws Exception {
		mockMvc.perform(options("/feed/posts/x/reactions")
				.header("Origin", "https://exemplo-nao-cadastrado.test")
				.header("Access-Control-Request-Method", "POST")
				.header("Access-Control-Request-Headers", "content-type,x-session-token,idempotency-key"))
			.andExpect(status().is2xxSuccessful())
			.andExpect(header().string("Access-Control-Allow-Origin", "https://exemplo-nao-cadastrado.test"))
			.andExpect(header().string("Access-Control-Allow-Methods",
				org.hamcrest.Matchers.containsString("OPTIONS")))
			.andExpect(header().string("Access-Control-Allow-Headers",
				org.hamcrest.Matchers.containsString("x-session-token")));
	}

	/**
	 * O front chama a API cross-origin com o cookie de sessao. Sem a credencial ecoada no preflight o
	 * navegador descarta a resposta ("must be 'true' when the request's credentials mode is
	 * 'include'") e a tela aparece vazia — foi o que quebrou a QA depois do resposta por cookie.
	 */
	@Test
	void trustedOriginPreflightCarriesCredentials() throws Exception {
		mockMvc.perform(options("/feed/posts/x/reactions")
				.header("Origin", "https://enois.ia.br")
				.header("Access-Control-Request-Method", "POST")
				.header("Access-Control-Request-Headers", "content-type"))
			.andExpect(status().is2xxSuccessful())
			.andExpect(header().string("Access-Control-Allow-Origin", "https://enois.ia.br"))
			.andExpect(header().string("Access-Control-Allow-Credentials", "true"));
	}

	/**
	 * Admin e moderação: o preflight de outra origem é recusado no portão, em vez de ser respondido
	 * "pode" e falhar depois como CORS. Foi a origem desconhecida que passou a devolver uma página
	 * 403 sem CORS em produção — o navegador mostrava "NetworkError" e o GET com cookie das abas
	 * do painel nem saía.
	 */
	@Test
	void adminPreflightOutsideTheAppOriginIsRefused() throws Exception {
		mockMvc.perform(options("/moderation/applications")
				.header("Origin", "https://exemplo-nao-cadastrado.test")
				.header("Access-Control-Request-Method", "GET")
				.header("Access-Control-Request-Headers", "x-client-origin"))
			.andExpect(status().isForbidden())
			.andExpect(header().doesNotExist("Access-Control-Allow-Origin"))
			.andExpect(header().string("Cache-Control", "no-store"));
	}

	/** A origem explícita do app continua levando o preflight de admin, com a credencial. */
	@Test
	void adminPreflightFromTheAppOriginCarriesCredentials() throws Exception {
		mockMvc.perform(options("/moderation/applications")
				.header("Origin", "https://enois.ia.br")
				.header("Access-Control-Request-Method", "GET")
				.header("Access-Control-Request-Headers", "x-client-origin"))
			.andExpect(status().is2xxSuccessful())
			.andExpect(header().string("Access-Control-Allow-Origin", "https://enois.ia.br"))
			.andExpect(header().string("Access-Control-Allow-Credentials", "true"));
	}

	/**
	 * O painel chama `/admin/...`: e essa a rota que o preflight novo tem que acompanhar, nao so
	 * `/moderation`. Fora da origem do app, a recusa e do portao, com o mesmo codigo.
	 */
	@Test
	void adminPathPreflightOutsideTheAppOriginIsRefused() throws Exception {
		mockMvc.perform(options("/admin/appeals")
				.header("Origin", "https://exemplo-nao-cadastrado.test")
				.header("Access-Control-Request-Method", "GET")
				.header("Access-Control-Request-Headers", "x-client-origin"))
			.andExpect(status().isForbidden())
			.andExpect(header().doesNotExist("Access-Control-Allow-Origin"))
			.andExpect(header().string("Cache-Control", "no-store"))
			.andExpect(content().string(org.hamcrest.Matchers.containsString("ORIGIN_NOT_TRUSTED")));
	}

	/** E a origem do app leva o preflight de `/admin` com a credencial. */
	@Test
	void adminPathPreflightFromTheAppOriginCarriesCredentials() throws Exception {
		mockMvc.perform(options("/admin/appeals")
				.header("Origin", "https://enois.ia.br")
				.header("Access-Control-Request-Method", "GET")
				.header("Access-Control-Request-Headers", "x-client-origin"))
			.andExpect(status().is2xxSuccessful())
			.andExpect(header().string("Access-Control-Allow-Origin", "https://enois.ia.br"))
			.andExpect(header().string("Access-Control-Allow-Credentials", "true"));
	}

	/**
	 * Subdominio do curinga passa o portao de admin (estruturalmente confiavel, sem cookie de
	 * terceiro): o preflight nao pode recusa-lo por nao estar na lista de credencial, senao troca
	 * o erro de CORS por outro. Continua sem a credencial, como no preflight comum.
	 */
	@Test
	void adminPreflightFromWildcardSubdomainFollowsTheGate() throws Exception {
		mockMvc.perform(options("/admin/appeals")
				.header("Origin", "https://outro.b7cloud.tech")
				.header("Access-Control-Request-Method", "GET"))
			.andExpect(status().is2xxSuccessful())
			.andExpect(header().string("Access-Control-Allow-Origin", "https://outro.b7cloud.tech"))
			.andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
	}

	/** Origem de terceiro cadastrada (ou desconhecida) nao recebe credencial cross-origin. */
	@Test
	void unknownOriginPreflightDoesNotCarryCredentials() throws Exception {
		mockMvc.perform(options("/feed/posts/x/reactions")
				.header("Origin", "https://exemplo-nao-cadastrado.test")
				.header("Access-Control-Request-Method", "POST"))
			.andExpect(status().is2xxSuccessful())
			.andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
	}

	/**
	 * Subdominio que casa com o curinga confiavel passa o gate, mas NAO recebe credencial: um
	 * subdominio irmao comprometido nao pode chamar a API com o cookie da vitima.
	 */
	@Test
	void wildcardSubdomainPreflightDoesNotCarryCredentials() throws Exception {
		mockMvc.perform(options("/feed/posts/x/reactions")
				.header("Origin", "https://outro.b7cloud.tech")
				.header("Access-Control-Request-Method", "POST"))
			.andExpect(status().is2xxSuccessful())
			.andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
	}

	@Test
	void pathThatDoesNotExistAlsoGetsPreflightAnswered() throws Exception {
		mockMvc.perform(options("/caminho/que/nao/existe")
				.header("Origin", "https://enois.ia.br")
				.header("Access-Control-Request-Method", "POST"))
			.andExpect(status().is2xxSuccessful());
	}

	@Test
	void preflightWithoutOriginIsNotRejected() throws Exception {
		mockMvc.perform(options("/feed/posts/x/reactions")
				.header("Access-Control-Request-Method", "POST"))
			.andExpect(status().is2xxSuccessful());
	}
}
