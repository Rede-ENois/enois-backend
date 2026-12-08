package com.socialcoisa.rede.network.adapters.out.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.socialcoisa.rede.network.application.port.out.StorageCatalogRepository;
import com.socialcoisa.rede.network.domain.ObjectMetadata;
import com.socialcoisa.rede.network.domain.StorageBucketPolicy;
import com.socialcoisa.rede.network.domain.StorageObject;
import com.socialcoisa.rede.network.domain.StoragePlacement;
import com.socialcoisa.rede.network.domain.StorageRebalance;

/**
 * O catálogo do Storage em JDBC direto.
 *
 * <p>JDBC e não JPA pelo mesmo motivo das demais persistências do módulo: as operações têm
 * semântica própria que um {@code save()} esconderia. As duas que importam:</p>
 *
 * <ul>
 * <li>{@code createPending} é <b>inserir-ou-ler</b>, não inserir: o mesmo cliente repetindo o
 * upload (retry de rede, multipart retomado) dobra a chave única e a resposta tem de ser o objeto
 * que já existe, não um 500. O {@code on duplicate key update id = id} é o no-op explícito — não
 * atualiza {@code updated_at}, senão um retry pareceria modificação do objeto.</li>
 * <li>{@code markStored} e {@code markDeleted} são transições condicionais no {@code where}: só
 * saem do estado em que a transição faz sentido. Um upload que termina depois de o objeto ter
 * sido lapidado não pode ressuscitá-lo ({@code where state = 'PENDING'}).</li>
 * </ul>
 *
 * <p><b>Uma porta, um bean, duas metades.</b> A porta {@link StorageCatalogRepository} não muda:
 * continua sendo <b>este</b> bean, injetado onde sempre foi. Dentro dele o código está dividido
 * em {@link StorageCatalogReadAdapter} (os {@code find.*}, as listagens, as versões, os resumos) e
 * {@link StorageCatalogWriteAdapter} (os comandos: insert/update/delete, versões, política,
 * colocação). Não são dois beans que implementam a porta — um adapter de escrita que também
 * lesse seria uma terceira cópia da leitura; aqui a escrita chama a leitura que já existe, no
 * mesmo {@link JdbcTemplate} e na mesma transação.</p>
 */
@Repository
class StorageCatalogPersistenceAdapter implements StorageCatalogRepository {

	private final JdbcTemplate jdbc;
	private final StorageCatalogReadAdapter leitura;
	private final StorageCatalogWriteAdapter escrita;

	StorageCatalogPersistenceAdapter(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
		this.leitura = new StorageCatalogReadAdapter(jdbc);
		this.escrita = new StorageCatalogWriteAdapter(jdbc, leitura);
	}

	@Override
	public boolean storageNodeExists(String nodeId) {
		Integer existentes = jdbc.queryForObject(StorageCatalogSql.STORAGE_NODE_EXISTS, Integer.class, nodeId,
			"%NODE_STORAGE%");
		return existentes != null && existentes > 0;
	}

	@Override
	public Optional<StorageObject> find(String bucket, String key) {
		return leitura.find(bucket, key);
	}

	@Override
	public Optional<StorageObject> findById(String id) {
		return leitura.findById(id);
	}

	@Override
	public Optional<StorageObject> findByDigest(String sha256) {
		return leitura.findByDigest(sha256);
	}

	@Override
	public StorageObject createPending(String id, String bucket, String key, String contentType, String createdBy,
			Instant now) {
		return escrita.createPending(id, bucket, key, contentType, createdBy, now);
	}

	@Override
	public StorageObject insertVersion(String id, String bucket, String key, String contentType, String createdBy,
			Instant now, long version) {
		return escrita.insertVersion(id, bucket, key, contentType, createdBy, now, version);
	}

	@Override
	public void setClientHeaders(String id, ObjectMetadata metadata, String cacheControl, String contentDisposition) {
		escrita.setClientHeaders(id, metadata, cacheControl, contentDisposition);
	}

	@Override
	public boolean markSuperseded(String bucket, String key, String supersededBy, Instant now) {
		return escrita.markSuperseded(bucket, key, supersededBy, now);
	}

	@Override
	public void setExpiresAt(String id, Instant expiresAt) {
		escrita.setExpiresAt(id, expiresAt);
	}

	@Override
	public List<StorageObject> versions(String bucket, String key) {
		return leitura.versions(bucket, key);
	}

	@Override
	public PaginaDeVersoes paginaDeVersoes(String bucket, String prefix, String keyMarker, Long versionMarker,
			int maxKeys) {
		return leitura.paginaDeVersoes(bucket, prefix, keyMarker, versionMarker, maxKeys);
	}

	@Override
	public List<StorageObject> expired(Instant now, int limit) {
		return leitura.expired(now, limit);
	}

	@Override
	public List<StorageObject> supersededBefore(Instant cutoff, int limit) {
		return leitura.supersededBefore(cutoff, limit);
	}

	@Override
	public Optional<StorageBucketPolicy> bucketPolicy(String bucket) {
		return leitura.bucketPolicy(bucket);
	}

	@Override
	public StorageBucketPolicy saveBucketPolicy(StorageBucketPolicy policy) {
		return escrita.saveBucketPolicy(policy);
	}

	@Override
	public void saveRebalance(StorageRebalance rebalance) {
		escrita.saveRebalance(rebalance);
	}

	@Override
	public Optional<StorageRebalance> activeRebalance(String objectId, int fromReplica) {
		return leitura.activeRebalance(objectId, fromReplica);
	}

	@Override
	public Optional<StorageRebalance> findRebalance(String id) {
		return leitura.findRebalance(id);
	}

	@Override
	public List<StorageRebalance> activeRebalances(int limit) {
		return leitura.activeRebalances(limit);
	}

	@Override
	public boolean transitionRebalance(String id, StorageRebalance.State from, StorageRebalance.State to,
			String failureReason, Instant now) {
		return escrita.transitionRebalance(id, from, to, failureReason, now);
	}

	@Override
	public boolean markStored(String id, long bytes, String sha256, Instant now) {
		return escrita.markStored(id, bytes, sha256, now);
	}

	@Override
	public boolean markDeleted(String id, Instant now) {
		return escrita.markDeleted(id, now);
	}

	@Override
	public boolean discardPending(String id) {
		return escrita.discardPending(id);
	}

	@Override
	public boolean restorePending(String id, String contentType, Long bytes, String sha256, ObjectMetadata metadata,
			String cacheControl, String contentDisposition, Instant expiresAt) {
		return escrita.restorePending(id, contentType, bytes, sha256, metadata, cacheControl, contentDisposition,
			expiresAt);
	}

	@Override
	public List<StorageObject> list(String bucket, String prefix, String afterKey, int limit) {
		return leitura.list(bucket, prefix, afterKey, limit);
	}

	@Override
	public List<String> bucketsOf(String ownerUserId) {
		return leitura.bucketsOf(ownerUserId);
	}

	@Override
	public boolean bucketHasObjectsOf(String bucket, String ownerUserId) {
		return leitura.bucketHasObjectsOf(bucket, ownerUserId);
	}

	@Override
	public List<StorageObject> listAll(String afterBucket, String afterKey, int limit) {
		return leitura.listAll(afterBucket, afterKey, limit);
	}

	@Override
	public void savePlacement(StoragePlacement placement) {
		escrita.savePlacement(placement);
	}

	@Override
	public List<StoragePlacement> copies(String objectId) {
		return leitura.copies(objectId);
	}

	@Override
	public List<StoragePlacement> placements(String objectId) {
		return leitura.placements(objectId);
	}

	@Override
	public List<StorageObject> withOnlyReplicaZero(int limit) {
		return leitura.withOnlyReplicaZero(limit);
	}

	@Override
	public List<StoragePlacement> placementsInState(StoragePlacement.State state) {
		return leitura.placementsInState(state);
	}

	@Override
	public List<StorageObject> listDeletedBefore(Instant before, String afterBucket, String afterKey, int limit) {
		return leitura.listDeletedBefore(before, afterBucket, afterKey, limit);
	}

	@Override
	public Optional<StoragePlacement> placementOn(String objectId, String nodeId) {
		return leitura.placementOn(objectId, nodeId);
	}

	@Override
	public long bytesOwnedBy(String ownerUserId) {
		return leitura.bytesOwnedBy(ownerUserId);
	}

	@Override
	public Map<String, long[]> summarizeObjects() {
		return leitura.summarizeObjects();
	}

	@Override
	public Map<String, long[]> summarizePlacements() {
		return leitura.summarizePlacements();
	}

	@Override
	public Map<String, long[]> summarizeBuckets() {
		return leitura.summarizeBuckets();
	}

	@Override
	public List<StoragePlacement> placementsOnNode(String nodeId) {
		return leitura.placementsOnNode(nodeId);
	}

	@Override
	public List<StoragePlacement> copiesOnNode(String nodeId) {
		// Em qualquer estado: a colocação precisa ver também a designação pendente, que reserva folga.
		return leitura.placementsOnNode(nodeId);
	}
}