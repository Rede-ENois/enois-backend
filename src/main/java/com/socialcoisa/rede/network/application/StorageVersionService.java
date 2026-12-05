package com.socialcoisa.rede.network.application;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.network.application.port.out.StorageCatalogRepository;
import com.socialcoisa.rede.network.application.port.out.StorageCatalogRepository.PaginaDeVersoes;
import com.socialcoisa.rede.network.domain.StorageBucketPolicy;
import com.socialcoisa.rede.network.domain.StorageObject;
import com.socialcoisa.rede.shared.audit.AuditTrail;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * A <b>política do bucket</b> e o <b>histórico de versões</b> do Énóis Storage (brief §14, V352).
 *
 * <p>São as duas leituras que respondem pelo mesmo registro: quem pergunta o versionamento lê a
 * linha que a listagem de versões filtra, e quem grava a política decide se a próxima gravação de
 * uma chave vira versão nova. Ficam juntas — e fora do {@link StorageCatalogService}, que trata do
 * objeto e do corpo — porque nenhuma das duas toca em byte: são catálogo, relógio e auditoria.</p>
 *
 * <p><b>A restauração não mora aqui.</b> {@link StorageCatalogService#restore} é uma gravação: ela
 * copia o corpo da versão antiga pelo caminho do upload ({@code doFinishUpload} e
 * {@code openReplicaZeroBody}), esquecendo a conta de cota do participante no caminho. Mantê-la no
 * serviço do catálogo evita expor os internos do upload a um segundo colaborador só para uma
 * operação.</p>
 */
@Service
public class StorageVersionService {

	private final StorageCatalogRepository catalog;
	private final AuditTrail audit;
	private final Clock clock;

	StorageVersionService(StorageCatalogRepository catalog, AuditTrail audit, Clock clock) {
		this.catalog = catalog;
		this.audit = audit;
		this.clock = clock;
	}

	/** A política do bucket, ou os padrões quando ninguém configurou. */
	public StorageBucketPolicy bucketPolicy(String bucket) {
		StorageNames.validateBucket(bucket);
		return catalog.bucketPolicy(bucket).orElseGet(() -> StorageBucketPolicy.padrao(bucket));
	}

	/**
	 * Configura o ciclo de vida do bucket (brief §14). Retenção e expiração são validadas aqui, não
	 * só no banco: a <code>check</code> do banco devolve erro de SQL, e o cliente precisa de um 400
	 * com o campo errado.
	 */
	@Transactional
	public StorageBucketPolicy putBucketPolicy(String actorId, String bucket, boolean versioning,
			Integer retainSupersededDays, Integer expireAfterDays) {
		StorageNames.validateBucket(bucket);
		if (retainSupersededDays != null && retainSupersededDays < 0) {
			throw new ApiException(400, "STORAGE_POLICY_INVALID", "A retencao nao pode ser negativa.");
		}
		if (expireAfterDays != null && expireAfterDays <= 0) {
			throw new ApiException(400, "STORAGE_POLICY_INVALID", "A expiracao precisa ser de ao menos um dia.");
		}
		if (!versioning && retainSupersededDays != null) {
			// Retenção existe para versão substituída. Guardar o número num bucket sem versionamento
			// seria configurar algo que nunca vai agir — aceitar calado é o pior dos dois mundos.
			throw new ApiException(400, "STORAGE_POLICY_INVALID",
				"Retencao so faz sentido em bucket com versionamento.");
		}
		Instant now = clock.instant();
		// `ownerUserId` só é gravado se a coluna ainda estiver vazia (o `coalesce` do UPSERT): o
		// primeiro a tocar na linha é o criador do bucket, e as políticas seguintes não o trocam.
		StorageBucketPolicy saved = catalog.saveBucketPolicy(new StorageBucketPolicy(bucket, versioning,
			retainSupersededDays, expireAfterDays, actorId, now, actorId));
		audit.record(actorId, "STORAGE_BUCKET_POLICY", bucket,
			"{\"versioning\":" + versioning + ",\"retainSupersededDays\":" + json(retainSupersededDays)
				+ ",\"expireAfterDays\":" + json(expireAfterDays) + "}");
		return saved;
	}

	/**
	 * O histórico de <b>todas</b> as chaves do bucket — o {@code ListObjectVersions} do gateway S3.
	 *
	 * <p><b>Antes:</b> só existia o histórico de uma chave. O {@code GET /{bucket}?versions} caía no
	 * {@code ListObjects}, que ignora o subrecurso, e o cliente recebia os objetos correntes com
	 * {@code 200} — nem erro, nem versão.</p>
	 */
	public PaginaDeVersoes versionsNoBucket(String bucket, String prefix, String keyMarker, Long versionMarker,
			int maxKeys) {
		StorageNames.validateBucket(bucket);
		return catalog.paginaDeVersoes(bucket, prefix, keyMarker, versionMarker, maxKeys);
	}

	/** O histórico da chave, da versão mais antiga para a mais nova. */
	public List<StorageObject> versions(String bucket, String key) {
		StorageNames.validateBucket(bucket);
		StorageNames.validateKey(key);
		return catalog.versions(bucket, key);
	}

	private static String json(Integer value) {
		return value == null ? "null" : value.toString();
	}
}