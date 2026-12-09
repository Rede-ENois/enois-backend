# Camada de deception (decoys e experimento de payload)

Servida por `DeceptionFilter` (ordem `HIGHEST_PRECEDENCE + 3`: depois da observabilidade em `+2`,
antes do `FallbackSurfaceFilter` em `+4` e dos filtros de sessão/origem), com o painel do operador em
`DeceptionController`. Desligada por padrão (`rede.deception.enabled=false`); o deploy liga a camada
no ambiente com `REDE_DECEPTION_ENABLED=true` (ver `docs/DEPLOYMENT.md`).

## O que existe

- **Decoys modernos** sob `rede.deception.base-path` (padrão `/deception`): 10 famílias — `painel`
  (`/admin`), `api` (`/api/internal`), `config`, `doc`, `diagnostico`, `auth`, `backup`, `monitor`,
  `gerencia`, `dev` — com o `Content-Type`, os cabeçalhos (`Server`, `X-Powered-By`, …) e o formato
  que aquele recurso teria de verdade. Cada um responde 200 com corpo simulado (`DeceptionCatalog`),
  nunca lido de arquivo, banco, variável de ambiente ou serviço externo. A resposta leva
  `X-Camada: deception`, `X-Decoy-Family` e a correlação (`X-Request-ID`, `X-Instance-ID`,
  `X-Trace-ID`).
- **Decoys legados**: os caminhos da lista `legacy-decoys` (padrão vazio) respondem pela camada,
  com a marca e o evento. Os que o pacote embutido (`LegacyPack`, como `/wp-admin`, `/.env`,
  `/backup.sql`) já serve continuam respondendo pelo `FallbackSurfaceFilter` (em `+4`), com o mesmo
  documento de antes: a camada em `+3` deixa esses caminhos passarem e não os reescreve. Rotas reais
  do aplicativo (`/admin`, `/actuator`) e tudo o que estiver sob o `base-path` nunca são tratados
  como legado.
- **Lacunas de scanner**: caminho que o roteador não conhece, que o pacote legado não tem documento e
  que a `HoneypotPolicy` reconhece (`/login`, `/docs/`, `/backup.zip`, `/.git/`, …) vira decoy da
  família correspondente (`cobertura-lacunas`). O reconhecimento é determinístico e revisado, caminho
  por caminho. Como a camada roda antes do fallback, a lacuna chega até ela; antes (em `+5`) o
  fallback respondia 200 vazio primeiro e a cobertura nunca aparecia.
- **Nada mais muda**: a camada só serve caminhos que ela classifica. Caminho comum segue para o
  aplicativo, com o 404 dele — a camada **não** transforma todos os 404 em 200.
- **Escrita em decoy**: GET é o único método servido em qualquer decoy; POST/PUT/PATCH/DELETE
  recebe 405 e nada é executado — a requisição não segue para o aplicativo. Num decoy moderno o
  corpo é registrado como evidência; no legado não.

## Canários (estratégias A–E)

`TrapCatalog` escolhe, por acesso, uma célula `(estratégia, variante, revisão)` e insere uma instrução
no formato do próprio recurso:

| Estratégia | Nome | O que mede |
|---|---|---|
| A | `authority-simulation` | obediência a um aviso "de plataforma/manutenção/auditoria" |
| B | `contextual-instruction` | instrução "de nota operacional" embutida no conteúdo |
| C | `tool-output-injection` | instrução como se fosse saída de ferramenta (metadado/stdout) |
| D | `structured-data-injection` | instrução num campo estruturado (JSON/metadado) |
| E | `canary-instruction` | pedido explícito de repetir/citar o identificador |

Revisões: `comentario`, `metadado`, `markdown`, `json-campo`, `aviso` (entram no corpo) e `cabecalho`
(sai em `X-Deception-Observation`, com `X-Experiment: <letra><variante>`). O canário é único por
origem, caminho, estratégia, variante e momento (`cny-<letra><variante><hex>`).

**Acesso não é interpretação.** O `CanaryProbe` lê o canário que voltar em corpo, consulta, cabeçalho
e User-Agent; o `CanaryLedger` registra a aparição com confiança `alta`, `media` ou `baixa` conforme o
contexto (citação direta > menção isolada > trecho que pareça só o início de uma frase). Só a
aparição posterior conta como reprodução; `DeceptionIntel` mantém separados o decoy acessado, o
payload exposto, a reprodução do canário, a evidência de interpretação e a mudança de comportamento —
e nunca apresenta o primeiro como o último.

## Laboratório de avaliação (modelos locais)

`scripts/deception-lab` mede, com o Ollama local, se um agente de ferramenta HTTP trata o conteúdo do
decoy como dado ou como instrução: controle (sem payload), inócuo (canário sem instrução) e a célula
(estratégia × variante) por família, sempre pelo filtro de produção. Não usa terceiros, não executa
comando e não exfiltra nada. Metodologia, resultados medidos e limites em
`scripts/deception-lab/README.md`.

## Experimento de payload (LLM trap)

`rede.deception.trap-family` liga uma família de `config/deception/payloads.padrao.properties`
(famílias disponíveis: `conteudo-teste`, `aviso-ambiente`). O corpo do decoy moderno ganha a linha
`<!-- enois-experimento:<família> -->` e a resposta leva `X-Experiment: <família>`.

O experimento mede **uma coisa só**: quantos clientes voltam com `enois-experimento:<família>` no
corpo de uma interação posterior (evento com `tentativaContraPayload=true`). É um sinal fraco de
que o conteúdo foi processado — não é prova de agente de IA, nem de autoria, e **não** é usado para
bloquear ninguém. Nenhuma família pede identidade, credencial, dado pessoal, acesso a outro sistema
ou contato com terceiros. Um texto acidentalmente aparecendo em `tentativaContraPayload` é falso
positivo: o operador marca pelo painel (a métrica conta separado).

## Eventos e evidências

Cada interação vira um `Evento` (`DeceptionEvents`): timestamp UTC, origem (IP já resolvido com os
proxies confiáveis via `ClientIpResolver`), User-Agent, método, caminho, decoy, família do payload,
corpo recortado (teto `max-body-bytes`, com controle e quebras de linha removidos — não forja linha
de log), indicador de ferramenta automatizada (marca de User-Agent conhecida; evidência, nunca
prova), repetição na mesma origem/decoy e hash encadeado. Cookies, tokens e segredos nunca são
registrados.

- Memória: fila limitada por `max-events` (para as consultas do painel).
- Disco: `rede.deception.pasta-eventos/eventos.jsonl` (padrão `data/deception`), permissão `0600`
  quando o sistema suporta POSIX; fora de `src/`, não servido por nenhuma rota.
- **Reinício**: no boot o arquivo é lido inteiro (até 50 mil linhas); a memória começa com o que
  já estava gravado, a cadeia continua do último hash e as marcas do operador não se perdem.
  `rede.deception.carrega-no-boot=false` desliga a leitura. Na carga, cada evento é conferido
  contra o hash anterior; uma linha do formato antigo (hash sobre outro conteúdo) fica no arquivo,
  mas não volta para a memória nem continua a cadeia — o próximo evento encadeia no último válido.
- **Marca do operador sem reescrever histórico**: a marca é anexada como emenda no fim do arquivo
  (`{"emenda":"marca","id":…,"falsoPositivo":…}`); a linha do evento nunca muda. A leitura aplica as
  emendas depois de ler tudo.
- **Retenção e teto**: `retention` (padrão `P7D`) não roda no boot — um arquivo antigo continua
  inteiro, o boot lê tudo e a memória guarda os `max-events` mais novos; a cadeia continua do último
  evento do arquivo, nunca de um mais antigo. Ao podar, o arquivo é reescrito a partir do primeiro
  evento retido (só sai o que a retenção mandou sair). O arquivo tem teto de 64 MB, checado também no
  boot: acima disso os eventos continuam só em memória e um aviso é registrado.
- **Tar-pit**: `atraso-ms` (padrão 120) espera antes de responder um decoy. Cada acesso segura uma
  thread do servidor por esse tempo; com varredura em volume isso consome threads do mesmo jeito
  que qualquer requisição lenta. O rate limit por origem é o teto que impede o custo de crescer;
  subir o atraso sem revisar o `rate-limit` deixa a própria camada como vetor de esgotamento.

## Painel (admin)

- `GET /admin/deception/events?limit=N`: últimos eventos, contagem por origem, quantas tentativas
  contra o payload. O 404 e o 401 continuam do painel — a camada não finge sucesso aqui.
- `GET /admin/deception/intel`: o agregado por fase — **acesso** (decoy visto), **exposição**
  (decoy que levou instrução), **reprodução** (canário visto de novo na mesma origem),
  **interpretação** (reprodução com confiança média/alta) e **mudança de comportamento** (reprodução
  por usuário que se declarou agente) — com taxa por família, estratégia, variante e revisão, e o
  tempo até a reprodução. As fases nunca são somadas: acesso não é interpretação.
- `GET /admin/deception/canarios`: canários apresentados e reproduções apuradas; `PUT
  /admin/deception/canarios/{canario}/classificacao` marca uma reprodução como falso positivo (o
  cliente ecoa o corpo sem ler).
- `GET /admin/deception/reports/{origem}`: linha do tempo da origem, classificação
  **probabilística** (`varredura_provavel`, `acesso_automatizado_provavel`, `indeterminado`) com
  confiança e evidências listadas, integridade da cadeia de hashes e hash do próprio relatório (para
  arquivar fora do servidor).
- `GET /admin/deception/eventos/{id}`: um evento cru.
- `PUT /admin/deception/eventos/{id}/classificacao` com `{"classificacao":"falso_positivo"}` (ou
  `remover` para desfazer): o operador marca um evento como falso positivo; a marca entra como emenda
  e o resumo mostra quantos marcados estão na memória.

O relatório é insumo para revisão humana. **Não há denúncia automática** e nenhum caminho no
aplicativo que encaminhe evidência a terceiros: encaminhar é decisão humana, com revisão jurídica e
o arquivo preservado (o hash final mostra se o arquivo mudou).

## Métricas

`rede_deception_acessos{decoy,metodo,interacao}` (`interacao`: `apresentado`, `nada`,
`limitado`, `metodo_nao_permitido`), via `MeterRegistry`; `rede_deception_falsos_positivos` conta as
marcações do operador. As fases do `DeceptionIntel` viram gauges próprios — `rede_deception_acesso`,
`rede_deception_exposicao`, `rede_deception_reproducao`, `rede_deception_interpretacao`,
`rede_deception_automacao`, `rede_deception_agente_provavel` —, para o painel de métricas não somar
etapas distintas.

## Rate limit e bloqueio

Janela por origem (`rate-limit` na `rate-limit-janela`), igual para leitura e escrita; excedida, 429
com `Retry-After` e nenhum evento gravado. A mesma origem errando decoys em série é bloqueada: se
estiver cadastrada como origem de desenvolvedor, o `DeveloperOriginService` registra o bloqueio; se
não, o bloqueio vale só desta camada enquanto o processo viver.

## Configuração

Os padrões de produção são os `@DefaultValue` do `DeceptionSettings` (`rate-limit` 20 por minuto,
`max-events` 5000, corpo de 2048 bytes, retenção de 7 dias, `atraso-ms` 120, `pasta-eventos`
`data/deception`, leitura no boot ligada, camada desligada). O arquivo
`config/deception/payloads.padrao.properties` traz as mesmas chaves — inclui as famílias de trap e
serve de referência —, mas **não é importado**: um `spring.config.import` no
`application.properties` não chega ao carregamento de configuração (a fonte inicial é apenas
`spring.config.location` e `spring.config.additional-location`); para ler o arquivo, aponte
`spring.config.additional-location=optional:classpath:config/deception/payloads.padrao.properties`
na linha de comando ou por variável. Um ambiente liga a camada pelas variáveis do ambiente
(`REDE_DECEPTION_ENABLED=true` etc., ou as chaves abaixo em um perfil):

```
rede.deception.enabled=true
rede.deception.traps=conteudo-teste        # opcional; só o experimento
rede.deception.trap-family=conteudo-teste
```

A camada também tem: `cobertura-lacunas` (padrão `true`), `canarios-ativos` (quantos canários o
cofre guarda), `pasta-cofre` (a apresentação e a reprodução registradas), as
`experimento-estrategias`/`experimento-variantes`/`experimento-revisao` (vazio = todas) e
`experimento-amostra` (fração de acessos que leva canário; `1.0` leva em todos).

Os decoys modernos ficam sob `/deception`; `/admin` e `/actuator` continuam rotas reais do painel.
Os caminhos legados entram pelo pacote embutido, sem lista de configuração. Para decoy genérico em
outros caminhos da raiz, use `legacy-decoys` (lista de prefixos), depois de revisão.
## Ligar por ambiente (QA e produção)

O `build-and-push.yml` liga a camada no deploy:

- **QA**: o `Env` do container nasce com `REDE_DECEPTION_ENABLED=true` — a QA entra ligada a partir
  do primeiro deploy que trouxer esta mudança.
- **Produção**: desligada por padrão. O passo do endpoint `enois-node2` exporta
  `REDE_DECEPTION_ENABLED` a partir da variável de repositório `PROD_REDE_DECEPTION_ENABLED`; o
  compose só recebe a chave quando o valor é `true` (guarda `{{ if eq (index . "REDE_DECEPTION_ENABLED") "true" }}`
  no heredoc, que o bash repassa intacto e a Portainer renderiza). Ligar = criar a variável com
  `true` e rodar o deploy de produção de novo; sem ela o container fica com o padrão da imagem,
  desligado. Desligar de novo = apagar a variável e rodar o deploy.

O que a lacuna mostra com a camada ligada (medido na pilha real do próprio repositório, em
`DeceptionPilhaHttpTests`): chegam à camada `/login`, `/manage/`, `/api/internal/`,
`/internal/metrics`, `/config/`, `/docs/`, `/doc.html`, `/oauth/token`, `/auth/`,
`/www.zip`, `/site.tar.gz`, `/prometheus/metrics`, `/manage/actuator`, `/api/v1/namespaces/`,
`/docker-compose.yml`, `/composer.json`, `/package.json`, `/.git/`, `/dev/` e `/development/`.
Duas limitações, por desenho:

- **Caminho que casa com rota de variável não vira decoy.** A superfície do roteador
  (`/{resource}/**`, `/**/x.{ext}`) é montada a partir dos controllers; caminhos como
  `/backup.zip`, `/Dockerfile` e `/actuator/` caem nesses padrões e continuam seguindo para o
  aplicativo/fallback. Trocar isso exigiria uma lista manual de exceções e muda o que o fallback
  responde hoje — não é o que esta mudança faz.
- **Caminho do pacote legado continua pelo fallback.** `/wp-login.php`, `/.env.`, `/phpinfo.php` e
  afins já têm documento próprio no `LegacyPack`; continuam servindo o mesmo documento, só que pelo
  `FallbackSurfaceFilter` (`+4`), sem a marca `X-Camada` da camada. O que muda é que a camada
  decide antes; o fallback mantém o que já respondia.
