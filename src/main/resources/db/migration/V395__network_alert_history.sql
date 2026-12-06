-- Histórico de resolução dos alertas da rede (brief §8.8: "deduplicação, agrupamento e histórico de
-- resolução").
--
-- O quadro do painel (doc 20 §14) é MEDIDO a cada pedido: ele diz o que está acontecendo agora e
-- esquece tudo. O que faltava era o outro lado — quando o alerta começou, quantas vezes reapareceu,
-- e quem marcou como resolvido. Isso é estado entre ciclos e mora aqui.
--
-- Uma linha por alerta (código + sujeito): é a deduplicação. O sujeito é o nó, ou 'network' quando o
-- alerta é da rede inteira (divergência, captura, trabalho sem quem faça) — o mesmo `nodeId` nulo
-- do quadro, materializado para poder ser chave.
--
-- `presence` = quantas observações seguidas o alerta aberto já apareceu no quadro; é zerado quando ele
-- falta numa rodada (a seguinte, se ele voltar, recomeça a contagem). Substitui conferir
-- `last_seen_at` contra "agora", que dependeria de intervalo fixo entre rodadas.
--
-- `resolved_at` nulo = aberto. Um alerta aberto que reaparece só atualiza contagem e último visto;
-- um alerta aberto que some do quadro por `rede.network.alert-history.gone-cycles` observações em
-- que foi procurado é fechado com `resolved_by='auto: sem reaparecer'` — a resolução automática é
-- registrada como tal, nunca como decisão humana.

create table if not exists network_alert_history (
  alert_key varchar(160) not null,
  alert_code varchar(64) not null,
  subject varchar(64) not null,
  dimension varchar(16) not null,
  severity int not null,
  first_seen_at datetime(3) not null,
  last_seen_at datetime(3) not null,
  occurrences int not null default 1,
  last_reason varchar(500) not null,
  resolved_at datetime(3) null,
  resolved_by varchar(120) null,
  resolution_note varchar(300) null,
  presence int not null default 1,
  primary key (alert_key),
  key idx_network_alert_history_open (resolved_at, last_seen_at),
  key idx_network_alert_history_subject (subject, resolved_at)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;

-- Quando a varredura rodou pela última vez: é o que separa "o alerta sumiu" de "ninguém olhou".
create table if not exists network_alert_scan (
  id varchar(16) not null,
  scanned_at datetime(3) not null,
  present int not null,
  primary key (id)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;