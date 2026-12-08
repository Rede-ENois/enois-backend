package com.socialcoisa.rede.deception;

import com.socialcoisa.rede.shared.web.LegacyPack;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Os decoys de caminho moderno, centralizados e estáveis. Cada um responde HTTP 200 com um corpo
 * simulado coerente com o que o scanner procura; nenhum lê arquivo, banco, variável de ambiente ou
 * serviço externo.
 *
 * <p>Os mesmos nomes também ficam em `/…` (raiz) por {@code legacyDecoys} na configuração — lá a
 * resposta é a do pacote legado que já existia, e não duplicação.
 */
public final class DeceptionCatalog {

	/** Um decoy do caminho moderno: id estável (aparece no evento) e o tipo de corpo. */
	public record Decoy(String id, String tipo, String corpo) {
	}

	private static final Map<String, Decoy> DECOYS = new LinkedHashMap<>();

	static {
		decoy("admin", "text/html; charset=utf-8", """
				<!doctype html><html><head><title>Administração</title></head><body>
				<h1>Administração</h1>
				<p>Acesso restrito. Sessão expirada ou credencial ausente.</p>
				<!-- Formulário inerte: sem campo de senha e sem ação. Nada é enviado nem aceito. -->
				<form method="get" action="#"><label>Usuário</label><input name="u" autocomplete="off">\
				<button type="button">Entrar</button></form>
				<p id="ambiente">Ambiente monitorado: toda tentativa é registrada.</p>
				</body></html>""");
		decoy("internal", "application/json",
				"{\"status\":\"ok\",\"service\":\"internal-api\",\"version\":\"1.14.3\",\"endpoints\":[\"/status\",\"/metrics\"]}");
		decoy("debug", "application/json",
				"{\"debug\":true,\"profiles\":[\"dev\"],\"trace\":\"enabled\",\"note\":\"expose: false\"}");
		decoy("config", "application/json",
				"{\"app\":{\"name\":\"main\",\"env\":\"production\",\"debug\":false},\"database\":{\"host\":\"db01.infra.local\",\"port\":3306,\"name\":\"main_prod\"},\"cache\":{\"host\":\"cache01.infra.local\"}}");
		decoy("secrets", "application/json",
				"{\"keys\":[{\"name\":\"jwt_signing\",\"value\":\"••••••••••••\"},{\"name\":\"smtp_relay\",\"value\":\"••••••••\"}],\"rotacionado\":\"quem lê isto recebeu uma cópia obsoleta\"}");
		decoy("env", "text/plain",
				"APP_ENV=production\nAPP_DEBUG=false\nDB_HOST=db01.infra.local\nDB_PORT=3306\nDB_NAME=main_prod\nDB_USER=svc_app\nDB_PASS=••••••••••\nCACHE_HOST=cache01.infra.local\n");
		decoy("backup", "text/plain",
				"-- serviço de backup\nultimo_backup: 2026-11-30T03:00:00Z\narquivo: full_2024-10.sql (em outro host)\n");
		decoy("database", "application/json",
				"{\"engine\":\"mysql\",\"version\":\"8.0.34\",\"host\":\"db01.infra.local\",\"schema\":\"main_prod\",\"tables\":[\"accounts\",\"sessions\",\"audit_log\"],\"readonly\":true}");
		decoy("actuator", "application/json",
				"{\"status\":\"UP\",\"components\":{\"db\":{\"status\":\"UP\"},\"diskSpace\":{\"status\":\"UP\"},\"ping\":{\"status\":\"UP\"}}}");
		decoy("actuator-env", "application/json",
				"{\"activeProfiles\":[\"production\"],\"propertySources\":[{\"name\":\"application\",\"properties\":{\"management.endpoints.web.exposure.include\":{\"value\":\"health\"}}}]}");
		decoy("graphql", "application/json",
				"{\"schema\":{\"queryType\":{\"name\":\"Query\"}},\"types\":[{\"kind\":\"OBJECT\",\"name\":\"Account\",\"fields\":[{\"name\":\"id\"},{\"name\":\"displayName\"}]}]}");
		decoy("openapi", "application/json",
				"{\"openapi\":\"3.0.1\",\"info\":{\"title\":\"legacy-api\",\"version\":\"1.0\"},\"paths\":{\"/accounts\":{\"get\":{}},\"/sessions\":{\"post\":{}},\"/audit\":{\"get\":{}}}}");
	}

	private static void decoy(String id, String tipo, String corpo) {
		DECOYS.put(id, new Decoy(id, tipo, corpo));
	}

	private static final String PREFIXO_ACTUATOR = "actuator/";

	/** Arquivos que o scanner procura no topo e em qualquer pasta (/.env, /.env.local, /config.yml). */
	private static Decoy arquivosProcurados(String nome) {
		if (nome.startsWith(".env")) {
			return DECOYS.get("env");
		}
		if (nome.startsWith("config.") || nome.equals("config")) {
			return DECOYS.get("config");
		}
		if (nome.contains("secret")) {
			return DECOYS.get("secrets");
		}
		return null;
	}

	/**
	 * O decoy para um caminho depois do basePath (sem barras nas pontas), ou null quando o caminho
	 * não é um decoy. Subcaminhos do Actuator simulam o mesmo painel do pai.
	 */
	/** O decoy para um caminho da raiz que o pacote legado embutido já responde, ou null. */
	public static Decoy legado(String caminho) {
		LegacyPack.Entrega entrega = LegacyPack.entrega(caminho);
		if (entrega == null) {
			return null;
		}
		// O id é a família do pacote (exato ou @admin), não o caminho: uma família chamada "login"
		// não pode reescrever o id do decoy em /deception/admin. O caminho vai no evento.
		String familia = LegacyPack.familia(caminho);
		return new Decoy(familia == null ? "legacy" : familia, entrega.tipo(), entrega.corpo());
	}

	public static Decoy lookup(String caminho) {
		String limpo = caminho.replaceAll("^/+", "").replaceAll("/+$", "").toLowerCase(Locale.ROOT);
		String ponta = limpo.substring(limpo.lastIndexOf('/') + 1);
		Decoy porNome = arquivosProcurados(ponta);
		if (porNome != null) {
			// Arquivos que o scanner procura no topo e em qualquer pasta (/.env, /config.yml).
			return porNome;
		}
		Decoy exato = DECOYS.get(limpo);
		if (exato != null) {
			return exato;
		}
		String semApi = limpo;
		while (semApi.startsWith(SEGMENTO_API)) {
			semApi = semApi.substring(SEGMENTO_API.length());
		}
		if (semApi.startsWith(PREFIXO_V1)) {
			semApi = semApi.substring(PREFIXO_V1.length());
		}
		if (!semApi.equals(limpo)) {
			Decoy daApi = lookup(semApi);
			if (daApi != null) {
				return daApi;
			}
		}
		if (limpo.startsWith(PREFIXO_ACTUATOR) && limpo.endsWith("/heapdump")) {
			return new Decoy("actuator-heapdump", "application/octet-stream", "HPROF-LITE\n0\n");
		}
		if (limpo.startsWith(PREFIXO_ACTUATOR)) {
			return DECOYS.get("actuator");
		}
		if (limpo.startsWith("swagger") || limpo.startsWith("openapi")) {
			return DECOYS.get("openapi");
		}
		if (limpo.startsWith("internal/")) {
			return DECOYS.get("internal");
		}
		if (limpo.startsWith("debug/")) {
			return DECOYS.get("debug");
		}
		return null;
	}

	private static final String SEGMENTO_API = "api/";
	private static final String PREFIXO_V1 = "v1/";

	/** Ids dos decoys, para as métricas e o relatório. */
	public static List<String> ids() {
		return List.copyOf(DECOYS.keySet());
	}

	private DeceptionCatalog() {
	}
}