package com.socialcoisa.rede.network.application;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.socialcoisa.rede.shared.web.ApiException;

/**
 * O corpo de um objeto: o temporário em que ele é medido enquanto chega e o backup do corpo que uma
 * gravação substituiu.
 *
 * <p><b>O que este serviço não decide.</b> Ele não sabe de cota, de colocação nem de estado do
 * catálogo — só de bytes: onde ficam, quanto ocupam, qual é o SHA-256 do que foi escrito, e como
 * devolver o corpo de antes quando a gravação é recusada. As decisões ficam no
 * {@link StorageCatalogService}, que usa este serviço como quem usa o disco.</p>
 *
 * <p><b>O digest é do texto claro.</b> O catálogo promete o SHA-256 do que o cliente mandou, não do
 * que está no disco. O corpo pode ser gravado cifrado pelo envelope ({@link EnvelopeBodyCrypto}): o
 * temporário medido sai em claro e o arquivo destino recebe a versão cifrada.</p>
 */
final class StorageBodyFiles {

	private static final Logger LOG = LoggerFactory.getLogger(StorageBodyFiles.class);

	/** Teto do corpo de um objeto, em bytes ({@code rede.storage.max-object-bytes}). */
	private final long maxObjectBytes;

	/**
	 * Envelope do corpo (brief §10): chave de dados por objeto, embrulhada pela chave mestra.
	 * Nulo = instalação sem chave; nesse caso o corpo é guardado em claro, e o doc 19 declara.
	 */
	private final EnvelopeBodyCrypto envelope;

	/**
	 * O corpo que cada gravação em curso substituiu, por id de objeto. Existe só durante o
	 * {@code finishUpload}, até a gravação ser confirmada ou recusada: a recusa precisa dos bytes de
	 * antes, não só dos metadados. A chave é o id do objeto, porque quem responde {@code 200} e quem
	 * recusa falam com o mesmo id.
	 */
	private final java.util.Map<String, Path> backups = new java.util.concurrent.ConcurrentHashMap<>();

	private final StorageBodyStore bodies;

	StorageBodyFiles(long maxObjectBytes, EnvelopeBodyCrypto envelope, StorageBodyStore bodies) {
		this.maxObjectBytes = maxObjectBytes;
		this.envelope = envelope;
		this.bodies = bodies;
	}

	/** Lê o corpo para um temporário, medindo o digest e o tamanho — <b>parando no teto</b>. */
	Spooled measure(InputStream body) {
		MessageDigest digest = sha256();
		long total = 0;
		Path temp;
		try {
			temp = Files.createTempFile(bodies.root(), ".upload-", ".part");
		}
		catch (IOException unusable) {
			throw new ApiException(500, "STORAGE_ROOT_UNAVAILABLE", "Diretorio de armazenamento indisponivel.");
		}
		byte[] buffer = new byte[64 * 1024];
		try (InputStream input = body; OutputStream sink = Files.newOutputStream(temp)) {
			int read;
			while ((read = lerNoMaximo(input, buffer, maxObjectBytes - total + 1)) != -1) {
				total += read;
				if (total > maxObjectBytes) {
					// O corpo passou do teto: nada dele será guardado, e continuar lendo só gastaria
					// disco para a mesma recusa.
					deleteQuietly(temp);
					throw new ApiException(413, "STORAGE_OBJECT_TOO_LARGE",
						"O objeto excede o teto desta instalacao (" + maxObjectBytes + " bytes).");
				}
				digest.update(buffer, 0, read);
				sink.write(buffer, 0, read);
			}
		}
		catch (IOException unreadable) {
			deleteQuietly(temp);
			throw new ApiException(400, "STORAGE_UPLOAD_FAILED", "Nao foi possivel ler o corpo enviado.");
		}
		return new Spooled(temp, total, HexFormat.of().formatHex(digest.digest()));
	}

	/**
	 * Põe o corpo medido no arquivo do objeto e guarda o corpo que havia antes como backup.
	 *
	 * <p>O arquivo vai para o destino <b>antes</b> de o catálogo registrar "tem cópia": apontar para
	 * um arquivo que ainda não existe daria um objeto servível sem bytes. A cifra é por objeto, e o
	 * digest que fica no catálogo continua sendo o do texto claro, medido no temporário.</p>
	 */
	void gravarCorpo(String objectId, Spooled measured) {
		Path destination = bodies.bodyPath(objectId);
		Path backup = guardarCorpoAnterior(destination);
		try {
			if (envelope == null) {
				Files.move(measured.temp(), destination, StandardCopyOption.REPLACE_EXISTING);
			}
			else {
				envelope.encryptTo(measured.temp(), destination, bodies.root());
				deleteQuietly(measured.temp());
			}
		}
		catch (IOException unwritable) {
			deleteQuietly(measured.temp());
			restaurarBackup(objectId, backup, destination);
			throw new ApiException(500, "STORAGE_ROOT_UNAVAILABLE", "Nao foi possivel gravar o objeto.");
		}
		if (backup != null) {
			backups.put(objectId, backup);
		}
	}

	private Path guardarCorpoAnterior(Path destination) {
		if (!Files.exists(destination)) {
			return null;
		}
		Path backup = Path.of(destination + ".antes-" + java.util.UUID.randomUUID().toString().replace("-", ""));
		try {
			Files.move(destination, backup, StandardCopyOption.ATOMIC_MOVE);
			return backup;
		}
		catch (IOException semBackup) {
			return null;
		}
	}

	/** Devolve o backup à chave, se a gravação guardou um; idempotente. */
	void restaurarBackup(String objectId) {
		Path backup = backups.remove(objectId);
		restaurarBackup(objectId, backup, bodies.bodyPath(objectId));
	}

	/** Descarta o backup guardado pela gravação confirmada (a resposta `200`). */
	void soltarBackup(String objectId) {
		Path backup = backups.remove(objectId);
		if (backup != null) {
			deleteQuietly(backup);
		}
	}

	private void restaurarBackup(String objectId, Path backup, Path destination) {
		if (backup == null) {
			return;
		}
		try {
			Files.move(backup, destination, StandardCopyOption.REPLACE_EXISTING);
		}
		catch (IOException naoRestaurou) {
			// O backup fica no disco, com nome próprio: apagá-lo perderia o único corpo de antes. O
			// caminho fica no log para quem for recuperar à mão.
			LOG.warn("Corpo de antes nao voltou para `{}`; o backup esta em `{}`.", objectId, backup);
		}
	}

	/** Apaga sem transformar erro de limpeza em erro da requisição: o lixo é recuperável, o upload não. */
	static void deleteQuietly(Path path) {
		try {
			Files.deleteIfExists(path);
		}
		catch (IOException ignored) {
			// O temporário fica para a coleta do diretório; falhar aqui mudaria o erro que o cliente vê.
		}
	}

	static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		}
		catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException("SHA-256 ausente na JVM");
		}
	}

	/**
	 * Lê no máximo {@code limite} bytes — um byte além do teto basta para saber que ele passou.
	 *
	 * <p>Sem isto, um bloco de 64 KiB inteiro era lido (e descartado) mesmo quando só faltavam dois
	 * bytes para o teto. Não é o custo do disco — nada dele era escrito —, é o do corpo: o servidor
	 * pede 64 KiB a mais ao cliente para recusar.</p>
	 */
	static int lerNoMaximo(InputStream input, byte[] buffer, long limite) throws IOException {
		int pedido = (int) Math.min(buffer.length, Math.max(1, limite));
		return input.read(buffer, 0, pedido);
	}

	/** O temporário recém-gravado e o que foi medido nele. O declarado não é lido. */
	record Spooled(Path temp, long bytes, String sha256) {
	}
}