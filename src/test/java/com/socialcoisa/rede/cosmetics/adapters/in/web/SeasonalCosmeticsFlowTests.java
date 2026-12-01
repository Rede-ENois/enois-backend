package com.socialcoisa.rede.cosmetics.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.cosmetics.application.CosmeticsService;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The seasonal shop on the duel day (2026-10-31): collections in and out of season, rewards that
 * are never sold, looks, every profile slot, the status bubble and seasonal name styles.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(SeasonalTestClock.class)
class SeasonalCosmeticsFlowTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private SeasonalTestClock.MovableClock clock;

	@Autowired
	private CosmeticsService cosmetics;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		clock.set(SeasonalTestClock.DUEL_DAY);
		auth = new TestAuthHelper(mockMvc, objectMapper);
	}

	/**
	 * Runs the check at a moment outside every January–October season (o Réveillon ocupa janeiro),
	 * putting the clock back afterwards so the next test starts on the duel day.
	 */
	private void weather(Runnable check) {
		var previous = clock.get();
		clock.set(java.time.Instant.parse("2026-07-01T15:00:00Z"));
		try {
			check.run();
		}
		finally {
			clock.set(previous);
		}
	}

	private TestAuthHelper.AuthSession wallet(String name) throws Exception {
		var user = auth.authenticate(name);
		// Opens the wallet: 100 faíscas of genesis + 5 of presence = 105.000 mf.
		mockMvc.perform(get("/carteira").header("X-Session-Token", user.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.balance").value(105_000));
		return user;
	}

	private long balance(TestAuthHelper.AuthSession user) throws Exception {
		MvcResult result = mockMvc.perform(get("/carteira").header("X-Session-Token", user.token()))
			.andExpect(status().isOk()).andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString()).get("balance").asLong();
	}

	private void buy(TestAuthHelper.AuthSession user, String itemId) throws Exception {
		mockMvc.perform(post("/loja/" + itemId + "/comprar").header("X-Session-Token", user.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(itemId))
			.andExpect(jsonPath("$.owned").value(true));
	}

	private JsonNode me(TestAuthHelper.AuthSession user) throws Exception {
		MvcResult result = mockMvc.perform(get("/me").header("X-Session-Token", user.token()))
			.andExpect(status().isOk()).andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString());
	}

	private String json(Object value) throws Exception {
		return objectMapper.writeValueAsString(value);
	}

	@Test
	void catalogListsKindsCollectionsSeasonAndSaleFlags() throws Exception {
		// Só a loja de hoje: os clássicos mais Saci, Halloween, Dia das Crianças, Essenciais e Aparências, na temporada.
		mockMvc.perform(get("/loja"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(200))
			.andExpect(jsonPath("$[?(@.collection == 'saci')]").isNotEmpty())
			.andExpect(jsonPath("$[?(@.collection == 'halloween')]").isNotEmpty())
			.andExpect(jsonPath("$[?(@.collection == 'essenciais')]").isNotEmpty())
			.andExpect(jsonPath("$[?(@.collection == 'aparencias')]").isNotEmpty())
			.andExpect(jsonPath("$[?(@.collection == 'criancas')]").isNotEmpty())
			.andExpect(jsonPath("$[?(@.collection == 'natal')]").isEmpty())
			.andExpect(jsonPath("$[?(@.id == 'moldura-ambar')].collection").value(org.hamcrest.Matchers.contains(
				org.hamcrest.Matchers.nullValue())))
			.andExpect(jsonPath("$[?(@.id == 'moldura-ambar')].available").value(true))
			.andExpect(jsonPath("$[?(@.id == 'moldura-ambar')].kind").value("FRAME"))
			.andExpect(jsonPath("$[?(@.id == 'tema-saci')].kind").value("CARD_THEME"))
			.andExpect(jsonPath("$[?(@.id == 'tema-saci')].releaseOrder").value(27))
			.andExpect(jsonPath("$[?(@.id == 'tema-saci')].collection").value("saci"))
			.andExpect(jsonPath("$[?(@.id == 'tema-saci')].priceMf").value(4_000))
			.andExpect(jsonPath("$[?(@.id == 'tema-saci')].available").value(true))
			.andExpect(jsonPath("$[?(@.id == 'tema-saci')].purchasable").value(true))
			.andExpect(jsonPath("$[?(@.id == 'tema-saci')].cssRing").value(""))
			.andExpect(jsonPath("$[?(@.id == 'moldura-redemoinho')].priceMf").value(5_000))
			.andExpect(jsonPath("$[?(@.id == 'emblema-carapuca')].kind").value("BADGE"))
			.andExpect(jsonPath("$[?(@.id == 'nome-saci')].kind").value("NAME_STYLE"))
			.andExpect(jsonPath("$[?(@.id == 'placa-mata')].kind").value("NAMEPLATE"))
			.andExpect(jsonPath("$[?(@.id == 'banner-saci')].kind").value("BANNER"))
			.andExpect(jsonPath("$[?(@.id == 'efeito-redemoinho')].kind").value("PROFILE_EFFECT"))
			.andExpect(jsonPath("$[?(@.id == 'garden-cerrado')].kind").value("GARDEN"))
			.andExpect(jsonPath("$[?(@.id == 'garden-cerrado')].available").value(true))
			.andExpect(jsonPath("$[?(@.id == 'tema-criancas')].available").value(true))
			.andExpect(jsonPath("$[?(@.id == 'emblema-time-saci')].purchasable").value(false))
			.andExpect(jsonPath("$[?(@.id == 'emblema-time-saci')].collection").value("saci"))
			.andExpect(jsonPath("$[0].owned").doesNotExist())
			.andExpect(jsonPath("$[0].equipped").doesNotExist());
	}

	@Test
	void collectionsExposeWindowsAvailabilityAndLooks() throws Exception {
		// Duel day (31 de outubro): só as coleções com o mês na temporada aparecem; as outras nem entram na lista.
		mockMvc.perform(get("/loja/colecoes"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(5))
			.andExpect(jsonPath("$[*].id")
				.value(org.hamcrest.Matchers.contains("saci", "halloween", "criancas", "essenciais", "aparencias")))
			.andExpect(jsonPath("$[?(@.id == 'natal')]").isEmpty())
			// Essenciais is permanent: on sale whatever the season.
			.andExpect(jsonPath("$[?(@.id == 'essenciais')].available").value(true))
			.andExpect(jsonPath("$[?(@.id == 'essenciais')].looks.length()").value(11))
			.andExpect(jsonPath("$[?(@.id == 'essenciais')].looks[0].id").value("look-papel"))
			.andExpect(jsonPath("$[?(@.id == 'essenciais')].looks[0].items[0]").value("tema-papel"))
			// The ready-made looks beyond the original four are Essenciais-only, so they never leave the shop.
			.andExpect(jsonPath("$[?(@.id == 'essenciais')].looks[4].id").value("look-manha-de-domingo"))
			.andExpect(jsonPath("$[?(@.id == 'essenciais')].looks[10].id").value("look-mar-de-pedra"))
			// One look for each theme of the appearance gallery, all of them on sale all year.
			.andExpect(jsonPath("$[?(@.id == 'aparencias')].available").value(true))
			.andExpect(jsonPath("$[?(@.id == 'aparencias')].looks.length()").value(85))
			.andExpect(jsonPath("$[?(@.id == 'aparencias')].looks[0].id").value("look-tubarao"))
			.andExpect(jsonPath("$[?(@.id == 'aparencias')].looks[0].items[0]").value("tema-blahaj"))
			.andExpect(jsonPath("$[?(@.id == 'aparencias')].looks[84].items[0]").value("tema-neumorfismo"))
			.andExpect(jsonPath("$[?(@.id == 'saci')].name").value("Dia do Saci"))
			.andExpect(jsonPath("$[?(@.id == 'saci')].available").value(true))
			.andExpect(jsonPath("$[?(@.id == 'saci')].windows[0].start").value("10-01"))
			.andExpect(jsonPath("$[?(@.id == 'saci')].windows[0].end").value("10-31"))
			.andExpect(jsonPath("$[?(@.id == 'saci')].looks[0].id").value("look-saci"))
			.andExpect(jsonPath("$[?(@.id == 'saci')].looks[0].title").value("Saci-pererê"))
			.andExpect(jsonPath("$[?(@.id == 'saci')].looks[0].items[0]").value("tema-saci"))
			.andExpect(jsonPath("$[?(@.id == 'saci')].looks[0].statusIcon").value("carapuca"))
			.andExpect(jsonPath("$[?(@.id == 'saci')].looks[0].statusText").value("Procurando minha carapuça"))
			// A seasonal collection carries only its own look; the ready-made ones live in Essenciais.
			.andExpect(jsonPath("$[?(@.id == 'saci')].looks.length()").value(1))
			.andExpect(jsonPath("$[?(@.id == 'halloween')].looks.length()").value(1))
			.andExpect(jsonPath("$[?(@.id == 'saci')].looks[0].items.length()").value(11));
	}

	@Test
	void eachCollectionKeepsItsOwnWindowAndLooksWhenItIsInSeason() throws Exception {
		// O Dia do Programador tem duas janelas no ano e o Réveillon vira o ano no meio da janela.
		clock.set(java.time.Instant.parse("2026-09-10T15:00:00Z"));
		mockMvc.perform(get("/loja/colecoes"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == 'dev')].windows.length()").value(2))
			.andExpect(jsonPath("$[?(@.id == 'dev')].looks[0].id").value("look-dev"));
		clock.set(java.time.Instant.parse("2026-12-28T15:00:00Z"));
		mockMvc.perform(get("/loja/colecoes"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == 'reveillon')].windows[0].start").value("12-26"))
			.andExpect(jsonPath("$[?(@.id == 'reveillon')].windows[0].end").value("01-31"))
			.andExpect(jsonPath("$[?(@.id == 'reveillon')].looks.length()").value(1))
			.andExpect(jsonPath("$[?(@.id == 'dev')]").isEmpty());
	}

	@Test
	void seasonalCollectionsAndTheirItemsLeaveTheShopOutsideTheirWindow() throws Exception {
		// Fevereiro, depois do mês do Saci: a coleção cai da loja e nenhuma peça dela fica de vitrine.
		clock.set(java.time.Instant.parse("2026-02-10T15:00:00Z"));
		mockMvc.perform(get("/loja/colecoes"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[*].id").value(org.hamcrest.Matchers.contains("carnaval", "essenciais",
				"aparencias")))
			.andExpect(jsonPath("$[?(@.id == 'saci')]").isEmpty());
		mockMvc.perform(get("/loja"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.collection == 'saci')]").isEmpty())
			.andExpect(jsonPath("$[?(@.collection == 'halloween')]").isEmpty())
			.andExpect(jsonPath("$[?(@.id == 'tema-saci')]").isEmpty())
			.andExpect(jsonPath("$[?(@.id == 'moldura-ambar')]").isNotEmpty())
			.andExpect(jsonPath("$[?(@.collection == 'essenciais')]").isNotEmpty())
			// The appearance themes do not follow any season: they stay at sale all year.
			.andExpect(jsonPath("$[?(@.id == 'tema-blahaj')].available").value(true))
			.andExpect(jsonPath("$[?(@.collection == 'aparencias')]").isNotEmpty());
	}

	@Test
	void aSeasonalCollectionDoesNotAppearBeforeItsWindowOpens() throws Exception {
		// Setembro começa fora da janela do Saci (outubro): no dia 30 a coleção ainda não existe na loja — e o
		// Dia das Crianças também fica para o mês dele.
		clock.set(java.time.Instant.parse("2026-09-30T15:00:00Z"));
		mockMvc.perform(get("/loja/colecoes"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == 'saci')]").isEmpty())
			.andExpect(jsonPath("$[?(@.id == 'criancas')]").isEmpty());
		mockMvc.perform(get("/loja"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.collection == 'saci')]").isEmpty())
			.andExpect(jsonPath("$[?(@.collection == 'criancas')]").isEmpty());

		// E no primeiro dia da janela ela já está lá, com as peças à venda.
		clock.set(java.time.Instant.parse("2026-10-01T15:00:00Z"));
		mockMvc.perform(get("/loja/colecoes"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == 'saci')].available").value(true));
		mockMvc.perform(get("/loja"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == 'tema-saci')].available").value(true));
	}

	@Test
	void ownedSeasonalPiecesStayInTheShopAfterTheSeasonSoTheyCanBeEquipped() throws Exception {
		var buyer = wallet("seasonal_after");
		buy(buyer, "tema-saci");
		clock.set(java.time.Instant.parse("2026-12-20T15:00:00Z"));
		// Fora da temporada a peça comprada continua na lista — marcada como sua — mas a que não foi
		// comprada sai; comprar a que saiu segue recusado.
		var rows = cosmetics.onSaleNow(buyer.userId(), "oldest");
		assertThat(rows).anySatisfy(row -> {
			assertThat(row.item().id()).isEqualTo("tema-saci");
			assertThat(row.owned()).isTrue();
			assertThat(row.available()).isFalse();
		});
		assertThat(rows).noneMatch(row -> row.item().collection() != null
			&& row.item().collection().equals("saci") && !"tema-saci".equals(row.item().id()));
		assertThatThrownBy(() -> cosmetics.buy(buyer.userId(), "moldura-redemoinho"))
			.hasFieldOrPropertyWithValue("code", "OUT_OF_SEASON");
		assertThat(cosmetics.equip(buyer.userId(), "tema-saci").cardTheme()).isEqualTo("tema-saci");
	}

	@Test
	void aSeasonStaysOnSaleUntilTheLastDayOfItsMonth() throws Exception {
		// No fim de outubro o Saci ainda está à venda (a temporada vai até o dia 31, não até o Dia do Saci).
		clock.set(java.time.Instant.parse("2026-10-31T23:30:00Z"));
		mockMvc.perform(get("/loja/colecoes"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == 'saci')].available").value(true))
			.andExpect(jsonPath("$[?(@.id == 'halloween')].available").value(true));
		// Virada do dia 31 para 1º de novembro: o mês acabou e as duas coleções saem da loja.
		clock.set(java.time.Instant.parse("2026-11-01T03:30:00Z"));
		mockMvc.perform(get("/loja/colecoes"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == 'saci')]").isEmpty())
			.andExpect(jsonPath("$[?(@.id == 'halloween')]").isEmpty());
	}

	@Test
	void natalStaysOnSaleThroughDecemberAndTheNextMonth() throws Exception {
		// Natal no último dia de dezembro; o Réveillon cobre janeiro inteiro e some em 1º de fevereiro.
		clock.set(java.time.Instant.parse("2026-12-31T23:30:00Z"));
		mockMvc.perform(get("/loja/colecoes"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == 'natal')].available").value(true))
			.andExpect(jsonPath("$[?(@.id == 'natal')].windows[0].end").value("12-31"))
			.andExpect(jsonPath("$[?(@.id == 'reveillon')].available").value(true));
		clock.set(java.time.Instant.parse("2027-01-31T23:30:00Z"));
		mockMvc.perform(get("/loja/colecoes"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == 'natal')]").isEmpty())
			.andExpect(jsonPath("$[?(@.id == 'reveillon')].available").value(true));
		clock.set(java.time.Instant.parse("2027-02-01T03:30:00Z"));
		mockMvc.perform(get("/loja/colecoes"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == 'reveillon')]").isEmpty());
	}

	@Test
	void buyRespectsSeasonSaleFlagAndOwnership() throws Exception {
		var buyer = wallet("seasonal_buyer");
		buy(buyer, "tema-saci");
		assertThat(balance(buyer)).isEqualTo(101_000);

		mockMvc.perform(post("/loja/tema-saci/comprar").header("X-Session-Token", buyer.token()))
			.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALREADY_OWNED"));
		mockMvc.perform(post("/loja/tema-folclore/comprar").header("X-Session-Token", buyer.token()))
			.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OUT_OF_SEASON"));
		mockMvc.perform(post("/loja/emblema-time-saci/comprar").header("X-Session-Token", buyer.token()))
			.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_FOR_SALE"));
		mockMvc.perform(post("/loja/nao-existe/comprar").header("X-Session-Token", buyer.token()))
			.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"));
		mockMvc.perform(post("/loja/tema-saci/comprar"))
			.andExpect(status().isUnauthorized());
		assertThat(balance(buyer)).isEqualTo(101_000);

		// Fora da temporada a peça não aparece mais na loja e não pode ser comprada; a que já é sua
		// continua na lista (fora de venda) e pode ser equipada. A sessão não sobrevive ao salto do
		// relógio, então esta parte fala direto com o serviço.
		weather(() -> {
			var row = cosmetics.shop(buyer.userId(), "oldest").stream()
				.filter(item -> item.item().id().equals("tema-saci")).findFirst().orElseThrow();
			assertThat(row.available()).isFalse();
			assertThat(row.owned()).isTrue();
			var listed = cosmetics.onSaleNow(buyer.userId(), "oldest");
			assertThat(listed).extracting(item -> item.item().id()).contains("tema-saci")
				.doesNotContain("moldura-carapuca");
			assertThat(cosmetics.onSaleNow(null, "oldest")).extracting(item -> item.item().id())
				.doesNotContain("tema-saci", "moldura-carapuca");
			assertThatThrownBy(() -> cosmetics.buy(buyer.userId(), "moldura-carapuca"))
				.hasFieldOrPropertyWithValue("code", "OUT_OF_SEASON");
			assertThat(cosmetics.equip(buyer.userId(), "tema-saci").cardTheme()).isEqualTo("tema-saci");
		});
	}

	@ParameterizedTest
	@CsvSource({ "moldura-caixao, 357", "moldura-bruxa, 358", "moldura-lanterna, 359", "moldura-uivo, 360",
		"moldura-lacraia, 361" })
	void halloweenAnimatedFramesSellInSeasonAndEquip(String frame, int releaseOrder) throws Exception {
		String item = "$[?(@.id == '" + frame + "')]";
		mockMvc.perform(get("/loja"))
			.andExpect(status().isOk())
			.andExpect(jsonPath(item + ".kind").value("FRAME"))
			.andExpect(jsonPath(item + ".collection").value("halloween"))
			.andExpect(jsonPath(item + ".releaseOrder").value(releaseOrder))
			.andExpect(jsonPath(item + ".priceMf").value(10_000))
			.andExpect(jsonPath(item + ".purchasable").value(true))
			.andExpect(jsonPath(item + ".available").value(true));
		var buyer = wallet("hw_" + frame.substring("moldura-".length()));
		buy(buyer, frame);
		assertThat(balance(buyer)).isEqualTo(95_000);
		mockMvc.perform(post("/loja/" + frame + "/equipar").header("X-Session-Token", buyer.token()))
			.andExpect(status().isOk());
		assertThat(me(buyer).get("avatarFrame").asText()).isEqualTo(frame);
	}

	@Test
	void permanentLookCanBeBoughtOutsideEverySeason() throws Exception {
		var buyer = wallet("seasonal_essenciais");
		clock.set(java.time.Instant.parse("2027-03-15T15:00:00Z"));
		// March sits outside every seasonal window: only the permanent collection is open.
		assertThatThrownBy(() -> cosmetics.buy(buyer.userId(), "tema-saci"))
			.hasFieldOrPropertyWithValue("code", "OUT_OF_SEASON");
		var purchase = cosmetics.buyLook(buyer.userId(), "look-papel");
		assertThat(purchase.id()).isEqualTo("look-papel");
		assertThat(purchase.bought()).containsExactly("tema-papel", "moldura-ambar", "nome-papel", "placa-papel",
			"emblema-papel");
		// 13 faíscas of pieces at 75% = 9.75, rounded to 10.
		assertThat(purchase.priceMf()).isEqualTo(10_000);
		assertThat(cosmetics.ownedItemIds(buyer.userId())).contains("tema-papel", "moldura-ambar", "nome-papel",
			"placa-papel", "emblema-papel");
	}

	@Test
	void buyingUntilTheWalletRunsOutStopsWithInsufficientSparks() throws Exception {
		var buyer = wallet("seasonal_broke");
		MvcResult shop = mockMvc.perform(get("/loja")).andExpect(status().isOk()).andReturn();
		int lastStatus = 200;
		for (JsonNode item : objectMapper.readTree(shop.getResponse().getContentAsString())) {
			if (!item.get("available").asBoolean() || !item.get("purchasable").asBoolean()) {
				continue;
			}
			MvcResult result = mockMvc.perform(post("/loja/" + item.get("id").asText() + "/comprar")
				.header("X-Session-Token", buyer.token())).andReturn();
			lastStatus = result.getResponse().getStatus();
			if (lastStatus != 200) {
				assertThat(objectMapper.readTree(result.getResponse().getContentAsString()).get("code").asText())
					.isEqualTo("INSUFFICIENT_SPARKS");
				break;
			}
		}
		assertThat(lastStatus).isEqualTo(400);
		assertThat(balance(buyer)).isBetween(0L, 104_999L);
	}

	@Test
	void lookBuysMissingPiecesAtDiscountAndEquipsEverything() throws Exception {
		var buyer = wallet("seasonal_look");
		MvcResult bought = mockMvc.perform(post("/loja/looks/look-saci/comprar").header("X-Session-Token", buyer.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value("look-saci"))
			.andExpect(jsonPath("$.bought.length()").value(11))
			// 31 faíscas of pieces, 75% = 23.25, rounded to 23.
			.andExpect(jsonPath("$.priceMf").value(23_000))
			.andReturn();
		assertThat(objectMapper.readTree(bought.getResponse().getContentAsString()).get("bought").get(0).asText())
			.isEqualTo("tema-saci");
		assertThat(balance(buyer)).isEqualTo(82_000);

		JsonNode me = me(buyer);
		assertThat(me.get("cardTheme").asText()).isEqualTo("tema-saci");
		assertThat(me.get("avatarFrame").asText()).isEqualTo("moldura-saci-completo");
		assertThat(me.get("nameTheme").asText()).isEqualTo("nome-saci");
		assertThat(me.get("profileEffect").asText()).isEqualTo("efeito-redemoinho");
		assertThat(me.get("bannerItem").asText()).isEqualTo("banner-saci");
		assertThat(me.get("nameplate").asText()).isEqualTo("placa-mata");
		assertThat(me.get("statusText").asText()).isEqualTo("Procurando minha carapuça");
		assertThat(me.get("statusIcon").asText()).isEqualTo("carapuca");
		assertThat(objectMapper.convertValue(me.get("badges"), List.class)).containsExactly("emblema-carapuca",
			"emblema-cachimbo", "emblema-redemoinho", "emblema-pe", "emblema-folhaSeca");

		// The public profile carries the same slots.
		String username = me.get("username").asText();
		mockMvc.perform(get("/users/" + username))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.cardTheme").value("tema-saci"))
			.andExpect(jsonPath("$.nameplate").value("placa-mata"))
			.andExpect(jsonPath("$.bannerItem").value("banner-saci"))
			.andExpect(jsonPath("$.profileEffect").value("efeito-redemoinho"))
			.andExpect(jsonPath("$.statusText").value("Procurando minha carapuça"))
			.andExpect(jsonPath("$.statusIcon").value("carapuca"))
			.andExpect(jsonPath("$.nameTheme").value("nome-saci"));

		mockMvc.perform(post("/loja/looks/look-saci/comprar").header("X-Session-Token", buyer.token()))
			.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALREADY_OWNED"));
		assertThat(balance(buyer)).isEqualTo(82_000);
	}

	@Test
	void aReadyMadeLookBuysItsPiecesAndIsOnSaleWhateverTheSeason() throws Exception {
		var buyer = wallet("seasonal_look_theme");
		MvcResult bought = mockMvc
			.perform(post("/loja/looks/look-manha-de-domingo/comprar").header("X-Session-Token", buyer.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value("look-manha-de-domingo"))
			.andExpect(jsonPath("$.bought.length()").value(7))
			// 18 faíscas of pieces, 75% = 13.5, rounded to 14.
			.andExpect(jsonPath("$.priceMf").value(14_000))
			.andReturn();
		assertThat(objectMapper.readTree(bought.getResponse().getContentAsString()).get("bought").get(0).asText())
			.isEqualTo("tema-papel");
		assertThat(balance(buyer)).isEqualTo(91_000);

		JsonNode me = me(buyer);
		assertThat(me.get("cardTheme").asText()).isEqualTo("tema-papel");
		assertThat(me.get("avatarFrame").asText()).isEqualTo("moldura-coral");
		assertThat(me.get("nameTheme").asText()).isEqualTo("nome-papel");
		assertThat(me.get("profileEffect").asText()).isEqualTo("efeito-estrelas");
		assertThat(me.get("bannerItem").isNull()).isTrue();
		assertThat(me.get("nameplate").asText()).isEqualTo("placa-papel");
		assertThat(me.get("statusText").asText()).isEqualTo("Café, jornal e nada marcado");
		assertThat(me.get("statusIcon").asText()).isEqualTo("sol");
		assertThat(objectMapper.convertValue(me.get("badges"), List.class)).containsExactly("emblema-papel",
			"emblema-estrela-calma");

		// A look does not bypass the collection season: Carnaval is out on the duel day.
		mockMvc.perform(post("/loja/looks/look-carnaval/comprar").header("X-Session-Token", buyer.token()))
			.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OUT_OF_SEASON"));
	}

	@Test
	void anAppearanceLookIsBoughtAndWornWhateverTheSeason() throws Exception {
		// Fora de qualquer temporada: o look de aparência continua à venda.
		clock.set(java.time.Instant.parse("2026-04-01T15:00:00Z"));
		var buyer = wallet("appearance_look");
		mockMvc.perform(post("/loja/looks/look-tubarao/comprar").header("X-Session-Token", buyer.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value("look-tubarao"))
			.andExpect(jsonPath("$.bought.length()").value(5))
			// 24 faíscas of pieces, 75% = 18.
			.andExpect(jsonPath("$.priceMf").value(18_000));
		assertThat(balance(buyer)).isEqualTo(87_000);

		JsonNode me = me(buyer);
		assertThat(me.get("cardTheme").asText()).isEqualTo("tema-blahaj");
		assertThat(me.get("avatarFrame").asText()).isEqualTo("moldura-mare");
		assertThat(me.get("nameTheme").asText()).isEqualTo("nome-papel");
		assertThat(me.get("nameplate").asText()).isEqualTo("placa-papel");
		assertThat(me.get("profileEffect").asText()).isEqualTo("efeito-estrelas");
		assertThat(me.get("statusText").asText()).isEqualTo("Nadando devagar entre as ondas");
		assertThat(me.get("statusIcon").asText()).isEqualTo("coracao");

		// Vestir de novo não cobra nada; comprar de novo é recusado.
		mockMvc.perform(post("/loja/looks/look-tubarao/equipar").header("X-Session-Token", buyer.token()))
			.andExpect(status().isOk());
		mockMvc.perform(post("/loja/looks/look-tubarao/comprar").header("X-Session-Token", buyer.token()))
			.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALREADY_OWNED"));
		assertThat(balance(buyer)).isEqualTo(87_000);
	}

	@Test
	void lookChargesOnlyMissingPiecesAndRespectsSeason() throws Exception {
		var buyer = wallet("seasonal_look_partial");
		buy(buyer, "tema-halloween");
		mockMvc.perform(post("/loja/looks/look-halloween/comprar").header("X-Session-Token", buyer.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.bought.length()").value(10))
			// 27 faíscas still missing, 75% = 20.25, rounded to 20.
			.andExpect(jsonPath("$.priceMf").value(20_000));
		assertThat(balance(buyer)).isEqualTo(105_000 - 4_000 - 20_000);

		mockMvc.perform(post("/loja/looks/look-carnaval/comprar").header("X-Session-Token", buyer.token()))
			.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OUT_OF_SEASON"));
		mockMvc.perform(post("/loja/looks/look-nada/comprar").header("X-Session-Token", buyer.token()))
			.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"));
	}

	@Test
	void concurrentLookPurchasesChargeOnce() throws Exception {
		var buyer = wallet("seasonal_look_race");
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			List<Callable<String>> calls = new ArrayList<>();
			for (int i = 0; i < 2; i++) {
				calls.add(() -> {
					try {
						return String.valueOf(cosmetics.buyLook(buyer.userId(), "look-saci").priceMf());
					}
					catch (RuntimeException e) {
						return e.getClass().getSimpleName();
					}
				});
			}
			List<String> outcomes = new ArrayList<>();
			for (Future<String> outcome : pool.invokeAll(calls)) {
				outcomes.add(outcome.get());
			}
			assertThat(outcomes).contains("23000");
		}
		finally {
			pool.shutdownNow();
		}
		assertThat(balance(buyer)).isEqualTo(82_000);
	}

	@Test
	void everyKindEquipsAndUnequipsIntoItsSlot() throws Exception {
		var user = wallet("seasonal_slots");
		Map<String, String> slots = new HashMap<>();
		slots.put("moldura-carapuca", "avatarFrame");
		slots.put("nome-saci", "nameTheme");
		slots.put("placa-mata", "nameplate");
		slots.put("banner-saci", "bannerItem");
		slots.put("tema-saci", "cardTheme");
		slots.put("efeito-redemoinho", "profileEffect");
		slots.put("garden-cerrado", "gardenStyle");

		for (String item : slots.keySet()) {
			mockMvc.perform(post("/loja/" + item + "/equipar").header("X-Session-Token", user.token()))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_OWNED"));
			mockMvc.perform(post("/loja/" + item + "/desequipar").header("X-Session-Token", user.token()))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_OWNED"));
			buy(user, item);
			mockMvc.perform(post("/loja/" + item + "/equipar").header("X-Session-Token", user.token()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.id").value(item))
				.andExpect(jsonPath("$.equipped").value(true));
		}
		buy(user, "emblema-carapuca");
		mockMvc.perform(post("/loja/emblema-carapuca/equipar").header("X-Session-Token", user.token()))
			.andExpect(status().isOk());

		JsonNode me = me(user);
		slots.forEach((item, field) -> assertThat(me.get(field).asText()).as(field).isEqualTo(item));
		// The public profile carries the garden style and the garden itself (a new account: seeds, healthy).
		mockMvc.perform(get("/users/" + me.get("username").asText()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.gardenStyle").value("garden-cerrado"))
			.andExpect(jsonPath("$.garden.tenure").value(0))
			.andExpect(jsonPath("$.garden.health").value(2));
		assertThat(me.get("badges").get(0).asText()).isEqualTo("emblema-carapuca");
		MvcResult shop = mockMvc.perform(get("/loja").header("X-Session-Token", user.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == 'emblema-carapuca')].equipped").value(true))
			.andExpect(jsonPath("$[?(@.id == 'emblema-carapuca')].owned").value(true))
			.andExpect(jsonPath("$[?(@.id == 'emblema-cachimbo')].owned").value(false))
			.andExpect(jsonPath("$[?(@.id == 'moldura-ambar')].equipped").value(false))
			.andReturn();
		for (JsonNode row : objectMapper.readTree(shop.getResponse().getContentAsString())) {
			if (slots.containsKey(row.get("id").asText())) {
				assertThat(row.get("equipped").asBoolean()).as(row.get("id").asText()).isTrue();
			}
		}

		for (String item : slots.keySet()) {
			mockMvc.perform(post("/loja/" + item + "/desequipar").header("X-Session-Token", user.token()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.id").value(item))
				.andExpect(jsonPath("$.equipped").value(false));
		}
		mockMvc.perform(post("/loja/emblema-carapuca/desequipar").header("X-Session-Token", user.token()))
			.andExpect(status().isOk());
		JsonNode cleared = me(user);
		slots.values().forEach(field -> assertThat(cleared.get(field).isNull()).as(field).isTrue());
		assertThat(cleared.get("badges")).isEmpty();
	}

	@Test
	void pickingOwnCoverTakesTheShopBannerOff() throws Exception {
		var user = wallet("seasonal_own_cover");
		buy(user, "banner-saci");
		mockMvc.perform(post("/loja/banner-saci/equipar").header("X-Session-Token", user.token()))
			.andExpect(status().isOk());
		// Editing other fields (the profile form sends the same cover back) keeps the banner on.
		mockMvc.perform(patch("/me/profile").header("X-Session-Token", user.token()).header("Idempotency-Key", "own-cover-1")
				.contentType(MediaType.APPLICATION_JSON).content(json(Map.of("headline", "Dev"))))
			.andExpect(status().isOk());
		assertThat(me(user).get("bannerItem").asText()).isEqualTo("banner-saci");

		mockMvc.perform(patch("/me/profile").header("X-Session-Token", user.token()).header("Idempotency-Key", "own-cover-2")
				.contentType(MediaType.APPLICATION_JSON).content(json(Map.of("banner", "https://ik.imagekit.io/x/capa.jpg"))))
			.andExpect(status().isOk());
		assertThat(me(user).get("bannerItem").isNull()).isTrue();

		mockMvc.perform(post("/loja/banner-saci/equipar").header("X-Session-Token", user.token()))
			.andExpect(status().isOk());
		mockMvc.perform(patch("/me/profile").header("X-Session-Token", user.token()).header("Idempotency-Key", "own-cover-3")
				.contentType(MediaType.APPLICATION_JSON).content(json(Map.of("bannerHtml", "<p>minha capa</p>"))))
			.andExpect(status().isOk());
		assertThat(me(user).get("bannerItem").isNull()).isTrue();
		// Still owned: it can go back on.
		mockMvc.perform(post("/loja/banner-saci/equipar").header("X-Session-Token", user.token()))
			.andExpect(status().isOk());
	}

	@Test
	void sixthBadgeIsRefusedButReorderingAnEquippedOneIsNot() throws Exception {
		var user = wallet("seasonal_badges");
		mockMvc.perform(post("/loja/looks/look-saci/comprar").header("X-Session-Token", user.token()))
			.andExpect(status().isOk());
		buy(user, "emblema-morcego");
		mockMvc.perform(post("/loja/emblema-morcego/equipar").header("X-Session-Token", user.token()))
			.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MAX_BADGES"));
		mockMvc.perform(post("/loja/emblema-pe/equipar").header("X-Session-Token", user.token()))
			.andExpect(status().isOk());
		assertThat(me(user).get("badges").get(0).asText()).isEqualTo("emblema-pe");
		assertThat(me(user).get("badges")).hasSize(5);
	}

	@Test
	void officialBadgesCannotBeShownWithoutOwningThem() throws Exception {
		var user = wallet("seasonal_badge_forge");
		mockMvc.perform(put("/me/badges").header("X-Session-Token", user.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("badges", List.of("emblema-time-saci")))))
			.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_OWNED"));
		buy(user, "emblema-cachimbo");
		mockMvc.perform(put("/me/badges").header("X-Session-Token", user.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("badges", List.of("emblema-cachimbo", "https://cdn.test/meu-emblema.png")))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.badges[0]").value("emblema-cachimbo"));
	}

	@Test
	void statusAcceptsFreeAndOwnedIconsOnly() throws Exception {
		var user = wallet("seasonal_status");
		mockMvc.perform(put("/me/status").header("X-Session-Token", user.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("text", "  Tomando um café​  ", "icon", "cafe"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.statusText").value("Tomando um café"))
			.andExpect(jsonPath("$.statusIcon").value("cafe"));

		mockMvc.perform(put("/me/status").header("X-Session-Token", user.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("text", "Procurando", "icon", "carapuca"))))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_STATUS_ICON"));
		mockMvc.perform(put("/me/status").header("X-Session-Token", user.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("text", "Oi", "icon", "url(evil)"))))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_STATUS_ICON"));
		buy(user, "emblema-carapuca");
		mockMvc.perform(put("/me/status").header("X-Session-Token", user.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("text", "Procurando", "icon", "carapuca"))))
			.andExpect(status().isOk()).andExpect(jsonPath("$.statusIcon").value("carapuca"));

		mockMvc.perform(put("/me/status").header("X-Session-Token", user.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("text", "x".repeat(61)))))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("FIELD_TOO_LONG"));

		Map<String, Object> clear = new HashMap<>();
		clear.put("text", "");
		clear.put("icon", null);
		mockMvc.perform(put("/me/status").header("X-Session-Token", user.token())
				.contentType(MediaType.APPLICATION_JSON).content(json(clear)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.statusText").doesNotExist());
		JsonNode me = me(user);
		assertThat(me.get("statusText").isNull()).isTrue();
		assertThat(me.get("statusIcon").isNull()).isTrue();
	}

	@Test
	void equippingASeasonalNameStyleDropsTheFontAndColorPickedBefore() throws Exception {
		var user = wallet("seasonal_name_reset");
		mockMvc.perform(put("/cosmetics/profile/name-style").header("X-Session-Token", user.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("theme", "GOLD", "font", "SERIF", "color", "#123ABC"))))
			.andExpect(status().isOk());
		buy(user, "nome-saci");
		mockMvc.perform(post("/loja/nome-saci/equipar").header("X-Session-Token", user.token()))
			.andExpect(status().isOk());

		JsonNode me = me(user);
		assertThat(me.get("nameTheme").asText()).isEqualTo("nome-saci");
		assertThat(me.get("nameFont").isNull()).isTrue();
		assertThat(me.get("nameColor").isNull()).isTrue();
	}

	@Test
	void nameStyleAcceptsFreeAndOwnedSeasonalThemesAndFollowsPostsAndComments() throws Exception {
		var user = wallet("seasonal_name_style");
		mockMvc.perform(put("/cosmetics/profile/name-style").header("X-Session-Token", user.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("theme", "GOLD", "font", "SERIF", "color", "#123ABC"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.theme").value("GOLD"))
			.andExpect(jsonPath("$.color").value("#123abc"));

		mockMvc.perform(put("/cosmetics/profile/name-style").header("X-Session-Token", user.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("theme", "nome-assombrado"))))
			.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_OWNED"));

		buy(user, "nome-saci");
		mockMvc.perform(put("/cosmetics/profile/name-style").header("X-Session-Token", user.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("theme", "nome-saci"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.theme").value("nome-saci"))
			.andExpect(jsonPath("$.font").doesNotExist());

		MvcResult published = mockMvc.perform(post("/feed/posts").header("X-Session-Token", user.token())
				.header("Idempotency-Key", "seasonal-name-style-post")
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("topic", "TECNOLOGIA", "type", "INSIGHT", "content", "Post com nome do Saci", "tags", List.of(),
					"mediaIds", List.of()))))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.authorStyle.theme").value("nome-saci"))
			.andReturn();
		String postId = objectMapper.readTree(published.getResponse().getContentAsString()).get("id").asText();
		mockMvc.perform(post("/feed/posts/" + postId + "/comments").header("X-Session-Token", user.token())
				.header("Idempotency-Key", "seasonal-name-style-comment")
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(Map.of("content", "Comentario do Saci", "mediaIds", List.of(),
					"mentionedUserIds", List.of()))))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.authorStyle.theme").value("nome-saci"));
		mockMvc.perform(get("/feed/posts/" + postId + "/comments").header("X-Session-Token", user.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[0].authorStyle.theme").value("nome-saci"));
	}
}
