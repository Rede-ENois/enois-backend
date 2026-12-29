package com.socialcoisa.rede.network.application;

import java.time.Clock;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.network.application.NetworkDashboardService.HealthAlert;
import com.socialcoisa.rede.shared.audit.AuditTrail;

/**
 * O histórico de resolução dos alertas da rede (brief §8.8: "deduplicação, agrupamento e histórico
 * de resolução").
 *
 * <p>O quadro do painel (doc 20 §14) é <b>medido</b> a cada pedido: diz o que acontece agora e
 * esquece tudo. Duas perguntas que ele não responde e que o operador faz — "há quanto tempo isso
 * está acontecendo?" e "quem marcou como resolvido, e quando?" — são estado entre ciclos, e por isso
 * moram em {@code network_alert_history}.</p>
 *
 * <p><b>Deduplicação</b> é a chave {@code código + sujeito}: o sujeito é o nó, ou {@code network}
 * para os alertas da rede inteira. Um alerta que reaparece <b>não</b> abre linha nova: incrementa
 * {@code occurrences} e move {@code last_seen_at}. <b>Agrupamento</b> é o sujeito: todos os alertas
 * de um nó dividem a mesma coluna, e o histórico se lê por nó.</p>
 *
 * <p><b>Resolução</b> tem duas portas: o humano ({@link #resolve}, com quem e o porquê, auditado) e
 * o desaparecimento medido — um alerta aberto que sumiu do quadro em {@code gone-cycles} observações
 * seguidas fecha com {@code resolved_by = 'auto: sem reaparecer'}. A resolução automática é
 * registrada como automática, nunca com cara de decisão humana.</p>
 *
 * <p>A varredura segue o modelo dos outros workers do projeto: laço aqui, transação por rodada,
 * desligável por propriedade para a suíte chamar {@link #runOnce()} na mão.
 *
 * <p>A coluna {@code presence} é o que separa "sumiu" de "ninguém olhou": só a medida de uma rodada a
 * move.</p>
 */
@Component
public class NetworkAlertHistoryService {

	/** Sujeito dos alertas da rede inteira (divergência, captura, trabalho sem quem faça). */
	static final String NETWORK_SUBJECT = "network";
	private static final String SCAN_ID = "global";
	/** O motivo vem do quadro e pode crescer; a coluna é varchar(500). */
	private static final int MAX_REASON = 480;

	private final JdbcTemplate jdbc;
	private final AuditTrail audit;
	private final Clock clock;
	private final NetworkDashboardService dashboard;
	private final boolean sweepEnabled;
	private final int goneCycles;

	/**
	 * O quadro é medido AQUI, por este serviço, a cada rodada: a varredura precisa da medida do
	 * mesmo instante em que grava, e receber o quadro pronto pela tela acoplaria o histórico ao
	 * pedido de alguém.
	 */
	NetworkAlertHistoryService(JdbcTemplate jdbc, AuditTrail audit, Clock clock, NetworkDashboardService dashboard,
			@Value("${rede.network.alert-history.enabled:true}") boolean sweepEnabled,
			@Value("${rede.network.alert-history.gone-cycles:3}") int goneCycles) {
		this.jdbc = jdbc;
		this.audit = audit;
		this.clock = clock;
		this.dashboard = dashboard;
		this.sweepEnabled = sweepEnabled;
		this.goneCycles = Math.max(1, goneCycles);
	}

	/** Desligável por propriedade para a suíte não depender de tempo. */
	@Scheduled(initialDelayString = "${rede.network.alert-history.initial-delay-ms:90000}",
			fixedDelayString = "${rede.network.alert-history.delay-ms:60000}",
			scheduler = "agendadorManutencao")
	void sweep() {
		if (!sweepEnabled) {
			return;
		}
		runOnce();
	}

	/** Uma rodada pela medida de agora. Devolve quantos alertas estavam no quadro. */
	public int runOnce() {
		NetworkDashboardService.Dashboard quadro = dashboard.dashboard();
		return recordFrom(quadro);
	}

	/**
	 * Uma rodada: o que está no quadro agora, contra o que estava antes.
	 *
	 * @param quadro o quadro medido NESTA rodada (ver {@link NetworkDashboardService})
	 * @return quantos alertas estavam no quadro (o mesmo {@code alertsTotal} da tela)
	 */
	@Transactional
	public int recordFrom(NetworkDashboardService.Dashboard quadro) {
		Instant now = clock.instant();
		List<HealthAlert> alertas = quadro.health().alerts();
		Map<String, HealthAlert> presentes = new LinkedHashMap<>();
		for (HealthAlert alerta : alertas) {
			presentes.put(chave(alerta), alerta);
		}

		for (Map.Entry<String, HealthAlert> entrada : presentes.entrySet()) {
			HealthAlert alerta = entrada.getValue();
			Integer aberto = jdbc.queryForObject(
				"select count(*) from network_alert_history where alert_key = ? and resolved_at is null",
				Integer.class, entrada.getKey());
			String chave = entrada.getKey();
			if (aberto != null && aberto > 0) {
				// Mesmo incidente, de novo: não abre linha — conta a ocorrência e recomeça a espera.
				jdbc.update("""
					update network_alert_history set last_seen_at = ?, occurrences = occurrences + 1,
						severity = ?, last_reason = ?, presence = 0
					where alert_key = ? and resolved_at is null
					""", Timestamp.from(now), alerta.severity(), motivo(alerta.reason()), chave);
				continue;
			}
			if (linhaExiste(chave)) {
				// Um alerta que VOLTOU depois de resolvido não é o mesmo incidente: o fechado fica no
				// histórico e o novo abre `chave#2`, `chave#3`… — reaproveitar a chave do fechado
				// apagaria "quando foi resolvido e por quem", que é o que o histórico guarda.
				chave = chaveLivre(chave);
			}
			jdbc.update("""
				insert into network_alert_history (alert_key, alert_code, subject, dimension, severity,
					first_seen_at, last_seen_at, occurrences, last_reason, presence)
				values (?, ?, ?, ?, ?, ?, ?, 1, ?, 0)
				""", chave, alerta.code(), sujeito(alerta), alerta.dimension().name(), alerta.severity(),
				Timestamp.from(now), Timestamp.from(now), motivo(alerta.reason()));
		}

		// Aberto e NÃO visto nesta rodada: conta uma falta. Chegando a `goneCycles` faltas SEGUIDAS,
		// o alerta sumiu por medida e fecha. A quarta rodada já o fecha — a verificação final é `>=`,
		// porque a cadeia de varreduras é viva e um alerta não pode depender de um número exato.
		jdbc.update("""
			update network_alert_history
			set presence = presence + 1
			where resolved_at is null and alert_key not in (%s)
			""".formatted(placeholders(presentes.size())), presentes.keySet().toArray());
		jdbc.update("""
			update network_alert_history
			set resolved_at = ?, resolved_by = 'auto: sem reaparecer',
				resolution_note = concat('ausente em ', presence, ' verificacao(oes) seguida(s)')
			where resolved_at is null and presence >= ?
			""", Timestamp.from(now), goneCycles);

		jdbc.update("""
			insert into network_alert_scan (id, scanned_at, present) values (?, ?, ?)
			on duplicate key update scanned_at = values(scanned_at), present = values(present)
			""", SCAN_ID, Timestamp.from(now), presentes.size());
		return presentes.size();
	}

	/**
	 * Resolução por decisão humana. Recusa quando não há alerta aberto com essa chave — "resolvi" um
	 * alerta que não existe é um clique enganado, e registrar o engano no histórico seria pior.
	 *
	 * @return {@code true} se havia um alerta aberto e ele foi fechado
	 */
	@Transactional
	public boolean resolve(String alertKey, String actorId, String note) {
		if (note == null || note.isBlank()) {
			throw new IllegalArgumentException("resolucao exige motivo: o historico guarda o porque");
		}
		int linhas = jdbc.update("""
			update network_alert_history set resolved_at = ?, resolved_by = ?, resolution_note = ?
			where alert_key = ? and resolved_at is null
			""", Timestamp.from(clock.instant()), actorId, motivo(note), alertKey);
		if (linhas == 0) {
			return false;
		}
		audit.record(actorId, "NETWORK_ALERT_RESOLVED", alertKey, "{\"note\":\"" + escapar(note.trim()) + "\"}");
		return true;
	}

	/** Os abertos agora, mais recentes primeiro: a lista que o painel mostra antes dos medidos. */
	public List<OpenAlert> open(int limit) {
		return jdbc.query("""
			select alert_key, alert_code, subject, dimension, severity, first_seen_at, last_seen_at,
				occurrences, last_reason
			from network_alert_history where resolved_at is null
			order by severity desc, last_seen_at desc limit ?
			""", (rs, i) -> new OpenAlert(rs.getString("alert_key"), rs.getString("alert_code"),
			rs.getString("subject"), rs.getString("dimension"), rs.getInt("severity"),
			rs.getTimestamp("first_seen_at").toInstant(), rs.getTimestamp("last_seen_at").toInstant(),
			rs.getInt("occurrences"), rs.getString("last_reason")), Math.max(1, Math.min(limit, 200)));
	}

	/** O histórico de um sujeito (um nó, ou {@code network}), resolvidos inclusive. */
	public List<HistoryEntry> history(String subject, int limit) {
		return jdbc.query("""
			select alert_key, alert_code, severity, first_seen_at, last_seen_at, occurrences, resolved_at,
				resolved_by, resolution_note
			from network_alert_history where subject = ?
			order by first_seen_at desc limit ?
			""", (rs, i) -> new HistoryEntry(rs.getString("alert_key"), rs.getString("alert_code"),
			rs.getInt("severity"), rs.getTimestamp("first_seen_at").toInstant(),
			rs.getTimestamp("last_seen_at").toInstant(), rs.getInt("occurrences"),
			rs.getTimestamp("resolved_at") == null ? null : rs.getTimestamp("resolved_at").toInstant(),
			rs.getString("resolved_by"), rs.getString("resolution_note")), subject, Math.max(1, Math.min(limit, 500)));
	}

	/** Quando a última varredura rodou; nulo = o histórico nunca foi alimentado. */
	public Instant lastScan() {
		List<Timestamp> linha = jdbc.queryForList(
			"select scanned_at from network_alert_scan where id = ?", Timestamp.class, SCAN_ID);
		return linha.isEmpty() ? null : linha.get(0).toInstant();
	}

	/** A chave de deduplicação: código + sujeito. Um alerta de rede tem todos em {@code network}. */
	static String chave(HealthAlert alerta) {
		return alerta.code() + ":" + sujeito(alerta);
	}

	static String sujeito(HealthAlert alerta) {
		return alerta.nodeId() == null ? NETWORK_SUBJECT : alerta.nodeId();
	}

	/** "?,?,?" para o `not in` de um conjunto possivelmente vazio ({@code in ()} não é SQL). */
	private static String placeholders(int n) {
		if (n == 0) {
			return "select null where false";
		}
		return String.join(",", java.util.Collections.nCopies(n, "?"));
	}

	/** A próxima chave livre de uma reincidência (a fechada e as versões anteriores ocupam o prefixo). */
	private String chaveLivre(String base) {
		for (int n = 2; n < 1000; n++) {
			String candidata = base + "#" + n;
			if (!linhaExiste(candidata)) {
				return candidata;
			}
		}
		return base + "#" + System.nanoTime();
	}

	private boolean linhaExiste(String chave) {
		Integer n = jdbc.queryForObject("select count(*) from network_alert_history where alert_key = ?",
			Integer.class, chave);
		return n != null && n > 0;
	}

	private static String motivo(String texto) {
		if (texto == null) {
			return "";
		}
		return texto.length() <= MAX_REASON ? texto : texto.substring(0, MAX_REASON);
	}

	private static String escapar(String text) {
		return text.replace("\\", "\\\\").replace("\"", "\\\"");
	}

	/** Um alerta aberto: o mesmo código, com a idade e quantas vezes já foi visto. */
	public record OpenAlert(String key, String code, String subject, String dimension, int severity,
			Instant firstSeenAt, Instant lastSeenAt, int occurrences, String lastReason) {
	}

	/** Uma linha do histórico, resolvida ou não. */
	public record HistoryEntry(String key, String code, int severity, Instant firstSeenAt, Instant lastSeenAt,
			int occurrences, Instant resolvedAt, String resolvedBy, String resolutionNote) {
	}
}