package com.socialcoisa.rede.deception;

import java.util.List;
import java.util.Locale;

/**
 * A política da cobertura de lacunas: quais caminhos que o roteador não conhece a camada responde
 * como decoy (200 próprio, evento marcado como camada de deception) em vez de deixar o fallback
 * responder em branco.
 *
 * <p>A lista é fechada e escrita à mão, caminho por caminho: nada de "qualquer 404 vira 200". Um
 * caminho só entra quando (1) não está na superfície do roteador, (2) não tem documento no pacote
 * legado — esses continuam com o fallback de hoje — e (3) é procurado por scanner (painéis, arquivos
 * de configuração, backups, diagnóstico, gestão, dev). A resolução é determinística: mesmo caminho,
 * mesma família, sempre.</p>
 */
final class HoneypotPolicy {

	private record Regra(String prefixo, boolean exato, String familia) {
	}

	/** Os recursos procurados por scanner, com a família que responde cada um. */
	private static final List<Regra> REGRAS = List.of(
		// painéis administrativos
		new Regra("/login", true, "painel"),
		new Regra("/admin.php", true, "painel"),
		new Regra("/admin/", false, "painel"),
		new Regra("/manager/html", true, "painel"),
		new Regra("/manage/", false, "painel"),
		// APIs internas
		new Regra("/api/internal/", false, "api"),
		new Regra("/internal/metrics", true, "api"),
		// configuração
		new Regra("/config/", false, "config"),
		new Regra("/.env.", true, "config"),
		new Regra("/.env.bak", true, "config"),
		// documentação
		new Regra("/docs/", false, "doc"),
		new Regra("/doc.html", true, "doc"),
		// diagnóstico
		new Regra("/phpinfo.php", true, "diagnostico"),
		new Regra("/info.php", true, "diagnostico"),
		new Regra("/server-info", true, "diagnostico"),
		new Regra("/actuator/", false, "diagnostico"),
		// autenticação simulada
		new Regra("/oauth/token", true, "auth"),
		new Regra("/auth/", false, "auth"),
		// backups
		new Regra("/backups/", false, "backup"),
		new Regra("/backup.zip", true, "backup"),
		new Regra("/www.zip", true, "backup"),
		new Regra("/site.tar.gz", true, "backup"),
		// monitoramento
		new Regra("/prometheus/metrics", true, "monitor"),
		// gestão
		new Regra("/manage/actuator", true, "gerencia"),
		new Regra("/api/v1/namespaces/", false, "gerencia"),
		// ambientes de dev
		new Regra("/Dockerfile", true, "dev"),
		new Regra("/docker-compose.yml", true, "dev"),
		new Regra("/composer.json", true, "dev"),
		new Regra("/package.json", true, "dev"),
		new Regra("/.git/", false, "dev"),
		new Regra("/dev/", false, "dev"),
		new Regra("/development/", false, "dev"),
		new Regra("/test/", false, "dev"),
		new Regra("/staging/", false, "dev"));

	/** A família responsável pelo caminho (só a decisão; o corpo sai do catálogo). */
	static String familia(String caminho) {
		if (caminho == null || caminho.isEmpty() || caminho.equals("/")) {
			return null;
		}
		// O catálogo compara em caixa baixa: o caminho da política segue a mesma regra.
		String limpo = caminho.toLowerCase(Locale.ROOT);
		for (Regra regra : REGRAS) {
			// "/.git/" também pega o próprio "/.git" (sem barra final) e a subárvore.
			boolean casa = regra.exato() ? limpo.equals(regra.prefixo())
				: limpo.startsWith(regra.prefixo())
					|| regra.prefixo().endsWith("/") && limpo.equals(regra.prefixo().substring(0, regra.prefixo().length() - 1));
			if (casa) {
				return regra.familia();
			}
		}
		return null;
	}

	/** Quantas regras a política tem (para o painel e para o teste de cobertura). */
	static int regras() {
		return REGRAS.size();
	}

	private HoneypotPolicy() {
	}
}