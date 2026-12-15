package com.socialcoisa.rede.importlinkedin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.util.StringUtils;

import com.socialcoisa.rede.shared.web.ApiException;

/**
 * A montagem do retrato a partir dos CSVs (ou do texto colado): o que o importador devolve para
 * revisão no front.
 *
 * <p>Não lê arquivo e não persiste: recebe o {@code Map} que o {@link LinkedinArchiveReader}
 * devolveu (ou o texto que a pessoa colou) e decide o conteúdo — datas, cabeçalhos que mudaram de
 * nome entre exports, seções do perfil público. Os records do retrato são do
 * {@link LinkedinImportService}, que é a porta pública; aqui é a montagem.</p>
 */
class LinkedinProfileBuilder {

	/** Teto de contatos por importação (o arquivo real costuma ter centenas, não milhares). */
	private static final int MAX_CONTACTS = 5000;
	/** Teto da coluna do nome (linkedin_contact_invites.contact_name) e do e-mail consultado. */
	private static final int MAX_NAME_LENGTH = 200;
	private static final int MAX_EMAIL_LENGTH = 254;
	private static final int MAX_TEXTO_CHARS = 120_000;
	/** Teto de cada lado do "início - fim" e do "emitido em ...": mais que a linha útil do LinkedIn. */
	private static final int MAX_FIM_CHARS = 200;

	// ReDoS: `\\s+`, `.+` e `.*` abertos sobre uma linha longa admitem backtracking que o CodeQL
	// marca (polynomial-redos — o texto vem do ZIP que a pessoa sobe). Aqui todo quantificador é
	// limitado e nada é aninhado: cada lado do separador cabe numa classe simples com teto.
	private static final String SEPARADOR = "[-–—]";
	/** O lado esquerdo ("mar de 2021" / "Jan 2020" / "2015"): mês, "de" e ano, cada um com teto. */
	private static final String DATA_INICIO = "\\p{L}{3,12}\\.?(?: +de)? +\\d{4}";
	private static final String LADO_DIREITO = "[^\\r\\n]*[^ \\r\\n][^\\r\\n]*";
	private static final java.util.regex.Pattern FAIXA_MESES = java.util.regex.Pattern.compile(
		"(?i)^(" + DATA_INICIO + ") *" + SEPARADOR + " *(" + LADO_DIREITO + ")$");
	private static final java.util.regex.Pattern FAIXA_ANOS = java.util.regex.Pattern.compile(
		"^(\\d{4}) *" + SEPARADOR + " *(" + LADO_DIREITO + ")$");
	private static final java.util.regex.Pattern LINHA_DE_LOCAL = java.util.regex.Pattern
		.compile("[\\p{L}\\p{M}' .,-]+");
	private static final java.util.regex.Pattern EMITIDO = java.util.regex.Pattern.compile(
		"(?i)^(?:emitido em|issued) +(" + LADO_DIREITO + ")$");

	// ===== retrato do arquivo (CSVs) =====

	LinkedinImportService.LinkedinImportPreview preview(Map<String, String> csvs) {
		// O export RÁPIDO ("fast file") só traz Profile.csv + Registration.csv — aceitamos ele com
		// o que tem (perfil), em vez de dar beco sem saída. Recusamos só quando NENHUM CSV é do
		// LinkedIn (arquivo que não é export, imagem etc.). O export completo vem com senha: o
		// ZipInputStream do Java não abre, e a saída é a aba de COLAR TEXTO (mesma análise).
		if (!StringUtils.hasText(csvs.get("Positions.csv")) && !StringUtils.hasText(csvs.get("Profile.csv"))) {
			throw new ApiException(400, "NOT_A_LINKEDIN_EXPORT",
				"Não encontrei os CSVs do LinkedIn dentro do arquivo. Exporte em Configurações → "
					+ "\"Obter uma cópia dos seus dados\" → arquivamento completo.");
		}

		List<LinkedinImportService.ExperiencePreview> experiences = new ArrayList<>();
		for (Map<String, String> row : rows(csvs.getOrDefault("Positions.csv", ""))) {
			// A coluna mudou de nome no export: "Position Title" (antigo) → "Title" (atual). Sem o
			// fallback, TODA experiência importada vinha sem cargo.
			String title = firstFilled(row, "position title", "title");
			String company = row.get("company name");
			if (!StringUtils.hasText(title) && !StringUtils.hasText(company)) {
				continue;
			}
			String start = parseDate(row.get("started on"));
			String end = parseDate(row.get("finished on"));
			experiences.add(new LinkedinImportService.ExperiencePreview(orNull(title), orNull(company),
				orNull(row.get("location")), orNull(row.get("description")), start, end, end == null));
		}

		List<LinkedinImportService.EducationPreview> education = new ArrayList<>();
		for (Map<String, String> row : rows(csvs.getOrDefault("Education.csv", ""))) {
			String school = row.get("school name");
			if (!StringUtils.hasText(school)) {
				continue;
			}
			String start = parseDate(row.get("start date"));
			String end = parseDate(row.get("end date"));
			// Mesmo caso do cargo: "Degree" (antigo) → "Degree Name" (atual).
			education.add(new LinkedinImportService.EducationPreview(school,
				orNull(firstFilled(row, "degree", "degree name")),
				orNull(firstFilled(row, "field of study", "field name")), orNull(row.get("notes")), start, end,
				end == null));
		}

		List<LinkedinImportService.CertificationPreview> certifications = new ArrayList<>();
		for (Map<String, String> row : rows(csvs.getOrDefault("Certifications.csv", ""))) {
			String name = row.get("name");
			if (!StringUtils.hasText(name)) {
				continue;
			}
			certifications.add(new LinkedinImportService.CertificationPreview(name, orNull(row.get("authority")), null,
				parseDate(firstFilled(row, "time period", "started on")), null, orNull(row.get("url"))));
		}

		List<LinkedinImportService.ProjectPreview> projects = new ArrayList<>();
		for (Map<String, String> row : rows(csvs.getOrDefault("Projects.csv", ""))) {
			String title = row.get("title");
			if (!StringUtils.hasText(title)) {
				continue;
			}
			projects.add(new LinkedinImportService.ProjectPreview(title, orNull(row.get("description")),
				orNull(row.get("url")), parseDate(row.get("started on")), parseDate(row.get("finished on"))));
		}

		// Publicações do LinkedIn têm casa nos PROJETOS do perfil (título, descrição, link, data).
		for (Map<String, String> row : rows(csvs.getOrDefault("Publications.csv", ""))) {
			String title = row.get("title");
			if (!StringUtils.hasText(title)) {
				continue;
			}
			projects.add(new LinkedinImportService.ProjectPreview(title, orNull(row.get("description")),
				orNull(row.get("url")), parseDate(row.get("published on")), null));
		}

		// Profile.csv: só os campos que o perfil do Énóis tem onde guardar.
		LinkedinImportService.ProfilePreview profile = null;
		for (Map<String, String> row : rows(csvs.getOrDefault("Profile.csv", ""))) {
			String headline = orNull(row.get("headline"));
			String summary = orNull(row.get("summary"));
			String location = orNull(row.get("geo location")) != null ? orNull(row.get("geo location"))
				: orNull(row.get("location"));
			String industry = orNull(row.get("industry"));
			String first = orNull(row.get("first name"));
			String last = orNull(row.get("last name"));
			String name = (first == null && last == null) ? null
				: ((first == null ? "" : first) + " " + (last == null ? "" : last)).trim();
			if (headline != null || summary != null || location != null || industry != null || name != null) {
				profile = new LinkedinImportService.ProfilePreview(name, headline, summary, location, industry);
			}
			break;
		}

		// Skills.csv: a coluna é "name" no export atual (o antigo usava "skill name").
		List<String> skills = new ArrayList<>();
		for (Map<String, String> row : rows(csvs.getOrDefault("Skills.csv", ""))) {
			String skill = orNull(row.get("name")) != null ? orNull(row.get("name")) : orNull(row.get("skill name"));
			if (skill != null && !skills.contains(skill)) {
				skills.add(skill);
			}
		}

		// O que veio mas não tem estrutura no Énóis: contamos para a pessoa saber (nada é perdido
		// em silêncio, e conexões/mensagens NÃO entram — são dados de terceiros, LGPD).
		Map<String, Integer> semEstrutura = new LinkedHashMap<>();
		registrarSemEstrutura(semEstrutura, "Idiomas", rows(csvs.getOrDefault("Languages.csv", "")));
		registrarSemEstrutura(semEstrutura, "Prêmios", rows(csvs.getOrDefault("Honors & Awards.csv", "")));
		registrarSemEstrutura(semEstrutura, "Voluntariado", rows(csvs.getOrDefault("Volunteering.csv", "")));
		registrarSemEstrutura(semEstrutura, "Cursos", rows(csvs.getOrDefault("Courses.csv", "")));

		int found = experiences.size() + education.size() + certifications.size() + projects.size()
			+ skills.size() + (profile != null ? 1 : 0);
		return new LinkedinImportService.LinkedinImportPreview(experiences, education, certifications, projects,
			profile, skills, semEstrutura, found);
	}

	private void registrarSemEstrutura(Map<String, Integer> alvo, String rotulo, List<Map<String, String>> linhas) {
		int comConteudo = 0;
		for (Map<String, String> linha : linhas) {
			if (linha.values().stream().anyMatch(StringUtils::hasText)) {
				comConteudo++;
			}
		}
		if (comConteudo > 0) {
			alvo.put(rotulo, comConteudo);
		}
	}

	// ===== contatos (Connections.csv) =====

	List<LinkedinImportService.ParsedContact> contactsFromCsv(String csv) {
		if (!StringUtils.hasText(csv)) {
			throw new ApiException(400, "CONNECTIONS_NOT_FOUND",
				"Não encontrei o Connections.csv. Exporte em Configurações → \"Obter uma cópia dos seus dados\".");
		}
		// O export do LinkedIn põe algumas linhas de nota antes do cabeçalho.
		String[] lines = csv.split("R?\\n", -1);
		int header = -1;
		for (int i = 0; i < lines.length; i++) {
			if (lines[i].trim().toLowerCase(java.util.Locale.ROOT).startsWith("first name")) {
				header = i;
				break;
			}
		}
		String body = header < 0 ? csv : String.join("\n", java.util.Arrays.copyOfRange(lines, header, lines.length));
		List<LinkedinImportService.ParsedContact> contacts = new ArrayList<>();
		java.util.Set<String> seen = new java.util.HashSet<>();
		for (Map<String, String> row : rows(body)) {
			String name = (row.getOrDefault("first name", "") + " " + row.getOrDefault("last name", "")).trim();
			if (name.isBlank()) {
				continue;
			}
			// A coluna guarda 200 caracteres; coluna do arquivo é texto livre e não pode derrubar o INSERT.
			if (name.length() > MAX_NAME_LENGTH) {
				name = name.substring(0, MAX_NAME_LENGTH).trim();
			}
			String key = name.toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", " ");
			if (!seen.add(key)) {
				continue;
			}
			String email = row.getOrDefault("email address", "").trim();
			if (email.length() > MAX_EMAIL_LENGTH) {
				email = "";
			}
			contacts.add(new LinkedinImportService.ParsedContact(name,
				email.isBlank() ? null : email.toLowerCase(java.util.Locale.ROOT)));
			if (contacts.size() >= MAX_CONTACTS) {
				break;
			}
		}
		return contacts;
	}

	// ===== CSV (com aspas e vírgula escapada) =====

	private List<Map<String, String>> rows(String csv) {
		List<Map<String, String>> rows = new ArrayList<>();
		if (!StringUtils.hasText(csv)) {
			return rows;
		}
		List<List<String>> records = new ArrayList<>();
		for (String line : csv.split("R?\\n", -1)) {
			if (line.isBlank()) {
				continue;
			}
			records.add(parseCsvLine(line));
		}
		if (records.isEmpty()) {
			return rows;
		}
		List<String> header = records.get(0);
		for (int i = 1; i < records.size(); i++) {
			Map<String, String> row = new LinkedHashMap<>();
			List<String> record = records.get(i);
			for (int c = 0; c < header.size(); c++) {
				row.put(header.get(c).trim().toLowerCase(), c < record.size() ? record.get(c).trim() : "");
			}
			rows.add(row);
		}
		return rows;
	}

	/** Uma linha de CSV com aspas ("" = aspas literal) e vírgulas dentro de campos. */
	private List<String> parseCsvLine(String line) {
		List<String> fields = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		boolean inQuotes = false;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (inQuotes) {
				if (c == '"') {
					if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
						current.append('"');
						i++;
					} else {
						inQuotes = false;
					}
				} else {
					current.append(c);
				}
			} else if (c == '"') {
				inQuotes = true;
			} else if (c == ',') {
				fields.add(current.toString());
				current.setLength(0);
			} else {
				current.append(c);
			}
		}
		fields.add(current.toString());
		return fields;
	}

	/**
	 * Data ISO completa ("YYYY-MM-DD") — que é o que a API do perfil recebe (`LocalDate`).
	 *
	 * O LinkedIn só informa mês/ano nas experiências, então o dia é o 1º: é a data que a pessoa vê
	 * e edita depois. Devolver "2020-01" (como antes) fazia o SAVE da importação falhar com
	 * "requisição inválida" — o JSON não vira `LocalDate`.
	 */
	private String parseDate(String raw) {
		if (!StringUtils.hasText(raw)) {
			return null;
		}
		String value = raw.trim();
		// Data já completa (o export tem alguns "YYYY-MM-DD").
		if (value.matches("\\d{4}-\\d{2}-\\d{2}")) {
			return value;
		}
		// "2020-01" (formato de export antigo): 1º dia do mês.
		if (value.matches("\\d{4}-\\d{2}")) {
			return value + "-01";
		}
		// "Jan 2020" / "jan de 2020" / "janeiro de 2020"
		var matcher = java.util.regex.Pattern
			.compile("(?i)^(\\w{3,12})\\.?\\s*(?:de\\s*)?(\\d{4})$").matcher(value);
		if (matcher.matches()) {
			int month = monthNumber(matcher.group(1));
			if (month > 0) {
				return "%s-%02d-01".formatted(matcher.group(2), month);
			}
		}
		return null;
	}

	/** O primeiro valor preenchido entre as colunas (o LinkedIn renomeia cabeçalhos entre exports). */
	private String firstFilled(Map<String, String> row, String... columns) {
		for (String column : columns) {
			String value = row.get(column);
			if (StringUtils.hasText(value)) {
				return value;
			}
		}
		return null;
	}

	private int monthNumber(String name) {
		String key = name.toLowerCase().replaceAll("[^a-zà-ú]", "");
		Map<String, Integer> months = Map.ofEntries(
			Map.entry("jan", 1), Map.entry("janeiro", 1), Map.entry("january", 1),
			Map.entry("fev", 2), Map.entry("fevereiro", 2), Map.entry("february", 2),
			Map.entry("mar", 3), Map.entry("marco", 3), Map.entry("março", 3), Map.entry("march", 3),
			Map.entry("abr", 4), Map.entry("abril", 4), Map.entry("april", 4),
			Map.entry("mai", 5), Map.entry("maio", 5), Map.entry("may", 5),
			Map.entry("jun", 6), Map.entry("junho", 6), Map.entry("june", 6),
			Map.entry("jul", 7), Map.entry("julho", 7), Map.entry("july", 7),
			Map.entry("ago", 8), Map.entry("agosto", 8), Map.entry("august", 8), Map.entry("aug", 8),
			Map.entry("set", 9), Map.entry("setembro", 9), Map.entry("september", 9), Map.entry("sep", 9),
			Map.entry("out", 10), Map.entry("outubro", 10), Map.entry("october", 10), Map.entry("oct", 10),
			Map.entry("nov", 11), Map.entry("novembro", 11), Map.entry("november", 11),
			Map.entry("dez", 12), Map.entry("dezembro", 12), Map.entry("december", 12), Map.entry("dec", 12));
		return months.getOrDefault(key, 0);
	}

	private String orNull(String value) {
		return StringUtils.hasText(value) ? value.trim() : null;
	}

	// ===== TEXTO COLADO (o perfil copiado do LinkedIn, sem arquivo nenhum) =====
	//
	// A API do LinkedIn só entrega nome/e-mail/foto (histórico é programa de parceiros), e o
	// ZIP da exportação é atrito demais. O caminho sem arquivo: a pessoa abre o perfil dela,
	// copia e cola — o LinkedIn renderiza as seções num formato repetível (título, org, datas,
	// descrição) e este parser extrai pelo MESMO retrato do import de arquivo. Heurístico de
	// propósito: nada é salvo sem a pessoa conferir a prévia no front.

	LinkedinImportService.LinkedinImportPreview texto(String texto) {
		if (!StringUtils.hasText(texto)) {
			throw new ApiException(400, "TEXT_REQUIRED", "Cole o texto do seu perfil do LinkedIn.");
		}
		if (texto.length() > MAX_TEXTO_CHARS) {
			throw new ApiException(400, "TEXT_TOO_LARGE", "O texto colado é grande demais (limite de 120 mil caracteres).");
		}
		List<String> linhas = java.util.Arrays.stream(texto.replace("\r\n", "\n").split("\n", -1))
			.map(String::trim)
			.toList();

		// Fronteiras das seções: uma linha que (sem acento, minúscula) É um cabeçalho conhecido.
		Map<String, List<Integer>> secoes = new LinkedHashMap<>();
		String atual = "cabecalho";
		for (int i = 0; i < linhas.size(); i++) {
			String nome = secao(linhas.get(i));
			if (nome != null) {
				atual = nome;
				continue;
			}
			secoes.computeIfAbsent(atual, k -> new ArrayList<>()).add(i);
		}

		List<LinkedinImportService.ExperiencePreview> experiences = entradasComDatas(
			secoes.getOrDefault("experiencia", List.of()), linhas, true).stream()
			.map(e -> new LinkedinImportService.ExperiencePreview(e.titulo(), e.org(), e.local(), e.descricao(),
				e.inicio(), e.fim(), e.atual()))
			.toList();
		List<LinkedinImportService.EducationPreview> education = entradasComDatas(
			secoes.getOrDefault("educacao", List.of()), linhas, true).stream()
			.map(e -> new LinkedinImportService.EducationPreview(e.titulo(), e.org(), null, e.descricao(),
				e.inicio(), e.fim(), e.atual()))
			.toList();
		List<LinkedinImportService.ProjectPreview> projects = entradasComDatas(
			secoes.getOrDefault("projetos", List.of()), linhas, false).stream()
			.map(e -> new LinkedinImportService.ProjectPreview(e.titulo(), e.descricao(), null, e.inicio(), e.fim()))
			.toList();
		List<LinkedinImportService.CertificationPreview> certifications = certificacoes(
			secoes.getOrDefault("certificacoes", List.of()), linhas);
		List<String> skills = habilidades(secoes.getOrDefault("habilidades", List.of()), linhas);

		// Perfil: nome/headline são as primeiras linhas do paste; o resumo vem da seção "Sobre".
		String nome = null;
		String headline = null;
		for (int i : secoes.getOrDefault("cabecalho", List.of())) {
			if (linhas.get(i).isBlank()) {
				continue;
			}
			if (nome == null && linhas.get(i).length() <= 60) {
				nome = linhas.get(i);
			} else if (headline == null && linhas.get(i).length() <= 120) {
				headline = linhas.get(i);
			} else {
				break;
			}
		}
		String sobre = textoSecao(secoes.getOrDefault("sobre", List.of()), linhas);
		LinkedinImportService.ProfilePreview profile = nome != null || headline != null || sobre != null
			? new LinkedinImportService.ProfilePreview(nome, headline, sobre, null, null)
			: null;

		Map<String, Integer> semEstrutura = new LinkedHashMap<>();
		contarSecao(semEstrutura, "Idiomas", secoes.getOrDefault("idiomas", List.of()), linhas);
		contarSecao(semEstrutura, "Prêmios", secoes.getOrDefault("premios", List.of()), linhas);
		contarSecao(semEstrutura, "Voluntariado", secoes.getOrDefault("voluntariado", List.of()), linhas);
		contarSecao(semEstrutura, "Cursos", secoes.getOrDefault("cursos", List.of()), linhas);

		int found = experiences.size() + education.size() + certifications.size() + projects.size()
			+ skills.size() + (profile != null ? 1 : 0);
		return new LinkedinImportService.LinkedinImportPreview(experiences, education, certifications, projects,
			profile, skills, semEstrutura, found);
	}

	/** Cabeçalhos de seção do perfil público do LinkedIn (pt e en), sem acento e minúsculo. */
	private String secao(String linha) {
		String s = java.text.Normalizer.normalize(linha.toLowerCase(), java.text.Normalizer.Form.NFD)
			.replaceAll("\\p{M}", "")
			.replaceAll("\\s+", " ")
			.replaceAll(":$", "")
			.trim();
		return switch (s) {
			case "experiencia", "experience", "experiencia profissional" -> "experiencia";
			case "formacao academica", "formacao", "educacao", "education" -> "educacao";
			case "licencas e certificacoes", "certificacoes", "licenses & certifications",
					"licences & certifications", "certifications" -> "certificacoes";
			case "projetos", "projects" -> "projetos";
			case "sobre", "about" -> "sobre";
			case "habilidades", "competencias", "skills" -> "habilidades";
			case "idiomas", "languages" -> "idiomas";
			case "premios", "premios e honras", "honors & awards", "honors and awards", "premios e premiacoes" ->
				"premios";
			case "voluntariado", "volunteering" -> "voluntariado";
			case "cursos", "courses" -> "cursos";
			default -> null;
		};
	}

	private record EntradaDatas(String titulo, String org, String local, String descricao, String inicio,
			String fim, boolean atual) {
	}

	/**
	 * Entradas de uma seção cujo formato é "título, org, datas, descrição…" (experiência e
	 * formação; para projetos `org=false` — lá vai direto "título, datas, descrição"). A linha
	 * de datas é a âncora: o que vem 1–2 linhas antes é título/org, o que vem depois é o resto
	 * até o começo da próxima entrada.
	 */
	private List<EntradaDatas> entradasComDatas(List<Integer> indices, List<String> linhas, boolean comOrg) {
		List<EntradaDatas> entradas = new ArrayList<>();
		if (indices.isEmpty()) {
			return entradas;
		}
		// Âncoras: posição da linha de datas dentro da lista de ÍNDICES da seção.
		record Ancora(int pos, String inicio, String fim, boolean atual) {
		}
		List<Ancora> ancoras = new ArrayList<>();
		for (int p = 0; p < indices.size(); p++) {
			var faixa = faixa(linhas.get(indices.get(p)));
			if (faixa != null) {
				ancoras.add(new Ancora(p, faixa[0], faixa[1], Boolean.parseBoolean(faixa[2])));
			}
		}
		for (int a = 0; a < ancoras.size(); a++) {
			int p = ancoras.get(a).pos();
			// A entrada acaba no TÍTULO da próxima (não na linha de datas dela — senão as duas
			// linhas de título/org do próximo item entrariam como descrição deste).
			int fimProxima = a + 1 < ancoras.size()
				? indices.get(Math.max(0, ancoras.get(a + 1).pos() - (comOrg ? 2 : 1)))
				: Integer.MAX_VALUE;
			String titulo = null;
			String org = null;
			if (p >= 1 && (p >= 2 || !comOrg)) {
				// LinkedIn manda título e org nas linhas ANTES da data (2 para experiência e
				// formação; 1 para projetos). Se falta uma, o que sobrou é só o título.
				int idxTitulo = indices.get(p - (comOrg ? 2 : 1));
				if (p - (comOrg ? 2 : 1) >= 0) {
					titulo = linhaUtil(linhas.get(idxTitulo));
				}
				if (comOrg && p >= 1) {
					org = linhaUtil(linhas.get(indices.get(p - 1)));
				}
			} else if (p >= 1) {
				titulo = linhaUtil(linhas.get(indices.get(p - 1)));
			}
			if (!StringUtils.hasText(titulo)) {
				titulo = p >= 1 ? linhaUtil(linhas.get(indices.get(p - 1))) : null;
				org = null;
			}
			if (!StringUtils.hasText(titulo)) {
				continue; // sem título não há entrada — o texto solto fica de fora (nada é perdido: está no perfil colado)
			}
			String local = null;
			StringBuilder descricao = new StringBuilder();
			for (int i = p + 1; i < indices.size() && indices.get(i) < fimProxima; i++) {
				String linha = linhaUtil(linhas.get(indices.get(i)));
				if (linha == null) {
					continue;
				}
				if (local == null && pareceLocal(linha)) {
					local = linha;
					continue;
				}
				if (descricao.length() > 0) {
					descricao.append("\n");
				}
				descricao.append(linha);
				if (descricao.length() > 3000) {
					break;
				}
			}
			entradas.add(new EntradaDatas(titulo, org, local, StringUtils.hasText(descricao) ? descricao.toString() : null,
				ancoras.get(a).inicio(), ancoras.get(a).fim(), ancoras.get(a).atual()));
		}
		return entradas;
	}

	/** Reconhece "mar de 2021 - o momento · 4 anos", "Jan 2020 - Jun 2022" e "2015 - 2019". */
	private String[] faixa(String linha) {
		if (!StringUtils.hasText(linha)) {
			return null;
		}
		String[] faixa = faixaPeloPadrao(linha);
		if (faixa == null) {
			return null;
		}
		String inicio = parseDate(faixa[0]);
		if (inicio == null) {
			// Ano solto ("2015 - 2019", comum em formação): janeiro na entrada e dezembro na saída,
			// para a faixa não encolher — em ISO completo, que é o que a API do perfil aceita.
			inicio = faixa[0].matches("\\d{4}") ? faixa[0] + "-01-01" : null;
		}
		if (inicio == null) {
			return null;
		}
		// O fim vem antes do "· duração" ("mar de 2021 - o momento · 4 anos 2 meses").
		String ladoFim = faixa[1].split("·")[0].trim();
		boolean atual = ladoFim.matches("(?i)(o momento|presente|atualmente|present|now|current.*)");
		String fim = atual ? null : parseDate(ladoFim);
		if (!atual && fim == null && ladoFim.matches("\\d{4}")) {
			fim = ladoFim + "-12-01";
		}
		if (!atual && fim == null && ladoFim.matches("(?i)(o momento|presente|present)")) {
			atual = true;
		}
		return new String[] { inicio, fim, String.valueOf(atual) };
	}

	/**
	 * Os padrões do texto colado: sem quantidade aberta sobre a linha (o texto vem da pessoa) —
	 * ver o comentário das constantes.
	 */
	static String[] faixaPeloPadrao(String linha) {
		if (!StringUtils.hasText(linha)) {
			return null;
		}
		var m = FAIXA_MESES.matcher(linha);
		if (!m.matches() && !(m = FAIXA_ANOS.matcher(linha)).matches()) {
			return null;
		}
		return new String[] { m.group(1).trim(), m.group(2).trim() };
	}

	static boolean emitido(String linha) {
		return EMITIDO.matcher(linha).matches();
	}

	/** "Emitido em mar de 2022 · Sem validade": nome/emissor 1–2 linhas antes, link depois. */
	private List<LinkedinImportService.CertificationPreview> certificacoes(List<Integer> indices, List<String> linhas) {
		List<LinkedinImportService.CertificationPreview> certificados = new ArrayList<>();
		for (int p = 0; p < indices.size(); p++) {
			var m = EMITIDO.matcher(linhas.get(indices.get(p)));
			if (!m.matches()) {
				continue;
			}
			String quando = m.group(1).split("·")[0].trim();
			String nome = p >= 2 ? linhaUtil(linhas.get(indices.get(p - 2))) : null;
			String emissor = p >= 1 ? linhaUtil(linhas.get(indices.get(p - 1))) : null;
			if (!StringUtils.hasText(nome)) {
				nome = emissor;
				emissor = null;
			}
			if (!StringUtils.hasText(nome)) {
				continue;
			}
			String url = null;
			for (int q = p + 1; q < indices.size(); q++) {
				var link = java.util.regex.Pattern.compile("https?://\\S+")
					.matcher(linhas.get(indices.get(q)));
				if (link.find()) {
					url = link.group();
					break;
				}
				if (faixa(linhas.get(indices.get(q))) != null || emitido(linhas.get(indices.get(q)))) {
					break;
				}
			}
			certificados.add(new LinkedinImportService.CertificationPreview(nome, emissor, null, parseDate(quando),
				null, url));
		}
		return certificados;
	}

	private List<String> habilidades(List<Integer> indices, List<String> linhas) {
		List<String> skills = new ArrayList<>();
		for (int i : indices) {
			for (String pedaco : linhas.get(i).split("[,;·|]")) {
				String skill = pedaco.trim();
				if (skill.length() >= 2 && skill.length() <= 60 && !skills.contains(skill)) {
					skills.add(skill);
				}
				if (skills.size() >= 50) {
					return skills;
				}
			}
		}
		return skills;
	}

	private String textoSecao(List<Integer> indices, List<String> linhas) {
		StringBuilder texto = new StringBuilder();
		for (int i : indices) {
			String linha = linhaUtil(linhas.get(i));
			if (linha == null) {
				continue;
			}
			if (texto.length() > 0) {
				texto.append("\n");
			}
			texto.append(linha);
			if (texto.length() > 2000) {
				break;
			}
		}
		return texto.length() > 0 ? texto.toString() : null;
	}

	private void contarSecao(Map<String, Integer> alvo, String rotulo, List<Integer> indices, List<String> linhas) {
		int n = 0;
		for (int i : indices) {
			if (StringUtils.hasText(linhas.get(i))) {
				n++;
			}
		}
		if (n > 0) {
			alvo.put(rotulo, n);
		}
	}

	/** Descrições coladas terminam em "…ver mais"/"…more" e as linhas podem ser vazias. */
	private String linhaUtil(String linha) {
		if (!StringUtils.hasText(linha)) {
			return null;
		}
		String s = linha.trim();
		if (s.matches("(?i)(ver mais|ver menos|…more|…see more|see more|mostrar mais)")) {
			return null;
		}
		return s;
	}

	/** "São Paulo, Brasil" e afins: poucas palavras, sem dígitos, com vírgula — nunca descrição. */
	private boolean pareceLocal(String linha) {
		// Sem `matches` sobre o texto inteiro: a classe de caracteres com `{2,60}` sobre entrada
		// longa é o outro ponto que o CodeQL marca (polynomial-redos). Aqui a linha é CURTA por
		// construção e a checagem é por caracteres.
		return linha.length() >= 2 && linha.length() <= 60
			&& LINHA_DE_LOCAL.matcher(linha).matches()
			&& !linha.chars().anyMatch(Character::isDigit)
			&& linha.contains(", ");
	}
}