package com.socialcoisa.rede.importlinkedin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.springframework.web.multipart.MultipartFile;

import com.socialcoisa.rede.shared.web.ApiException;

/**
 * A entrada do arquivo de dados do LinkedIn: o teto do upload, o limite de descompressão e o
 * encoding dos CSVs.
 *
 * <p>Fica fora do {@link LinkedinImportService} porque o parser não deveria saber de ZIP: ele
 * recebe {@code Map<String, String>} (nome do CSV → conteúdo) e decide o retrato. Esta classe é
 * quem abre o arquivo — pelo diretório central, para os milhares de entradas que o importador não
 * usa (fotos, mensagens) nunca serem descomprimidas — e devolve só os CSVs da lista.</p>
 */
public class LinkedinArchiveReader {

	/** O teto do arquivo (o multipart aceita mais; este é o limite do import). */
	static final int MAX_ZIP_BYTES = 5 * 1024 * 1024;
	/**
	 * Decompression budget: a small ZIP can expand to hundreds of MB. Only the CSVs the importer
	 * uses are ever inflated; each is streamed against these caps (bytes actually read, never the
	 * sizes the archive declares) and the read stops as soon as one is crossed.
	 */
	private static final int MAX_ENTRIES = 50;
	private static final long MAX_ENTRY_BYTES = 2L * 1024 * 1024;
	/** Expansion ratio cap, only checked past {@link #RATIO_FLOOR_BYTES} so tiny exports never trip it. */
	private static final long MAX_EXPANSION_RATIO = 100;
	private static final long RATIO_FLOOR_BYTES = 1024L * 1024;
	/** The CSVs read below; every other entry (photos, messages, other data) is never inflated. */
	private static final Set<String> USED_CSVS = Set.of("Positions.csv", "Profile.csv", "Education.csv",
		"Skills.csv", "Certifications.csv", "Courses.csv", "Languages.csv", "Projects.csv", "Publications.csv",
		"Volunteering.csv", "Honors & Awards.csv", "Connections.csv");

	static final long DEFAULT_MAX_TOTAL_BYTES = 8L * 1024 * 1024;

	private final long maxTotalBytes;

	/**
	 * O teto de descompressão vem do serviço (a propriedade {@code
	 * rede.import.linkedin.max-uncompressed-bytes}); o valor default é o mesmo de antes.
	 */
	LinkedinArchiveReader(long maxTotalBytes) {
		this.maxTotalBytes = maxTotalBytes;
	}

	/**
	 * Spools the upload (already capped at {@link #MAX_ZIP_BYTES}) to a temp file and opens it by its
	 * central directory, so entries the importer does not use are skipped without being inflated.
	 */
	Map<String, String> readUsedCsvs(MultipartFile file) {
		Map<String, String> csvs = new LinkedHashMap<>();
		Path spooled = null;
		try {
			spooled = Files.createTempFile("linkedin-import-", ".zip");
			file.transferTo(spooled);
			try (ZipFile zip = new ZipFile(spooled.toFile())) {
				long totalCap = Math.min(maxTotalBytes, Math.max(RATIO_FLOOR_BYTES, file.getSize() * MAX_EXPANSION_RATIO));
				long totalRead = 0;
				int usedEntries = 0;
				for (ZipEntry entry : java.util.Collections.list(zip.entries())) {
					String name = entry.getName();
					// O ZIP do LinkedIn guarda os CSVs numa pasta (".../Positions.csv") — casa pelo nome.
					String simple = name.substring(name.lastIndexOf('/') + 1);
					if (entry.isDirectory() || !USED_CSVS.contains(simple)) {
						continue;
					}
					// Each copy is inflated and skipped, so it must count before the dedupe. The test
					// that pins MAX_ENTRIES (LinkedinImportServiceTests) relies on this order: moving
					// the counter after the dedupe would stop repeated copies from being counted.
					if (++usedEntries > MAX_ENTRIES) {
						throw tooLarge();
					}
					if (csvs.containsKey(simple)) {
						continue;
					}
					ByteArrayOutputStream out = new ByteArrayOutputStream();
					try (InputStream in = zip.getInputStream(entry)) {
						totalRead = readBounded(in, out, totalRead, totalCap);
					}
					csvs.put(simple, stripBom(out.toString(StandardCharsets.UTF_8)));
				}
			}
		} catch (IOException | IllegalArgumentException error) {
			// A central directory is read up front: a ZipException is a truncated/non-ZIP upload, never a cap.
			throw new ApiException(400, "INVALID_FILE", "Não foi possível ler o arquivo. É um .zip do LinkedIn?");
		} finally {
			if (spooled != null) {
				try {
					Files.deleteIfExists(spooled);
				} catch (IOException ignored) {
					// The OS temp cleaner removes it; the content is the user's own export.
				}
			}
		}
		return csvs;
	}

	/**
	 * Streams one entry into {@code out}, counting the bytes actually inflated, and aborts as soon
	 * as the entry or the running total crosses its cap. Returns the new running total.
	 */
	private static long readBounded(InputStream in, ByteArrayOutputStream out, long totalSoFar, long totalCap)
			throws IOException {
		byte[] buffer = new byte[8192];
		long entryBytes = 0;
		long total = totalSoFar;
		int read;
		while ((read = in.read(buffer)) != -1) {
			entryBytes += read;
			total += read;
			if (entryBytes > MAX_ENTRY_BYTES || total > totalCap) {
				throw tooLarge();
			}
			out.write(buffer, 0, read);
		}
		return total;
	}

	private static String stripBom(String content) {
		return content.startsWith("﻿") ? content.substring(1) : content;
	}

	private static ApiException tooLarge() {
		return new ApiException(413, "IMPORT_TOO_LARGE",
			"O conteudo descompactado do ZIP e grande demais para um export do LinkedIn.");
	}
}