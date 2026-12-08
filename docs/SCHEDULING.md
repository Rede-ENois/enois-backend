# Agendamento — os jobs e a divisão por criticidade

Inventário dos `@Scheduled` do backend e o critério da divisão em pools de execução (entrega,
moderação, manutenção). Hoje **todos** os jobs rodam no agendador do Boot, com
`spring.task.scheduling.pool.size` threads compartilhadas; esta entrega fixa o critério e cria o
executor de manutenção — ligar a divisão é a etapa seguinte (ver o fim do documento).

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
A tabela abaixo é o catálogo de **decisão**: **79 anotações `@Scheduled` em 70 classes** no
código-fonte, contadas por método — **15 na entrega, 10 na moderação e 54 na manutenção**. O
contexto de teste registra **75 tarefas**: as 4 que faltam são de classe que a suíte desliga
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

## O que foi feito nesta entrega (e o que não foi)

Feito:

- o critério e o catálogo, em código com docstring por pool;
- a classificação de uma tarefa pronta a partir do método executado
  (`classeNoNome`, `poolDe`, `porMetodo`) — o que o executor por pool vai consultar;
- o executor de manutenção (`agendadorManutencao`), separado e com thread
  `rede-sched-manutencao-*`;
- o log de boot com as tarefas por pool (`LogDaClassificacao`), que falha em silêncio nenhum:
  tarefa sem classe reconhecível aparece como manutenção;
- o teste de arranque: as 75 tarefas continuam registradas e o executor de manutenção sobe com o
  prefixo certo (`ScheduledPoolsTests`).

Não feito (e por quê): a troca do agendamento para os pools exigiria pôr os `@Scheduled` de entrega
e moderação em executores próprios. A rota limpa (um `@Scheduled` com identificador de scheduler por
classe) mexe nas anotações de ~11 + 10 workers; a rota sem tocar em anotação depende de mapear o
`Runnable` do agendador à classe dona, e a API de `ScheduledTask` não expõe isso de forma estável.
Nenhuma das duas cabe numa entrega "só configuração, sem mudar lógica" com prova de que nenhum job
deixou de rodar — por isso a divisão fica registrada aqui, com o critério, a classificação e o
executor já prontos.

## Próxima etapa (critério de aceite)

1. `@Scheduled` de entrega e moderação passa a declarar o scheduler do pool (`scheduler = "..."`),
   só as anotações dos workers listados acima — nenhuma lógica muda.
2. Cada pool nasce com `SCHEDULING_POOL_SIZE` threads (nada perde thread; a soma cresce).
3. O teste de arranque conta as tarefas por pool e exige a mesma soma de hoje (75 no contexto de
   teste) e a presença de cada classe no pool declarado.
4. O log de boot da `LogDaClassificacao` passa a bater com o que o contexto registrou — é a prova de
   que a anotação e o manifesto concordam.

## Leitura em produção

- O log de boot mostra `agendamento por criticidade: {entrega=15, moderacao=10, manutencao=54}` no
  contexto completo (as três casas do catálogo de decisão). No contexto de teste, com 75 tarefas
  registradas, a soma cai para 75 — o log mostra o que o contexto ligou, não o catálogo inteiro.
- A thread de um job lento aparece no log estruturado com o prefixo do agendador. Enquanto a divisão
  não está ligada, o prefixo é sempre `rede-sched-`; depois, `rede-sched-entrega-*`,
  `rede-sched-moderacao-*` e `rede-sched-manutencao-*`.
- Latência de rota (o que o usuário sente) é medida pelo `http.server.requests` — ver
  [`PERFORMANCE.md`](PERFORMANCE.md).
