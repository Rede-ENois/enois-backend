package com.socialcoisa.rede.games.application;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.games.domain.ExperienciaPersistente;
import com.socialcoisa.rede.shared.web.ApiException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Estado persistente dos jogos de longa duração: documento JSON por pessoa/jogo, salvo com
 * concorrência otimista (a pessoa envia a versão que leu e o servidor recusa versão velha).
 * Cada jogo futuro valida as próprias transições antes de chamar o save.
 */
@Service
public class ExperienciaPersistentStateService {

	public static final int MAX_STATE_BYTES = 32_768;

	public record StateView(String game, int version, JsonNode state, Long updatedAt) {
	}

	private final JdbcTemplate jdbc;
	private final ObjectMapper mapper;
	private final Clock clock;

	public ExperienciaPersistentStateService(JdbcTemplate jdbc, ObjectMapper mapper, Clock clock) {
		this.jdbc = jdbc;
		this.mapper = mapper;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public StateView get(String userId, ExperienciaPersistente game) {
		List<StateView> rows = jdbc.query(
			"select version, state, updated_at from experiencia_persistent_states where user_id = ? and game = ?",
			(rs, rowNum) -> new StateView(game.id(), rs.getInt("version"),
				readState(rs.getString("state")), rs.getTimestamp("updated_at").toInstant().toEpochMilli()),
			userId, game.id());
		if (rows.isEmpty()) {
			return new StateView(game.id(), 0, mapper.readTree("{}"), null);
		}
		return rows.get(0);
	}

	/** Salva o estado se a versão enviada ainda for a atual; conflito responde 409. */
	@Transactional
	public StateView save(String userId, ExperienciaPersistente game, int expectedVersion, JsonNode state) {
		if (expectedVersion < 0) {
			throw new ApiException(400, "EXPERIENCIA_ESTADO_INVALIDO", "Versao esperada invalida.");
		}
		if (state == null || !state.isObject()) {
			throw new ApiException(400, "EXPERIENCIA_ESTADO_INVALIDO", "O estado precisa ser um objeto JSON.");
		}
		String json = mapper.writeValueAsString(state);
		if (json.getBytes(StandardCharsets.UTF_8).length > MAX_STATE_BYTES) {
			throw new ApiException(400, "EXPERIENCIA_ESTADO_INVALIDO", "Estado maior que o limite permitido.");
		}
		Instant now = clock.instant();
		Timestamp timestamp = Timestamp.from(now);
		if (expectedVersion == 0) {
			try {
				jdbc.update("""
					insert into experiencia_persistent_states (user_id, game, version, state, updated_at, created_at)
					values (?, ?, 1, ?, ?, ?)
					""", userId, game.id(), json, timestamp, timestamp);
				return new StateView(game.id(), 1, state, now.toEpochMilli());
			}
			catch (DataIntegrityViolationException raced) {
				throw conflict();
			}
		}
		int updated = jdbc.update("""
			update experiencia_persistent_states
			set version = ?, state = ?, updated_at = ?
			where user_id = ? and game = ? and version = ?
			""", expectedVersion + 1, json, timestamp, userId, game.id(), expectedVersion);
		if (updated != 1) {
			throw conflict();
		}
		return new StateView(game.id(), expectedVersion + 1, state, now.toEpochMilli());
	}

	private JsonNode readState(String json) {
		try {
			return mapper.readTree(json);
		}
		catch (RuntimeException corrupted) {
			throw new ApiException(500, "EXPERIENCIA_ESTADO_CORROMPIDO", "Estado persistente invalido.");
		}
	}

	private static ApiException conflict() {
		return new ApiException(409, "EXPERIENCIA_ESTADO_CONFLITO",
			"O estado mudou desde a ultima leitura; recarregue antes de salvar.");
	}
}
