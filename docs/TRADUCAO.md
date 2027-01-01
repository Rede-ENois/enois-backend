# Tradução de publicações (LibreTranslate)

A tradução de posts é opcional e desligada por padrão. Quando habilitada, o backend chama um
LibreTranslate **interno** (serviço na `enois-node3` atrás do Traefik); o navegador nunca fala com
o motor nem baixa modelo, e não há script, banner ou widget de terceiro na página.

## Como funciona

1. `PostView.language` é derivado na leitura (`pt-BR`, `en`, `es` ou `und`). A detecção é
   determinística, ignora blocos de código, HTML, URLs e menções; na dúvida devolve `und` e o
   cliente não oferece tradução automática.
2. O cliente decide: botão manual "Traduzir" no post ou a preferência
   **Ativar tradução automática de postagens** (desligada por padrão; o texto avisa que consome
   recursos). A interface do app é traduzida por catálogos do front, feitos em desenvolvimento;
   nada da interface passa pelo motor de tradução em tempo de execução.
3. O front chama `POST /feed/posts/{postId}/translations` com `{"targetLanguage":"pt-BR"}`.
4. O backend busca o post respeitando a visibilidade para quem pediu (inclusive anônimo),
   detecta o idioma de origem, retorna o original quando já está no idioma de destino, consulta o
   cache e só então chama o LibreTranslate.
5. A resposta é `{ postId, sourceLanguage, targetLanguage, content, articleBody, cached }`.
   O texto devolvido **não é reprocessado como Markdown/HTML**: os trechos protegidos voltam
   idênticos ao original.

## Blocos de código nunca são traduzidos

Antes de qualquer texto sair, `ProseProtector` troca por tokens opacos:

- cercas Markdown ```` ``` ````/`~~~` (fechadas ou não) e blocos `<pre>`/`<code>`;
- código inline entre crases;
- tags HTML, entidades, links Markdown/imagens, URLs;
- menções, hashtags, figurinhas (`:codigo:`), marcadores de mídia e prefixos de lista/citação.

O motor recebe só a prosa. Na volta, cada token tem de aparecer exatamente uma vez; se sumir,
duplicar ou mudar, a tradução é recusada com `502 TRANSLATION_FAILED` em vez de entregar um post
com código corrompido. O teste de unidade trava o caso de um tutorial Java:
o bloco inteiro, comentários e strings inclusos, volta byte a byte igual.

## Cache

`content_translations` guarda a tradução por `SHA-256(tipo|postId|idiomaDestino|hashConteudo)`,
onde `hashConteudo` cobre `content` e `articleBody`. Editar o post muda o hash e gera nova
tradução; repetir o pedido no mesmo idioma não chama o motor de novo. A escrita duplicada em
corrida é ignorada.

## API

```
POST /feed/posts/{postId}/translations
Content-Type: application/json

{"targetLanguage":"pt-BR"}
```

- Rota pública de escrita (post público é lido por visitante); `X-Session-Token` é opcional e,
  quando presente, respeita bloqueios e visibilidade de seguidores. O endpoint está na lista
  pública de `WriteRouteInterceptor` e no teste `AutomatedWritePathsTests`.
- Limitada por IP em `rede.security.rate-limit.translation.limit` (padrão 60 por 15 min).
- Erros: `400 INVALID_TARGET_LANGUAGE`/`TARGET_LANGUAGE_REQUIRED`, `404` post invisível/inexistente,
  `429 RATE_LIMITED`, `502 TRANSLATION_FAILED`, `503 TRANSLATION_UNAVAILABLE` (motor desligado ou
  fora do ar).
- Idiomas de destino: `pt-BR`, `en`, `es` (normalizados para `pt`, `en`, `es` no LibreTranslate).
- Hoje traduz `content` e `articleBody`. `pageHtml` (página HTML) e `repostOfContent` (citação)
  ficam como estão; a página é um documento próprio e não é reescrita pelo tradutor.

## Preferências da conta

`GET/PUT /me/preferences` ganharam:

- `preferredLocale`: `"pt-BR"`, `"en"`, `"es"` ou `null` (detectar pelo aparelho). Valor fora
  disso é `400 INVALID_LOCALE`; vazio limpa a escolha.
- `autoTranslatePosts`: booleano, padrão `false`. É opt-in porque cada tradução nova consome CPU
  e memória do motor no servidor.

Atualizações parciais preservam os dois campos, assim como a troca de tema e os descartes de
aviso da madrugada/novidades.

## Configuração

```properties
rede.traducao.enabled=${REDE_TRADUCAO_ENABLED:false}
rede.traducao.base-url=${LIBRETRANSLATE_URL:http://libretranslate:5000}
rede.traducao.api-key=${LIBRETRANSLATE_API_KEY:}
rede.traducao.timeout-seconds=${LIBRETRANSLATE_TIMEOUT_SECONDS:20}
rede.security.rate-limit.translation.limit=${TRANSLATION_RATE_LIMIT:60}
rede.security.rate-limit.translation.window-minutes=15
```

O padrão desligado mantém deploys existentes intactos. No deploy atual o motor roda na
`enois-node3` (endpoint `12` do Portainer), na rede `epapo-prod_epapo`, com a imagem fixa
`libretranslate/libretranslate:v1.11.0` e o volume `enois-libretranslate-models`. O contêiner não
publica porta: o Traefik de borda publica `https://meet.enois.ia.br/libretranslate` (TLS Let's
Encrypt, prefixo removido) e só aceita os IPs de saída `154.12.230.222` (backend de QA) e
`13.140.233.25` (backend de produção). Os deploys de QA e de produção definem
`REDE_TRADUCAO_ENABLED=true` e
`LIBRETRANSLATE_URL=https://meet.enois.ia.br/libretranslate` no
`.github/workflows/build-and-push.yml`; manifestos e passo a passo em
[`deploy/libretranslate/`](../deploy/libretranslate/README.md).

Sem `REDE_TRADUCAO_ENABLED=true`, o endpoint responde `503` e o front mostra o aviso de
indisponibilidade no lugar do resultado — nada quebra. O modelo de cada idioma é baixado no
primeiro uso com o volume vazio e pode demorar mais que o timeout padrão de 20 s; depois fica
guardado no volume.

## Limites conhecidos

- LibreTranslate é Python e roda no servidor; o "client-side" aqui é o controle do cliente
  (botão manual e preferência), nunca o modelo no navegador.
- O cache é uma tabela única; crescimento é proporcional a posts traduzidos em cada idioma.
- Tradução automática de posts não altera notificações, e-mails nem títulos de SEO.
