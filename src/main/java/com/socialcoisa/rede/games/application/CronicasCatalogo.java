package com.socialcoisa.rede.games.application;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Catálogo e curvas das Crônicas de Énóis (RPG persistente 18): classes, habilidades, itens,
 * inimigos com comportamentos próprios, zonas, missões, conquistas e receitas. Ouro, itens e
 * materiais são recursos internos do jogo, não convertíveis em Faíscas — só as conquistas de
 * chefe e a caçada diária emitem Faíscas pelo orçamento oficial.
 */
public final class CronicasCatalogo {

	public static final int SCHEMA = 1;
	public static final int MAX_NIVEL = 20;
	public static final int MAX_ATRIBUTO = 50;
	public static final long MAX_OURO = 1_000_000L;
	public static final int MAX_ITENS = 60;
	public static final int MAX_PILHA = 99;
	public static final int PASSOS_EXPEDICAO = 4;
	public static final int APOSTA_MINIMA_OURO = 10;
	public static final int MAX_APOSTA_OURO = 100;
	public static final int ALVO_DIARIA_ABATES = 3;
	public static final long DIARIA_RECOMPENSA_MF = 1_000L;
	public static final int VENENO_TURNOS = 2;
	public static final long VENENO_DANO = 3L;
	public static final int ESQUIVA_INIMIGA_PERCENT = 25;
	public static final int DEFESA_REDUCAO_PERCENT = 40;
	public static final int DEFENDER_MP_GANHO = 2;
	public static final int CRITICO_MULT_PERCENT = 150;
	public static final long OURO_INICIAL = 15L;
	public static final String ARMA_INICIAL = "arma_graveto";
	public static final String ITEM_INICIAL = "pocao_pequena";
	public static final int ITEM_INICIAL_QTD = 2;

	private CronicasCatalogo() {
	}

	public enum TipoItem {
		ARMA("arma"), ARMADURA("armadura"), ACESSORIO("acessorio"), CONSUMIVEL("consumivel"),
		MATERIAL("material");

		private final String id;

		TipoItem(String id) {
			this.id = id;
		}

		public String id() {
			return id;
		}
	}

	public enum Comportamento {
		BASICO, INVESTIDA, REGENERADOR, FURIA, VENENOSO, ESQUIVO
	}

	public record ClasseDef(String id, int forca, int agilidade, int intelecto, int vitalidade,
			String habilidadeId) {
	}

	public record HabilidadeDef(String id, String classeId, int custoMp) {
	}

	public record ItemDef(String id, TipoItem tipo, long precoOuro, long ataque, long defesa, long bonusHp,
			long bonusMp, int critico, int esquiva, long cura, long mana) {

		public boolean equipavel() {
			return tipo == TipoItem.ARMA || tipo == TipoItem.ARMADURA || tipo == TipoItem.ACESSORIO;
		}

		public boolean consumivel() {
			return tipo == TipoItem.CONSUMIVEL;
		}
	}

	public record InimigoDef(String id, String zonaId, boolean chefe, long hp, long ataque, long defesa, long xp,
			long ouro, Comportamento comportamento, String dropId, int dropChance) {
	}

	public record ZonaDef(String id, String requisitoChefeId, String chefeId, List<String> monstros) {
	}

	public record MissaoDef(String id, String tipo, String alvoTipo, String alvoRef, int alvoQtd,
			long recompensaOuro, String recompensaItemId, int recompensaItemQtd) {
	}

	public record ConquistaDef(String id, String chefeId, long recompensaMf) {
	}

	public record MaterialDef(String itemId, int qtd) {
	}

	public record ReceitaDef(String id, String itemId, long ouro, List<MaterialDef> materiais) {
	}

	private static ItemDef item(String id, TipoItem tipo, long precoOuro, long ataque, long defesa, long bonusHp,
			long bonusMp, int critico, int esquiva, long cura, long mana) {
		return new ItemDef(id, tipo, precoOuro, ataque, defesa, bonusHp, bonusMp, critico, esquiva, cura, mana);
	}

	private static ItemDef material(String id) {
		return new ItemDef(id, TipoItem.MATERIAL, 0, 0, 0, 0, 0, 0, 0, 0, 0);
	}

	private record InimigoLinha(String id, String zonaId, boolean chefe, long hp, long ataque, long defesa, long xp,
			long ouro, Comportamento comportamento, String dropId, int dropChance) {
	}

	private static InimigoLinha inimigoLinha(String id, String zonaId, boolean chefe, long hp, long ataque,
			long defesa, long xp, long ouro, Comportamento comportamento, String dropId, int dropChance) {
		return new InimigoLinha(id, zonaId, chefe, hp, ataque, defesa, xp, ouro, comportamento, dropId, dropChance);
	}

	private static final List<ClasseDef> CLASSES = List.of(
		new ClasseDef("guerreiro", 6, 3, 2, 6, "golpe_firme"),
		new ClasseDef("arcanista", 2, 3, 7, 4, "faisca_arcana"),
		new ClasseDef("ladino", 3, 7, 3, 4, "punhal_sombrio"));

	private static final List<HabilidadeDef> HABILIDADES = List.of(
		new HabilidadeDef("golpe_firme", "guerreiro", 3),
		new HabilidadeDef("faisca_arcana", "arcanista", 4),
		new HabilidadeDef("punhal_sombrio", "ladino", 3));

	private static final List<ItemDef> ITENS = List.of(
		item("arma_graveto", TipoItem.ARMA, 0, 1, 0, 0, 0, 0, 0, 0, 0),
		item("espada_curta", TipoItem.ARMA, 30, 3, 0, 0, 0, 0, 0, 0, 0),
		item("espada_longa", TipoItem.ARMA, 65, 5, 0, 0, 0, 0, 0, 0, 0),
		item("cajado_arcano", TipoItem.ARMA, 60, 3, 0, 0, 6, 0, 0, 0, 0),
		item("adagas_sombrias", TipoItem.ARMA, 65, 4, 0, 0, 0, 10, 0, 0, 0),
		item("lamina_forjada", TipoItem.ARMA, 0, 8, 0, 0, 0, 5, 0, 0, 0),
		item("armadura_couro", TipoItem.ARMADURA, 25, 0, 2, 0, 0, 0, 0, 0, 0),
		item("cota_malha", TipoItem.ARMADURA, 55, 0, 4, 0, 0, 0, 0, 0, 0),
		item("manto_runico", TipoItem.ARMADURA, 50, 0, 2, 8, 6, 0, 0, 0, 0),
		item("armadura_forjada", TipoItem.ARMADURA, 0, 0, 6, 12, 0, 0, 0, 0, 0),
		item("amuleto_faisca", TipoItem.ACESSORIO, 35, 0, 0, 0, 8, 0, 0, 0, 0),
		item("anel_vigor", TipoItem.ACESSORIO, 40, 0, 0, 18, 0, 0, 0, 0, 0),
		item("botas_vento", TipoItem.ACESSORIO, 35, 0, 0, 0, 0, 5, 8, 0, 0),
		item("pocao_pequena", TipoItem.CONSUMIVEL, 8, 0, 0, 0, 0, 0, 0, 15, 0),
		item("pocao_media", TipoItem.CONSUMIVEL, 18, 0, 0, 0, 0, 0, 0, 35, 0),
		item("pocao_grande", TipoItem.CONSUMIVEL, 0, 0, 0, 0, 0, 0, 0, 70, 0),
		item("tonico_mana", TipoItem.CONSUMIVEL, 10, 0, 0, 0, 0, 0, 0, 0, 8),
		material("fibra_vegetal"),
		material("pele_curtida"),
		material("broto_radiante"),
		material("teia_seda"),
		material("juba_alfa"),
		material("osso_antigo"),
		material("essencia_arcana"),
		material("nucleo_golem"),
		material("lingote_escoria"),
		material("nucleo_brasa"),
		material("coracao_forja"));

	private static final List<InimigoLinha> INIMIGOS_LINHAS = List.of(
		inimigoLinha("slime_verde", "clareira", false, 16, 5, 0, 12, 3, Comportamento.BASICO, "fibra_vegetal",
			700),
		inimigoLinha("javali_bravo", "clareira", false, 22, 7, 1, 16, 5, Comportamento.INVESTIDA, "pele_curtida",
			600),
		inimigoLinha("guardiao_clareira", "clareira", true, 60, 8, 2, 60, 25, Comportamento.REGENERADOR,
			"broto_radiante", 1000),
		inimigoLinha("lobo_cinzento", "bosque", false, 30, 9, 2, 24, 8, Comportamento.FURIA, "pele_curtida", 650),
		inimigoLinha("aranha_teia", "bosque", false, 26, 8, 1, 22, 7, Comportamento.VENENOSO, "teia_seda", 650),
		inimigoLinha("loba_alfa", "bosque", true, 130, 14, 4, 130, 60, Comportamento.FURIA, "juba_alfa", 1000),
		inimigoLinha("esqueleto_guardiao", "ruinas", false, 44, 14, 5, 36, 12, Comportamento.BASICO, "osso_antigo",
			650),
		inimigoLinha("espectro_faminto", "ruinas", false, 36, 16, 2, 34, 12, Comportamento.ESQUIVO,
			"essencia_arcana", 600),
		inimigoLinha("golem_escoria", "ruinas", true, 200, 22, 9, 240, 120, Comportamento.INVESTIDA,
			"nucleo_golem", 1000),
		inimigoLinha("constructo_falho", "forja", false, 60, 20, 9, 55, 22, Comportamento.REGENERADOR,
			"lingote_escoria", 650),
		inimigoLinha("demonio_brasa", "forja", false, 54, 22, 6, 58, 26, Comportamento.FURIA, "nucleo_brasa", 650),
		inimigoLinha("senhor_forja", "forja", true, 300, 28, 12, 450, 250, Comportamento.VENENOSO, "coracao_forja",
			1000));

	private static final List<ZonaDef> ZONAS = List.of(
		new ZonaDef("clareira", null, "guardiao_clareira", List.of("slime_verde", "javali_bravo")),
		new ZonaDef("bosque", "guardiao_clareira", "loba_alfa", List.of("lobo_cinzento", "aranha_teia")),
		new ZonaDef("ruinas", "loba_alfa", "golem_escoria", List.of("esqueleto_guardiao", "espectro_faminto")),
		new ZonaDef("forja", "golem_escoria", "senhor_forja", List.of("constructo_falho", "demonio_brasa")));

	private static final List<MissaoDef> MISSOES = List.of(
		new MissaoDef("principal_guardiao", "principal", "chefe", "guardiao_clareira", 1, 30, "pocao_pequena", 1),
		new MissaoDef("principal_loba", "principal", "chefe", "loba_alfa", 1, 60, "pocao_media", 1),
		new MissaoDef("principal_golem", "principal", "chefe", "golem_escoria", 1, 100, "tonico_mana", 1),
		new MissaoDef("principal_senhor", "principal", "chefe", "senhor_forja", 1, 180, "pocao_media", 1),
		new MissaoDef("secundaria_cacada", "secundaria", "abates", "", 5, 25, null, 0),
		new MissaoDef("secundaria_artesao", "secundaria", "crafts", "", 1, 20, null, 0),
		new MissaoDef("secundaria_veterano", "secundaria", "nivel", "", 5, 40, null, 0));

	private static final List<ConquistaDef> CONQUISTAS = List.of(
		new ConquistaDef("conquista_guardiao", "guardiao_clareira", 2_000L),
		new ConquistaDef("conquista_loba", "loba_alfa", 2_000L),
		new ConquistaDef("conquista_golem", "golem_escoria", 2_000L),
		new ConquistaDef("conquista_senhor", "senhor_forja", 3_000L));

	private static final List<ReceitaDef> RECEITAS = List.of(
		new ReceitaDef("receita_cota_malha", "cota_malha", 25, List.of(new MaterialDef("pele_curtida", 2),
			new MaterialDef("teia_seda", 1))),
		new ReceitaDef("receita_adagas_sombrias", "adagas_sombrias", 30,
			List.of(new MaterialDef("osso_antigo", 1), new MaterialDef("teia_seda", 1))),
		new ReceitaDef("receita_cajado_arcano", "cajado_arcano", 30,
			List.of(new MaterialDef("essencia_arcana", 1), new MaterialDef("osso_antigo", 1))),
		new ReceitaDef("receita_amuleto_faisca", "amuleto_faisca", 20,
			List.of(new MaterialDef("essencia_arcana", 1), new MaterialDef("broto_radiante", 1))),
		new ReceitaDef("receita_pocao_grande", "pocao_grande", 15,
			List.of(new MaterialDef("nucleo_brasa", 1), new MaterialDef("essencia_arcana", 1))),
		new ReceitaDef("receita_armadura_forjada", "armadura_forjada", 40,
			List.of(new MaterialDef("lingote_escoria", 2), new MaterialDef("nucleo_golem", 1))),
		new ReceitaDef("receita_lamina_forjada", "lamina_forjada", 40,
			List.of(new MaterialDef("lingote_escoria", 2), new MaterialDef("nucleo_brasa", 1))));

	private static final Map<String, ClasseDef> CLASSES_POR_ID = indexar(CLASSES, ClasseDef::id);
	private static final Map<String, HabilidadeDef> HABILIDADES_POR_ID = indexar(HABILIDADES, HabilidadeDef::id);
	private static final Map<String, ItemDef> ITENS_POR_ID = indexar(ITENS, ItemDef::id);
	private static final Map<String, InimigoDef> INIMIGOS = indexarInimigos();
	private static final Map<String, ZonaDef> ZONAS_POR_ID = indexar(ZONAS, ZonaDef::id);
	private static final Map<String, MissaoDef> MISSOES_POR_ID = indexar(MISSOES, MissaoDef::id);
	private static final Map<String, ConquistaDef> CONQUISTAS_POR_ID = indexar(CONQUISTAS, ConquistaDef::id);
	private static final Map<String, ReceitaDef> RECEITAS_POR_ID = indexar(RECEITAS, ReceitaDef::id);

	private static <T> Map<String, T> indexar(List<T> itens, java.util.function.Function<T, String> chave) {
		Map<String, T> mapa = new LinkedHashMap<>();
		for (T item : itens) {
			mapa.put(chave.apply(item), item);
		}
		return Map.copyOf(mapa);
	}

	private static Map<String, InimigoDef> indexarInimigos() {
		Map<String, InimigoDef> mapa = new LinkedHashMap<>();
		for (InimigoLinha linha : INIMIGOS_LINHAS) {
			mapa.put(linha.id(), new InimigoDef(linha.id(), linha.zonaId(), linha.chefe(), linha.hp(), linha.ataque(),
				linha.defesa(), linha.xp(), linha.ouro(), linha.comportamento(), linha.dropId(), linha.dropChance()));
		}
		return Map.copyOf(mapa);
	}

	public static List<ClasseDef> classes() {
		return CLASSES;
	}

	public static Optional<ClasseDef> classe(String id) {
		return id == null ? Optional.empty() : Optional.ofNullable(CLASSES_POR_ID.get(id.trim()));
	}

	public static Optional<HabilidadeDef> habilidade(String id) {
		return id == null ? Optional.empty() : Optional.ofNullable(HABILIDADES_POR_ID.get(id.trim()));
	}

	public static HabilidadeDef habilidadeDaClasse(ClasseDef classe) {
		return HABILIDADES_POR_ID.get(classe.habilidadeId());
	}

	public static List<ItemDef> itens() {
		return ITENS;
	}

	public static Optional<ItemDef> item(String id) {
		return id == null ? Optional.empty() : Optional.ofNullable(ITENS_POR_ID.get(id.trim()));
	}

	public static List<ItemDef> loja() {
		return ITENS.stream().filter(item -> item.precoOuro() > 0).toList();
	}

	public static List<InimigoDef> inimigos() {
		return List.copyOf(INIMIGOS.values());
	}

	public static Optional<InimigoDef> inimigo(String id) {
		return id == null ? Optional.empty() : Optional.ofNullable(INIMIGOS.get(id.trim()));
	}

	public static List<ZonaDef> zonas() {
		return ZONAS;
	}

	public static Optional<ZonaDef> zona(String id) {
		return id == null ? Optional.empty() : Optional.ofNullable(ZONAS_POR_ID.get(id.trim()));
	}

	public static List<MissaoDef> missoes() {
		return MISSOES;
	}

	public static Optional<MissaoDef> missao(String id) {
		return id == null ? Optional.empty() : Optional.ofNullable(MISSOES_POR_ID.get(id.trim()));
	}

	public static List<ConquistaDef> conquistas() {
		return CONQUISTAS;
	}

	public static Optional<ConquistaDef> conquista(String id) {
		return id == null ? Optional.empty() : Optional.ofNullable(CONQUISTAS_POR_ID.get(id.trim()));
	}

	public static List<ReceitaDef> receitas() {
		return RECEITAS;
	}

	public static Optional<ReceitaDef> receita(String id) {
		return id == null ? Optional.empty() : Optional.ofNullable(RECEITAS_POR_ID.get(id.trim()));
	}

	public static boolean zonaDesbloqueada(ZonaDef zona, java.util.Set<String> chefesDerrotados) {
		return zona.requisitoChefeId() == null || chefesDerrotados.contains(zona.requisitoChefeId());
	}

	public static long xpNecessario(int nivel) {
		return 40L + (long) (Math.max(1, nivel) - 1) * 35L;
	}

	/** Dano físico: ataque × multiplicador menos a defesa, mínimo 1. */
	public static long danoFisico(long ataque, long defesa, double multiplicador) {
		return Math.max(1L, Math.round(ataque * multiplicador) - defesa);
	}

	/** Dano da habilidade da classe: cada classe tem uma fórmula e uma regra própria. */
	public static long danoHabilidade(ClasseDef classe, int nivel, long ataque, long defesaInimiga, int intelecto,
			int agilidade) {
		return switch (classe.id()) {
			case "guerreiro" -> danoFisico(ataque, defesaInimiga, 1.8);
			case "arcanista" -> Math.max(1L, Math.round((intelecto * 2L + nivel) * 1.3));
			case "ladino" -> Math.max(1L, Math.round(ataque * 1.3) + agilidade - defesaInimiga / 2L);
			default -> Math.max(1L, ataque - defesaInimiga);
		};
	}

	/** Habilidade arcana ignora defesa e esquiva; as demais podem ser esquivadas. */
	public static boolean habilidadeIgnoraEsquiva(ClasseDef classe) {
		return "arcanista".equals(classe.id());
	}

	public static boolean habilidadePodeCritar(ClasseDef classe) {
		return !"arcanista".equals(classe.id());
	}

	public static long danoInimigo(long ataqueInimigo, long defesaJogador, double multiplicador, boolean defendeu) {
		long dano = Math.max(1L, Math.round(ataqueInimigo * multiplicador) - defesaJogador);
		if (defendeu) {
			dano = Math.max(1L, Math.round(dano * DEFESA_REDUCAO_PERCENT / 100.0));
		}
		return dano;
	}

	public static long curaRegenerador(long hpMax) {
		return Math.max(1L, hpMax / 10L);
	}

	public static boolean enfurecido(Comportamento comportamento, long hp, long hpMax) {
		return comportamento == Comportamento.FURIA && hpMax > 0 && hp * 2 <= hpMax;
	}

	/** Intenção do próximo turno do inimigo (o cliente mostra e o jogador decide com ela). */
	public static String intencao(Comportamento comportamento, int proximoTurno) {
		return switch (comportamento) {
			case INVESTIDA -> proximoTurno % 3 == 2 ? "carregando"
					: proximoTurno % 3 == 0 ? "golpe_pesado" : "ataque";
			case REGENERADOR -> proximoTurno % 3 == 0 ? "curando" : "ataque";
			case VENENOSO -> proximoTurno % 2 == 0 ? "veneno" : "ataque";
			default -> "ataque";
		};
	}
}
