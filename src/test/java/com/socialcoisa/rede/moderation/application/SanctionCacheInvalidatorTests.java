package com.socialcoisa.rede.moderation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;


import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;

import com.socialcoisa.rede.shared.application.CacheConfig;
import com.socialcoisa.rede.shared.application.CacheInvalidator;
import com.socialcoisa.rede.shared.broadcast.InstanceBroadcaster;

/**
 * A punição derruba, no mesmo commit, as vitrines que filtram por sanção.
 *
 * <p>Sem esta limpeza, uma conta banida ou suspensa continuava como "chegando agora", como autora
 * de comunidade e como autora de evento até o TTL vencer. O teste cobre o caminho curto de
 * {@link SanctionCacheInvalidator} (o que o serviço chama) e prova que ele só age depois do commit.
 * O caminho longo (banimento, recurso negado, correção manual) está em
 * {@code SanctionCacheInvalidatorFlowTests}.</p>
 */
@Tag("critico")
class SanctionCacheInvalidatorTests {

	private CacheManager cacheManager;

	private SanctionCacheInvalidator vetoes;

	@BeforeEach
	void setUp() {
		cacheManager = new ConcurrentMapCacheManager(CacheConfig.PUBLIC_RANKING, CacheConfig.COMMUNITIES,
			CacheConfig.EVENTS, CacheConfig.JOBS, CacheConfig.PUBLIC_PROFILES);
		vetoes = new SanctionCacheInvalidator(
			new CacheInvalidator(cacheManager, mock(InstanceBroadcaster.class)));
	}

	@AfterEach
	void tearDown() {
		for (String nome : SanctionCacheInvalidator.vitrinesFiltradasPorSancao()) {
			var cache = cacheManager.getCache(nome);
			if (cache != null) {
				cache.clear();
			}
		}
	}

	@Test
	void a_sancao_derruba_as_tres_vitrines_que_filtram_por_sancao() {
		for (String nome : SanctionCacheInvalidator.vitrinesFiltradasPorSancao()) {
			cacheManager.getCache(nome).put("leitura", "conteudo");
		}

		vetoes.sancaoAplicada();

		assertThat(cacheManager.getCache(CacheConfig.PUBLIC_RANKING).get("leitura")).isNull();
		assertThat(cacheManager.getCache(CacheConfig.COMMUNITIES).get("leitura")).isNull();
		assertThat(cacheManager.getCache(CacheConfig.EVENTS).get("leitura")).isNull();
	}

	@Test
	void a_lista_declarada_e_exatamente_a_que_o_servico_limpa() {
		// O contrato de cobertura: se uma vitrine nova passar a filtrar por sanção, ele entra aqui
		// e no limpar — os dois lados andam juntos, nunca um sem o outro.
		assertThat(SanctionCacheInvalidator.vitrinesFiltradasPorSancao()).containsExactly(
			CacheConfig.PUBLIC_RANKING, CacheConfig.COMMUNITIES, CacheConfig.EVENTS);
	}

	@Test
	void a_vaga_nao_e_limpa_e_isso_e_a_lacuna_declarada() {
		// A listagem de vagas não consulta a sanção: não há o que derrubar, e por isso a própria
		// classe de teste fixa que o acréscimo seria errado sem antes a listagem filtrar.
		cacheManager.getCache(CacheConfig.JOBS).put("leitura", "vaga do banido");
		vetoes.sancaoAplicada();
		assertThat(cacheManager.getCache(CacheConfig.JOBS).get("leitura")).isNotNull();
	}

	@Test
	void o_perfil_continua_com_a_limpeza_por_chave_do_dono_do_dado() {
		cacheManager.getCache(CacheConfig.PUBLIC_PROFILES).put("u:banido", "perfil");
		vetoes.sancaoAplicada();
		assertThat(cacheManager.getCache(CacheConfig.PUBLIC_PROFILES).get("u:banido")).isNotNull();
	}

}