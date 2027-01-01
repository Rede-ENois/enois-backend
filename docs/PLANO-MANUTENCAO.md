# Plano de manutenção e performance

Documento vivo. Cada item tem dono, evidência e uma condição de saída que pode ser verificada — não
é lista de desejos. Atualizado a cada fase concluída.

Baseline medido em 2026-12-01, sobre `qa`.

## Retrato do projeto

| Repositório | Tamanho | Linhas | Dificuldade | Nota |
| --- | --- | --- | --- | --- |
| `enois-backend` | 17 MB | 202k (main) + 150k (test) | alta | 65 módulos, 1.074 endpoints, 331 migrações, 74 `@Scheduled` |
| `enois-frontend` | 49 MB | 132k | alta | 1.640 arquivos, `feed.tsx` com 1.973 linhas, 6.768 violações de lint suprimidas em 142 arquivos |
| `enois-design-system` | 7,5 MB | 139k | média-alta | consumido por todas as telas; mudança quebra tela |
| `Api-gateway` | 47 KB | Go | baixa | o melhor tamanho/risco da casa |
| `enois-distributed` | 1,4 MB | Java + Python | média | ativo, escopo fechado |
| `enois-backend-kof`, `enois-kof-api`, `enois-kof-desktop` | 3 MB / 11 KB / 1 MB | Java/HTML/JS | alta, isolada | escopo fechado, ritmo lento (decisão: manter) |
| `epapo` | 363 MB | TS/Java/Lua | — | **aposentado** (fork do Jitsi substituído por chamadas P2P nativas) |
| `enois-infra`, `enois-security`, `enois-suporte` | KB | docs | baixa | conhecimento |

Confiabilidade medida (últimos 7 dias antes da baseline): backend 95 sucessos / 4 falhas; front 81
sucessos / 7 falhas / 6 cancelamentos. O sistema não está quebrado; está sob volume (594 PRs
mergeadas no backend e 508 no front só em novembro).

## Fases

### Fase 0 — Observar

Sem número de base não existe ganho comprovado.

| Item | Estado |
| --- | --- |
| p95/p99 de `/feed`, `/perfil`, `/mensagens` | pendente — instrumentar e coletar 7 dias |
| tempo de boot por etapa (Flyway, Hibernate, beans) | medido: ~50–115 s por contexto, sendo Flyway ~10 s e EMF ~20 s |
| uso de memória e CPU por contêiner | pendente — coletar com o painel do Prometheus |

### Fase 1 — Travões

| Item | Estado |
| --- | --- |
| Suíte crítica no PR (`-Pcriticos`) | entregue — #1081, 331 testes em 4m35s |
| Suíte fora do caminho de deploy | entregue — front #1173, backend #1079 |
| ArchUnit nas fronteiras de módulo | em andamento |
| Baseline de lint do front travado | pendente |

### Fase 2 — Gigantes

Nenhuma classe acima de 800 linhas, nenhuma rota acima de 600.

| Classe | Linhas | Estado |
| --- | --- | --- |
| `S3GatewayController` | 2.509 | em andamento |
| `StorageCatalogService` | 1.789 | aguardando |
| `JobContractController` | 1.142 → `JobController` 808 + `JobApplicationController` 338 | em andamento |
| `GetFeedService` | 961 | aguardando |
| `routes/feed.tsx` | 1.973 | aguardando (front, exige views no design system) |

### Fase 3 — Performance (feed, perfil, mensagens)

| Achado | Evidência | Plano |
| --- | --- | --- |
| N+1 no feed | `GetFeedService` chama `postRepository.findByIds` 7 vezes, `userProfileRepository.findAllByIds` 5, `postRepository.findActiveByType` 6 no mesmo fluxo | consolidar em uma consulta por conceito, com prova de p95 antes/depois |
| TTL curto demais | perfil, comunidades, eventos e vagas em 20 s | TTL por categoria, com o dado que justifica cada número |
| 74 `@Scheduled` no mesmo pool | `spring.task.scheduling.pool.size=4` | separar por criticidade (entrega, moderação, manutenção) |
| Custo de boot | Flyway + EMF ≈ 30 s de ~50–115 s | avaliar `ddl-auto` e inicialização preguiçosa por perfil |

### Fase 4 — Sustentar

Dívida com dono e prazo; revisão mensal das métricas; dívida total caindo mês a mês.

## Segurança

Ver [`SEGURANCA-VERIFICACAO.md`](SEGURANCA-VERIFICACAO.md). Das 26 descobertas abertas no repositório
privado, 15 estão barradas no código, 3 dependem de rotação/operação e 2 são lacunas pequenas.

## Regra de manutenção que vale para todo PR

- Classe nova ou alterada não passa de 500 linhas; 500–599 é dívida registrada; 600 bloqueia.
- Teste e implementação no mesmo commit; correção tem teste que falha no código antigo.
- Nenhuma violação nova de lint: o baseline só diminui.
- Performance só se muda com medição antes e depois, no mesmo ambiente.