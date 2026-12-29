package com.socialcoisa.rede.identity.application;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.socialcoisa.rede.identity.application.port.out.IdentityVerificationRepository;
import com.socialcoisa.rede.identity.domain.IdentityVerification;
import com.socialcoisa.rede.identity.domain.IdentityVerificationStatus;

/**
 * Cancela as verificações de identidade abertas além do prazo ({@link IdentityVerification#PRAZO}).
 *
 * <p>Quem iniciou e não concluiu fica em PENDING; sem este trabalho, a tentativa velha continuaria
 * "em andamento" e a tela pediria para esperar um desfecho que nunca chega. A leitura já cancela
 * ({@link IdentityVerificationService#current}); este trabalho só não deixa a conta parada até
 * alguém abrir a tela.</p>
 *
 * <p>Roda em lotes — o primeiro ciclo depois do deploy pode encontrar uma fila de contas vencidas,
 * e cada cancelamento é a própria transação.</p>
 */
@Component
public class IdentityPendingCleanupWorker {

	private static final Logger LOG = LoggerFactory.getLogger(IdentityPendingCleanupWorker.class);

	private final IdentityVerificationRepository repository;
	private final IdentityVerificationService service;
	private final Clock clock;
	private final boolean enabled;
	private final int lote;

	public IdentityPendingCleanupWorker(IdentityVerificationRepository repository,
			IdentityVerificationService service, Clock clock,
			@Value("${rede.identity.pending-cleanup-enabled:true}") boolean enabled,
			@Value("${rede.identity.pending-cleanup-batch:200}") int lote) {
		this.repository = repository;
		this.service = service;
		this.clock = clock;
		this.enabled = enabled;
		this.lote = Math.max(1, lote);
	}

	@Scheduled(initialDelayString = "${rede.identity.pending-cleanup-initial-delay-ms:60000}",
			fixedDelayString = "${rede.identity.pending-cleanup-interval-ms:3600000}",
			scheduler = "agendadorManutencao")
	public void run() {
		if (!enabled) {
			return;
		}
		try {
			int canceladas = purge();
			if (canceladas > 0) {
				LOG.info("Verificações de identidade sem desfecho há mais de {}h canceladas: {}",
					IdentityVerification.PRAZO.toHours(), canceladas);
			}
		}
		catch (RuntimeException failure) {
			LOG.warn("Falha ao cancelar verificações de identidade vencidas: {}", failure.getMessage());
		}
	}

	/** Devolve quantas tentativas saíram de PENDING (usado no teste e no log). */
	public int purge() {
		Instant limite = Instant.now(clock).minus(IdentityVerification.PRAZO);
		List<String> userIds = repository.pendingStartedBefore(limite, lote);
		int canceladas = 0;
		for (String userId : userIds) {
			IdentityVerification depois = service.cancelPendingBeyondWindow(userId);
			// A releitura pode ter voltado um desfecho legitimo (VERIFIED) no meio do caminho.
			if (depois != null && depois.state() == IdentityVerificationStatus.NOT_VERIFIED) {
				canceladas++;
			}
		}
		return canceladas;
	}
}
