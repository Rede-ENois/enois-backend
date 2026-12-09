package com.socialcoisa.rede.network.adapters.out.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;

import com.socialcoisa.rede.network.application.port.out.StorageCatalogRepository;
import com.socialcoisa.rede.network.application.port.out.StorageCatalogRepository.PaginaDeVersoes;
import com.socialcoisa.rede.network.domain.StorageBucketPolicy;
import com.socialcoisa.rede.network.domain.StorageObject;
import com.socialcoisa.rede.network.domain.StoragePlacement;
import com.socialcoisa.rede.network.domain.StorageRebalance;

/**
 * As leituras do catálogo do Storage: os {@code find.*}, as listagens, as versões, os resumos e as
 * leituras de política e de rebalanceamento.
 *
 * <p>É a metade de leitura de {@link StorageCatalogRepositoryAdapter}; o {@link JdbcTemplate} é o
 * mesmo, porque a transação e a conexão são da requisição — dividir o <i>código</i> não divide o
 * banco. Nenhum método daqui escreve.</p>
 *
 * <p>As consultas ficam em {@link StorageCatalogSql}; aqui só a decisão de quais parâmetros cada
 * uma recebe (o cursor do par bucket/chave, o teto da página de versões, o "agora" que vem do Java
 * para não depender do relógio do banco).</p>
 */
final class StorageCatalogReadAdapter {

	private final JdbcTemplate jdbc;

	StorageCatalogReadAdapter(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	Optional<StorageObject> find(String bucket, String key) {
		return jdbc.query(StorageCatalogSql.SELECT_BY_KEY, StorageCatalogSql.OBJECT_MAPPER, bucket, key)
			.stream().findFirst();
	}

	Optional<StorageObject> findById(String id) {
		return jdbc.query(StorageCatalogSql.SELECT_BY_ID, StorageCatalogSql.OBJECT_MAPPER, id).stream().findFirst();
	}

	Optional<StorageObject> findByDigest(String sha256) {
		return jdbc.query(StorageCatalogSql.SELECT_BY_DIGEST, StorageCatalogSql.OBJECT_MAPPER, sha256)
			.stream().findFirst();
	}

	List<StorageObject> versions(String bucket, String key) {
		return jdbc.query(StorageCatalogSql.SELECT_VERSIONS, StorageCatalogSql.OBJECT_MAPPER, bucket, key);
	}

	PaginaDeVersoes paginaDeVersoes(String bucket, String prefix, String keyMarker, Long versionMarker,
			int maxKeys) {
		int teto = StorageCatalogRepository.tetoDeVersoes(maxKeys);
		StringBuilder where = new StringBuilder();
		java.util.List<Object> args = new java.util.ArrayList<>();
		args.add(bucket);
		if (prefix != null && !prefix.isEmpty()) {
			// `like` do SQL: `%` e `_` do nome precisam de escape.
			where.append(" and object_key like ?");
			args.add(prefix.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
		}
		if (keyMarker != null && !keyMarker.isEmpty()) {
			if (versionMarker == null) {
				// Só a chave: o marcador pula a chave INTEIRA, todas as versões dela. Recomeçar
				// nela reentregaria versões que o cliente já recebeu — e o S3 não faz isso.
				where.append(" and object_key > ?");
				args.add(keyMarker);
			}
			else {
				// Ordem (chave asc, versão desc): depois do marcador vem o resto das chaves maiores e,
				// na MESMA chave, as versões menores que a do marcador.
				where.append(" and (object_key > ? or (object_key = ? and version < ?))");
				args.add(keyMarker);
				args.add(keyMarker);
				args.add(versionMarker);
			}
		}
		args.add(teto + 1);
		List<StorageObject> achadas = jdbc.query(StorageCatalogSql.paginaDeVersoes(where.toString()),
			StorageCatalogSql.OBJECT_MAPPER, args.toArray());
		boolean truncada = achadas.size() > teto;
		return new PaginaDeVersoes(truncada ? achadas.subList(0, teto) : achadas, truncada);
	}

	List<StorageObject> expired(Instant now, int limit) {
		return jdbc.query(StorageCatalogSql.SELECT_EXPIRED, StorageCatalogSql.OBJECT_MAPPER, Timestamp.from(now), limit);
	}

	List<StorageObject> supersededBefore(Instant cutoff, int limit) {
		return jdbc.query(StorageCatalogSql.SELECT_PURGEABLE_SUPERSEDED, StorageCatalogSql.OBJECT_MAPPER,
			Timestamp.from(cutoff), limit);
	}

	Optional<StorageBucketPolicy> bucketPolicy(String bucket) {
		return jdbc.query(StorageCatalogSql.SELECT_BUCKET_POLICY, StorageCatalogSql.BUCKET_MAPPER, bucket)
			.stream().findFirst();
	}

	List<StorageObject> list(String bucket, String prefix, String afterKey, int limit) {
		// O LIKE é prefixo literal: o '%' do cliente seria curinga e listaria outra coisa.
		String pattern = escapeLike(prefix == null ? "" : prefix) + "%";
		String after = afterKey == null ? "" : afterKey;
		return jdbc.query(StorageCatalogSql.LIST, StorageCatalogSql.OBJECT_MAPPER, bucket, pattern, after,
			Timestamp.from(Instant.now()), limit);
	}

	List<String> bucketsOf(String ownerUserId) {
		return jdbc.query(StorageCatalogSql.BUCKETS_OF, (rs, row) -> rs.getString(1), ownerUserId,
			Timestamp.from(Instant.now()));
	}

	boolean bucketHasObjectsOf(String bucket, String ownerUserId) {
		Integer total = jdbc.queryForObject(StorageCatalogSql.BUCKET_HAS_OBJECTS_OF, Integer.class, bucket,
			ownerUserId, bucket, ownerUserId);
		return total != null && total > 0;
	}

	List<StorageObject> listAll(String afterBucket, String afterKey, int limit) {
		// Parâmetros NOMEADOS: o mesmo bucket aparece duas vezes na condição, e posicional o H2 recebia
		// os binds fora de ordem — a página repetia o último item e a varredura entrava em laço.
		Map<String, Object> params = new HashMap<>();
		params.put("limite", limit);
		var nomeado = new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc);
		if (afterBucket == null) {
			return nomeado.query(StorageCatalogSql.LIST_ALL_INICIO, params, StorageCatalogSql.OBJECT_MAPPER);
		}
		params.put("bucket", afterBucket);
		params.put("chave", afterKey == null ? "" : afterKey);
		return nomeado.query(StorageCatalogSql.LIST_ALL, params, StorageCatalogSql.OBJECT_MAPPER);
	}

	List<StoragePlacement> copies(String objectId) {
		return jdbc.query(StorageCatalogSql.SELECT_COPIES, StorageCatalogSql.PLACEMENT_MAPPER, objectId);
	}

	List<StoragePlacement> placements(String objectId) {
		return jdbc.query(StorageCatalogSql.SELECT_PLACEMENTS, StorageCatalogSql.PLACEMENT_MAPPER, objectId);
	}

	List<StorageObject> withOnlyReplicaZero(int limit) {
		// O "agora" vem do Java, não do relógio do banco: é o mesmo instante em que a varredura e a
		// leitura decidem que um objeto venceu, e um fuso do servidor não muda a resposta.
		return jdbc.query(StorageCatalogSql.WITH_ONLY_REPLICA_ZERO, StorageCatalogSql.OBJECT_MAPPER,
			Timestamp.from(Instant.now()), limit);
	}

	List<StoragePlacement> placementsInState(StoragePlacement.State state) {
		return jdbc.query(StorageCatalogSql.SELECT_PLACEMENTS_BY_STATE, StorageCatalogSql.PLACEMENT_MAPPER,
			state.name());
	}

	List<StorageObject> listDeletedBefore(Instant before, String afterBucket, String afterKey, int limit) {
		// Cursor nulo vira par vazio: `? = ''` desliga o filtro e a primeira página começa do início
		// de todos os buckets, inclusive de bucket que começa com o menor byte.
		String bucket = afterBucket == null ? "" : afterBucket;
		String key = afterKey == null ? "" : afterKey;
		String semCursor = afterBucket == null ? "" : "x";
		return jdbc.query(StorageCatalogSql.LIST_DELETED_BEFORE, StorageCatalogSql.OBJECT_MAPPER,
			Timestamp.from(before), semCursor, bucket, bucket, key, limit);
	}

	Optional<StoragePlacement> placementOn(String objectId, String nodeId) {
		return jdbc.query(StorageCatalogSql.SELECT_PLACEMENT_ON, StorageCatalogSql.PLACEMENT_MAPPER, objectId, nodeId)
			.stream().findFirst();
	}

	long bytesOwnedBy(String ownerUserId) {
		Long total = jdbc.queryForObject(StorageCatalogSql.BYTES_OWNED_BY, Long.class, ownerUserId);
		return total == null ? 0L : total;
	}

	java.util.Map<String, long[]> summarizeObjects() {
		java.util.Map<String, long[]> porEstado = new java.util.LinkedHashMap<>();
		jdbc.query(StorageCatalogSql.SUMMARIZE_OBJECTS, (rs) -> {
			porEstado.put(rs.getString("state"), new long[] { rs.getLong("objetos"), rs.getLong("bytes") });
		});
		return porEstado;
	}

	java.util.Map<String, long[]> summarizePlacements() {
		java.util.Map<String, long[]> porEstado = new java.util.LinkedHashMap<>();
		jdbc.query(StorageCatalogSql.SUMMARIZE_PLACEMENTS, (rs) -> {
			porEstado.put(rs.getString("state"), new long[] { rs.getLong("copias"), rs.getLong("bytes") });
		});
		return porEstado;
	}

	java.util.Map<String, long[]> summarizeBuckets() {
		java.util.Map<String, long[]> porBucket = new java.util.LinkedHashMap<>();
		jdbc.query(StorageCatalogSql.SUMMARIZE_BUCKETS, (rs) -> {
			porBucket.put(rs.getString("bucket"), new long[] { rs.getLong("objetos"), rs.getLong("bytes") });
		});
		return porBucket;
	}

	List<StoragePlacement> placementsOnNode(String nodeId) {
		return jdbc.query(StorageCatalogSql.SELECT_NODE_PLACEMENTS, StorageCatalogSql.PLACEMENT_MAPPER, nodeId);
	}

	Optional<StorageRebalance> activeRebalance(String objectId, int fromReplica) {
		return jdbc.query(StorageCatalogSql.SELECT_REBALANCE_ACTIVE, StorageCatalogSql.REBALANCE_MAPPER, objectId,
			fromReplica).stream().findFirst();
	}

	Optional<StorageRebalance> findRebalance(String id) {
		return jdbc.query(StorageCatalogSql.SELECT_REBALANCE_BY_ID, StorageCatalogSql.REBALANCE_MAPPER, id)
			.stream().findFirst();
	}

	List<StorageRebalance> activeRebalances(int limit) {
		return jdbc.query(StorageCatalogSql.SELECT_REBALANCE_ACTIVE_ALL, StorageCatalogSql.REBALANCE_MAPPER, limit);
	}

	/** {@code %}, {@code _} e {@code \} do prefixo são literais numa chave S3, não padrão de busca. */
	static String escapeLike(String raw) {
		StringBuilder escaped = new StringBuilder(raw.length() + 8);
		for (char c : raw.toCharArray()) {
			if (c == '%' || c == '_' || c == '\\') {
				escaped.append('\\');
			}
			escaped.append(c);
		}
		return escaped.toString();
	}
}
