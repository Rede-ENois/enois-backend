package com.socialcoisa.rede.games.application;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.coin.application.port.out.CoinLedgerRepository;
import com.socialcoisa.rede.coin.domain.CoinEntry;
import com.socialcoisa.rede.games.domain.ExperienciaPersistente;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Loja cosmética dos jogos de longa duração: catálogo fechado no servidor, compra direta na
 * carteira oficial de Faíscas (lançamento PURCHASE no ledger, com a tesouraria do outro lado) e
 * posse derivada do próprio ledger — sem moeda paralela, sem item pay-to-win e compra idempotente
 * pela referência determinística por pessoa/item.
 */
@Service
public class ExperienciaCosmeticShopService {

	public record CosmeticItem(String id, String game, long priceMf, String name) {
	}

	public record PurchaseResult(CosmeticItem item, boolean alreadyOwned, long balanceMf) {
	}

	private static final String REF_PREFIX = "experiencias:loja:";

	public static final List<CosmeticItem> CATALOG = List.of(
		new CosmeticItem("taverna_balcao_carvalho", ExperienciaPersistente.TAVERNA.id(),
			CoinService.FAIS(15), "Balcao de Carvalho"),
		new CosmeticItem("mina_picareta_dourada", ExperienciaPersistente.MINA.id(),
			CoinService.FAIS(20), "Picareta Dourada"),
		new CosmeticItem("cronicas_estandarte_enoys", ExperienciaPersistente.CRONICAS.id(),
			CoinService.FAIS(12), "Estandarte do Enois"),
		new CosmeticItem("fortaleza_muralha_rubi", ExperienciaPersistente.FORTALEZA.id(),
			CoinService.FAIS(18), "Muralha de Rubi"),
		new CosmeticItem("pescaria_isca_brilhante", ExperienciaPersistente.PESCARIA.id(),
			CoinService.FAIS(10), "Isca Brilhante"));

	private final CoinService coins;
	private final CoinLedgerRepository ledger;

	public ExperienciaCosmeticShopService(CoinService coins, CoinLedgerRepository ledger) {
		this.coins = coins;
		this.ledger = ledger;
	}

	public List<CosmeticItem> catalog() {
		return CATALOG;
	}

	public boolean owns(String userId, String itemId) {
		return item(itemId).isPresent()
			&& ledger.existsByKindAndRefId(CoinEntry.Kind.PURCHASE, ref(userId, itemId));
	}

	public Set<String> ownedIds(String userId) {
		String prefix = REF_PREFIX + userId + ":";
		Set<String> owned = new LinkedHashSet<>();
		ledger.refIdsOf(userId, CoinEntry.Kind.PURCHASE).stream()
			.filter(ref -> ref.startsWith(prefix))
			.map(ref -> ref.substring(prefix.length()))
			.filter(id -> item(id).isPresent())
			.forEach(owned::add);
		return owned;
	}

	/** Compra direta; repetir o pedido devolve o item sem cobrar de novo. */
	@Transactional
	public PurchaseResult buy(String userId, String itemId) {
		CosmeticItem item = item(itemId)
			.orElseThrow(() -> new ApiException(404, "EXPERIENCIA_COSMETICO_DESCONHECIDO",
				"Cosmetico desconhecido."));
		if (owns(userId, item.id())) {
			return new PurchaseResult(item, true, coins.balance(userId));
		}
		coins.purchase(userId, item.priceMf(), ref(userId, item.id()),
			"Loja de cosmeticos: " + item.name());
		return new PurchaseResult(item, false, coins.balance(userId));
	}

	private Optional<CosmeticItem> item(String itemId) {
		return CATALOG.stream().filter(item -> item.id().equals(itemId)).findFirst();
	}

	private static String ref(String userId, String itemId) {
		return REF_PREFIX + userId + ":" + itemId;
	}
}
