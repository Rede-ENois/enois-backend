package com.socialcoisa.rede.moderation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.socialcoisa.rede.moderation.application.port.out.AppealRepository;
import com.socialcoisa.rede.moderation.application.port.out.ReportRepository;
import com.socialcoisa.rede.moderation.application.port.out.SanctionRepository;
import com.socialcoisa.rede.moderation.domain.Appeal;
import com.socialcoisa.rede.moderation.domain.Report;
import com.socialcoisa.rede.moderation.domain.SanctionType;
import com.socialcoisa.rede.moderation.domain.UserSanction;
import com.socialcoisa.rede.notifications.application.NotificationService;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.shared.application.CacheConfig;
import com.socialcoisa.rede.shared.application.CacheInvalidator;
import com.socialcoisa.rede.shared.broadcast.InstanceBroadcaster;

/**
 * O banimento em si derruba as vitrines — e só quando a transação commita.
 *
 * <p>O caminho provado é o de recurso negado (SUSPENDED → BAN), que é o desfecho mais comum da
 * moderação. A prova é sobre o comportamento observável: a entrada da vitrine some no commit e
 * continua lá se a transação for desfeita.</p>
 */
@Tag("critico")
class SanctionCacheInvalidatorFlowTests {

	private static final Instant AGORA = Instant.parse("2026-11-01T12:00:00Z");

	private static final com.socialcoisa.rede.identity.application.port.out.AuthSessionRepository SESSOES =
		mock(com.socialcoisa.rede.identity.application.port.out.AuthSessionRepository.class);

	private CacheManager cacheManager;

	private SanctionRepository sanctions;

	private AppealRepository appeals;

	private SanctionService service;

	@BeforeEach
	void setUp() {
		cacheManager = new ConcurrentMapCacheManager(CacheConfig.PUBLIC_RANKING, CacheConfig.COMMUNITIES,
			CacheConfig.EVENTS);
		CacheInvalidator invalidator = new CacheInvalidator(cacheManager, mock(InstanceBroadcaster.class));
		sanctions = mock(SanctionRepository.class);
		appeals = mock(AppealRepository.class);
		service = new SanctionService(sanctions, appeals, mock(ReportRepository.class),
			mock(com.socialcoisa.rede.moderation.application.port.out.ReportedContentAuthorReader.class), mock(ReportedContentRemover.class),
			mock(NotificationService.class), mock(BanCleanupService.class), mock(UserProfileRepository.class),
			mock(ProvaDaPunicao.class), new SanctionCacheInvalidator(invalidator), Clock.fixed(AGORA, ZoneOffset.UTC));
	}

	private void vitrinesPreenchidas() {
		for (String nome : SanctionCacheInvalidator.vitrinesFiltradasPorSancao()) {
			cacheManager.getCache(nome).put("leitura", "conteudo anterior a punicao");
		}
	}

	private Appeal recursoPendente(String id) {
		return Appeal.create(id, "sanc_" + java.util.UUID.randomUUID(), "user_banido",
			"Mensagem de recurso suficientemente longa.", AGORA);
	}

	private void commit() {
		var synchronizations = TransactionSynchronizationManager.getSynchronizations();
		assertThat(synchronizations).isNotEmpty();
		TransactionSynchronizationManager.clear();
		synchronizations.forEach(TransactionSynchronization::afterCommit);
	}

	@Test
	void recurso_negado_derruba_as_vitrines_no_commit() {
		String appealId = "appl_" + java.util.UUID.randomUUID();
		var appeal = recursoPendente(appealId);
		when(appeals.findById(appealId)).thenReturn(Optional.of(appeal));
		var sancao = UserSanction.create("sanc_" + java.util.UUID.randomUUID(), "user_banido", "report_1",
			"Motivo da sancao", AGORA);
		when(sanctions.findById(anyString())).thenReturn(Optional.of(sancao));
		when(sanctions.save(any())).thenAnswer(invocacao -> invocacao.getArgument(0));

		TransactionSynchronizationManager.initSynchronization();
		vitrinesPreenchidas();
		service.denyAppeal(appealId, "admin_1", SESSOES);

		// Antes do commit nada muda: transação desfeita não tira ninguém do ar.
		assertThat(cacheManager.getCache(CacheConfig.COMMUNITIES).get("leitura")).isNotNull();
		commit();
		assertThat(cacheManager.getCache(CacheConfig.PUBLIC_RANKING).get("leitura")).isNull();
		assertThat(cacheManager.getCache(CacheConfig.COMMUNITIES).get("leitura")).isNull();
		assertThat(cacheManager.getCache(CacheConfig.EVENTS).get("leitura")).isNull();
	}

	@Test
	void a_transacao_desfeita_nao_derruba_vitrine_nenhuma() {
		String appealId = "appl_" + java.util.UUID.randomUUID();
		var appeal = recursoPendente(appealId);
		when(appeals.findById(appealId)).thenReturn(Optional.of(appeal));
		when(sanctions.findById(anyString())).thenReturn(Optional.of(UserSanction.create("sanc_x",
			"user_banido", "report_1", "Motivo", AGORA)));
		when(sanctions.save(any())).thenAnswer(invocacao -> invocacao.getArgument(0));

		TransactionSynchronizationManager.initSynchronization();
		vitrinesPreenchidas();
		service.denyAppeal(appealId, "admin_1", SESSOES);
		// Rollback: as sincronizações são descartadas sem afterCommit.
		TransactionSynchronizationManager.clear();

		for (String nome : SanctionCacheInvalidator.vitrinesFiltradasPorSancao()) {
			assertThat(cacheManager.getCache(nome).get("leitura")).isNotNull();
		}
	}

	@Test
	void sem_conteudo_punido_o_servico_nao_toca_em_cache() {
		// Um recurso inexistente responde erro antes de qualquer limpeza: nada de cache mexido.
		when(appeals.findById(anyString())).thenReturn(Optional.empty());
		vitrinesPreenchidas();
		try {
			service.denyAppeal("appl_inexistente", "admin_1", SESSOES);
		}
		catch (RuntimeException esperada) {
			// 404 de recurso inexistente: o efeito esperado do teste é a ausência de limpeza.
		}
		for (String nome : SanctionCacheInvalidator.vitrinesFiltradasPorSancao()) {
			assertThat(cacheManager.getCache(nome).get("leitura")).isNotNull();
		}
	}
}