# Cache de leitura

Política de cache das leituras públicas do backend: o que é guardado, por quanto tempo, quando é
descartado e o que **não** é cacheado. Tudo em memória do processo (Caffeine) — sem Redis, sem
infraestrutura nova.

## Regra que vale para tudo

**TTL é o tempo máximo de validade de uma entrada, não um intervalo de consulta.** Nada aqui agenda
`SELECT`: a entrada vence e a próxima requisição que precisar dela paga a consulta e repõe o cache.
Recurso que ninguém abre não gera consulta nenhuma. Quando a entrada vence e várias requisições
chegam juntas, `@Cacheable(sync = true)` faz uma consultar e as outras esperarem o resultado dela —
sem avalanche.

## Categorias

Os valores ficam em `application.properties` (`rede.cache.*`), lidos por
[`CacheProperties`](../src/main/java/com/socialcoisa/rede/shared/application/CacheProperties.java).
As figurinhas da comunidade continuam herdando `REDE_CACHE_DYNAMIC_TTL` (padrão 20 s); as vitrines
têm número próprio, ajustável por variável (`REDE_CACHE_PROFILES_TTL`, `REDE_CACHE_RANKING_TTL`,
`REDE_CACHE_COMMUNITIES_TTL`, `REDE_CACHE_EVENTS_TTL`, `REDE_CACHE_JOBS_TTL`).

### O TTL segue o invalidador, não o gosto

Com invalidação direta — a escrita limpa a entrada, ou a entrada do dono do dado — o TTL só cobre o
que escapou (sinal perdido entre pods, contador que muda por ação de terceiro) e pode ser maior.
Sem invalidação direta, o TTL é a **única** garantia de convergência e fica curto. Subir o TTL de uma
categoria sem provar que a escrita derruba a entrada é bug de produto, e é por isso que o teste
[`CacheTtlContractTests`](../src/test/java/com/socialcoisa/rede/shared/application/CacheTtlContractTests.java)
fixa o número de cada vitrine junto com o motivo.

| Cache | O que guarda | Chave | TTL | Teto | Quem invalida / o que o TTL cobre |
| --- | --- | --- | --- | --- | --- |
| `publicProfiles` | projeção pública do perfil (sem e-mail, sem dado de sessão) | `u:<username>` / `i:<id>` | 2 min | 5000 | edição/aparência/idade derrubam a entrada da pessoa; o TTL cobre credibilidade e contagem de posts |
| `publicRanking` | vitrine "quem está chegando agora" | `limit` | 60 s | 64 | escrita de perfil e punição limpam; o TTL cobre cadastro novo |
| `communitiesList` | vitrine de comunidades (filtros + paginação) | filtros + cursor + limit | 45 s | 500 | criar/editar/entrar/sair/apagar e punição limpam; o TTL cobre o texto suspeito |
| `eventsList` | vitrine de eventos | filtros + cursor + limit | 45 s | 500 | criar/editar/recorrência/presença/apagar e punição limpam; o TTL tira o evento que vence |
| `jobsList` | vitrine de vagas internas | filtros + cursor + limit | 20 s | 500 | publicar/editar/fechar/apagar limpam; **a punição não** — lacuna declarada, o TTL é a garantia |
| `communityStats` | contador da landing | — | 10 min | 4 |
| `externalJobs` | vagas importadas | consulta | 5 min | 16 |
| `pagePreviewCards` | cartão de compartilhamento (PNG) | post | 1 h | 16 |
| `gifSearch` | busca de GIF | termo + limit | 10 min | 200 |
| `githubRepositories` / `githubReadme` | importação do perfil | login | 3 min | 200 |
| `trendingGames` | contagem de PLAY_START das últimas 24 h por jogo ("jogados hoje"); os jogos são lidos a cada requisição, numa consulta só | — | 2 min | 4 |

**Só entra no cache o que é igual para todo mundo.** O que é do leitor — `joined` (sou membro),
`attending` (vou participar), `applied`/`saved` (já me candidatei, salvei), contagem de candidaturas
do dono — é calculado no controller, depois do cache, em consulta em lote. O cache guarda o recorte
público; a visão de cada leitor é montada por requisição. Prova em
[`PublicReadCacheHttpTests`](../src/test/java/com/socialcoisa/rede/shared/web/PublicReadCacheHttpTests.java).

## Invalidação

Escrita que muda o que está em cache derruba a entrada (`CacheInvalidator`), sempre **depois do
commit**: se a transação falhar, o cache continua como estava; um dado que não commitou nunca é
servido.

| Escrita | Descarta |
| --- | --- |
| criar/editar/entrar/sair/apagar comunidade | `communitiesList` |
| criar/editar/recorrência/apagar/confirmar presença em evento | `eventsList` |
| publicar/editar/fechar/apagar vaga | `jobsList` |
| editar perfil, trocar de usuário, ligar/desligar ranking, declarar idade | as entradas **daquela pessoa** em `publicProfiles` (id, nome antigo e nome novo) + `publicRanking` |
| restringir/banir, negar recurso, correção manual de penalidade | `publicRanking`, `communitiesList`, `eventsList` (`SanctionCacheInvalidator`, depois do commit) |

Perfil é invalidado por chave, não limpando o cache inteiro: uma edição não custa a leitura de todo
mundo.

**O cache é por pod.** Limpar aqui limpa o pod que atendeu a escrita; os outros servem a versão
anterior até o TTL vencer. O TTL é a garantia de convergência; a invalidação é a aceleração dentro do
pod que escreveu. O atraso no pior caso é o TTL da categoria — 2 min no perfil, 60 s no ranking,
45 s nas vitrines de comunidades e eventos, 20 s nas vagas. Cache compartilhado (Redis) só se um dia
esse atraso incomodar de verdade — hoje não incomoda e não vale a dependência.

### Lacunas declaradas

- **Vagas**: a listagem não consulta a sanção (`JobService.list` não tem `SanctionGateReader`), então
  banir o autor de uma vaga não derruba nada. Até a listagem filtrar, o TTL de 20 s é a única
  garantia e não sobe. Fechar a lacuna é decisão de produto: a vaga de conta banida sai da vitrine
  ou continua até alguém apagá-la?
- **Texto suspeito** (`SuspiciousText`): é configurado por propriedade e não dispara invalidação.
  Trocar o vocabulário vale a partir do TTL da vitrine (45 s em comunidades e eventos).

## Camada HTTP

`PublicReadCacheConfig` fecha o caminho navegador ↔ API para as leituras públicas:

- `ShallowEtagHeaderFilter` calcula um ETag do corpo; o navegador manda `If-None-Match` e leva
  **304 sem corpo** quando nada mudou.
- `Cache-Control: public, max-age=0, must-revalidate` — o corpo pode ficar guardado, mas nunca é
  servido sem conferir. A economia é o 304, não servir dado velho.
- **Requisição com sessão não entra nessa política**: `SecurityHeadersFilter` põe `no-store` em toda
  resposta autenticada, o interceptor não sobrescreve quem já decidiu, e o filtro de ETag ignora
  resposta `no-store`. Visão de leitor logado nunca vira cache público.
- Fora da lista: streaming, upload, mídia e qualquer escrita.

No front, o HTML da aplicação sai `no-store` (é a porta do app e carrega nonce de CSP de uso único) e
o `sw.js` sai `no-cache`, com `updateViaCache: "none"` no registro do service worker.

## Consultas que eram o gargalo

O cache não substitui consulta ruim. O que foi corrigido junto:

- **Coleções e murais**: os posts visíveis são carregados e enriquecidos em lote, preservando os
  conteúdos completos de página e artigo na resposta.
- **Vitrine de comunidades**: duas consultas por comunidade (contagem de membros e "sou membro")
  viraram duas por página, com `group by` — de ~40 consultas por página de 20 para 3.
- **Descoberta de grupos**: contagens, papéis e pedidos pendentes são consultados em lote por página;
  os dados do leitor são resolvidos a cada requisição.
- **Vitrine de eventos**: uma contagem de presenças por card virou uma consulta por página.
- **Resumo da rede**: os pedidos recebidos visíveis são contados no banco, sem carregar a lista de perfis.
- **Leitura de perfil**: `populateCounts` chamava `repository.save(...)` numa transação `readOnly` —
  o `save` virava `merge` (SELECT da linha) em toda abertura de perfil, sem nunca persistir nada.
  Removido.
- **Feed e perfis**: tags e mídias de posts e habilidades, objetivos e links de perfis usam
  carregamento antecipado em lotes de até 32 donos, reduzindo consultas em listagens.
- **Índices** (`V232__read_list_indexes.sql`): `users(created_at)`, `communities(created_at)` e
  `events(created_at)` para as vitrines que paginam por `created_at DESC`. Sem eles a primeira página
  varria e ordenava a tabela inteira.

## Como medir e ajustar

- Cada cache tem `recordStats()`: `requestCount`, `hitCount` e `evictionCount` do pod.
- Para mudar o frescor de uma categoria sem deploy de código: `REDE_CACHE_PROFILES_TTL=5s`,
  `REDE_CACHE_RANKING_TTL=5s`, `REDE_CACHE_COMMUNITIES_TTL=5s`, `REDE_CACHE_EVENTS_TTL=5s`,
  `REDE_CACHE_JOBS_TTL=5s`; `REDE_CACHE_DYNAMIC_TTL=5s` ainda vale para as figurinhas.
  Antes de SUBIR um número, confira o invalidador na tabela e o teste `CacheTtlContractTests`.
- Teste de comportamento (hit, expiração sob demanda, renovação, concorrência, falha de escrita sem
  sujeira): [`IntelligentCacheTests`](../src/test/java/com/socialcoisa/rede/shared/application/IntelligentCacheTests.java).
- Teste de invalidação cirúrgica do perfil:
  [`ProfilePublicCacheTests`](../src/test/java/com/socialcoisa/rede/profile/application/ProfilePublicCacheTests.java).

## O que não é cacheado

Feed, notificações, mensagens, conteúdo de post, reações, perfil próprio (`/me`) e todo dado que
depende de sessão. Continuam sendo leitura direta, com as regras de paginação por cursor que já
existiam. Respostas de escrita nunca passam pelo cache.
O feed da comunidade tem o índice `posts(community_id, status, channel_id, created_at)` para apoiar
a filtragem e a ordenação.
