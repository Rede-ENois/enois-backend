# Édraw e evolução dos jogos

## Édraw

Canvas colaborativo de **3840×2160** pixels. O estado autoritativo fica no backend; o navegador
carrega apenas os chunks visíveis (`256×256`), em lotes de até 64 chunks, e desenha os pixels
pintados retornados — o navegador nunca baixa a matriz inteira de 8,3 milhões de pixels.

### Persistência e concorrência

- `edraw_pixels` guarda o estado atual por coordenada `(x,y)` com `color_rgb`, `color_hex`,
  `user_id`, `origin` (`USER`, `MODERATION`) e `changed_at`, indexado também por chunk.
- `edraw_pixel_history` é append-only: cada alteração registra cor anterior, nova cor, autor,
  origem e horário. É a fonte da linha do tempo, do histórico por pixel e do ranking.
- `edraw_paint_requests` é a idempotência por `(user_id, request_id)` com hash do conteúdo.
- A linha de `edraw_energy` do usuário é travada com `SELECT ... FOR UPDATE` antes de validar e
  debitar energia, impedindo gasto duplo concorrente. O mesmo vale para o crédito de Booster.
- Escritas usam `INSERT ... ON DUPLICATE KEY UPDATE` para que a última pintura vence sem
  duplicar linhas; o histórico preserva todas as versões.

### Energia

- Cada conta começa com 1 pixel e recebe **1 pixel por hora**, acumulando até **50**, inclusive
  **offline**: a regeneração é calculada pelo relógio do servidor na próxima leitura/pintura.
- Ao chegar a 50 a regeneração pausa; ao gastar, a contagem recomeça daquele instante.
- `GET /edraw/energy` e `POST /edraw/paint` calculam e persistem a regeneração com o relógio do
  servidor. O frontend nunca informa saldo nem quantidade de pixels.
- **Desfazer (5 min):** `POST /edraw/undo` desfaz a última pintura da conta feita nos últimos 5
  minutos, restaura o estado anterior de cada pixel (cor/autor/horário) e devolve os pixels
  gastos (comuns e Booster). Se outra pessoa alterou o pixel depois, responde `409
  EDRAW_UNDO_CONFLICT` sem mexer em nada. A UI mostra o total `comuns + Booster`, aceita clique
  duplo/toque duplo para pintar e mantém o botão de desfazer no modo normal e em tela cheia.

### API principal

| Método | Rota | Descrição |
|---|---|---|
| GET | `/edraw/state` | Dimensões, chunks, preço dos Boosters e regras de energia |
| GET | `/edraw/chunks?chunks=cx,cy;...` | Pixels pintados dos chunks visíveis (máx. 64) |
| GET | `/edraw/pixels/{x}/{y}` | Cor, autor, origem, data e histórico do pixel |
| GET | `/edraw/history?limit=` | Alterações recentes do canvas |
| GET | `/edraw/timeline?days=` | Evolução diária: pixels alterados e colaboradores |
| GET | `/edraw/ranking?limit=` | Ranking por participação (pixels pintados/ativos, cores, regiões) |
| GET | `/edraw/gallery` | Destaques curados e regiões mais colaborativas |
| GET | `/edraw/events` | Eventos/desafios comunitários e progresso coletivo |
| GET | `/edraw/users/{username}/stats` | Estatísticas públicas, conquistas e posição |
| GET | `/edraw/energy` | Energia horária e pixels extras de Booster (autenticado) |
| GET | `/edraw/me/stats` | Estatísticas completas da própria conta |
| POST | `/edraw/paint` | Pinta 1..64 pixels com `requestId` idempotente (autenticado) |
| POST | `/edraw/undo` | Desfaz a última pintura nos últimos 5 min e devolve a energia (autenticado) |
| POST | `/edraw/boosters` | Gera Pix de R$ 100 do Booster (2.500 pixels) |
| GET | `/edraw/boosters/quote?pixels=` | Cotação proporcional em faíscas na cotação vigente |
| POST | `/edraw/boosters/sparks` | Compra pixels proporcionais com faíscas da carteira |
| POST | `/edraw/boosters/{id}/support` | Abre chamado no suporte com comprovante Pix |
| GET | `/edraw/boosters/mine` | Histórico de Boosters e status |
| POST | `/webhooks/edraw/payments` | Webhook Pix assinado (HMAC-SHA256) e idempotente |
| GET | `/admin/edraw/boosters` | Fila administrativa de Boosters |
| POST | `/admin/edraw/boosters/{id}/confirm-payment` | Confirmação manual administrativa |
| GET | `/admin/edraw/boosters/payments` | Histórico de eventos de pagamento |
| POST | `/admin/support/{ticketId}/approve-booster` | Suporte aprova o Pix do chamado BOOSTER |
| POST | `/admin/edraw/events` | Cria evento/desafio comunitário |
| POST | `/admin/edraw/highlights` | Destaca região na galeria |

### Booster

O Booster não é upload de imagem nem espaço publicitário. É um pacote de pixels adicionais na
conta da pessoa:

- **Pix:** R$ 100,00 fixos = 2.500 pixels (50×50). O Pix é gerado com `txid` próprio; o webhook
  `POST /webhooks/edraw/payments` exige `X-Edraw-Signature` (HMAC-SHA256 do corpo cru com
  `rede.edraw.webhook-secret`), valida valor/txid e usa `e2eId` único para impedir pagamento
  duplicado. Replay idempotente devolve `ALREADY_APPROVED` sem novo crédito.
- **Chamado de suporte:** o comprador anexa o **print do comprovante Pix** e abre um chamado da
  categoria `BOOSTER` (`POST /edraw/boosters/{id}/support`); o anexo é obrigatório. O chamado
  guarda txid, valor, pixels, print e observação opcional. Admins e moderadores recebem uma
  notificação no app que abre o chamado direto no painel; o time aprova em
  `POST /admin/support/{ticketId}/approve-booster` e o crédito acontece uma única vez.
- **Faíscas:** compra proporcional na mesma cotação de reais (`R$ 100 = 2.500 pixels`), usando a
  cotação vigente da faísca (`CoinRateService`). O débito usa o ledger idempotente
  (`CoinService.purchase`) e o crédito de pixels entra na mesma transação. Ex.: na cotação
  inicial (100 faíscas = R$ 1), 25 pixels (5×5) custam 100 faíscas; R$ 10 em faíscas compram
  250 pixels.
- `rede.edraw.payment-expiry-hours` (padrão 24h) expira Pix não pago; `EdrawMaintenanceWorker`
  marca `EXPIRED` e registra evento/auditoria.
- Pix não pago nunca libera pixels; o frontend apenas exibe o status vindo do backend.

### Engajamento

- Histórico e linha do tempo derivam de `edraw_pixel_history`; a consulta individual mostra
  autor e versões do pixel.
- Eventos comunitários (`edraw_events`) têm tema, objetivo de pixels, período e região opcional;
  o progresso é calculado no servidor.
- A galeria combina destaques curados (`edraw_highlights`) com as regiões com mais autores e
  pixels.
- Conquistas são registradas em `edraw_achievements` no momento da pintura (primeiro pixel, 10,
  100, 1000, 5 cores, 3 regiões, participação em evento).
- O ranking ordena por pixels pintados e exibe também pixels ativos, cores e regiões; eventos
  e conquistas valorizam a colaboração, não só o volume.

## Palavra

- O banco `dailygames/respostas-pt-br.tsv` tem 1.000 respostas de 5 letras em pt-BR, com
  categoria e dificuldade (`FACIL`, `MEDIO`, `DIFICIL`), além do vocabulário de 5.427 palpites
  já existente.
- A escolha diária é determinística por dia: alterna a dificuldade em ciclo fixo (`FACIL`,
  `MEDIO`, `DIFICIL`, `MEDIO`), percorre um ciclo embaralhado de cada dificuldade e evita repetir
  qualquer resposta usada nos 180 dias anteriores.
- `GET /daily-games/words/categories` devolve apenas contagens por categoria/dificuldade, sem
  expor as respostas. A mecânica de 6 tentativas, marcas, streaks, ranking e prêmios permanece.
- **Classificação do dia:** o ranking considera só a palavra principal. Entram as sessões
  `WON` sem `integrity_flag`, em ordem por **menor número de tentativas** na palavra principal,
  depois **menor `completed_at`** registrado no servidor, depois `username` e, por fim, `user_id`
  (id interno estável). Quem não completou ou perdeu fica fora. `leaderboard(date)` e
  `payoutOrder(day)` leem a mesma ordenação (`ranked(day)`): a notificação de fechamento usa a
  posição entre as contas elegíveis (as mesmas do prêmio, então a posição só melhora em relação
  ao ranking público); o ranking público nunca diverge da fila do prêmio na ordem relativa.
- `GET /daily-games/words/leaderboard` aceita `date` opcional (`YYYY-MM-DD`, hoje por padrão;
  qualquer dia passado para histórico, nunca o futuro) para o ranking ser exatamente o do
  desafio exibido, inclusive na retomada de ontem.
- **Dobrar aposta (Duetto):** depois de vencer o desafio normal, a pessoa pode iniciar uma
  aposta dupla com duas respostas do dia e 6 tentativas compartilhadas; cada palpite é avaliado
  nos dois quadros. As tentativas e o `completed_at` do duetto ficam em tabelas próprias e
  **nunca alteram a classificação da palavra principal**. Acertar as duas até a 6ª tentativa
  marca a sessão principal como `double_bonus` e dobra o prêmio de faíscas do dia (o nome ganha o
  selo "Dobrou a aposta" com as tentativas de cada palavra); falhar em uma delas muda a sessão
  principal para `LOST`, tirando a pessoa do ranking e do prêmio. Quem não participa ou começa e
  não termina mantém posição e prêmio normais. Endpoints:
  `GET /daily-games/words/double/today`, `POST /daily-games/words/double/today/start` e
  `POST /daily-games/words/double/today/guesses` (com `date` opcional para retomada do dia
  anterior). As respostas das duas palavras só são reveladas após o fim da aposta.

## Blocos (Tetris)

- A limpeza de linhas, o placar local e o fim de partida continuam sendo processados de forma
  síncrona no motor local; as ações vão para a fila assíncrona do servidor.
- A ação que encerra a partida agora dispara `endLocal()`/`pump()` em vez de retornar antes do
  envio, eliminando o travamento em “validando resultado” após completar a linha objetivo.
- O backend continua validando o replay determinístico das ações (`BlocksEngine.replay`) e
  devolvendo o estado oficial sem condicionar o loop local à resposta.

## Configuração

| Propriedade | Padrão | Uso |
|---|---|---|
| `rede.edraw.webhook-secret` | vazio | Segredo HMAC do webhook Pix; vazio recusa fechado |
| `rede.edraw.payment-expiry-hours` | 24 | Validade do Pix de Booster |
| `rede.edraw.expiry-delay-ms` | 900000 | Intervalo do worker de expiração |
