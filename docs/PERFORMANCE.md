# Performance — como medir e como ler

Documento de medição: o que o backend já expõe, como cada número é lido (Prometheus/Grafana e o
diagnóstico por pod), quais consultas usar e qual é o número de base. É o lugar para conferir
"esta rota piorou?" com dado, não com impressão.

Política de cache: [`CACHE.md`](CACHE.md). Observabilidade de erro e logs: [`MONITORAMENTO.md`](MONITORAMENTO.md).

## O que já existe

- `spring-boot-starter-actuator` + `micrometer-registry-prometheus` (`pom.xml`).
- `management.metrics.distribution.percentiles-histogram.http.server.requests=true` — histograma por
  rota, o suficiente para `histogram_quantile`.
- `management.metrics.web.server.request.autotime.enabled=true` — toda requisição vira
  `http.server.requests` com os rótulos `method`, `status`, `uri`, `outcome`, `exception`.
- O endpoint do Prometheus (`/actuator/prometheus`) **não** está na exposição pública:
  `management.endpoints.web.exposure.include=${MANAGEMENT_ENDPOINTS:health}`. Quem raspa é o
  Prometheus do cluster, pelo endereço interno (ou pela porta separada de `MANAGEMENT_SERVER_PORT`).

## O rótulo `uri` é normalizado

O Micrometer usa o template do handler (`/feed/posts/{postId}`). Isso não bastava: requisição
recusada antes do MVC (limite de taxa, origem, sessão) chega sem template e o rótulo caía no caminho
cru — `/feed/posts/<uuid>` virava uma série nova por post; e o perfil carrega o nome da pessoa
(`/@ana`). Com o tráfego real, o valor de `uri` estoura o teto de tags do Boot
(`management.metrics.web.server.max-uri-tags`, 100): as séries excedentes são descartadas e o p95 da
rota que importa some justamente sob carga.

O normalizador (`shared/observability/RotaNormalizada` + `UriNormalizadaMeterFilter`) entra na
configuração do registry, **antes** do teto, e reescreve só o rótulo:

| Caminho bruto | `uri` da série |
| --- | --- |
| `/feed/posts/post_01J9ZK3M7Q4X/comments` | `/feed/posts/{id}/comments` |
| `/users/ana`, `/@ana` | `/users/{usuario}` |
| `/users/by-id/<uuid>` | `/users/by-id/{id}` |
| `/messages/<id>` | `/messages/{id}` |
| template do handler (`/feed/posts/{postId}`) | intacto |
| qualquer outra sondagem (`/wp-admin`, `/.env`) | `/outra` |

A lista fechada mora em `RotaNormalizada` e tem teste próprio (`RotaNormalizadaTests`): acrescentar
caminho é decisão registrada, não efeito colateral de um controller novo.

## Prometheus: as consultas

Taxa de requisição por rota (o volume que explica a latência):

```promql
sum by (uri) (rate(http_server_requests_seconds_count{application="rede"}[5m]))
```

p50/p95/p99 por rota nos últimos 5 minutos — **a consulta de referência do gate**:

```promql
histogram_quantile(0.50, sum by (le, uri) (rate(http_server_requests_seconds_bucket{application="rede"}[5m])))
histogram_quantile(0.95, sum by (le, uri) (rate(http_server_requests_seconds_bucket{application="rede"}[5m])))
histogram_quantile(0.99, sum by (le, uri) (rate(http_server_requests_seconds_bucket{application="rede"}[5m])))
```

Só a entrega (feed, perfil, mensagens), que é o recorte desta medição:

```promql
histogram_quantile(0.95, sum by (le, uri) (rate(http_server_requests_seconds_bucket{
  application="rede",
  uri=~"/feed.*|/users.*|/ranking|/messages.*"
}[5m])))
```

(`uri=~` casa expressão regular; como o rótulo é `/feed/posts/{id}`, o filtro por prefixo
`/feed.*` pega a rota sem precisar escapar as chaves.)

Relação de erro por rota (5xx não é latência, mas explica timeout no cliente):

```promql
sum by (uri, status) (rate(http_server_requests_seconds_count{application="rede", status=~"5.."}[5m]))
```

Séries visíveis por rota (deve ficar plano depois da normalização — se crescer, entrou caminho fora
da lista e caiu em `/outra`):

```promql
count by (uri) (http_server_requests_seconds_count{application="rede"})
```

Pods: compare sempre com `by (instance)` no sumário quando houver mais de uma réplica —
`uri` sozinho soma pod A e pod B:

```promql
histogram_quantile(0.99, sum by (le, instance, uri) (rate(http_server_requests_seconds_bucket{application="rede"}[5m])))
```

### Grafana

- Painel novo ("Entrega") com quatro linhas: `p50`, `p95`, `p99` e volume por `uri`.
- Painel de tendência: as mesmas consultas com `range` de 24 h e `le` por rota selecionada.
- Alerta de p95 do feed/posts acima de 800 ms por 10 minutos; alerta de 5xx acima de 1 % da taxa.

## Diagnóstico por pod (só admin)

`GET /admin/monitoring/latency` devolve p50/p95/p99 por rota a partir dos buckets do próprio registry
do pod. É para conferir na hora, depois de uma mudança, sem esperar a raspagem.

- **Só admin**: o `AdminRouteInterceptor` recusa `/admin/**` sem sessão (401) e sem `is_admin` (403);
  o controller repete a checagem com `AdminGuard`. O painel `/admin/monitoring/*` abre para
  moderador, mas o número de latência não — é ritmo do serviço inteiro.
- **A janela é do processo.** O Micrometer acumula desde o boot; `janelaMinutos` diz quanto o pod já
  viveu e `janelaCurta: true` avisa que a janela pedida é maior que isso. Tendência e janela móvel
  são do Prometheus.
- Parâmetros: `rota` (contém, sem caixa: `feed`, `users`, `messages`), `limite` (1 a 40),
  `minutos` (1 a 1440, só validação).
- Os percentis são estimados dos buckets do histograma — a mesma conta do `histogram_quantile`. O
  número é para achar a rota lenta, não para relatório de contrato.
- **Rota sem régua de buckets diz "não medido" (`-1`), nunca `0`.** A linha vale menos que qualquer
  medida na ordenação e cai para o fim, mesmo com o maior `max` da tabela: o p99 é a chave da lista,
  e usar o `max` da linha não medida para ordenar colocaria no topo justamente o que ninguém mediu.

## O que é medido e o que não é

Medido: latência do servidor inteiro em cada rota do MVC (inclusive o tempo de consulta ao banco,
porque está dentro da requisição), volume, status e a série de cada pod.

Não medido aqui: latência de CDN/navegador (é do front), tempo de uma consulta SQL isolada (use o
job de contagem de consultas do módulo, ex. `GetFeedQueryCountTests`) e trabalho de worker
`@Scheduled` (esses aparecem nos logs estruturados, não no `http.server.requests`).

## Número de base

O número de base desta entrega é **o procedimento e a rota de leitura**, não um valor de produção:
agente não roda carga nem lê métrica de produção. Os valores de referência entram no painel assim que
a primeira raspagem depois do deploy estiver no Prometheus, nos campos abaixo.

| Rota | p50 | p95 | p99 | Volume (req/min) | Coletado em |
| --- | --- | --- | --- | --- | --- |
| `/feed` | — | — | — | — | aguardando raspagem pós-deploy |
| `/feed/posts/{id}` | — | — | — | — | aguardando raspagem pós-deploy |
| `/feed/posts/{id}/comments` | — | — | — | — | aguardando raspagem pós-deploy |
| `/users/{usuario}` | — | — | — | — | aguardando raspagem pós-deploy |
| `/messages/{id}` | — | — | — | — | aguardando raspagem pós-deploy |
| `/ranking` | — | — | — | — | aguardando raspagem pós-deploy |

Referências locais que existem no repositório e servem de âncora para regressão de consulta (não de
latência): a montagem da página do feed com 20 posts custa 18 consultas (`GetFeedQueryCountTests`).

## TTL de cache — a decisão desta entrega

O TTL por categoria está em [`CACHE.md`](CACHE.md). O resumo da decisão: o número segue o
invalidador. Perfil, ranking, comunidades e eventos têm invalidação direta (a escrita limpa a
entrada) e por isso passaram de 20 s para 2 min, 60 s, 45 s e 45 s; vagas não têm (a listagem não
filtra sanção) e continuam em 20 s — **lacuna declarada**, não esquecimento.