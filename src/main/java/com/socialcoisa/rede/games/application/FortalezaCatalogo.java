package com.socialcoisa.rede.games.application;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Catálogo e curvas da Última Fortaleza (tower defense persistente 19): 3 mapas com caminhos
 * próprios, 3 dificuldades, 4 torres com melhorias e 2 especializações cada (dano único, área,
 * controle/lentidão e suporte/amplificação), 6 inimigos comuns com resistências/comportamentos e
 * 3 chefes, além do desafio diário especial. Ouro de partida é recurso interno do jogo; Faíscas
 * só saem pelas conquistas e pelo prêmio do desafio, pelo orçamento oficial de emissão.
 */
public final class FortalezaCatalogo {

	public static final int SCHEMA = 1;
	public static final int COLUNAS = 9;
	public static final int LINHAS = 9;
	public static final int PASSOS_CENTI = 100;
	public static final int MAX_TICKS = 8000;
	public static final int MAX_TORRES = 40;
	public static final long MAX_OURO = 1_000_000L;
	public static final long DESAFIO_ENTRADA_MF = 1_000L;
	public static final long DESAFIO_PREMIO_MF = 2_000L;
	public static final int DESAFIO_ONDAS = 8;
	public static final int DESAFIO_VIDA = 20;
	public static final int DESAFIO_OURO = 180;
	public static final String DESAFIO_MAPA = "serpentina";
	public static final String DESAFIO_DIFICULDADE = "normal";
	public static final int VENDA_PERCENT = 60;
	public static final int MAX_EVENTOS_ONDA = 300;

	private FortalezaCatalogo() {
	}

	public record Celula(int x, int y) {
	}

	public record Mapa(String id, int ondas, int vidaBase, int ouroBase, List<Celula> caminho) {

		public int comprimentoCenti() {
			return (caminho.size() - 1) * PASSOS_CENTI;
		}

		public boolean noCaminho(int x, int y) {
			for (Celula celula : caminho) {
				if (celula.x() == x && celula.y() == y) {
					return true;
				}
			}
			return false;
		}
	}

	public enum Dificuldade {
		FACIL("facil", 5, 120, 80, 90, 110),
		NORMAL("normal", 0, 100, 100, 100, 100),
		DIFICIL("dificil", -4, 90, 135, 110, 90);

		private final String id;
		private final int vidaBonus;
		private final int ouroPercent;
		private final int hpPercent;
		private final int velocidadePercent;
		private final int recompensaPercent;

		Dificuldade(String id, int vidaBonus, int ouroPercent, int hpPercent, int velocidadePercent,
				int recompensaPercent) {
			this.id = id;
			this.vidaBonus = vidaBonus;
			this.ouroPercent = ouroPercent;
			this.hpPercent = hpPercent;
			this.velocidadePercent = velocidadePercent;
			this.recompensaPercent = recompensaPercent;
		}

		public String id() {
			return id;
		}

		static Optional<Dificuldade> porId(String id) {
			if (id == null) {
				return Optional.empty();
			}
			String alvo = id.trim();
			for (Dificuldade dificuldade : values()) {
				if (dificuldade.id.equals(alvo)) {
					return Optional.of(dificuldade);
				}
			}
			return Optional.empty();
		}
	}

	public enum TipoDano {
		FISICO, MAGICO, SUPORTE
	}

	public record EspecDef(String id, String torreId, long custo, int danoPercent, int cadenciaPercent,
			int alcanceBonus, int areaBonus, int slowPercent, int slowTicks, int bonusDanoPercent,
			int bonusCadenciaPercent) {
	}

	public record TorreDef(String id, long custo, TipoDano tipoDano, long[] custoMelhorias,
			long custoEspecializacao, int[] dano, int[] cadencia, int[] alcance, int[] area,
			int[] slowPercent, int[] slowTicks, int[] bonusDanoPercent, int[] bonusCadenciaPercent,
			List<EspecDef> especializacoes) {

		public int nivelMaximo() {
			return dano.length;
		}

		public long custoMelhoria(int nivelAtual) {
			if (nivelAtual < 1 || nivelAtual >= nivelMaximo()) {
				return 0L;
			}
			return custoMelhorias[nivelAtual - 1];
		}

		public Optional<EspecDef> especializacao(String id) {
			if (id == null) {
				return Optional.empty();
			}
			for (EspecDef espec : especializacoes) {
				if (espec.id().equals(id.trim())) {
					return Optional.of(espec);
				}
			}
			return Optional.empty();
		}
	}

	public record StatsTorre(String tipo, TipoDano tipoDano, long dano, int cadencia, int alcance, int area,
			int slowPercent, int slowTicks, int bonusDanoPercent, int bonusCadenciaPercent) {
	}

	public record InimigoDef(String id, long hp, int velocidade, int resFisica, int resMagica, long recompensa,
			int pontuacao, int peso, boolean chefe, boolean imuneLentidao, int curaValor,
			int curaIntervaloTicks, int curaRaio, int invocaEmMetadePercent, String invocaId, int invocaQtd) {
	}

	public record Spawn(int tick, String inimigoId) {
	}

	public record ConquistaDef(String id, long recompensaMf) {
	}

	public record MapaDef(String id, int ondas, int vidaBase, int ouroBase, String chefeId) {
	}

	private static List<Celula> caminho(int... pares) {
		List<Celula> celulas = new ArrayList<>();
		for (int i = 0; i + 1 < pares.length; i += 2) {
			celulas.add(new Celula(pares[i], pares[i + 1]));
		}
		return List.copyOf(celulas);
	}

	private static EspecDef espec(String id, String torreId, long custo, int danoPercent, int cadenciaPercent,
			int alcanceBonus, int areaBonus, int slowPercent, int slowTicks, int bonusDanoPercent,
			int bonusCadenciaPercent) {
		return new EspecDef(id, torreId, custo, danoPercent, cadenciaPercent, alcanceBonus, areaBonus,
			slowPercent, slowTicks, bonusDanoPercent, bonusCadenciaPercent);
	}

	private static EspecDef especDano(String id, String torreId, long custo, int danoPercent,
			int cadenciaPercent, int alcanceBonus, int areaBonus) {
		return espec(id, torreId, custo, danoPercent, cadenciaPercent, alcanceBonus, areaBonus, -1, -1, 0, 0);
	}

	private static TorreDef torre(String id, long custo, TipoDano tipoDano, long[] custoMelhorias,
			long custoEspecializacao, int[] dano, int[] cadencia, int[] alcance, int[] area,
			int[] slowPercent, int[] slowTicks, int[] bonusDanoPercent, int[] bonusCadenciaPercent,
			EspecDef... especs) {
		return new TorreDef(id, custo, tipoDano, custoMelhorias, custoEspecializacao, dano, cadencia,
			alcance, area, slowPercent, slowTicks, bonusDanoPercent, bonusCadenciaPercent,
			List.of(especs));
	}

	private static InimigoDef inimigo(String id, long hp, int velocidade, int resFisica, int resMagica,
			long recompensa, int pontuacao, int peso) {
		return new InimigoDef(id, hp, velocidade, resFisica, resMagica, recompensa, pontuacao, peso, false,
			false, 0, 0, 0, 0, null, 0);
	}

	private static final List<Mapa> MAPAS = List.of(
		new Mapa("vau_do_rio", 12, 20, 120, caminho(
			0, 1, 1, 1, 2, 1, 3, 1, 3, 2, 3, 3, 3, 4, 3, 5, 2, 5, 1, 5, 1, 6, 1, 7, 2, 7, 3, 7, 4, 7, 5, 7,
			5, 6, 5, 5, 5, 4, 5, 3, 5, 2, 5, 1, 6, 1, 7, 1, 8, 1)),
		new Mapa("serpentina", 14, 18, 130, caminho(
			0, 0, 1, 0, 2, 0, 3, 0, 4, 0, 5, 0, 6, 0, 6, 1, 6, 2, 5, 2, 4, 2, 3, 2, 2, 2, 2, 3, 2, 4, 3, 4,
			4, 4, 5, 4, 6, 4, 7, 4, 8, 4, 8, 5, 8, 6, 7, 6, 6, 6, 5, 6, 4, 6, 3, 6, 2, 6, 2, 7, 2, 8, 3, 8,
			4, 8, 5, 8, 6, 8, 7, 8, 8, 8)),
		new Mapa("ultima_muralha", 15, 16, 140, caminho(
			0, 4, 1, 4, 2, 4, 3, 4, 4, 4, 4, 3, 4, 2, 4, 1, 4, 0, 5, 0, 6, 0, 7, 0, 8, 0, 8, 1, 8, 2, 8, 3,
			8, 4, 8, 5, 8, 6, 7, 6, 6, 6, 5, 6, 4, 6, 3, 6, 2, 6, 1, 6, 0, 6, 0, 7, 0, 8)));

	private static final List<String> CHEFES_POR_MAPA = List.of("chefe_capitao", "chefe_colosso",
		"chefe_arquimago");

	private static final List<TorreDef> TORRES = List.of(
		torre("arqueira", 50, TipoDano.FISICO, new long[] { 45, 70 }, 85,
			new int[] { 14, 19, 25 }, new int[] { 8, 8, 7 }, new int[] { 26, 27, 28 }, new int[] { 0, 0, 0 },
			new int[] { 0, 0, 0 }, new int[] { 0, 0, 0 }, new int[] { 0, 0, 0 }, new int[] { 0, 0, 0 },
			especDano("arqueira_precisa", "arqueira", 85, 160, 100, 4, 0),
			especDano("arqueira_rajada", "arqueira", 85, 80, 57, -1, 0)),
		torre("morteiro", 80, TipoDano.FISICO, new long[] { 65, 95 }, 110,
			new int[] { 26, 34, 44 }, new int[] { 20, 20, 19 }, new int[] { 34, 35, 36 },
			new int[] { 12, 12, 13 }, new int[] { 0, 0, 0 }, new int[] { 0, 0, 0 }, new int[] { 0, 0, 0 },
			new int[] { 0, 0, 0 },
			especDano("morteiro_metralha", "morteiro", 110, 115, 95, 0, 4),
			especDano("morteiro_pesado", "morteiro", 110, 170, 137, 1, 1)),
		torre("gelo", 60, TipoDano.MAGICO, new long[] { 50, 75 }, 95,
			new int[] { 6, 9, 12 }, new int[] { 14, 13, 12 }, new int[] { 28, 29, 30 }, new int[] { 14, 15, 16 },
			new int[] { 35, 40, 45 }, new int[] { 20, 20, 20 }, new int[] { 0, 0, 0 }, new int[] { 0, 0, 0 },
			espec("gelo_permafrost", "gelo", 95, 100, 100, 0, 1, 60, 26, 0, 0),
			espec("gelo_fragmentos", "gelo", 95, 230, 90, 0, -1, -1, -1, 0, 0)),
		torre("estandarte", 70, TipoDano.SUPORTE, new long[] { 55, 80 }, 100,
			new int[] { 0, 0, 0 }, new int[] { 0, 0, 0 }, new int[] { 25, 27, 30 }, new int[] { 0, 0, 0 },
			new int[] { 0, 0, 0 }, new int[] { 0, 0, 0 }, new int[] { 20, 28, 36 }, new int[] { 0, 0, 0 },
			espec("estandarte_guerra", "estandarte", 100, 100, 100, 0, 0, -1, -1, 55, 0),
			espec("estandarte_tambor", "estandarte", 100, 100, 100, 0, 0, -1, -1, 25, 25)));

	private static final List<InimigoDef> INIMIGOS = List.of(
		inimigo("batedor", 45, 30, 0, 0, 5, 10, 1),
		inimigo("soldado", 90, 20, 15, 10, 8, 15, 2),
		inimigo("espectral", 110, 24, 70, 0, 13, 22, 2),
		inimigo("blindado", 160, 13, 60, 0, 14, 25, 3),
		new InimigoDef("curandeiro", 120, 16, 20, 20, 15, 25, 3, false, false, 10, 12, 180, 0, null, 0),
		inimigo("brutamontes", 260, 12, 30, 30, 22, 40, 4),
		new InimigoDef("chefe_capitao", 900, 14, 25, 15, 60, 150, 0, true, false, 0, 0, 0, 50, "batedor", 2),
		new InimigoDef("chefe_colosso", 1600, 10, 60, 10, 80, 200, 0, true, true, 0, 0, 0, 0, null, 0),
		new InimigoDef("chefe_arquimago", 1300, 13, 15, 55, 75, 180, 0, true, false, 14, 10, 200, 0, null, 0));

	private static final List<ConquistaDef> CONQUISTAS = List.of(
		new ConquistaDef("conquista_onda_10", 1_000L),
		new ConquistaDef("conquista_vitoria_vau", 2_000L),
		new ConquistaDef("conquista_vitoria_serpentina", 2_000L),
		new ConquistaDef("conquista_vitoria_muralha", 2_000L),
		new ConquistaDef("conquista_lenda", 1_000L));

	private static final List<MapaDef> MAPAS_DEF = List.of(
		new MapaDef("vau_do_rio", 12, 20, 120, "chefe_capitao"),
		new MapaDef("serpentina", 14, 18, 130, "chefe_colosso"),
		new MapaDef("ultima_muralha", 15, 16, 140, "chefe_arquimago"));

	public static List<Mapa> mapas() {
		return MAPAS;
	}

	public static Optional<Mapa> mapa(String id) {
		if (id == null) {
			return Optional.empty();
		}
		String alvo = id.trim();
		for (Mapa mapa : MAPAS) {
			if (mapa.id().equals(alvo)) {
				return Optional.of(mapa);
			}
		}
		return Optional.empty();
	}

	public static String chefeDoMapa(String mapaId) {
		for (int i = 0; i < MAPAS.size(); i++) {
			if (MAPAS.get(i).id().equals(mapaId)) {
				return CHEFES_POR_MAPA.get(i);
			}
		}
		return null;
	}

	public static List<TorreDef> torres() {
		return TORRES;
	}

	public static Optional<TorreDef> torre(String id) {
		if (id == null) {
			return Optional.empty();
		}
		String alvo = id.trim();
		for (TorreDef torre : TORRES) {
			if (torre.id().equals(alvo)) {
				return Optional.of(torre);
			}
		}
		return Optional.empty();
	}

	public static List<InimigoDef> inimigos() {
		return INIMIGOS;
	}

	public static Optional<InimigoDef> inimigo(String id) {
		if (id == null) {
			return Optional.empty();
		}
		String alvo = id.trim();
		for (InimigoDef inimigo : INIMIGOS) {
			if (inimigo.id().equals(alvo)) {
				return Optional.of(inimigo);
			}
		}
		return Optional.empty();
	}

	public static List<ConquistaDef> conquistas() {
		return CONQUISTAS;
	}

	public static Optional<ConquistaDef> conquista(String id) {
		if (id == null) {
			return Optional.empty();
		}
		String alvo = id.trim();
		for (ConquistaDef conquista : CONQUISTAS) {
			if (conquista.id().equals(alvo)) {
				return Optional.of(conquista);
			}
		}
		return Optional.empty();
	}

	public static List<MapaDef> mapasDef() {
		return MAPAS_DEF;
	}

	public static StatsTorre statsTorre(TorreDef def, int nivel, String especId) {
		int indice = Math.max(0, Math.min(def.nivelMaximo() - 1, nivel - 1));
		long dano = def.dano()[indice];
		int cadencia = def.cadencia()[indice];
		int alcance = def.alcance()[indice];
		int area = def.area()[indice];
		int slowPercent = def.slowPercent()[indice];
		int slowTicks = def.slowTicks()[indice];
		int bonusDano = def.bonusDanoPercent()[indice];
		int bonusCadencia = def.bonusCadenciaPercent()[indice];
		Optional<EspecDef> especOpt = def.especializacao(especId);
		if (especOpt.isPresent()) {
			EspecDef espec = especOpt.get();
			if (def.tipoDano() == TipoDano.SUPORTE) {
				bonusDano = espec.bonusDanoPercent();
				bonusCadencia = espec.bonusCadenciaPercent();
			}
			else {
				dano = Math.max(1L, dano * espec.danoPercent() / 100L);
				cadencia = Math.max(2, cadencia * espec.cadenciaPercent() / 100);
				alcance = Math.max(1, alcance + espec.alcanceBonus());
				area = Math.max(0, area + espec.areaBonus());
				if (espec.slowPercent() >= 0) {
					slowPercent = espec.slowPercent();
				}
				if (espec.slowTicks() >= 0) {
					slowTicks = espec.slowTicks();
				}
			}
		}
		return new StatsTorre(def.id(), def.tipoDano(), dano, Math.max(2, cadencia), Math.max(1, alcance),
			Math.max(0, area), slowPercent, slowTicks, bonusDano, bonusCadencia);
	}

	public static long valorVenda(TorreDef def, int nivel, String especId) {
		long total = def.custo();
		for (int n = 1; n < nivel; n++) {
			total += def.custoMelhoria(n);
		}
		if (especId != null) {
			total += def.especializacao(especId).map(EspecDef::custo).orElse(0L);
		}
		return total * VENDA_PERCENT / 100L;
	}

	public static int hpPercentOnda(int onda) {
		return 100 + Math.min(80, Math.max(0, onda - 1) * 5);
	}

	public static long hpInicial(InimigoDef def, int onda, Dificuldade dificuldade) {
		long escala = (long) hpPercentOnda(onda) * dificuldade.hpPercent / 100L;
		return Math.max(1L, def.hp() * escala / 100L);
	}

	public static int velocidadeInicial(InimigoDef def, Dificuldade dificuldade) {
		return Math.max(1, def.velocidade() * dificuldade.velocidadePercent / 100);
	}

	public static long recompensaInicial(InimigoDef def, Dificuldade dificuldade) {
		return Math.max(1L, def.recompensa() * dificuldade.recompensaPercent / 100L);
	}

	/** Peso do inimigo no orçamento da onda (0 para chefes, que entram à parte). */
	public static int peso(InimigoDef def) {
		return def.peso();
	}

	/** Gera a composição determinística de uma onda (mesmo mapa/dificuldade/onda/seed). */
	public static List<Spawn> gerarOnda(String mapaId, String dificuldadeId, int onda, long seed,
			int ondasTotais) {
		Mapa mapa = mapa(mapaId).orElseThrow();
		boolean ultima = onda >= ondasTotais;
		List<Spawn> spawns = new ArrayList<>();
		long estado = seed ^ ((long) onda * 0x9E3779B97F4A7C15L) ^ ((long) mapaId.hashCode() << 32)
			^ (long) dificuldadeId.hashCode();
		if (estado == 0L) {
			estado = 0x2545F4914F6CDD1DL;
		}
		List<InimigoDef> disponiveis = new ArrayList<>();
		for (InimigoDef def : INIMIGOS) {
			if (!def.chefe() && desbloqueado(def.id(), onda)) {
				disponiveis.add(def);
			}
		}
		int orcamento = ultima ? 6 + onda : 3 + onda * 2 + onda / 3;
		int intervalo = Math.max(6, 18 - onda);
		int tick = 5;
		while (orcamento > 0) {
			List<InimigoDef> candidatos = new ArrayList<>();
			for (InimigoDef def : disponiveis) {
				if (def.peso() <= orcamento) {
					candidatos.add(def);
				}
			}
			if (candidatos.isEmpty()) {
				break;
			}
			estado = estado * 6364136223846793005L + 1442695040888963407L;
			InimigoDef escolhido = candidatos.get((int) Math.floorMod(estado >>> 33, candidatos.size()));
			spawns.add(new Spawn(tick, escolhido.id()));
			orcamento -= escolhido.peso();
			estado = estado * 6364136223846793005L + 1442695040888963407L;
			int jitter = (int) Math.floorMod(estado >>> 33, 4);
			tick += intervalo + jitter;
		}
		if (ultima) {
			String chefe = chefeDoMapa(mapa.id());
			int tickChefe = tick + 20;
			spawns.add(new Spawn(tickChefe, chefe));
		}
		return spawns;
	}

	private static boolean desbloqueado(String inimigoId, int onda) {
		return switch (inimigoId) {
			case "batedor" -> onda >= 1;
			case "soldado" -> onda >= 2;
			case "espectral" -> onda >= 3;
			case "blindado" -> onda >= 4;
			case "curandeiro" -> onda >= 5;
			case "brutamontes" -> onda >= 7;
			default -> false;
		};
	}

	/** Semente determinística do desafio diário (mesma para todas as contas no dia). */
	public static long seedDesafio(String dia) {
		long x = dia.hashCode() ^ 0x9E3779B97F4A7C15L;
		x ^= (x >>> 33);
		x *= 0xFF51AFD7ED558CCDL;
		x ^= (x >>> 33);
		return x == 0L ? 0x2545F4914F6CDD1DL : x;
	}

	public static int vidaInicial(Mapa mapa, Dificuldade dificuldade) {
		return Math.max(1, mapa.vidaBase() + dificuldade.vidaBonus);
	}

	public static long ouroInicial(Mapa mapa, Dificuldade dificuldade) {
		return mapa.ouroBase() * dificuldade.ouroPercent / 100L;
	}
}
