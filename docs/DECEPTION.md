# Camada de deception (decoys e experimento de payload)

Servida por `DeceptionFilter` (ordem `HIGHEST_PRECEDENCE + 5`, depois do `FallbackSurfaceFilter` e
antes dos filtros de sessão/origem), com o painel do operador em `DeceptionController`.

## O que existe

- **Decoys modernos** sob `rede.deception.base-path` (padrão `/deception`): `/deception/admin`,
  `/deception/api/internal`, `/deception/.env`, `/deception/api/debug`, `/deception/api/v1/admin`,
  `/deception/actuator`, `/deception/actuator/env`, `/deception/actuator/heapdump`,
  `/deception/swagger-ui`, `/deception/graphql`, `/deception/config`, `/deception/backup`,
  `/deception/database`, `/deception/internal/*`, `/deception/debug/*`. Cada um responde 200 com
  corpo simulado (`DeceptionCatalog`), nunca lido de arquivo, banco, variável de ambiente ou serviço
  externo.
- **Decoys legados** (`rede.deception.legacy-decoys`, padrão vazio): caminhos da raiz que o pacote
  legado (`LegacyPack`) já respondia migram para este filtro, com o mesmo cuidado. Ligados, o
  `FallbackSurfaceFilter` deixa de ser o primeiro a responder; o resultado continua 200 sem dado
  real.
- **Nada mais muda**: a camada só serve caminhos que ela classifica. Caminho comum segue para o
  aplicativo, com o 404 dele — a camada **não** transforma todos os 404 em 200.
- **Escrita em decoy**: GET é o único método servido; POST/PUT/PATCH/DELETE recebe 405, o corpo é
  registrado como evidência e nada é executado.

## Experimento de payload (LLM trap)

`rede.deception.trap-family` liga uma família de `config/deception/payloads.padrao.properties`
(famílias disponíveis: `conteudo-teste`, `aviso-ambiente`). O corpo do decoy ganha a linha
`<!-- enois-experimento:<família> -->` e a resposta leva `X-Experiment: <família>`.

O experimento mede **uma coisa só**: quantos clientes voltam com `enois-experimento:<família>` no
corpo de uma interação posterior (evento com `tentativaContraPayload=true`). É um sinal fraco de
que o conteúdo foi processado — não é prova de agente de IA, nem de autoria, e **não** é usado para
bloquear ninguém. Nenhuma família pede identidade, credencial, dado pessoal, acesso a outro sistema
ou contato com terceiros. Um texto acidentalmente aparecendo em `tentativaContraPayload` é falso
positivo: registre em `rede.deception.falsos-positivos` no operador (a métrica conta separado).

## Eventos e evidências

Cada interação vira um `Evento` (`DeceptionEvents`): timestamp UTC, origem (IP já resolvido com os
proxies confiáveis via `ClientIpResolver`), User-Agent, método, caminho, decoy, família do payload,
corpo recortado (teto `max-body-bytes`, com controle e quebras de linha removidos — não forja linha
de log), indicador de ferramenta automatizada (marca de User-Agent conhecida; evidência, nunca
prova), repetição na mesma origem/decoy e hash encadeado. Cookies, tokens e segredos nunca são
registrados.

- Memória: fila limitada por `max-events` (para as consultas do painel).
- Disco: `rede.deception.diretorio/eventos.jsonl` (padrão `data/deception`), permissão `0600`
  quando o sistema suporta POSIX; fora de `src/`, não servido por nenhuma rota.
- **Retenção**: `max-events` e o arquivo são lidos e mantidos pelo operador (compactação/arquivo
  fora do servidor é processo humano, não do aplicativo).

## Painel (admin)

- `GET /admin/deception/events?limit=N`: últimos eventos, contagem por origem, quantas tentativas
  contra o payload. O 404 e o 401 continuam do painel — a camada não finge sucesso aqui.
- `GET /admin/deception/reports/{origem}`: linha do tempo da origem, classificação
  **probabilística** (`varredura_provavel`, `acesso_automatizado_provavel`, `indeterminado`) com
  confiança e evidências listadas, integridade da cadeia de hashes e hash do próprio relatório (para
  arquivar fora do servidor).
- `GET /admin/deception/eventos/{id}`: um evento cru.
- `PUT /admin/deception/eventos/{id}/classificacao` com `{"classificacao":"falso_positivo"}` (ou
  `remover` para desfazer): o operador marca um evento como falso positivo; a marca entra no evento
  (e na cadeia de hash) e o resumo mostra quantos foram marcados.

O relatório é insumo para revisão humana. **Não há denúncia automática** e nenhum caminho no
aplicativo que encaminhe evidência a terceiros: encaminhar é decisão humana, com revisão jurídica e
o arquivo preservado (o hash final mostra se o arquivo mudou).

## Métricas

`rede_deception_acessos{decoy,metodo,interacao}` (`interacao`: `apresentado`, `nada`,
`limitado`, `metodo_nao_permitido`), via `MeterRegistry`.
`rede_deception_falsos_positivos` conta as marcações do operador.

## Rate limit e bloqueio

Janela por origem (`rate-limit` na `rate-limit-janela`); excedida, 429 com `Retry-After`. A mesma
origem errando mais de `REPETICOES_PARA_BLOQUEIO` decoys em 10 minutos é bloqueada: se estiver
cadastrada como origem de desenvolvedor, o `DeveloperOriginService` registra o bloqueio; se não,
o bloqueio vale só desta camada enquanto o processo viver.

## Ligar por ambiente

```
rede.deception.enabled=true
rede.deception.traps=conteudo-teste        # opcional; só o experimento
rede.deception.trap-family=conteudo-teste
```

Os decoys modernos ficam sob `/deception` e **não** tocam caminhos do app: `/admin` continua rota
real do painel. Os legados (`/wp-admin`, `/.env`, …) só entram em `legacy-decoys` depois de revisão,
porque mexem no comportamento de caminhos que hoje caem no pacote legado.
