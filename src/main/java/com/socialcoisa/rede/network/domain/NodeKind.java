package com.socialcoisa.rede.network.domain;

/**
 * Natureza do nó da rede cooperativa: um servidor autorizado ({@link #SERVER}) ou o navegador de
 * um participante ({@link #BROWSER}).
 *
 * <p>Não confundir com {@link NodeProfile}: o perfil diz <b>o que</b> o nó pode fazer (entrega,
 * mídia, storage); o tipo diz <b>onde</b> ele roda e, com isso, qual política de capacidades vale.
 * O navegador é oportunístico (aba, bateria, suspensão, sem porta aberta) e nunca recebe as
 * permissões de servidor por acidente: nasce com perfis vazios e uma política própria no Control
 * Plane. Nós anteriores à V409 são todos {@code SERVER}.</p>
 */
public enum NodeKind {

	/** Servidor autorizado (VPS, máquina física, runtime de container). */
	SERVER,

	/** Navegador do participante, com identidade criptográfica própria por dispositivo. */
	BROWSER;

	public boolean browser() {
		return this == BROWSER;
	}
}
