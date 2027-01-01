# Chamadas de áudio e vídeo (P2P nativo)

Chamadas dentro do Énóis, sem aba nova e sem serviço de videoconferência externo. A chamada é um
overlay do próprio app: a conversa 1:1 chama uma pessoa; o grupo, o tópico, o encontro, a mesa do
Éroleplay e a sala de mentoria usam a mesma sala "Tamo junto" nativa.

**A mídia é P2P entre os navegadores.** O backend do Énóis é só o plano de controle: decide quem
entra, guarda estado/presença, calcula o host lógico, troca os sinais SDP/ICE e emite credenciais
efêmeras de STUN/TURN. Áudio e vídeo nunca passam pelo servidor do Énóis. A antiga Epapo (fork do
Jitsi com Prosody/Jicofo/JVB) foi aposentada e não é mais chamada por nenhuma rota.

## Como a sala é protegida

1. **Vínculo**: entrar exige ser participante da conversa, membro do grupo/tópico, participante da
   campanha da mesa, pessoa com sessão no encontro ou participante da sessão/sala de mentoria. O
   vínculo é lido do banco a cada verificação; editar a URL ou o corpo do pedido não muda nada.
2. **Sala aleatória**: `roomId` é um UUID gerado no servidor e não contém o @ nem o nome de ninguém.
3. **Sinalização autorizada**: `POST /calls/{id}/signals` só aceita remetente e destinatário que
   sejam da audiência da chamada **e** estejam `JOINED`; `GET /calls/{id}/signals` só devolve os
   sinais endereçados a quem pede. O payload é opaco para o servidor, limitado a 32 KiB e vence em
   poucos minutos (padrão 180 s). Nada de SDP/ICE/segredo vai para log.
4. **SSE só com ids**: o evento `call-signal` no stream `/conversations/stream` avisa o destinatário
   com `callId`, `signalId`, `fromUserId` e `kind` — nunca o payload. O destinatário busca os sinais
   pelo endpoint autorizado.
5. **Rate limit**: `CALL_SIGNAL` (padrão 600/min por usuário) separado de `CALL_START`.
6. **Sem gravação no servidor**: o backend não recebe mídia. A única imagem que a plataforma guarda
   é a captura estática local de uma denúncia (ver "Denúncia de chamada").

## Plano de controle

- `POST /calls/{id}/join` registra presença idempotente e devolve:
  `{callId, kind, modality, roomId, hostUserId, iceServers, signalPollIntervalMs, signalTtlSeconds,
  roster, call}`.
- `GET /calls/{id}/roster` devolve `{callId, hostUserId, participants:[{userId, displayName, host,
  initiator, joinedAt}]}`.
- `POST /calls/{id}/signals` recebe `{toUserId, kind:"OFFER"|"ANSWER"|"ICE", payload}`.
- `GET /calls/{id}/signals?after=<id>` devolve os sinais ainda válidos destinados a quem pede.
- `POST /calls/{id}/presence` mantém a sala viva; `leave` sai (grupo continua),
  `end` encerra para todos, `fail` declara falha.
- `iceServers`: STUN configurado (`rede.calls.p2p.stun-urls`, padrão
  `stun:stun.l.google.com:19302`) e, quando há TURN (`turn-urls` + `turn-shared-secret`), um
  servidor TURN com credencial efêmera `username = <expiração>:<userId>` e
  `credential = base64(HMAC-SHA1(secret, username))`, no formato `static-auth-secret` do coturn. O
  segredo compartilhado nunca sai do backend. O TURN é só retransmissão para NAT restritivo; não
  hospeda a chamada nem controla entrada, e o tráfego continua cifrado por DTLS-SRTP entre as pontas.

### Host lógico e failover

O host lógico é o primeiro participante `JOINED`, ordenado por `(joinedAt, userId)`. Ele é
calculado pelo servidor a cada leitura/`JoinView`/`RosterView`/evento `call` e não depende de mídia:
quando o host sai ou cai, o próximo presente assume na hora, sem encerrar a chamada, sem
renegociar todo mundo e sem erro na tela. O cliente só atualiza o roster/host; a malha de mídia
continua e se reajusta sozinha (o host lógico não é âncora de mídia).

### Salas grandes

Até um limite pequeno de participantes (4), o cliente mantém malha completa: cada par tem sua
`RTCPeerConnection` direta. Acima disso, o cliente monta um anel determinístico sobre o roster
(ordem por `userId`) em que cada nó conecta ao anterior e ao próximo e repassa as faixas dos
demais com deduplicação por dono. Cada participante carrega uma parcela semelhante do
encaminhamento (grau 2), em vez de todos falarem com todos; quando alguém entra, sai ou o host cai,
o anel se refaz e as conexões restantes continuam. O servidor não participa do encaminhamento.
A topologia é adaptativa e explícita na interface; o limite prático de uma sala grande é a
capacidade de upload/CPU dos navegadores, não um limite do backend.

## Mentoria

As salas de mentoria são chamadas nativas do mesmo plano de controle:

| `roomMode` | Sala |
|---|---|
| `ENOIS_SESSION` (padrão) | Uma chamada P2P por sessão (`mentoring_session_id`), criada/reaproveitada no `join` da sessão |
| `ENOIS_PERMANENT` | Uma chamada P2P fixa do mentor (`mentoring_mentor_id`), reaproveitada em todas as sessões |
| `CUSTOM` | Link externo do mentor (`meetingUrl`, https); não cria chamada nativa |

Valores antigos `EPAPO_*`/`JITSI_*` são lidos e normalizados para `ENOIS_*` (`RoomMode.fromStored`) e
a migração V428 atualiza o banco e limpa `room_url` das sessões nativas. Sessões canceladas ou
concluídas respondem `409 SESSION_CANCELLED`/`SESSION_COMPLETED` no `join`; o link externo (`CUSTOM`)
continua abrindo em outra aba.

`POST /mentors/{mentorId}/sessions/{sessionId}/join` devolve
`{sessionId, roomMode, roomUrl, call}`: `call` é o `JoinView` P2P completo ou `null` em `CUSTOM`.

## Estados

| Estado | Significado | Quem sai dele |
|---|---|---|
| `RINGING` | 1:1 tocando para quem foi chamado | atender, recusar, cancelar, prazo de 40s |
| `CONNECTING` | Alguém vai entrar (1:1 atendido) | primeira entrada → `ACTIVE` |
| `ACTIVE` | Há gente na sala | encerrar, sair (grupo), falha, sala de grupo vazia por 1 min, abandono (30 min sem sinal) |
| `DECLINED` | Quem foi chamado recusou | — |
| `MISSED` | Ninguém atendeu a tempo | — |
| `CANCELLED` | Quem ligou desistiu antes de atender | — |
| `ENDED` | Terminou normalmente | — |
| `FAILED` | Falha de conexão, ou grupo aberto que ninguém entrou em 1 min | — |

Transições são conferidas no domínio (`CallState.canMoveTo`) e gravadas com **compare-and-set**.

## Diferenças entre 1:1 e "Tamo junto"

| | 1:1 | "Tamo junto" (grupo/tópico/encontro/mesa/mentoria) |
|---|---|---|
| Nome | "Ligação" | **"Tamo junto"** — "Tamo junto voz" (áudio) e "Tamo junto vídeo" |
| Toca no aparelho | Sim (toque sintetizado no cliente) | **Nunca** |
| Aviso | `CALL_INCOMING` | `CALL_GROUP_LIVE`, uma vez por chamada |
| Quem abre | Fica tocando até alguém atender | **Já entra**: a sala nasce ao vivo com quem a abriu dentro |
| Sair da sala | Encerra a chamada | Só a pessoa sai; sem ninguém por 1 min, encerra |
| Prazo | 40s tocando | 1 min sem ninguém dentro (contado da última saída) |

Cada tópico do grupo tem a própria sala, independente da sala geral e das outras (`topic_id`).
A sala do encontro é aberta a qualquer pessoa com sessão que tenha o id do evento. A voz da mesa é
de quem participa da campanha da mesa.

## Rotas

| Método | Rota | Descrição |
|---|---|---|
| POST | `/conversations/{id}/calls` | Começa (ou devolve) a chamada 1:1. Corpo opcional `{"kind":"AUDIO"\|"VIDEO"}` |
| POST | `/groups/{id}/calls` | Abre (ou entra n)o "Tamo junto" da sala geral do grupo |
| POST | `/groups/{id}/topics/{topicId}/calls` | Abre (ou entra n)o "Tamo junto" do tópico |
| POST | `/events/{id}/calls` | Abre (ou entra n)o "Tamo junto" do encontro |
| POST | `/roleplay/campaigns/{campaignId}/tables/{tableId}/voice` | Abre (ou devolve) a voz da mesa do Éroleplay (mestre); resposta é o `CallView` |
| GET | `/roleplay/campaigns/{campaignId}/tables/{tableId}/voice/open` | Chamada aberta da mesa (ou `null`) |
| GET | `/conversations/{id}/calls/open`, `/groups/{id}/calls/open`, `/groups/{id}/topics/{topicId}/calls/open`, `/events/{id}/calls/open` | Chamada aberta do vínculo (ou `null`) |
| GET | `/calls/open` | Tudo que está aberto para a pessoa (voltar de outra tela) |
| GET | `/calls/{id}` | Estado da chamada, incluindo `hostUserId` |
| GET | `/calls/{id}/roster` | Participantes presentes e host lógico |
| POST | `/calls/{id}/answer` | Atender (só 1:1). Idempotente |
| POST | `/calls/{id}/decline` | Recusar. Idempotente |
| POST | `/calls/{id}/cancel` | Quem iniciou desiste. Idempotente |
| POST | `/calls/{id}/join` | Autoriza a entrada e devolve os parâmetros P2P (`joinView` acima) |
| GET | `/calls/{id}/signals?after=` | Caixa de entrada de sinais P2P de quem pede |
| POST | `/calls/{id}/signals` | Envia OFERTA/RESPOSTA/ICE a outro participante presente |
| POST | `/calls/{id}/presence` | Sinal de vida de quem está na sala |
| POST | `/calls/{id}/leave` | Sair (grupo segue vivo) |
| POST | `/calls/{id}/end` | Encerrar para todos |
| POST | `/calls/{id}/fail` | A tela perdeu a mídia |
| GET | `/calls/{id}/reportable` | Quem entrou na sala e pode ser denunciado (sem quem denuncia) |
| POST | `/calls/{id}/reports` | Denúncia da chamada: `reportedUserId`, `reason`, `description`, `mediaId` |

### Denúncia de chamada

Quem está na sala denuncia outra pessoa que **entrou** nela. O servidor monta o contexto a partir de
`joined_at` e recusa denunciar quem não entrou (`NOT_IN_CALL`), a si mesmo
(`INVALID_REPORTED_USER`) e repetir a mesma denúncia (`409 ALREADY_REPORTED`). A captura é uma
imagem gerada localmente pelo próprio app (propósito `REPORT_CAPTURE`), enviada antes da denúncia;
não é publicada e só é servida a quem modera. A triagem por IA lê o relato, os participantes e a
captura, e **nunca penaliza sozinha** uma denúncia de chamada: penalidade e banimento são decisão
humana no painel de revisão (`/moderacao/{reportId}`).

O que a denúncia **não** aciona:

- **Sem gravação.** A captura é uma folha JPEG das telas visíveis no momento da denúncia, gerada no
  navegador. Não há áudio nem vídeo gravado no backend.
- **Sem aviso aos demais.** A captura é local ao aparelho de quem denuncia; os outros participantes
  não são notificados. A pessoa denunciada também não é avisada (o suporte recebe o aviso).
- **Sem retenção automática.** Não há worker que apague `REPORT_CAPTURE` por tempo; a evidência
  fica armazenada enquanto o registro existir (`media_deletion_job` só nasce por pedido do dono).
- **Com destino externo.** A imagem e o relato podem sair para o endpoint de análise de conteúdo
  usado pela triagem (`ModerationAiService.reportImages`, no máximo 2 imagens).

O `AgeGate` vale para chamadas: entrar (abrir, atender ou entrar em sala) exige data de nascimento
declarada e, para menor de 18, autorização parental ativa.

O stream `/conversations/stream` emite `event: call` com `{"callId","state",...}` (incluindo
`hostUserId`, `mentoringSessionId`, `mentoringMentorId` quando houver) e `event: call-signal` só
para o destinatário do sinal. O cliente busca o estado real nas rotas de chamadas, que autorizam de
novo.

Erros são explícitos: `NOT_PARTICIPANT`, `NOT_GROUP_MEMBER`, `CALL_STATE_CONFLICT`,
`CALL_CANCELLED`, `CALL_DECLINED`, `CALL_MISSED`, `CALL_ENDED`, `NOT_CALL_INITIATOR`,
`NOT_CALL_RECEIVER`, `NOT_A_DIRECT_CONVERSATION`, `CALL_NOT_OPEN`, `CALL_PARTICIPANT_NOT_IN_ROOM`,
`SIGNAL_RECIPIENT_REQUIRED`, `SIGNAL_SELF`, `INVALID_SIGNAL_KIND`, `SIGNAL_PAYLOAD_REQUIRED`,
`SIGNAL_TOO_LARGE`, `SESSION_CANCELLED`, `SESSION_COMPLETED`, `FORBIDDEN` e, na denúncia,
`NOT_IN_CALL`, `INVALID_REPORTED_USER`, `INVALID_REASON`, `DESCRIPTION_TOO_LONG`,
`ALREADY_REPORTED`.

## Configuração

| Propriedade | Env | Padrão |
|---|---|---|
| `rede.calls.p2p.stun-urls` | `REDE_CALLS_P2P_STUN_URLS` | `stun:stun.l.google.com:19302` |
| `rede.calls.p2p.turn-urls` | `REDE_CALLS_P2P_TURN_URLS` | vazio (sem TURN) |
| `rede.calls.p2p.turn-shared-secret` | `REDE_CALLS_P2P_TURN_SHARED_SECRET` | vazio |
| `rede.calls.p2p.turn-ttl-seconds` | `REDE_CALLS_P2P_TURN_TTL_SECONDS` | `3600` |
| `rede.calls.p2p.signal-ttl-seconds` | `REDE_CALLS_P2P_SIGNAL_TTL_SECONDS` | `180` |
| `rede.rate.call-start-limit` | `REDE_CALL_START_LIMIT` | `20` por `REDE_CALL_START_WINDOW_MINUTES` (60) |
| `rede.rate.call-signal-limit` | `REDE_CALL_SIGNAL_LIMIT` | `600` por `REDE_CALL_SIGNAL_WINDOW_MINUTES` (1) |

Sem TURN configurado a chamada funciona na mesma rede e em NAT simples (STUN). TURN (coturn com
`static-auth-secret`) é necessário para NAT restritivo/simétrico; configure `turn-urls` e o mesmo
segredo nos dois lados. Não há mais `REDE_CALLS_EPAPO_*`, `REDE_CALLS_JITSI_URL`,
`REDE_CALLS_GATEWAY_AUTHORIZE_TOKEN` nem `EPAPO_GATEWAY_CA_B64`.

## Notificações

| Tipo | Quando | Destino |
|---|---|---|
| `CALL_INCOMING` | 1:1 começa | quem foi chamado |
| `CALL_MISSED` | 1:1 não atendida | quem foi chamado |
| `CALL_ENDED` | chamada encerrada/recusada | todos os outros |
| `CALL_GROUP_LIVE` | "Tamo junto" começa | membros do grupo (uma por chamada) |
| `CALL_TABLE_LIVE` | Voz da mesa do Éroleplay abre | participantes da campanha (uma por chamada) |

Todas levam a `/call/{callId}`. No celular, o Web Push é *melhor esforço*; o toque só existe com o
app aberto, e a chamada perdida também gera notificação na caixa.

## Arquivos (backend)

| Classe | Papel |
|---|---|
| `CallSession`, `CallState`, `CallParticipant`, `CallParticipantState` | Domínio e máquina de estados |
| `CallService` | Começar, atender, recusar, cancelar, entrar, sair, encerrar, falhar, expirar; `joinMentoring`; host lógico e roster |
| `CallAudience` | Autorização pelo vínculo (conversa/grupo/evento/mesa/mentoria) |
| `CallMediaSettings` | STUN/TURN e credencial efêmera HMAC-SHA1; prazos e limites da sinalização |
| `CallSignalService` / `CallSignalController` | Caixa de entrada e envio de sinais P2P; TTL e rate limit |
| `CallSignalPersistenceAdapter` | `call_signals` (V428), leitura por destinatário e purge |
| `MessageStreamHub` | Eventos SSE `call` e `call-signal` (só ids) |
| `CallExpiryWorker` | Fecha o que venceu a cada 5 s e purga sinais expirados |
| `CallController` | Rotas `/calls/**` e início aberto por vínculo |
| `CallPersistenceAdapter` | Transições condicionais em `call_sessions`/`call_participants` (V240/V250/V428) |
| `CallReportService` / `CallReportController` | Quem pode ser denunciado e a denúncia da sala |
| `CallReportContext` / `CallReportPersistenceAdapter` | Contexto da denúncia em `call_reports` (V241) |
| `MentoringCallLookup` / `MentoringCallLookupAdapter` | Sessão/mentor e audiência da sala de mentoria |
| `MentoringRooms` / `RoomMode` | Modos `ENOIS_SESSION`/`ENOIS_PERMANENT`/`CUSTOM`; link externo só em `CUSTOM` |

## No app (front)

- `CallsProvider` escuta os eventos `call` e `call-signal` do stream, consulta o estado real e
  mantém o painel (overlay interno, minimizável, sem aba nova).
- O motor WebRTC fica no front: `getUserMedia`, malha completa pequena / anel com encaminhamento
  para salas maiores, negociação perfeita (glare), ICE restart e re-formação quando alguém sai.
- O host lógico vem do servidor (`hostUserId`/roster) e não é âncora de mídia; se cair, outro assume
  sem erro.
- Denúncia usa uma captura local gerada pelo próprio app (canvas com os vídeos visíveis), enviada
  como `REPORT_CAPTURE`.
- Fechar a aba durante a chamada avisa o servidor (`pagehide` → `POST /calls/{id}/leave`).
