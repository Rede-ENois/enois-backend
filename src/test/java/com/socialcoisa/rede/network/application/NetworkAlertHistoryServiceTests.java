package com.socialcoisa.rede.network.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import com.socialcoisa.rede.shared.audit.AuditTrail;

/**
 * O histórico de resolução dos alertas (§8.8) no banco real: deduplicação, resolução medida e
 * resolução humana. O quadro é mockado para dar o alerta exato de cada rodada — o que este teste
 * mede é o que o histórico faz com ele, não como o quadro o descobriu (isso é do doc 20 §14).
 */
@SpringBootTest
class NetworkAlertHistoryServiceTests {

	private static final Instant AGORA = Instant.parse("2026-12-01T12:00:00Z");

	@Autowired
	private JdbcTemplate jdbc;
	@Autowired
	private AuditTrail audit;

	private NetworkDashboardService dashboard;
	private NetworkAlertHistoryService historico;

	@BeforeEach
	void setUp() {
		jdbc.update("delete from network_alert_history");
		jdbc.update("delete from network_alert_scan");
		jdbc.update("delete from audit_logs where action = 'NETWORK_ALERT_RESOLVED'");
		dashboard = org.mockito.Mockito.mock(NetworkDashboardService.class);
		historico = new NetworkAlertHistoryService(jdbc, audit, Clock.fixed(AGORA, ZoneOffset.UTC), dashboard, true, 3);
	}

	@Test
	void o_mesmo_alerta_corrido_duas_vezes_e_uma_linha_com_duas_ocorrencias() {
		quadro(
			alerta("nd_a", "NODE_SILENT", 0),
			alerta("nd_a", "NODE_SATURATED", 3),
			alerta(null, "NETWORK_DIVERGED", 4));

		assertThat(historico.runOnce()).isEqualTo(3);
		assertThat(historico.runOnce()).isEqualTo(3);

		var abertos = historico.open(10);
		assertThat(abertos).hasSize(3);
		assertThat(abertos).allSatisfy(a -> assertThat(a.occurrences()).isEqualTo(2));
		// A ordem é a do quadro: severidade, o mais grave primeiro.
		assertThat(abertos.get(0).code()).isEqualTo("NETWORK_DIVERGED");
		// Agrupamento: o alerta da rede tem sujeito `network`, não um nó nulo.
		assertThat(abertos.get(0).subject()).isEqualTo(NetworkAlertHistoryService.NETWORK_SUBJECT);
		assertThat(historico.history("nd_a", 10)).extracting(
			NetworkAlertHistoryService.HistoryEntry::code).containsExactlyInAnyOrder("NODE_SILENT", "NODE_SATURATED");
	}

	@Test
	void alerta_que_some_fecha_so_na_terceira_ausencia_seguida_marcado_como_automatico() {
		quadro(alerta("nd_a", "NODE_SILENT", 0));
		historico.runOnce();

		// Sem alerta nenhum: cada rodada é uma procura que não o achou.
		quadro();
		historico.runOnce();
		assertThat(historico.open(10)).hasSize(1);
		historico.runOnce();
		assertThat(historico.open(10)).hasSize(1);

		historico.runOnce();
		assertThat(historico.open(10)).isEmpty();
		var linha = jdbc.queryForMap("select resolved_by, resolution_note from network_alert_history");
		assertThat(linha.get("resolved_by")).isEqualTo("auto: sem reaparecer");
		assertThat(String.valueOf(linha.get("resolution_note"))).contains("3");
	}

	@Test
	void alerta_que_volta_entre_duas_faltas_nao_fecha_e_continua_o_mesmo() {
		quadro(alerta("nd_a", "NODE_SILENT", 0));
		historico.runOnce();
		historico.runOnce();

		quadro();
		historico.runOnce();
		quadro(alerta("nd_a", "NODE_SILENT", 0));
		historico.runOnce();
		quadro();
		historico.runOnce();

		// Faltas intercaladas não fecham: "sumiu" é falta SEGUIDA, e um alarme intermitente não pode
		// parecer resolvido e reaparecer como novo.
		assertThat(historico.open(10)).hasSize(1);
		assertThat(historico.open(10).get(0).occurrences()).isEqualTo(3);
	}

	@Test
	void resolucao_humana_exige_motivo_fecha_o_aberto_e_audita() {
		quadro(alerta("nd_a", "NODE_SILENT", 0));
		historico.runOnce();
		String chave = historico.open(10).get(0).key();

		assertThatThrownBy(() -> historico.resolve(chave, "admin-1", "  "))
			.isInstanceOf(IllegalArgumentException.class);
		assertThat(historico.open(10)).hasSize(1);

		assertThat(historico.resolve(chave, "admin-1", "trocado o cabo")).isTrue();
		assertThat(historico.open(10)).isEmpty();
		var linha = historico.history("nd_a", 10).get(0);
		assertThat(linha.resolvedBy()).isEqualTo("admin-1");
		assertThat(linha.resolutionNote()).isEqualTo("trocado o cabo");
		assertThat(linha.resolvedAt()).isEqualTo(AGORA);
		assertThat(jdbc.queryForObject(
			"select count(*) from audit_logs where action = 'NETWORK_ALERT_RESOLVED' and actor_id = ?",
			Long.class, "admin-1")).isEqualTo(1L);

		// Resolver o já resolvido é falso, não erro: a rota traduz em 404.
		assertThat(historico.resolve(chave, "admin-1", "de novo")).isFalse();
	}

	@Test
	void alerta_resolvido_que_reaparece_abre_linha_nova_com_a_primeira_da_anterior_no_historico() {
		quadro(alerta("nd_a", "NODE_SILENT", 0));
		historico.runOnce();
		historico.resolve(historico.open(10).get(0).key(), "admin-1", "reiniciado");

		quadro(alerta("nd_a", "NODE_SILENT", 0));
		historico.runOnce();

		assertThat(historico.open(10)).hasSize(1);
		assertThat(historico.open(10).get(0).occurrences()).isEqualTo(1);
		// Duas entradas no histórico do nó: o incidente anterior (resolvido) e o novo (aberto).
		assertThat(historico.history("nd_a", 10)).hasSize(2);
	}

	// ----------------------------------------------------------------------------- helpers

	private static NetworkDashboardService.HealthAlert alerta(String no, String codigo, int severidade) {
		return new NetworkDashboardService.HealthAlert(no, no, com.socialcoisa.rede.network.domain.NodeHealth.Dimension.HOST,
			codigo, "motivo de " + codigo, severidade);
	}

	private void quadro(NetworkDashboardService.HealthAlert... alertas) {
		List<NetworkDashboardService.HealthAlert> lista = List.of(alertas);
		Map<String, Integer> vazio = java.util.Collections.emptyMap();
		NetworkDashboardService.HealthGroup saude = new NetworkDashboardService.HealthGroup(0, vazio, vazio, vazio,
			vazio, true, lista, lista.size());
		// Os blocos que o histórico não lê ficam vazios: o que este teste mede é o comportamento do
		// histórico sobre os alertas do quadro, não a conta deles (doc 20 §14).
		var distribuicao = new NetworkDashboardService.Distribution(List.of(), 0, 0, 0, null, false);
		NetworkDashboardService.Dashboard d = new NetworkDashboardService.Dashboard(0, 0, 0, 0, 0, 0, 0, 0, 0, null, 0, null,
			0, vazio, vazio, vazio, List.of(), distribuicao, List.of(), null, saude,
			new NetworkModeService.Capacity(0, 0, 0, List.of(), List.of()));
		org.mockito.Mockito.when(dashboard.dashboard()).thenReturn(d);
	}
}
