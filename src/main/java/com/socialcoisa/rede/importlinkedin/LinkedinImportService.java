package com.socialcoisa.rede.importlinkedin;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Importador do ARQUIVO DE DADOS do LinkedIn (Configurações → "Obter uma cópia dos seus
 * dados" → ZIP). O LinkedIn exige aprovação de parceiro para entregar histórico via API,
 * mas a exportação por arquivo é um direito do próprio membro — então o usuário sobe o ZIP,
 * o énois parseia e DEVOLVE o retrato para revisão; nada é salvo automaticamente.
 *
 * Formatos encontrados no arquivo: CSVs com BOM, colunas em inglês (Profile.csv,
 * Positions.csv, Education.csv, Certifications.csv, Projects.csv) e datas em "YYYY-MM"
 * ou "MMM YYYY" (pt/en) — o parser aceita as duas.
 *
 * <p><b>O que fica aqui:</b> a porta pública (os records do retrato, o teto do upload e a ordem
 * dos erros de entrada). Quem abre o ZIP e aplica os limites de descompressão é o
 * {@link LinkedinArchiveReader}; quem monta o retrato a partir dos CSVs (ou do texto colado) é o
 * {@link LinkedinProfileBuilder}. Nada é persistido por nenhum dos três — a revisão e o save são
 * do front e do perfil.</p>
 */
@Service
public class LinkedinImportService {

	private final LinkedinArchiveReader archive;
	private final LinkedinProfileBuilder builder = new LinkedinProfileBuilder();

	public LinkedinImportService() {
		this(LinkedinArchiveReader.DEFAULT_MAX_TOTAL_BYTES);
	}

	@Autowired
	public LinkedinImportService(
			@Value("${rede.import.linkedin.max-uncompressed-bytes:8388608}") long maxTotalBytes) {
		this.archive = new LinkedinArchiveReader(maxTotalBytes);
	}

	// ===== contatos (Connections.csv) =====

	/**
	 * Lê os contatos do arquivo de dados (Connections.csv dentro do ZIP) ou de um CSV avulso.
	 * A API de conexões do LinkedIn exige o escopo r_1st_connections, restrito a apps aprovados;
	 * o arquivo exportado é o caminho sancionado e o membro é dono dos próprios dados.
	 */
	public List<ParsedContact> parseContacts(MultipartFile file) {
		if (file == null || file.isEmpty()) {
			throw new ApiException(400, "FILE_REQUIRED", "Envie o arquivo .zip ou .csv do LinkedIn.");
		}
		try {
			// O multipart aceita centenas de MB; materializar em heap antes de conferir o limite
			// transformava alguns POSTs em esgotamento de memoria. O tamanho vem do multipart.
			if (file.getSize() > LinkedinArchiveReader.MAX_ZIP_BYTES) {
				throw new ApiException(400, "FILE_TOO_LARGE",
					"O arquivo passa do limite de " + (LinkedinArchiveReader.MAX_ZIP_BYTES / 1024 / 1024) + " MB.");
			}
			byte[] bytes = file.getBytes();
			if (bytes.length > LinkedinArchiveReader.MAX_ZIP_BYTES) {
				throw new ApiException(400, "FILE_TOO_LARGE",
					"O arquivo passa do limite de " + (LinkedinArchiveReader.MAX_ZIP_BYTES / 1024 / 1024) + " MB.");
			}
			String csv;
			if (bytes.length >= 2 && bytes[0] == 'P' && bytes[1] == 'K') {
				csv = archive.readUsedCsvs(file).get("Connections.csv");
			}
			else {
				csv = new String(bytes, StandardCharsets.UTF_8);
			}
			return builder.contactsFromCsv(csv);
		}
		catch (ApiException failure) {
			throw failure;
		}
		catch (Exception failure) {
			throw new ApiException(400, "INVALID_LINKEDIN_FILE",
				"Não foi possível ler o arquivo do LinkedIn. Use o ZIP de \"Obter uma cópia dos seus dados\".");
		}
	}

	public record ParsedContact(String name, String email) {
	}

	// ===== retrato devolvido para revisão no front =====

	public record ExperiencePreview(String title, String company, String location, String description,
			String startDate, String endDate, boolean currentlyHere) {
	}

	public record EducationPreview(String school, String degree, String field, String description,
			String startDate, String endDate, boolean currentlyHere) {
	}

	public record CertificationPreview(String name, String issuer, String description, String issueDate,
			String expirationDate, String credentialUrl) {
	}

	public record ProjectPreview(String title, String description, String url, String startDate,
			String endDate) {
	}

	/** Campos do Profile.csv que o perfil do Énóis tem onde guardar. */
	public record ProfilePreview(String name, String headline, String summary, String location, String industry) {
	}

	public record LinkedinImportPreview(List<ExperiencePreview> experiences,
			List<EducationPreview> education, List<CertificationPreview> certifications,
			List<ProjectPreview> projects,
			/** Headline/sobre/localização/indústria do Profile.csv (aplicados no perfil). */
			ProfilePreview profile,
			/** Skills.csv — entram na lista de habilidades do perfil. */
			List<String> skills,
			/** O que veio no arquivo mas NÃO tem estrutura no Énóis (idiomas, prêmios, cursos…). */
			Map<String, Integer> semEstrutura,
			int found) {
	}

	public LinkedinImportPreview parse(MultipartFile file) {
		if (file == null || file.isEmpty()) {
			throw new ApiException(400, "FILE_REQUIRED", "Envie o arquivo .zip exportado do LinkedIn.");
		}
		if (file.getSize() > LinkedinArchiveReader.MAX_ZIP_BYTES) {
			throw new ApiException(400, "FILE_TOO_LARGE", "O arquivo do LinkedIn deve ter no maximo 5 MB.");
		}
		return builder.preview(archive.readUsedCsvs(file));
	}

	/**
	 * O perfil copiado do LinkedIn, sem arquivo: o texto é dividido em seções e extraído pelo MESMO
	 * retrato da importação por ZIP (ver {@link LinkedinProfileBuilder}).
	 */
	public LinkedinImportPreview parseTexto(String texto) {
		return builder.texto(texto);
	}
}