package com.socialcoisa.rede.games.domain;

import java.util.Optional;

/** Jogos de longa duração com estado persistente no servidor (Minigames 2.0). */
public enum ExperienciaPersistente {

	TAVERNA("taverna"),
	MINA("mina"),
	CRONICAS("cronicas"),
	FORTALEZA("fortaleza"),
	PESCARIA("pescaria");

	private final String id;

	ExperienciaPersistente(String id) {
		this.id = id;
	}

	public String id() {
		return id;
	}

	public static Optional<ExperienciaPersistente> from(String id) {
		if (id == null) {
			return Optional.empty();
		}
		String normalized = id.trim();
		for (ExperienciaPersistente jogo : values()) {
			if (jogo.id.equals(normalized)) {
				return Optional.of(jogo);
			}
		}
		return Optional.empty();
	}
}
