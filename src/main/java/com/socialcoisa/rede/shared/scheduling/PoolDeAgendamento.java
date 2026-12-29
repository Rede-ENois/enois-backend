package com.socialcoisa.rede.shared.scheduling;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * O critério de divisão dos {@code @Scheduled} por pool, num lugar só.
 *
 * <p>Hoje todos os jobs dividem o pool do agendador do Boot. Um job lento (varredura de mídia,
 * importação, recálculo) segura a thread e atrasa o próximo — inclusive entrega de mensagem e
 * expiração de punição. A divisão separa o pool por <b>criticidade para o usuário</b>, não por
 * módulo:</p>
 *
 * <ul>
 * <li><b>entrega</b> — o que o usuário percebe em segundos: outbox (push, e-mail, notificação, aviso
 * de mensagem), sinal entre pods, presença em conversa, heartbeat do stream de mensagens, expiração
 * de chamada, mensagem agendada, lembrete e recorrência de agenda/evento, flush do painel de
 * monitoração. Job que atrasa aqui vira mensagem que não chega.</li>
 * <li><b>moderação</b> — o que protege a comunidade: triagem de denúncia, varredura de conteúdo,
 * mídia e link, auto-banimento, expiração de suspensão, limpeza de denúncias, aprendizado de peso e
 * triagem por IA. Atraso aqui é conteúdo impróprio no ar por mais tempo.</li>
 * <li><b>manutenção</b> — todo o resto: retenção, sincronização de rede/storage/GitHub, importações,
 * backfill de mídia, cálculo de economia e reputação, digest semanal, apologia. Pode atrasar sem o
 * usuário notar.</li>
 * </ul>
 *
 * <p>A tabela abaixo é o catálogo do que existe hoje: 81 anotações em 71 classes — 15 na entrega, 10
 * na moderação e 56 na manutenção (a conferência semanal do RBU é o job mais novo). O executor por pool é a etapa seguinte: o critério, a classificação
 * da tarefa pronta ({@link ClassificacaoDeAgendamento}) e o executor de manutenção já existem; a troca
 * dos {@code @Scheduled} de pool não está ligada nesta entrega e está registrada em
 * {@code docs/SCHEDULING.md}.</p>
 */
public final class PoolDeAgendamento {

	/** O que o usuário percebe em segundos (mensagem, push, chamada, agenda). */
	public static final String ENTREGA = "entrega";

	/** Nome do bean do pool de entrega, usado em {@code @Scheduled(scheduler = ...)}. */
	public static final String AGENDADOR_ENTREGA = "agendadorEntrega";

	/** Nome do bean do pool de moderação. */
	public static final String AGENDADOR_MODERACAO = "agendadorModeracao";

	/** Nome do bean do pool de manutenção. */
	public static final String AGENDADOR_MANUTENCAO = "agendadorManutencao";

	/** O que protege a comunidade (denúncia, conteúdo, sanção). */
	public static final String MODERACAO = "moderacao";

	/** Retenção, sincronização, importação, cálculo — pode esperar. */
	public static final String MANUTENCAO = "manutencao";

	/** Classes donas de jobs de entrega. */
	public static final List<String> ENTREGA_CLASSES = List.of("OutboxWorker", "InstanceSignalPoller",
		"ConversationViewers", "MessageStreamHub", "CallExpiryWorker", "CalendarReminderWorker",
		"CalendarRecurrenceService", "EventRecurrenceService", "ScheduledPostPublishWorker", "MomentExpiryScheduler",
		"MonitoringService");

	/** Classes donas de jobs de moderação. */
	public static final List<String> MODERACAO_CLASSES = List.of("ReportAiTriageScheduler",
		"ContentAutomationSweepWorker", "LinkSafetySweepWorker", "MediaSafetySweepWorker", "SuspiciousContentSweepWorker",
		"SuspiciousAutoBanWorker", "SuspensionExpiryWorker", "ModerationCleanupWorker", "ModerationLearningService",
		"EventSanitizationWorker");

	/** As classes de manutenção (o restante do catálogo de hoje). */
	public static final List<String> MANUTENCAO_CLASSES = List.of("OriginAbuseGuard", "CoinEconomyService", "CoinService",
		"GitHubContributionSyncWorker", "DailyGameRewardsScheduler", "EdrawMaintenanceWorker", "EmoteCatalogScheduler", "IdempotencyRetentionWorker",
		"SessionTokenHashMigration", "AuthSessionRetentionWorker", "IdentityPendingCleanupWorker", "IdentityReleaseWorker",
		"PendingSignupCleanupWorker", "LinkedinContactInviteWorker", "ExternalJobRefreshScheduler",
		"TalentPoolRetentionWorker", "MarketplaceGalleryImportWorker", "MarketplaceSanitizeWorker", "MarketplaceService",
		"LazyUrlMigrationService", "MediaDeletionWorker", "MediaDimensionsBackfillWorker", "MediaMigrationWorker",
		"MediaPageRenderWorker", "MentorService", "ContentChangeRetentionWorker", "ContentReconcileWorker",
		"EdgeCacheWorker", "NetworkSchedulerWorker", "NodeHealthWorker", "NodeUptimeService", "StandbySyncWorker",
		"StorageMultipartSweeper", "StorageOperationMetricsWorker", "StorageReplicationWorker", "CommunityApologyWorker",
		"WeeklyDigestDeliveryRetentionWorker", "WeeklyDigestService", "EmailLogRetentionWorker", "PapoRetoWorker",
		"ReputationRefreshWorker", "AuditLogRetentionWorker", "NetworkAlertHistoryService", "OutboxRetentionWorker", "PanicModeService",
		"StudyPairReminderScheduler", "TermometroWorker", "WrappedWorker", "DeceptionMetrics", "RbuScheduler",
		"RpaScheduler");

	private static final Map<String, List<String>> POR_POOL = Map.of(ENTREGA, ENTREGA_CLASSES, MODERACAO,
		MODERACAO_CLASSES, MANUTENCAO, MANUTENCAO_CLASSES);

	private PoolDeAgendamento() {
	}

	/**
	 * O pool da classe que declara o job. Classe desconhecida é manutenção — o critério fecha no lado
	 * que não promete pressa.
	 */
	public static String poolDaClasse(String nomeDaClasse) {
		for (Map.Entry<String, List<String>> pool : POR_POOL.entrySet()) {
			for (String classe : pool.getValue()) {
				if (classe.equals(nomeDaClasse)) {
					return pool.getKey();
				}
			}
		}
		return MANUTENCAO;
	}

	/**
	 * O pool de uma classe de job como o agendador a descobre: `Foo$Bar` conta no pool de `Foo`.
	 *
	 * <p>Sem o corte no `$`, uma classe interna do worker (`NodeUptimeService$RetentionWorker`) não
	 * casaria com o catálogo e cairia em manutenção pelo padrão — silenciosamente, mesmo que o job
	 * fosse de entrega. Hoje isso não muda nenhum pool; a etapa seguinte vai ler este resultado no
	 * log de boot como prova.</p>
	 */
	public static String poolDaClasseDeJob(String nomeDaClasseDoJob) {
		if (nomeDaClasseDoJob == null) {
			return MANUTENCAO;
		}
		int interno = nomeDaClasseDoJob.indexOf('$');
		return poolDaClasse(interno < 0 ? nomeDaClasseDoJob : nomeDaClasseDoJob.substring(0, interno));
	}

	/** A classe escreve o agendamento em algum pool do catálogo? */
	public static boolean noCatalogo(String nomeDaClasse) {
		for (List<String> classes : POR_POOL.values()) {
			if (classes.contains(nomeDaClasse)) {
				return true;
			}
		}
		return false;
	}

	/** As classes de um pool (vazio para pool desconhecido). */
	public static List<String> classes(String pool) {
		return POR_POOL.getOrDefault(pool, List.of());
	}

	/** Os três pools, na ordem de leitura do documento. */
	public static List<String> pools() {
		return List.of(ENTREGA, MODERACAO, MANUTENCAO);
	}

	/** O nome do bean do agendador de um pool, como declarado em {@code @Scheduled}. */
	public static String nomeDoAgendador(String pool) {
		return switch (pool) {
			case ENTREGA -> AGENDADOR_ENTREGA;
			case MODERACAO -> AGENDADOR_MODERACAO;
			case MANUTENCAO -> AGENDADOR_MANUTENCAO;
			default -> throw new IllegalArgumentException("pool de agendamento desconhecido: " + pool);
		};
	}

	/** O pool declarado por um nome de bean de agendador; vazio se não for um dos três. */
	public static Optional<String> poolDoAgendador(String nomeDoBean) {
		if (nomeDoBean == null) {
			return Optional.empty();
		}
		for (String pool : pools()) {
			if (nomeDoAgendador(pool).equals(nomeDoBean)) {
				return Optional.of(pool);
			}
		}
		return Optional.empty();
	}
}