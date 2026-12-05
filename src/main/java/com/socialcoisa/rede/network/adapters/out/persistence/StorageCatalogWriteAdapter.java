package com.socialcoisa.rede.network.adapters.out.persistence;

import java.sql.Timestamp;
import java.time.Instant;

import org.springframework.jdbc.core.JdbcTemplate;

import com.socialcoisa.rede.network.domain.ObjectMetadata;
import com.socialcoisa.rede.network.domain.StorageBucketPolicy;
import com.socialcoisa.rede.network.domain.StorageObject;
import com.socialcoisa.rede.network.domain.StoragePlacement;
import com.socialcoisa.rede.network.domain.StorageRebalance;

/**
 * As escritas do catálogo do Storage: criar/versão, transições condicionais, lápide, política,
 * colocação e rebalanceamento.
 *
 * <p>É a metade de escrita de {@link StorageCatalogRepositoryAdapter}. Quando a operação termina
 * com "e devolve o que ficou gravado" (o insert-ou-ler de {@code createPending}, a política), a
 * leitura é feita pela metade de leitura — o mesmo {@link JdbcTemplate}, então dentro da mesma
 * transação. O {@code WHERE} condicional de cada transição continua em {@link StorageCatalogSql}.</p>
 */
final class StorageCatalogWriteAdapter {

	private final JdbcTemplate jdbc;
	private final StorageCatalogReadAdapter leitura;

	StorageCatalogWriteAdapter(JdbcTemplate jdbc, StorageCatalogReadAdapter leitura) {
		this.jdbc = jdbc;
		this.leitura = leitura;
	}

	StorageObject createPending(String id, String bucket, String key, String contentType, String createdBy,
			Instant now) {
		Timestamp stamp = Timestamp.from(now);
		jdbc.update(StorageCatalogSql.INSERT_PENDING, id, bucket, key, contentType, createdBy, stamp, stamp);
		// Ler depois do insert-ou-noop é o que garante a mesma resposta nos dois caminhos: o objeto
		// recém-criado e o que já existia.
		return leitura.find(bucket, key).orElseThrow(() -> new IllegalStateException(
			"objeto " + bucket + "/" + key + " invisivel logo apos o insert"));
	}

	StorageObject insertVersion(String id, String bucket, String key, String contentType, String createdBy,
			Instant now, long version) {
		Timestamp stamp = Timestamp.from(now);
		jdbc.update(StorageCatalogSql.INSERT_VERSION, id, bucket, key, contentType, createdBy, stamp, stamp, version);
		return leitura.findById(id).orElseThrow(
			() -> new IllegalStateException("versao " + bucket + "/" + key + "#" + version + " invisivel apos inserir"));
	}

	void setClientHeaders(String id, ObjectMetadata metadata, String cacheControl, String contentDisposition) {
		// Nulo é "não declarou" e a leitura cai na política do tipo; o metadado vazio é gravado como
		// JSON vazio para o reenvio limpar o da gravação anterior em vez de deixá-lo para trás.
		jdbc.update(StorageCatalogSql.SET_CLIENT_HEADERS, metadata.toJson(), cacheControl, contentDisposition, id);
	}

	boolean markSuperseded(String bucket, String key, String supersededBy, Instant now) {
		return jdbc.update(StorageCatalogSql.MARK_SUPERSEDED, supersededBy, Timestamp.from(now), bucket, key) == 1;
	}

	void setExpiresAt(String id, Instant expiresAt) {
		jdbc.update(StorageCatalogSql.SET_EXPIRES, expiresAt == null ? null : Timestamp.from(expiresAt), id);
	}

	StorageBucketPolicy saveBucketPolicy(StorageBucketPolicy policy) {
		Timestamp stamp = Timestamp.from(policy.updatedAt());
		jdbc.update(StorageCatalogSql.UPSERT_BUCKET_POLICY, policy.bucket(), policy.versioning(),
			policy.retainSupersededDays(), policy.expireAfterDays(), policy.updatedBy(), stamp,
			policy.ownerUserId());
		return leitura.bucketPolicy(policy.bucket()).orElseThrow(() -> new IllegalStateException(
			"politica do bucket " + policy.bucket() + " invisivel apos gravar"));
	}

	void saveRebalance(StorageRebalance rebalance) {
		jdbc.update(StorageCatalogSql.INSERT_REBALANCE, rebalance.id(), rebalance.objectId(),
			rebalance.fromReplica(), rebalance.fromNodeId(), rebalance.toReplica(), rebalance.toNodeId(),
			rebalance.state().name(), rebalance.bytes(), rebalance.bandwidthLimitMbps(), rebalance.requestedBy(),
			Timestamp.from(rebalance.createdAt()));
	}

	boolean transitionRebalance(String id, StorageRebalance.State from, StorageRebalance.State to,
			String failureReason, Instant now) {
		return jdbc.update(StorageCatalogSql.TRANSITION_REBALANCE, to.name(), failureReason, Timestamp.from(now), id,
			from.name()) == 1;
	}

	boolean markStored(String id, long bytes, String sha256, Instant now) {
		return jdbc.update(StorageCatalogSql.MARK_STORED, bytes, sha256, Timestamp.from(now), id) == 1;
	}

	boolean markDeleted(String id, Instant now) {
		Timestamp stamp = Timestamp.from(now);
		return jdbc.update(StorageCatalogSql.MARK_DELETED, stamp, stamp, id) == 1;
	}

	boolean discardPending(String id) {
		// Apaga a LINHA, inclusive a já STORED: a gravação que a criou acabou de ser recusada por donagem
		// (o bucket é de outra conta), e a linha do invasor não pode ficar — ela é justamente o que daria
		// o bucket a ele. O que não se apaga é o objeto do DONO: quem chama só passa o id de um objeto que
		// não existia antes do {@code PUT} recusado ({@code desfazer} em S3ObjectController), nunca o de
		// uma chave que ele reescreveu — esse caminho é o {@code restorePending}.
		jdbc.update("delete from network_storage_placements where object_id = ?", id);
		return jdbc.update("delete from network_storage_objects where id = ?", id) == 1;
	}

	boolean restorePending(String id, String contentType, Long bytes, String sha256, ObjectMetadata metadata,
			String cacheControl, String contentDisposition, Instant expiresAt) {
		// O retrato lido ANTES da gravação volta inteiro, e o estado também: a linha, depois do
		// `finishUpload`, tem o conteúdo e o metadado que a gravação recusada deixou, mas o que ela era
		// antes é o que a recusa devolve. Voltar a `STORED` com o conteúdo de antes é o que a deixa
		// servível de novo; `PENDING` a tirava da listagem e do GET (e o HEAD da donagem a apagava).
		return jdbc.update("""
			update network_storage_objects
			set state = case when ? is null then 'PENDING' else 'STORED' end,
			  content_type = ?, bytes = ?, sha256 = ?, metadata_json = ?, cache_control = ?,
			  content_disposition = ?, expires_at = ?, updated_at = ?
			where id = ? and state = 'STORED'
			""", sha256, contentType, bytes, sha256, metadata.toJson(), cacheControl, contentDisposition,
			expiresAt == null ? null : Timestamp.from(expiresAt), Timestamp.from(Instant.now()), id) == 1;
	}

	void savePlacement(StoragePlacement placement) {
		jdbc.update(StorageCatalogSql.UPSERT_PLACEMENT, placement.objectId(), placement.replica(), placement.nodeId(),
			placement.bytes(), placement.sha256(), placement.state().name(), Timestamp.from(placement.verifiedAt()));
	}
}