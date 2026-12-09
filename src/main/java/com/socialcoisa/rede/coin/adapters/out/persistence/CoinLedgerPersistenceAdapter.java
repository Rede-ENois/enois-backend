package com.socialcoisa.rede.coin.adapters.out.persistence;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Repository;

import com.socialcoisa.rede.coin.application.port.out.CoinLedgerRepository;
import com.socialcoisa.rede.coin.domain.CoinAccount;
import com.socialcoisa.rede.coin.domain.CoinEntry;
import com.socialcoisa.rede.coin.domain.CoinEntryPage;

@Repository
class CoinLedgerPersistenceAdapter implements CoinLedgerRepository {

	private final SpringDataCoinAccountRepository accounts;
	private final SpringDataCoinEntryRepository entries;

	CoinLedgerPersistenceAdapter(SpringDataCoinAccountRepository accounts, SpringDataCoinEntryRepository entries) {
		this.accounts = accounts;
		this.entries = entries;
	}

	@Override
	public Optional<CoinAccount> findAccount(String accountId) {
		return accounts.findById(accountId).map(CoinAccountJpaEntity::toDomain);
	}

	@Override
	public Optional<CoinAccount> lockAccount(String accountId) {
		return accounts.lockById(accountId).stream().findFirst()
			.map(row -> new CoinAccount((String) row[0], ((Number) row[1]).longValue(), ((Number) row[2]).longValue(),
				toInstant(row[3])));
	}

	private static java.time.Instant toInstant(Object value) {
		if (value instanceof java.time.Instant instant) {
			return instant;
		}
		if (value instanceof java.sql.Timestamp timestamp) {
			return timestamp.toInstant();
		}
		if (value instanceof java.time.LocalDateTime local) {
			return local.toInstant(java.time.ZoneOffset.UTC);
		}
		if (value instanceof java.time.OffsetDateTime offset) {
			return offset.toInstant();
		}
		throw new IllegalStateException("Unexpected created_at type: " + value.getClass().getName());
	}

	@Override
	public CoinAccount insertAccount(CoinAccount account) {
		return accounts.save(CoinAccountJpaEntity.fromDomain(account)).toDomain();
	}

	@Override
	public CoinAccount updateBalance(String accountId, long newBalance, long expectedVersion, long nextVersion) {
		// Update otimista: se outra transação mexeu no snapshot entre leitura e escrita,
		// ninguém atualiza — o chamador refaz (409 COIN_CONCURRENCY para o usuário).
		int updated = accounts.updateBalanceIfVersion(accountId, newBalance, expectedVersion, nextVersion);
		if (updated == 0) {
			return null;
		}
		return accounts.findById(accountId).map(CoinAccountJpaEntity::toDomain).orElse(null);
	}

	@Override
	public Optional<CoinEntry> lastEntry(String accountId) {
		return entries.findFirstByAccountIdOrderByCreatedAtDesc(accountId).map(CoinEntryJpaEntity::toDomain);
	}

	@Override
	public CoinEntry append(CoinEntry entry) {
		try {
			return entries.saveAndFlush(CoinEntryJpaEntity.fromDomain(entry)).toDomain();
		}
		catch (DataIntegrityViolationException duplicate) {
			throw new DuplicateEntry(entry.accountId(), entry.idempotencyKey(), duplicate);
		}
	}

	@Override
	public java.util.Optional<CoinEntry> findByIdempotencyKey(String accountId, String idempotencyKey) {
		return entries.findFirstByAccountIdAndIdempotencyKey(accountId, idempotencyKey)
			.map(CoinEntryJpaEntity::toDomain);
	}

	@Override
	public boolean existsByKindAndRefId(com.socialcoisa.rede.coin.domain.CoinEntry.Kind kind, String refId) {
		return entries.existsByKindAndRefId(kind, refId);
	}

	@Override
	public java.util.List<String> refIdsOf(String accountId, com.socialcoisa.rede.coin.domain.CoinEntry.Kind kind) {
		return entries.findRefIdsByAccountIdAndKind(accountId, kind);
	}

	@Override
	public List<CoinEntry> recentEntries(String accountId, int limit) {
		return entries.findByAccountIdOrderByCreatedAtDesc(accountId, PageRequest.of(0, Math.max(1, limit)))
			.stream().map(CoinEntryJpaEntity::toDomain).toList();
	}

	@Override
	public CoinEntryPage entryPage(String accountId, int pageNumber, int size, Instant from, Instant to) {
		var page = PageRequest.of(pageNumber, size);
		Slice<CoinEntryJpaEntity> result;
		if (from != null && to != null) {
			result = entries.findByAccountIdAndCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtDescIdDesc(
					accountId, from, to, page);
		} else if (from != null) {
			result = entries.findByAccountIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDescIdDesc(
					accountId, from, page);
		} else if (to != null) {
			result = entries.findByAccountIdAndCreatedAtLessThanOrderByCreatedAtDescIdDesc(
					accountId, to, page);
		} else {
			result = entries.findByAccountIdOrderByCreatedAtDescIdDesc(accountId, page);
		}
		return new CoinEntryPage(result.stream().map(CoinEntryJpaEntity::toDomain).toList(), result.hasNext());
	}

	@Override
	public long transferredOn(String accountId, Instant start, Instant end) {
		return entries.sumDebitsBetween(accountId, start, end);
	}

	@Override
	public boolean accountExistsForUser(String userId) {
		return accounts.existsById(userId);
	}

	@Override
	public java.util.Optional<CoinEntry> findByAccountIdAndRefId(String accountId, String refId) {
		return entries.findFirstByAccountIdAndRefIdOrderByCreatedAtAscIdAsc(accountId, refId)
			.map(CoinEntryJpaEntity::toDomain);
	}

	@Override
	public java.util.Optional<CoinEntry> findByAccountIdAndRefIdAndKind(String accountId, String refId,
			com.socialcoisa.rede.coin.domain.CoinEntry.Kind kind) {
		return entries.findFirstByAccountIdAndRefIdAndKind(accountId, refId, kind).map(CoinEntryJpaEntity::toDomain);
	}

	@Override
	public java.util.Optional<CoinEntry> findByRefIdAndKind(String refId, com.socialcoisa.rede.coin.domain.CoinEntry.Kind kind) {
		return entries.findByRefIdAndKindOrderByCreatedAtAscIdAsc(refId, kind).stream().findFirst()
			.map(CoinEntryJpaEntity::toDomain);
	}

	@Override
	public java.util.List<CoinAccount> allAccounts() {
		return accounts.findAll().stream().map(CoinAccountJpaEntity::toDomain).toList();
	}

	@Override
	public long balanceFromLedger(String accountId) {
		return entries.sumAmounts(accountId);
	}

	@Override
	public java.util.Map<String, Long> balancesFromLedger() {
		return entries.sumAmountsByAccount().stream()
			.collect(java.util.stream.Collectors.toMap(row -> (String) row[0], row -> ((Number) row[1]).longValue()));
	}

	@Override
	public long totalBalance() {
		return accounts.sumBalances();
	}

	@Override
	public long countRewardsByRefPrefix(String prefix) {
		return entries.countByKindAndRefIdStartingWith(com.socialcoisa.rede.coin.domain.CoinEntry.Kind.REWARD, prefix);
	}

	@Override
	public long sumAmountByKindBetween(com.socialcoisa.rede.coin.domain.CoinEntry.Kind kind, Instant from,
			Instant to) {
		return entries.sumAmountByKindBetween(kind, from, to);
	}
}
