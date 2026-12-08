package com.socialcoisa.rede.network.adapters.out.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;

import org.springframework.jdbc.core.RowMapper;

import com.socialcoisa.rede.network.domain.ObjectMetadata;
import com.socialcoisa.rede.network.domain.StorageBucketPolicy;
import com.socialcoisa.rede.network.domain.StorageObject;
import com.socialcoisa.rede.network.domain.StorageObjectState;
import com.socialcoisa.rede.network.domain.StoragePlacement;
import com.socialcoisa.rede.network.domain.StorageRebalance;

/**
 * O SQL e os mapeadores do catálogo do Storage (V319/V320).
 *
 * <p>Fica fora do adapter porque as duas pontas da porta — leitura e escrita — usam as mesmas
 * colunas e os mesmos {@code RowMapper}: duplicar o {@code OBJECT_COLUMNS} nas duas classes era o
 * caminho curto para um SELECT dessincronizado do {@code fromJson}. Cada constante traz o
 * comentário do motivo que a mantém condicional (insert-ou-noop, transição condicional, cursor
 * exclusivo).</p>
 */
final class StorageCatalogSql {

	private StorageCatalogSql() {
	}

	static final String OBJECT_COLUMNS = """
		id, bucket, object_key, content_type, bytes, sha256, state, created_by, created_at, updated_at, deleted_at,
		version, superseded_by, expires_at, metadata_json, cache_control, content_disposition
		""";

	/**
	 * A chave resolve para a versão <b>corrente</b>. Sem o filtro de {@code superseded_by}, a
	 * segunda versão virava uma linha a mais que o cliente nunca alcançava.
	 */
	static final String SELECT_BY_KEY = "select " + OBJECT_COLUMNS
		+ " from network_storage_objects where bucket = ? and object_key = ? and superseded_by is null"
		+ " order by version desc limit 1";

	static final String SELECT_BY_ID = "select " + OBJECT_COLUMNS
		+ " from network_storage_objects where id = ?";

	/** Pelo digest: primeiro STORED (o caso comum), e a ordenação torna o resultado determinístico
	 * quando dois objetos distintos compartilham o mesmo conteúdo. */
	static final String SELECT_BY_DIGEST = "select " + OBJECT_COLUMNS
		+ " from network_storage_objects where sha256 = ? and state = 'STORED' order by created_at asc";

	/**
	 * Insert-ou-noop <b>da versão corrente</b>. O {@code on duplicate key} casa com
	 * {@code uq_network_storage_objects_current}, o índice único condicional que só cobre a versão
	 * corrente de cada chave (V352). Com versionamento, a inserção de uma versão nova é feita pelo
	 * {@code insertVersion}, não por este caminho.
	 */
	static final String INSERT_PENDING = """
		insert into network_storage_objects (id, bucket, object_key, content_type, state, created_by, created_at, updated_at)
		values (?, ?, ?, ?, 'PENDING', ?, ?, ?)
		on duplicate key update id = id
		""";

	/** A versão nova: sempre insere, nunca reaproveita. A anterior já foi marcada como substituída. */
	static final String INSERT_VERSION = """
		insert into network_storage_objects (id, bucket, object_key, content_type, state, created_by, created_at, updated_at, version)
		values (?, ?, ?, ?, 'PENDING', ?, ?, ?, ?)
		""";

	/**
	 * Substitui a versão corrente anterior. Condicional no {@code superseded_by is null}: só quem
	 * ainda é corrente é substituído, então duas gravações simultâneas não marcam a mesma versão
	 * duas vezes com dois sucessores diferente.
	 */
	static final String MARK_SUPERSEDED = """
		update network_storage_objects
		set superseded_by = ?, updated_at = ?
		where bucket = ? and object_key = ? and superseded_by is null and state <> 'DELETED'
		""";

	static final String SET_EXPIRES = """
		update network_storage_objects set expires_at = ? where id = ?
		""";

	/**
	 * O que o cliente declarou no começo do upload. Escrever aqui, e não no {@code markStored}, é o
	 * que faz o reenvio de um PUT interrompido (que reaproveita a linha PENDING) não herdar o
	 * metadado da gravação anterior: cada upload declara o seu.
	 */
	static final String SET_CLIENT_HEADERS = """
		update network_storage_objects
		set metadata_json = ?, cache_control = ?, content_disposition = ?
		where id = ? and state = 'PENDING'
		""";

	static final String SELECT_BUCKET_POLICY = """
		select bucket, versioning, retain_superseded_days, expire_after_days, updated_by, updated_at,
			owner_user_id
		from network_storage_buckets where bucket = ?
		""";

	static final String UPSERT_BUCKET_POLICY = """
		insert into network_storage_buckets (bucket, versioning, retain_superseded_days, expire_after_days,
			updated_by, updated_at, owner_user_id)
		values (?, ?, ?, ?, ?, ?, ?)
		on duplicate key update versioning = values(versioning),
			retain_superseded_days = values(retain_superseded_days),
			expire_after_days = values(expire_after_days),
			updated_by = values(updated_by), updated_at = values(updated_at),
			-- O criador não é reescrito: quem configura a política não vira dono.
			owner_user_id = coalesce(owner_user_id, values(owner_user_id))
		""";

	/** A ordenação é por chave ascendente e versão ascendente para o histórico ser estável. */
	static final String SELECT_VERSIONS = """
		select %s from network_storage_objects
		where bucket = ? and object_key = ?
		order by version asc
		""".formatted(OBJECT_COLUMNS);

	/**
	 * Uma página do histórico do bucket — o ListObjectVersions (§4.67).
	 *
	 * <p>A ordem é a do S3: {@code object_key} ascendente e {@code version} <b>descendente</b>; o
	 * {@code limit ?} vem do chamador com o teto + 1 para ele saber se há próxima página.</p>
	 */
	static String paginaDeVersoes(String filtro) {
		return """
			select %s from network_storage_objects
			where bucket = ?%s
			order by object_key asc, version desc
			limit ?
			""".formatted(OBJECT_COLUMNS, filtro);
	}

	/**
	 * Objetos com prazo vencido, corrente <b>ou substituído</b>.
	 *
	 * <p>O prazo é do objeto, e cada versão é um objeto com id próprio (doc 17 §11.1) — a versão nova
	 * não herda o prazo nem o anula. Exigir {@code superseded_by is null} aqui fazia o prazo de
	 * qualquer versão que deixou de ser corrente ser ignorado: gravado com sete dias e substituído no
	 * segundo, o conteúdo nunca vencia, nunca virava lápide, nunca era coletado, e sem política de
	 * retenção (§11.3, "sem política o padrão é guardar") ficava para sempre — na conta do dono e no
	 * disco dos nós.</p>
	 *
	 * <p>O {@code state = 'STORED'} continua: a lápide já feita não volta à varredura, e
	 * {@code PENDING} ainda não tem corpo para expirar.</p>
	 */
	static final String SELECT_EXPIRED = """
		select %s from network_storage_objects
		where expires_at is not null and expires_at <= ? and state = 'STORED'
		order by expires_at asc
		limit ?
		""".formatted(OBJECT_COLUMNS);

	/** Versões substituídas há mais que a retenção. A lápide já foi aplicada ou ainda não: as duas contam. */
	static final String SELECT_PURGEABLE_SUPERSEDED = """
		select %s from network_storage_objects
		where superseded_by is not null and updated_at <= ? and state <> 'DELETED'
		order by updated_at asc
		limit ?
		""".formatted(OBJECT_COLUMNS);

	/** Só o PENDING vira STORED: cópia que chega depois da lápide não ressuscita o objeto. */
	static final String MARK_STORED = """
		update network_storage_objects
		set state = 'STORED', bytes = ?, sha256 = ?, updated_at = ?
		where id = ? and state = 'PENDING'
		""";

	/** Lápide idempotente: repetir em DELETED não reescreve a data da primeira remoção. */
	static final String MARK_DELETED = """
		update network_storage_objects
		set state = 'DELETED', deleted_at = ?, updated_at = ?
		where id = ? and state <> 'DELETED'
		""";

	/**
	 * Catalogo inteiro em ordem total (bucket, chave). O cursor por chave e o do contrato: a mesma
	 * chave em dois buckets aparece na mesma pagina, e como a ordem e total nenhuma linha se perde
	 * entre paginas.
	 */
	// O cursor é (bucket, object_key) — a MESMA ordem do `order by`. Paginar só por chave pulava
	// todo objeto de bucket posterior cuja chave fosse menor que a última lida (fotos/z.jpg seguido
	// de midia/a.mp4): a varredura de durabilidade nunca os via.
	//
	// O cursor é EXCLUSIVO (`>` no par): o último item da página não volta na seguinte. Com `>=`, a
	// página repetia o último item e a varredura em laço recontava o mesmo objeto para sempre.
	static final String LIST_ALL = """
		select %s from network_storage_objects
		where (bucket > :bucket or (bucket = :bucket and object_key > :chave)) and state <> 'DELETED'
		order by bucket asc, object_key asc
		limit :limite
		""".formatted(OBJECT_COLUMNS);

	/** A primeira página: tudo, sem cursor. Bucket negativo/da chave inicial é o começo do catálogo. */
	static final String LIST_ALL_INICIO = """
		select %s from network_storage_objects
		where state <> 'DELETED'
		order by bucket asc, object_key asc
		limit :limite
		""".formatted(OBJECT_COLUMNS);

	/**
	 * O dono tem <b>linha</b> no bucket: objeto de qualquer estado (vivo ou lapide) ou a linha de
	 * politica que o {@code CreateBucket} grava com o criador.
	 *
	 * <p><b>Antes:</b> contava so objeto vivo. O dono registrado por {@code CreateBucket} (§4.32) nao
	 * tem objeto nenhum, e o {@code DELETE} do proprio bucket respondia {@code 403 AccessDenied} ("nao
	 * e do dono"): o bucket ficava inapagavel por quem o criou.</p>
	 *
	 * <p><b>Agora:</b> a linha de politica com {@code updated_by} igual ao dono tambem conta. Quem
	 * nunca gravou nem criou nada num bucket alheio continua de fora.</p>
	 */
	static final String BUCKET_HAS_OBJECTS_OF = """
		select (select count(*) from network_storage_objects where bucket = ? and created_by = ?)
			+ (select count(*) from network_storage_buckets where bucket = ? and updated_by = ?)
		""";

	/**
	 * Os buckets do dono: distintos e alfabéticos, sem as lápides (que não são conteúdo) e
	 * <b>sem o que já venceu</b>.
	 *
	 * <p>A régua é a mesma da listagem de objeto e do download: bucket cujo conteúdo inteiro venceu
	 * não aparece aqui, porque no {@code ListObjects} ele sai vazio e no {@code GET} qualquer objeto
	 * dele dá {@code 404}. Antes ele continuava listado com o critério antigo (só lápide fora), e o
	 * cliente via um nome que não abria para nada — e que o {@code DELETE} recusava com {@code 409}
	 * "ainda tem objetos". Três respostas contraditórias sobre o mesmo nome.</p>
	 */
	static final String BUCKETS_OF = """
		select distinct bucket from network_storage_objects
		where created_by = ? and state <> 'DELETED'
		  and (expires_at is null or expires_at > ?)
		order by bucket asc
		""";

	/**
	 * A listagem de bucket, <b>sem o que já venceu</b>.
	 *
	 * <p>O download de um objeto vencido responde {@code 404} desde a fase 1 (a leitura filtra o
	 * prazo). A listagem só excluía lápide, então mostrava uma chave que o cliente não consegue
	 * baixar: para um sincronizador de diretório, "existe" e "some quando você pede" é o pior dos
	 * dois — ele pede, recebe 404 e repete, ou apaga a cópia local achando que o remoto venceu.</p>
	 *
	 * <p>O predicado é o mesmo do {@code GET} ({@code expires_at} nulo ou no futuro), escrito aqui
	 * porque a listagem é por página e filtrar depois de ler faria {@code KeyCount} e
	 * {@code IsTruncated} mentirem.</p>
	 */
	static final String LIST = """
		select %s from network_storage_objects
		where bucket = ? and object_key like ? and object_key > ? and state = 'STORED'
		  and superseded_by is null and (expires_at is null or expires_at > ?)
		order by object_key asc
		limit ?
		""".formatted(OBJECT_COLUMNS);

	static final String UPSERT_PLACEMENT = """
		insert into network_storage_placements (object_id, replica, node_id, bytes, sha256, state, verified_at)
		values (?, ?, ?, ?, ?, ?, ?)
		on duplicate key update node_id = values(node_id), bytes = values(bytes), sha256 = values(sha256),
		  state = values(state), verified_at = values(verified_at)
		""";

	static final String PLACEMENT_COLUMNS = "object_id, replica, node_id, bytes, sha256, state, verified_at";

	/**
	 * A cópia deste objeto neste nó em QUALQUER estado ativo (OK ou PENDING_REMOTE) — a fase 3
	 * precisa ver a designação que ela mesma criou, e filtrar por OK aqui devolvia "não designado"
	 * para todo objeto recém-designado. GONE fica de fora: cópia coletada não volta sem designação
	 * nova.
	 */
	static final String SELECT_PLACEMENT_ON = "select " + PLACEMENT_COLUMNS
		+ " from network_storage_placements where object_id = ? and node_id = ? and state <> 'GONE' "
		+ "order by replica asc";

	/**
	 * Objetos servíveis cuja colocação é só a réplica 0 — ou seja, nenhuma linha de nó.
	 *
	 * <p>{@code not exists} em qualquer colocação, e não {@code count(o) = 1}: objeto sem colocação
	 * nenhuma (upload anterior à colocação) também está só na réplica 0 e é candidato. O que não
	 * entra é objeto com cópia {@code STALE}/{@code GONE}/{@code PENDING_REMOTE} — esses têm o healing
	 * da cópia ruim, e pedir outra réplica por cima duplicaria a transferência.</p>
	 */
	static final String WITH_ONLY_REPLICA_ZERO = """
		select %s from network_storage_objects o
		where o.state = 'STORED' and o.superseded_by is null and o.sha256 is not null and o.bytes is not null
		and (o.expires_at is null or o.expires_at > ?)
		and not exists (select 1 from network_storage_placements p where p.object_id = o.id and p.replica <> 0)
		order by o.created_at asc, o.id asc
		limit ?
		""".formatted(OBJECT_COLUMNS);

	static final String SELECT_COPIES = "select " + PLACEMENT_COLUMNS
		+ " from network_storage_placements where object_id = ? order by replica asc";

	static final String SELECT_PLACEMENTS = "select " + PLACEMENT_COLUMNS
		+ " from network_storage_placements where object_id = ? and state = 'OK' order by replica asc";

	/** Cópias num estado, das mais antigas para as mais novas: a que está parada há mais tempo vem
	 * primeiro. */
	static final String SELECT_PLACEMENTS_BY_STATE = "select " + PLACEMENT_COLUMNS
		+ " from network_storage_placements where state = ? "
		+ "order by verified_at asc, object_id asc, replica asc";

	/**
	 * Lápides vencidas em ordem total (bucket, chave), estritamente depois do cursor. O índice
	 * {@code (state, updated_at)} da V319 filtra o estado; a ordenação vem do índice do bucket.
	 *
	 * <p>A comparação é de PAR como na ordenação ({@code bucket > ? or (bucket = ? and key > ?)}),
	 * não {@code object_key >= ?}: com o cursor só pela chave, a linha do mesmo nome no bucket
	 * seguinte fazia a página voltar — medido, o coletor paginava até o teto relendo a mesma linha.</p>
	 */
	static final String LIST_DELETED_BEFORE = """
		select %s from network_storage_objects
		where state = 'DELETED' and deleted_at is not null and deleted_at <= ?
		  and (? = '' or bucket > ? or (bucket = ? and object_key > ?))
		order by bucket asc, object_key asc
		limit ?
		""".formatted(OBJECT_COLUMNS);

	static final String SELECT_NODE_PLACEMENTS = "select " + PLACEMENT_COLUMNS
		+ " from network_storage_placements where node_id = ? order by verified_at desc";

	/**
	 * Resumo do catalogo inteiro em UMA consulta: quantos objetos por estado e quantos bytes eles
	 * somam. E o que o painel precisa para "capacidade total" e "espaco utilizado" sem varrer linha
	 * por linha -- e sem estimar, que e o que o brief proibe.
	 *
	 * <p>Os bytes sao os MEDIDOS na gravacao (coluna {@code bytes}), nao os declarados. Objeto
	 * PENDING tem bytes nulos e soma zero: ele ainda nao ocupa espaco medido, e contar um tamanho
	 * que nao existe inflaria o uso.</p>
	 */
	static final String SUMMARIZE_OBJECTS = """
		select state, count(*) as objetos, coalesce(sum(bytes), 0) as bytes
		from network_storage_objects
		group by state
		""";

	/**
	 * Resumo das colocacoes por estado: quantas copias existem e quantos bytes estao em disco por
	 * estado. {@code PENDING_REMOTE} e designacao (nao ocupa disco), {@code OK} e copia medida --
	 * somar os dois daria um "espaco utilizado" que ninguem tem.
	 */
	static final String SUMMARIZE_PLACEMENTS = """
		select state, count(*) as copias, coalesce(sum(bytes), 0) as bytes
		from network_storage_placements
		group by state
		""";

	/**
	 * Ocupacao de um participante: bytes das versoes CORRENTES que ele criou, sem lapide. E a leitura
	 * da cota (doc 20 §10). {@code coalesce} e obrigatorio: sem linha devolve NULL, e um NULL que vira
	 * zero por acidente e a diferenca entre "nao ocupa nada" e "nao medido".
	 */
	static final String BYTES_OWNED_BY = """
		select coalesce(sum(bytes), 0)
		from network_storage_objects
		where created_by = ? and superseded_by is null and state <> 'DELETED'
		""";

	/**
	 * Por bucket (§17 do brief): quantos objetos SERVIVEIS e quantos bytes MEDIDOS eles somam.
	 *
	 * <p>Serve o "quantidade de buckets" do painel sem uma segunda consulta — o numero de linhas
	 * devolvidas e o numero de buckets. E o indice {@code (bucket, object_key)} da V319 cobre o
	 * {@code group by}: o banco le o indice, nao a tabela.</p>
	 *
	 * <p>Fica de fora o objeto {@code DELETED}: lapide nao e conteudo, e o bucket "vazio" de um
	 * objeto removido nao e um bucket que o operador tem. {@code PENDING} entra com zero bytes —
	 * ele existe no bucket e ainda nao ocupa espaco medido.</p>
	 */
	// Só a versão CORRENTE soma. A substituída continua ocupando disco (fica no histórico), mas o
	// "uso do bucket" é o que ele guarda hoje — e é o mesmo critério do `usedBytes` do painel, que
	// soma cópia OK. Somar a substituída fazia os dois números do resumo discordarem. A quantidade
	// continua contando as duas: a chave existe no bucket nas duas versões.
	static final String SUMMARIZE_BUCKETS = """
		select bucket, count(*) as objetos,
			coalesce(sum(case when superseded_by is null then bytes end), 0) as bytes
		from network_storage_objects
		where state <> 'DELETED'
		group by bucket
		order by bucket asc
		""";

	/**
	 * O nó existe, está ACTIVE e tem o perfil de storage no CSV ordenado e sem espaço
	 * (`NODE_API,NODE_STORAGE`), então o `like` de trecho casa o perfil inteiro. Um só `count(*)`:
	 * a existência e o estado são a mesma pergunta.
	 */
	static final String STORAGE_NODE_EXISTS = """
		select count(*) from network_nodes
		where id = ? and status = 'ACTIVE' and profiles like ?
		""";

	static final String REBALANCE_COLUMNS = """
		id, object_id, from_replica, from_node_id, to_replica, to_node_id, state, failure_reason, bytes,
		bandwidth_limit_mbps, requested_by, created_at, finished_at
		""";

	static final String INSERT_REBALANCE = """
		insert into network_storage_rebalances (id, object_id, from_replica, from_node_id, to_replica, to_node_id,
			state, bytes, bandwidth_limit_mbps, requested_by, created_at)
		values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
		""";

	static final String SELECT_REBALANCE_ACTIVE = "select " + REBALANCE_COLUMNS
		+ " from network_storage_rebalances where object_id = ? and from_replica = ? and state = 'PENDING'";

	static final String SELECT_REBALANCE_BY_ID = "select " + REBALANCE_COLUMNS
		+ " from network_storage_rebalances where id = ?";

	static final String SELECT_REBALANCE_ACTIVE_ALL = "select " + REBALANCE_COLUMNS
		+ " from network_storage_rebalances where state = 'PENDING' order by created_at asc limit ?";

	/** Condicional no estado de origem: duas decisões simultâneas não se sobrescrevem. */
	static final String TRANSITION_REBALANCE = """
		update network_storage_rebalances
		set state = ?, failure_reason = ?, finished_at = ?
		where id = ? and state = ?
		""";

	static final RowMapper<StorageBucketPolicy> BUCKET_MAPPER = (ResultSet rs, int rowNum) ->
		new StorageBucketPolicy(rs.getString("bucket"), rs.getBoolean("versioning"),
			nullableInt(rs, "retain_superseded_days"), nullableInt(rs, "expire_after_days"),
			rs.getString("updated_by"), instant(rs, "updated_at"), rs.getString("owner_user_id"));

	static final RowMapper<StorageRebalance> REBALANCE_MAPPER = (ResultSet rs, int rowNum) ->
		new StorageRebalance(rs.getString("id"), rs.getString("object_id"), rs.getInt("from_replica"),
			rs.getString("from_node_id"), rs.getInt("to_replica"), rs.getString("to_node_id"),
			StorageRebalance.State.valueOf(rs.getString("state")), rs.getString("failure_reason"),
			rs.getLong("bytes"), nullableInt(rs, "bandwidth_limit_mbps"), rs.getString("requested_by"),
			instant(rs, "created_at"), instant(rs, "finished_at"));

	static final RowMapper<StorageObject> OBJECT_MAPPER = (ResultSet rs, int rowNum) -> new StorageObject(
		rs.getString("id"), rs.getString("bucket"), rs.getString("object_key"), rs.getString("content_type"),
		nullableLong(rs, "bytes"), rs.getString("sha256"), StorageObjectState.valueOf(rs.getString("state")),
		rs.getString("created_by"), instant(rs, "created_at"), instant(rs, "updated_at"),
		instant(rs, "deleted_at"), rs.getLong("version"), rs.getString("superseded_by"),
		instant(rs, "expires_at"), ObjectMetadata.fromJson(rs.getString("metadata_json")),
		rs.getString("cache_control"), rs.getString("content_disposition"));

	static final RowMapper<StoragePlacement> PLACEMENT_MAPPER = (ResultSet rs, int rowNum) ->
		new StoragePlacement(rs.getString("object_id"), rs.getInt("replica"), rs.getString("node_id"),
			rs.getLong("bytes"), rs.getString("sha256"), StoragePlacement.State.valueOf(rs.getString("state")),
			instant(rs, "verified_at"));

	static Integer nullableInt(ResultSet rs, String column) throws SQLException {
		int value = rs.getInt(column);
		return rs.wasNull() ? null : value;
	}

	static Long nullableLong(ResultSet rs, String column) throws SQLException {
		long value = rs.getLong(column);
		return rs.wasNull() ? null : value;
	}

	static Instant instant(ResultSet rs, String column) throws SQLException {
		Timestamp stamp = rs.getTimestamp(column);
		return stamp == null ? null : stamp.toInstant();
	}
}