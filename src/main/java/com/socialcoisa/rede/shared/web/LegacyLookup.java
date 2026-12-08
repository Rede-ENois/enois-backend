package com.socialcoisa.rede.shared.web;

/**
 * O que o pacote legado embutido entregaria para um caminho, para quem responde antes do
 * {@link FallbackSurfaceFilter}. A camada de deception usa isto para não transformar em decoy um
 * caminho que hoje tem documento próprio: quem já responde continua respondendo igual.
 */
public final class LegacyLookup {

	/** O caminho tem documento legado (exato ou de família)? */
	public static boolean temDocumento(String caminho) {
		return caminho != null && LegacyPack.entrega(caminho) != null;
	}

	/** O documento exato do caminho, ou null quando o caminho não está na lista exata. */
	public static Entrega exata(String caminho) {
		if (caminho == null) {
			return null;
		}
		LegacyPack.Entrega entrega = LegacyPack.exato(caminho);
		return entrega == null ? null : new Entrega(entrega.tipo(), entrega.corpo());
	}

	public record Entrega(String tipo, String corpo) {
	}

	private LegacyLookup() {
	}
}