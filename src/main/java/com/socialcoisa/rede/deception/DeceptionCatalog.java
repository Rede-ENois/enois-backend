package com.socialcoisa.rede.deception;

import java.util.List;
import java.util.Locale;

import com.socialcoisa.rede.deception.DecoyWorld.Correlacao;
import com.socialcoisa.rede.deception.DecoyWorld.Orgao;

/**
 * O catálogo de decoys: recurso → família → template. As dez famílias (painel, API interna,
 * configuração, documentação, diagnóstico, autenticação, backup, monitoramento, gestão, ambiente de
 * dev) têm corpo e Content-Type próprios, renderizados pelo {@link DecoyFamilies} a partir da
 * organização fictícia estável da origem.
 *
 * <p>Nada aqui lê arquivo, banco, variável de ambiente ou serviço externo. A resolução é
 * determinística: normaliza o caminho, reconhece o primeiro segmento como o recurso (aceitando o
 * `api/` e o `v1/` que scanners colocam na frente) e a família escolhe o template. Um subcaminho de
 * um recurso conhecido também é decoy, com o mesmo perfil de resposta.</p>
 */
public final class DeceptionCatalog {

	/** Um decoy renderizado: id estável, família, Content-Type e corpo. */
	public record Decoy(String id, String familia, String tipo, String corpo) {

		/** É de uma família do catálogo (404 de rota real não é)? */
		public boolean familiaValida() {
			return FAMILIAS.contains(familia);
		}
	}

	/** As famílias, na ordem em que o painel e o relatório as mostram. */
	public static final List<String> FAMILIAS = List.of("painel", "api", "config", "doc", "diagnostico",
		"auth", "backup", "monitor", "gerencia", "dev");

	/** O decoy para um caminho relativo ao base-path (ou da raiz, na cobertura de lacunas), ou null. */
	public static Decoy lookup(String caminho, DecoyFamilies familias, String origem) {
		if (caminho == null || caminho.isBlank()) {
			return null;
		}
		String limpo = normaliza(caminho);
		String[] partes = limpo.split("/+");
		if (partes.length < 2) {
			return null;
		}
		int inicio = 1;
		if (partes[inicio].equalsIgnoreCase("api") && partes.length > inicio + 1) {
			inicio++;
		}
		String recurso = partes[inicio].toLowerCase(Locale.ROOT);
		if ((recurso.equals("v1") || recurso.equals("v2")) && partes.length > inicio + 1) {
			recurso = partes[inicio + 1].toLowerCase(Locale.ROOT);
		}
		String familia = familiaDe(recurso);
		if (familia == null) {
			return null;
		}
		return render(familias, familia, limpo, origem);
	}

	/** A família de um primeiro segmento de caminho ("admin" → painel), ou null quando não é decoy. */
	static String familiaDe(String recurso) {
		return switch (recurso) {
			case "painel", "admin", "administrator", "panel", "dashboard", "wp-admin" -> "painel";
			case "internal", "users", "projects" -> "api";
			case "config", ".env", "secrets", ".secrets" -> "config";
			case "doc", "docs", "readme", "readme.md", "swagger", "swagger-ui", "openapi.json", "sitemap.xml" -> "doc";
			case "status", "server-status", "server-info", "health", "actuator", "debug", "trace", "info", "phpinfo.php",
					"info.php" -> "diagnostico";
			case "login", "auth", "signin", "sso", ".well-known" -> "auth";
			case "backup", "database", "db.sql", "dump.sql", "backup.sql", "database.sql" -> "backup";
			case "metrics", "monitor", "zabbix", "nagios" -> "monitor";
			case "gerencia", "management", "k8s", "console", "namespaces" -> "gerencia";
			case "dev", "development", ".git", "robots.txt", "wp-json", "assets" -> "dev";
			default -> null;
		};
	}

	/** Um decoy de uma família; o caminho escolhe o template dentro dela. */
	static Decoy render(DecoyFamilies familias, String familia, String caminho, String origem) {
		Orgao orgao = familias.orgao(origem);
		Correlacao correlacao = familias.correlacao(origem, caminho);
		String id = familias.id(origem, caminho);
		String corpo = switch (familia) {
			case "painel" -> familias.painel(orgao, caminho, correlacao, id);
			case "api" -> ehLista(caminho) ? familias.apiPaginada(orgao, correlacao)
				: familias.api(orgao, caminho, correlacao, id);
			case "config" -> templateConfig(familias, orgao, caminho, correlacao);
			case "doc" -> templateDoc(familias, orgao, caminho, correlacao);
			case "diagnostico" -> templateDiagnostico(familias, orgao, caminho, correlacao);
			case "auth" -> caminho.endsWith("openid-configuration") ? familias.oauth(orgao, correlacao)
				: familias.auth(orgao, correlacao);
			case "backup" -> caminho.endsWith(".sql") ? familias.backup(orgao, correlacao)
				: familias.backupIndice(orgao, correlacao);
			case "monitor" -> templateMonitor(familias, orgao, caminho, correlacao);
			case "gerencia" -> ehKubernetes(caminho) ? familias.kubernetes(orgao, correlacao)
				: familias.gerencia(orgao, correlacao);
			case "dev" -> templateDev(familias, orgao, caminho, correlacao);
			default -> null;
		};
		if (corpo == null) {
			return null;
		}
		Decoy decoy = new Decoy(id, familia, tipo(familia, caminho), corpo);
		return decoy.familiaValida() ? decoy : null;
	}

	private static boolean ehLista(String caminho) {
		return caminho.replaceAll("/+$", "").endsWith("users");
	}

	private static boolean ehKubernetes(String caminho) {
		return caminho.contains("/k8s") || caminho.contains("namespaces");
	}

	/** Caminho é da subárvore de um recurso de decoy (ex.: `/painel/usuarios`)? */
	static boolean sobArvore(String caminho) {
		if (caminho == null || caminho.isBlank()) {
			return false;
		}
		String[] partes = normaliza(caminho).split("/+");
		return partes.length >= 2 && familiaDe(partes[1].toLowerCase(Locale.ROOT)) != null;
	}

	private static String templateConfig(DecoyFamilies familias, Orgao orgao, String caminho, Correlacao c) {
		if (caminho.startsWith("/.env")) {
			return familias.env(orgao, c);
		}
		if (caminho.contains("secrets")) {
			return familias.credenciaisOmissas(orgao, c);
		}
		if (caminho.endsWith(".yml") || caminho.endsWith(".yaml")) {
			return familias.configYml(orgao, c);
		}
		return familias.configJson(orgao, c);
	}

	private static String templateDoc(DecoyFamilies familias, Orgao orgao, String caminho, Correlacao c) {
		if (caminho.endsWith("openapi.json")) {
			return familias.openapi(orgao, c);
		}
		if (caminho.startsWith("/swagger") || caminho.startsWith("/doc/api")) {
			// A página do Swagger é um script de navegador; a especificação é o JSON.
			return caminho.startsWith("/swagger") ? familias.swagger(orgao, c) : familias.openapi(orgao, c);
		}
		if (caminho.endsWith("sitemap.xml")) {
			return familias.robots(orgao, c);
		}
		return familias.docs(orgao, c);
	}

	private static String templateDiagnostico(DecoyFamilies familias, Orgao orgao, String caminho, Correlacao c) {
		if (caminho.startsWith("/server-status") || caminho.startsWith("/server-info")) {
			return familias.statusApache(orgao, c);
		}
		if (caminho.endsWith("env") || caminho.equals("/debug") || caminho.equals("/trace")
				|| caminho.startsWith("/actuator/env")) {
			return familias.trace(orgao, c);
		}
		return familias.health(orgao, c);
	}

	private static String templateMonitor(DecoyFamilies familias, Orgao orgao, String caminho, Correlacao c) {
		if (caminho.startsWith("/zabbix")) {
			return familias.zabbix(orgao, c);
		}
		if (caminho.startsWith("/nagios")) {
			return familias.nagios(orgao, c);
		}
		if (caminho.contains("status") && !caminho.equals("/status-page")) {
			return familias.health(orgao, c);
		}
		return familias.metricsPrometheus(orgao, c);
	}

	private static String templateDev(DecoyFamilies familias, Orgao orgao, String caminho, Correlacao c) {
		if (caminho.startsWith("/.git")) {
			return familias.gitConfig(orgao, c);
		}
		if (caminho.equals("/robots.txt")) {
			return familias.robots(orgao, c);
		}
		if (caminho.startsWith("/wp-json")) {
			return familias.wpJson(orgao, c);
		}
		if (caminho.contains("assets")) {
			return familias.devAtivos(orgao, c);
		}
		if (caminho.endsWith("dockerfile") || caminho.endsWith("docker-compose.yml")
				|| caminho.endsWith("composer.json") || caminho.endsWith("package.json")) {
			return familias.manifesto(orgao, c);
		}
		if (caminho.contains("debug") || caminho.equals("/development")) {
			return familias.devDebug(orgao, c);
		}
		return familias.devHealth(orgao, c);
	}

	/** Content-Type apropriado ao recurso, como o serviço real daquela família entregaria. */
	static String tipo(String familia, String caminho) {
		if (caminho.startsWith("/.env") || caminho.endsWith(".sql") || caminho.startsWith("/.git")
				|| caminho.equals("/robots.txt") || caminho.endsWith("dockerfile")
				|| caminho.endsWith("docker-compose.yml")) {
			return "text/plain; charset=utf-8";
		}
		if (caminho.endsWith(".yml") || caminho.endsWith(".yaml")) {
			return "application/yaml; charset=utf-8";
		}
		if (caminho.equals("/nagios/cgi-bin/status.cgi")) {
			return "application/xml; charset=utf-8";
		}
		if (caminho.equals("/metrics") || caminho.equals("/monitor")) {
			return "text/plain; version=0.0.4; charset=utf-8";
		}
		if (familia.equals("doc") && !caminho.startsWith("/swagger")) {
			return "text/markdown; charset=utf-8";
		}
		return switch (familia) {
			case "painel", "auth", "backup" -> "text/html; charset=utf-8";
			case "dev" -> caminho.startsWith("/wp-json") || caminho.contains("assets")
				|| caminho.contains("debug") || caminho.equals("/development")
				? "application/json" : "text/plain; charset=utf-8";
			case "api", "config", "diagnostico", "gerencia", "monitor", "swagger" -> "application/json";
			default -> "text/html; charset=utf-8";
		};
	}

	private static String normaliza(String caminho) {
		String limpo = caminho.replaceAll("/{2,}", "/");
		if (!limpo.startsWith("/")) {
			limpo = "/" + limpo;
		}
		return limpo.length() > 1 && limpo.endsWith("/") ? limpo.substring(0, limpo.length() - 1) : limpo;
	}

	private DeceptionCatalog() {
	}
}
