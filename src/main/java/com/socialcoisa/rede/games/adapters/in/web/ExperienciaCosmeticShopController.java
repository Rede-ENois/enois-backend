package com.socialcoisa.rede.games.adapters.in.web;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.games.application.ExperienciaCosmeticShopService;
import com.socialcoisa.rede.games.application.ExperienciaCosmeticShopService.CosmeticItem;
import com.socialcoisa.rede.games.application.ExperienciaCosmeticShopService.PurchaseResult;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/** Loja cosmética dos jogos de longa duração: catálogo público, posse e compra autenticadas. */
@RestController
@RequestMapping("/experiencias/loja/cosmeticos")
class ExperienciaCosmeticShopController {

	record CatalogoView(List<CosmeticItem> items) {
	}

	record MinhasView(List<String> owned) {
	}

	private final ExperienciaCosmeticShopService shop;
	private final CurrentUserResolver currentUserResolver;

	ExperienciaCosmeticShopController(ExperienciaCosmeticShopService shop,
			CurrentUserResolver currentUserResolver) {
		this.shop = shop;
		this.currentUserResolver = currentUserResolver;
	}

	@GetMapping
	CatalogoView catalogo() {
		return new CatalogoView(shop.catalog());
	}

	@GetMapping("/minhas")
	MinhasView minhas(@RequestHeader(value = "X-Session-Token", required = false) String token) {
		String userId = currentUserResolver.resolve(token).id().value();
		return new MinhasView(List.copyOf(shop.ownedIds(userId)));
	}

	@PostMapping("/{itemId}/comprar")
	PurchaseResult comprar(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@PathVariable("itemId") String itemId) {
		String userId = currentUserResolver.resolve(token).id().value();
		return shop.buy(userId, itemId);
	}
}
