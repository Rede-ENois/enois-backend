package com.socialcoisa.rede.moderation.application;

import java.util.List;

import org.springframework.stereotype.Service;

import com.socialcoisa.rede.shared.application.CacheConfig;
import com.socialcoisa.rede.shared.application.CacheInvalidator;

/**
 * Derruba as vitrines que mostram o conteúdo de uma conta que acabou de ser punida.
 *
 * <p>As vitrines de comunidades e de eventos tiram da lista quem foi banido ou suspenso
 * ({@code sanctionGate.bannedAmong}) e o texto com o padrão do ataque. Sem esta limpeza, uma conta
 * expulsa continuaria aparecendo como autora de comunidade ou de evento até o TTL vencer — o mesmo
 * defeito que a moderação já corrigiu na hora para os posts.</p>
 *
 * <p>A limpeza acompanha a transação da punição (só depois do commit) e é a mesma operação do
 * {@code CacheInvalidator}: limpar aqui limpa o pod que atendeu a escrita, e o sinal chega às
 * outras instâncias.</p>
 *
 * <p>Cobertura declarada por categoria:</p>
 * <ul>
 * <li>{@code publicRanking}, {@code communitiesList} e {@code eventsList} filtram por sanção — por
 * isso são limpos aqui;</li>
 * <li>{@code publicProfiles} não entra: a limpeza dele é por chave, no dono do dado (edição de
 * perfil), e a visibilidade pública de conta banida é decidida a cada leitura;</li>
 * <li>{@code jobsList} é a exceção registrada: a listagem de vagas não consulta a sanção, então
 * quem expulsa não tem como disparar invalidação para ela — só o TTL segura.</li>
 * </ul>
 */
@Service
public class SanctionCacheInvalidator {

	private final CacheInvalidator cacheInvalidator;

	public SanctionCacheInvalidator(CacheInvalidator cacheInvalidator) {
		this.cacheInvalidator = cacheInvalidator;
	}

	/** Limpa, depois do commit da punição, as vitrines que filtram por sanção. */
	public void sancaoAplicada() {
		cacheInvalidator.afterCommit(CacheConfig.PUBLIC_RANKING, CacheConfig.COMMUNITIES, CacheConfig.EVENTS);
	}

	/** As vitrines que uma punição precisa derrubar — o teste de cobertura confere esta lista. */
	public static List<String> vitrinesFiltradasPorSancao() {
		return List.of(CacheConfig.PUBLIC_RANKING, CacheConfig.COMMUNITIES, CacheConfig.EVENTS);
	}
}