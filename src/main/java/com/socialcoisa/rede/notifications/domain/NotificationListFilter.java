package com.socialcoisa.rede.notifications.domain;

import java.util.Collection;
import java.util.List;

/**
 * O que entra na página da lista (issue #1230), aplicado na consulta, antes do {@code limit}: o
 * estado de leitura ({@code read}: nulo mantém lidos e não lidos) e os tipos fora da página
 * ({@code excludeKinds}). Sem filtro, a lista é a de sempre.
 */
public record NotificationListFilter(Boolean read, List<String> excludeKinds) {

	/** Sem filtro: lidos e não lidos, todos os tipos. */
	public static final NotificationListFilter ALL = new NotificationListFilter(null, List.of());

	public NotificationListFilter {
		excludeKinds = excludeKinds == null ? List.of()
			: excludeKinds.stream().filter(kind -> kind != null && !kind.isBlank()).map(String::trim).toList();
	}

	public static NotificationListFilter of(Boolean read, Collection<String> excludeKinds) {
		return excludeKinds == null || excludeKinds.isEmpty() ? new NotificationListFilter(read, List.of())
			: new NotificationListFilter(read, List.copyOf(excludeKinds));
	}

	public boolean hasExcludedKinds() {
		return !excludeKinds.isEmpty();
	}

	public boolean excludesKind(String kind) {
		return kind != null && excludeKinds.stream().anyMatch(excluded -> excluded.equalsIgnoreCase(kind));
	}

	public boolean matches(Notification notification) {
		return (read == null || notification.isRead() == read) && !excludesKind(notification.kind());
	}

	/**
	 * {@code excludeKind=CONNECTION_REQUEST, NEW_MESSAGE}: lista separada por vírgula, com espaços
	 * aparados e vazios descartados. Vazio equivale a ausente.
	 */
	public static List<String> parseKinds(String value) {
		if (value == null || value.isBlank()) {
			return List.of();
		}
		return java.util.Arrays.stream(value.split(","))
			.map(String::trim)
			.filter(kind -> !kind.isEmpty())
			.toList();
	}
}