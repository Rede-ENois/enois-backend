# Agendamento — os jobs e a divisão por criticidade

Inventário dos `@Scheduled` do backend e o critério da divisão em pools de execução (entrega,
moderação, manutenção). Os jobs já rodam em três agendadores próprios (`agendadorEntrega`,
`agendadorModeracao`, `agendadorManutencao`), cada um com `spring.task.scheduling.pool.size` threads
e prefixo de thread próprio; cada anotação declara o bean do seu pool.

## Por que dividir

O agendador é um pool de 4 threads para todos os jobs (`SCHEDULING_POOL_SIZE`, padrão 4). Um job de
manutenção lento (varredura de mídia, importação, recálculo de economia) ocupa a thread e segura o
próximo job — inclusive os de entrega: aviso de mensagem, sinal entre pods, heartbeat do stream.
O usuário percebe como mensagem que demora a chegar.

O critério não é o módulo, é **o que o usuário sente**:

- **entrega** — mensagem, push, chamada, agenda, sinal entre pods: o que o usuário sente em segundos.
- **moderação** — denúncia, conteúdo, mídia, link, sanção: atraso é conteúdo impróprio no ar.
- **manutenção** — retenção, sincronização, importação, cálculo: pode atrasar sem ninguém notar.

O manifesto está em
[`PoolDeAgendamento`](../src/main/java/com/socialcoisa/rede/shared/scheduling/PoolDeAgendamento.java);
a classificação de uma tarefa pronta (cron, delay, rate) em
[`ClassificacaoDeAgendamento`](../src/main/java/com/socialcoisa/rede/shared/scheduling/ClassificacaoDeAgendamento.java).
A tabela abaixo é o catálogo de **decisão**: **83 anotações `@Scheduled` em 73 classes** no
código-fonte, contadas por método — **15 na entrega, 10 na moderação e 58 na manutenção**. O
contexto de teste registra **79 tarefas**: as 4 que faltam são de classe que a suíte desliga
(2 com `rede.media.migration.enabled=false`, 1 com `rede.media.dimensions.backfill.enabled=false`,
1 com `study-pairs.reminder-cron=-` e 1 pela configuração de executor). A contagem de decisão é provada por
[`CatalogoDeAgendamentoTests`](../src/test/java/com/socialcoisa/rede/shared/scheduling/CatalogoDeAgendamentoTests.java),
que lê a fonte; a de contexto, por `ScheduledPoolsTests`.

## Catálogo

| Classe | Método | Pool |
| --- | --- | --- |
| OriginAbuseGuard | releaseExpired, cleanup | manutenção |
| CalendarRecurrenceService | extendDue | entrega |
| CalendarReminderWorker | deliverDue | entrega |
| CallExpiryWorker | sweep | entrega |
| CoinEconomyService | scheduledRecalculate, scheduledMonthlyRecalculate | manutenção |
| CoinPurchaseMaintenanceWorker | expireOrders | manutenção |
| CoinService | reconcile | manutenção |
| RbuScheduler | closeDays | manutenção |
| RpaScheduler | settleCycle | manutenção |
| GitHubContributionSyncWorker | run | manutenção |
| DailyGameRewardsScheduler | payClosedDays | manutenção |
| EmoteCatalogScheduler | refreshDaily | manutenção |
| EventRecurrenceService | scheduledSpawn | entrega |
| EventSanitizationWorker | sanitize | moderação |
| MomentExpiryScheduler | expireDueMoments | entrega |
| ScheduledPostPublishWorker | publishDue | entrega |
| IdempotencyRetentionWorker | run | manutenção |
| SessionTokenHashMigration | rehashNewLegacyRows | manutenção |
| AuthSessionRetentionWorker | run | manutenção |
| IdentityPendingCleanupWorker | run | manutenção |
| IdentityReleaseWorker | tick | manutenção |
| PendingSignupCleanupWorker | run | manutenção |
| LinkedinContactInviteWorker | run | manutenção |
| ExternalJobRefreshScheduler | refreshNightly | manutenção |
| TalentPoolRetentionWorker | run | manutenção |
| MarketplaceGalleryImportWorker | importPublishedThemes | manutenção |
| MarketplaceSanitizeWorker | sanitize | manutenção |
| MarketplaceService | releaseExpired | manutenção |
| LazyUrlMigrationService | flipAndSweep | manutenção |
| MediaDeletionWorker | processPendingJobs | manutenção |
| MediaDimensionsBackfillWorker | run | manutenção |
| MediaMigrationWorker | run | manutenção |
| MediaPageRenderWorker | run | manutenção |
| MentorService | completeFinishedSessions, settleExpiredSessions | manutenção |
| MessageStreamHub | heartbeat | entrega |
| ConversationViewers | dropExpired | entrega |
| ReportAiTriageScheduler | triagePending | moderação |
| ContentAutomationSweepWorker | run | moderação |
| LinkSafetySweepWorker | sweep | moderação |
| MediaSafetySweepWorker | run | moderação |
| ModerationCleanupWorker | closeReportsAgainstBannedOrRemovedUsers | moderação |
| ModerationLearningService | learnWeights | moderação |
| SuspensionExpiryWorker | expireSuspensions | moderação |
| SuspiciousAutoBanWorker | run | moderação |
| SuspiciousContentSweepWorker | run | moderação |
| ContentChangeRetentionWorker | sweep | manutenção |
| ContentReconcileWorker | sweep | manutenção |
| EdgeCacheWorker | sweep | manutenção |
| NetworkSchedulerWorker | sweep | manutenção |
| NodeHealthWorker | sweep | manutenção |
| NodeUptimeService | run | manutenção |
| StandbySyncWorker | refreshDuringTheDay, fullSyncBeforeDawn | manutenção |
| StorageMultipartSweeper | run | manutenção |
| StorageOperationMetricsWorker | run | manutenção |
| StorageReplicationWorker | run | manutenção |
| CommunityApologyWorker | announce | manutenção |
| WeeklyDigestDeliveryRetentionWorker | run | manutenção |
| WeeklyDigestService | scheduledRun | manutenção |
| EmailLogRetentionWorker | run | manutenção |
| **MonitoringService** | flush, sampleResources, pruneMinutes, purgeOld | **entrega** (o fluxo de eventos do painel) |
| PapoRetoWorker | cortar | manutenção |
| ReputationRefreshWorker | refreshRankingColumn | manutenção |
| AuditLogRetentionWorker | run | manutenção |
| InstanceSignalPoller | sweep, purge | entrega (sinal entre pods) / manutenção (retenção) — a classe fica em entrega |
| OutboxRetentionWorker | run | manutenção |
| OutboxWorker | processPendingEvents | entrega |
| PanicModeService | refresh | manutenção |
| StudyPairReminderScheduler | expireProposals, remind | manutenção |
| TermometroWorker | cortar | manutenção |
| WrappedWorker | passo | manutenção |

## O que está ligado

- o critério e o catálogo, em código com docstring por pool;
- a classificação da tarefa pronta pelo `@Scheduled(scheduler = ...)` declarado na anotação, com
  fallback para a classe (`ClassificacaoDeAgendamento`);
- os três executores (`agendadorEntrega`, `agendadorModeracao`, `agendadorManutencao`), cada um com
  `SCHEDULING_POOL_SIZE` threads e thread `rede-sched-<pool>-*`;
- o log de boot com as tarefas por pool (`LogDaClassificacao`), contando pelo scheduler declarado;
- o teste de arranque confere que toda tarefa registrada declara o scheduler do pool do catálogo e
  que a soma continua a mesma (`ScheduledPoolsTests`). No contexto de teste os três pools são NoOp.

## Leitura em produção

- O log de boot mostra `agendamento por criticidade: {entrega=15, moderacao=10, manutencao=58}` no
  contexto completo (as três casas do catálogo de decisão). No contexto de teste, com 79 tarefas
  registradas, a soma cai para 79 — o log mostra o que o contexto ligou, não o catálogo inteiro.
- A thread de um job lento aparece no log estruturado com o prefixo do agendador. Enquanto a divisão
  não está ligada, o prefixo é sempre `rede-sched-`; depois, `rede-sched-entrega-*`,
  `rede-sched-moderacao-*` e `rede-sched-manutencao-*`.
- Latência de rota (o que o usuário sente) é medida pelo `http.server.requests` — ver
  [`PERFORMANCE.md`](PERFORMANCE.md).
