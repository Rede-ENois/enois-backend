# Camada de deception (decoys e experimento de payload)

Servida por `DeceptionFilter` (ordem `HIGHEST_PRECEDENCE + 3`: depois da observabilidade, antes do
`FallbackSurfaceFilter` em `+4` e dos filtros de sessão/origem), com o painel do operador em
`DeceptionController`.

## O que existe

- **Decoys modernos** sob `rede.deception.base-path` (padrão `/deception`): `/deception/admin`,
  `/deception/api/internal`, `/deception/.env`, `/deception/api/debug`, `/deception/api/v1/admin`,
  `/deception/actuator`, `/deception/actuator/env`, `/deception/actuator/heapdump`,
  `/deception/swagger-ui`, `/deception/graphql`, `/deception/config`, `/deception/backup`,
  `/deception/database`, `/deception/internal/*`, `/deception/debug/*`. Cada um responde 200 com
  corpo simulado (`DeceptionCatalog`), nunca lido de arquivo, banco, variável de ambiente ou serviço
  externo.
- **Decoys legados** (raiz): caminhos que o pacote embutido (`LegacyPack`) já servia — `/wp-admin`,
  `/.env`, `/backup.sql`, `/phpmyadmin/`, `/admin.php`, `/server-status`, as famílias `*.php` com
  `@admin`, etc. — passam por este filtro antes do `FallbackSurfaceFilter`: o corpo continua sendo o
  do pacote embutido (nenhum arquivo real), mas a interação vira evento, conta no rate limit e entra
  no hash encadeado. Rotas reais do aplicativo (`/admin`, `/actuator`) e tudo o que estiver sob o
  `base-path` nunca são tratados como legado.
- **Nada mais muda**: a camada só serve caminhos que ela classifica. Caminho comum segue para o
  aplicativo, com o 404 dele — a camada **não** transforma todos os 404 em 200.
- **Escrita em decoy**: GET é o único método servido em qualquer decoy; POST/PUT/PATCH/DELETE
  recebe 405 e nada é executado — a requisição não segue para o aplicativo. Num decoy moderno o
  corpo é registrado como evidência; no legado não.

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
  `rede.deception.carrega-no-boot=false` desliga a leitura.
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
`limitado`, `metodo_nao_permitido`), via `MeterRegistry`.
`rede_deception_falsos_positivos` conta as marcações do operador.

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

Os decoys modernos ficam sob `/deception`; `/admin` e `/actuator` continuam rotas reais do painel.
Os caminhos legados entram pelo pacote embutido, sem lista de configuração. Para decoy genérico em
outros caminhos da raiz, use `legacy-decoys` (lista de prefixos), depois de revisão.