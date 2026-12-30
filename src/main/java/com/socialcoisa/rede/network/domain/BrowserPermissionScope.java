package com.socialcoisa.rede.network.domain;

import java.util.Locale;
import java.util.Optional;

/**
 * Escopos fechados de permissão temporária de um nó {@code BROWSER}.
 *
 * <p>São operações, não capabilities: o dispositivo pode declarar {@code webWorker} ou
 * {@code indexedDb} e continuar sem permissão nenhuma até o dono conceder o escopo correspondente,
 * com consentimento ligado e dentro dos limites declarados.</p>
 */
public enum BrowserPermissionScope {
	TASK_EXECUTE, STORAGE_STORE;

	public static Optional<BrowserPermissionScope> parse(String raw) {
		if (raw == null || raw.isBlank()) {
			return Optional.empty();
		}
		try {
			return Optional.of(valueOf(raw.trim().toUpperCase(Locale.ROOT)));
		}
		catch (IllegalArgumentException invalid) {
			return Optional.empty();
		}
	}
}
