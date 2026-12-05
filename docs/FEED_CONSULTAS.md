# Feed — montagem da página e consultas repetidas

## O que existe

`GetFeedService` decide **quais** posts entram em cada feed — "Para você", "Em alta", "Tudo",
"Salvos", comunidade, canal, corporativo, perfil — e `FeedPageAssembler` transforma esses posts em
`PostView` e calcula o cursor.

O cursor sai **da janela lida do banco**, não da lista exibida: um post escondido (bloqueio, repost
oculto, comunidade sem participação) encurta a página, e um cursor tirado da página exibida faria o
scroll infinito achar que chegou ao fim.

## Chamadas repetidas conhecidas — registradas, não corrigidas

A montagem já busca autor, mídia, enquete, contadores, selos e citação **em lote para a página
inteira**. O que ainda repete, e por quê:

| chamada | onde | quanto |
|---|---|---|
| `postRepository.findByIds` | perfil (`GetProfilePosts`), consulta direta (`GetPosts`), salvos (`getSavedFeed`), citação de repost (`enrich`), reposts de amigos misturados ("Para você") | **7 sítios** — cada um numa operação diferente; é a próxima candidata, mas corrigir sem mudar o contrato exige uma leitura única por requisição, o que é uma mudança de comportamento (ordem e filtragem), não um refactor |
| `userProfileRepository.findAllByIds` | autores dos potes do perfil de respostas (`GetProfileReplies`), autores da página (`enrich`), autores citados (`enrich`), quem repostou ("Para você") | **5 sítios** |
| `postRepository.findActiveByType` | as tabs legadas por tipo (`PROJECTS`, `NEWS`, `TUTORIALS`, `OPPORTUNITIES`, `REVIEWS`, `FUN`) | **6 chamadas**, uma por tab, no mesmo `switch` — uma por requisição, não por linha |

Fora desta lista, o módulo ainda tem **código sem uso** no serviço (não chamado por nenhuma rota):
`fromCache` (leitura do cache de feed), `filterByTab` e `matchesTab`. Ele não é exercitado por
nenhum caminho — e por isso não entra na lista acima. Remover é decisão dos mantenedores, com um
teste próprio; não foi feito aqui porque esta etapa não muda comportamento.

## A próxima etapa

A leitura em lote por **requisição** (um `PostReader`/`ProfileReader` injetado, com cache por
chamada) resolve os 7 sítios de `findByIds` e os 5 de `findAllByIds` sem tocar nas consultas por
tab. Precisa de teste de contagem de consultas por rota (o `GetPostsQueryCountTests` é o modelo do
que já existe) — é a prova de que a consolidação não muda o resultado.