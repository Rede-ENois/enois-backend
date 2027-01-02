package com.socialcoisa.rede.games.application;

import static com.socialcoisa.rede.games.application.CronicasCatalogo.ALVO_DIARIA_ABATES;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.APOSTA_MINIMA_OURO;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.ARMA_INICIAL;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.CRITICO_MULT_PERCENT;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.DEFENDER_MP_GANHO;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.DIARIA_RECOMPENSA_MF;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.ESQUIVA_INIMIGA_PERCENT;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.ITEM_INICIAL;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.ITEM_INICIAL_QTD;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.MAX_APOSTA_OURO;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.MAX_ATRIBUTO;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.MAX_ITENS;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.MAX_NIVEL;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.MAX_OURO;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.MAX_PILHA;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.OURO_INICIAL;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.PASSOS_EXPEDICAO;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.SCHEMA;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.VENENO_DANO;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.VENENO_TURNOS;
import static com.socialcoisa.rede.games.application.CronicasCatalogo.zonaDesbloqueada;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.ToLongFunction;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.games.application.CronicasCatalogo.ClasseDef;
import com.socialcoisa.rede.games.application.CronicasCatalogo.Comportamento;
import com.socialcoisa.rede.games.application.CronicasCatalogo.ConquistaDef;
import com.socialcoisa.rede.games.application.CronicasCatalogo.HabilidadeDef;
import com.socialcoisa.rede.games.application.CronicasCatalogo.InimigoDef;
import com.socialcoisa.rede.games.application.CronicasCatalogo.ItemDef;
import com.socialcoisa.rede.games.application.CronicasCatalogo.MissaoDef;
import com.socialcoisa.rede.games.application.CronicasCatalogo.ReceitaDef;
import com.socialcoisa.rede.games.application.CronicasCatalogo.TipoItem;
import com.socialcoisa.rede.games.application.CronicasCatalogo.ZonaDef;
import com.socialcoisa.rede.games.application.ExperienciaPersistentStateService.StateView;
import com.socialcoisa.rede.games.domain.ExperienciaPersistente;
import com.socialcoisa.rede.shared.web.ApiException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Crônicas de Énóis (Minigames 2.0, jogo 18): RPG de aventura persistente com combate por turnos
 * resolvido no servidor. Classe, atributos, XP/nível, inventário/equipamento, forja, missões,
 * expedições por zona com chefes de comportamento próprio e risco opcional em ouro interno
 * (nunca em Faíscas, sempre confirmado antes). Faíscas só saem pelas conquistas de chefe e pela
 * caçada diária, pelo orçamento oficial de emissão ({@link ExperienciaEmissionService}).
 */
@Service
public class CronicasRpgService {

	private static final ZoneId ZONE = ExperienciaEmissionService.ZONE;
	private static final Set<String> ATRIBUTOS = Set.of("forca", "agilidade", "intelecto", "vitalidade");
	private static final Set<String> SLOTS = Set.of("arma", "armadura", "acessorio");

	public record AtributosView(int forca, int agilidade, int intelecto, int vitalidade) {
	}

	public record EquipamentoView(String arma, String armadura, String acessorio) {
	}

	public record ItemQtdView(String id, int qtd) {
	}

	public record HabilidadeView(String id, int custoMp) {
	}

	public record ZonaView(String id, boolean desbloqueada, boolean chefeDerrotado, String requisitoChefeId,
			String chefeId) {
	}

	public record InimigoView(String id, long hp, long hpMax, long ataque, long defesa, String comportamento,
			String intencao, int turno, boolean enfurecido, boolean esquivo) {
	}

	public record ExpedicaoView(String zona, int passo, int totalPassos, boolean chefe, long apostaOuro,
			InimigoView inimigo) {
	}

	public record VenenoView(int turnos, long dano) {
	}

	public record MissaoView(String id, String tipo, int progresso, int alvo, boolean concluida,
			boolean resgatada, long recompensaOuro, String recompensaItemId, int recompensaItemQtd) {
	}

	public record ConquistaView(String id, long recompensaMf, boolean alcancada, boolean resgatada) {
	}

	public record ReceitaView(String id, String itemId, long ouro, List<ItemQtdView> materiais,
			boolean disponivel) {
	}

	public record LojaItemView(String id, long precoOuro) {
	}

	public record DiariaView(String dia, int abates, int alvo, boolean concluida, boolean resgatada,
			long recompensaMf) {
	}

	public record EventoView(String tipo, String alvo, long valor, long valorSecundario, boolean critico,
			boolean esquiva, String ref) {
	}

	public record CronicasView(String game, int version, long servidorEm, String classe, boolean iniciado,
			int nivel, int nivelMax, long xp, long xpProximo, int pontosAtributo, AtributosView atributos,
			long hp, long hpMax, long mp, long mpMax, long ataque, long defesa, int criticoPercent,
			int esquivaPercent, long ouro, EquipamentoView equipamento, List<ItemQtdView> inventario,
			List<HabilidadeView> habilidades, List<ZonaView> zonas, ExpedicaoView expedicao, VenenoView veneno,
			List<MissaoView> missoes, List<ConquistaView> conquistas, List<ReceitaView> receitas,
			List<LojaItemView> loja, DiariaView diaria, List<EventoView> log) {
	}

	public record ResgateMissaoResult(boolean alreadyGranted, long ouroGanho, String itemId, int itemQtd,
			CronicasView cronicas) {
	}

	public record ResgateEmissaoResult(long amountMf, boolean alreadyGranted, CronicasView cronicas) {
	}

	private static final class Expedicao {
		String zona;
		int passo;
		long apostaOuro;
		String inimigoId;
		long inimigoHp;
		int inimigoTurno;
	}

	private static final class Estado {
		String classe;
		int nivel = 1;
		long xp;
		int pontosAtributo;
		int forca;
		int agilidade;
		int intelecto;
		int vitalidade;
		long hp;
		long mp;
		long ouro;
		String arma;
		String armadura;
		String acessorio;
		final Map<String, Integer> inventario = new LinkedHashMap<>();
		final Set<String> chefesDerrotados = new LinkedHashSet<>();
		long abates;
		long crafts;
		long abatesDia;
		String dia = "";
		boolean diariaResgatada;
		final Set<String> missoesResgatadas = new LinkedHashSet<>();
		final Set<String> conquistasResgatadas = new LinkedHashSet<>();
		Expedicao expedicao;
		int venenoTurnos;
		long venenoDano;
		long rngEstado;
		long derrotas;
	}

	private record Sessao(Estado estado, int version) {
	}

	private final ExperienciaPersistentStateService states;
	private final ExperienciaEmissionService emissions;
	private final ObjectMapper mapper;
	private final Clock clock;

	public CronicasRpgService(ExperienciaPersistentStateService states, ExperienciaEmissionService emissions,
			ObjectMapper mapper, Clock clock) {
		this.states = states;
		this.emissions = emissions;
		this.mapper = mapper;
		this.clock = clock;
	}

	/** Leitura do estado; a primeira leitura cria o documento (versão 1) ainda sem classe. */
	@Transactional
	public CronicasView estado(String userId) {
		Instant now = clock.instant();
		String hoje = hoje(now);
		StateView salvo = states.get(userId, ExperienciaPersistente.CRONICAS);
		Estado e = carregar(userId, salvo.state(), now, hoje);
		int versao = salvo.version();
		if (versao == 0) {
			try {
				versao = states.save(userId, ExperienciaPersistente.CRONICAS, 0, serializar(e)).version();
			}
			catch (ApiException corrida) {
				if (!"EXPERIENCIA_ESTADO_CONFLITO".equals(corrida.code())) {
					throw corrida;
				}
				salvo = states.get(userId, ExperienciaPersistente.CRONICAS);
				e = carregar(userId, salvo.state(), now, hoje);
				versao = salvo.version();
			}
		}
		return view(e, versao, now, List.of());
	}

	@Transactional
	public CronicasView iniciar(String userId, int expectedVersion, String classeId) {
		ClasseDef classe = CronicasCatalogo.classe(classeId)
			.orElseThrow(() -> new ApiException(400, "CRONICAS_CLASSE_DESCONHECIDA", "Classe desconhecida."));
		Instant now = clock.instant();
		Estado e = abrir(userId, now).estado();
		if (e.classe != null) {
			throw new ApiException(409, "CRONICAS_JA_INICIADO", "A personagem ja escolheu uma classe.");
		}
		e.classe = classe.id();
		e.nivel = 1;
		e.xp = 0L;
		e.pontosAtributo = 0;
		e.forca = classe.forca();
		e.agilidade = classe.agilidade();
		e.intelecto = classe.intelecto();
		e.vitalidade = classe.vitalidade();
		e.ouro = OURO_INICIAL;
		e.arma = ARMA_INICIAL;
		e.armadura = null;
		e.acessorio = null;
		e.inventario.clear();
		e.inventario.put(ITEM_INICIAL, ITEM_INICIAL_QTD);
		e.hp = hpMax(e);
		e.mp = mpMax(e);
		List<EventoView> log = List.of(ev("inicio", "jogador", 0L, classe.id()));
		return gravar(userId, expectedVersion, now, e, log);
	}

	@Transactional
	public CronicasView gastarAtributo(String userId, int expectedVersion, String atributo) {
		String campo = atributo == null ? "" : atributo.trim().toLowerCase(Locale.ROOT);
		if (!ATRIBUTOS.contains(campo)) {
			throw new ApiException(400, "CRONICAS_ATRIBUTO_DESCONHECIDO", "Atributo desconhecido.");
		}
		Instant now = clock.instant();
		Estado e = abrir(userId, now).estado();
		exigirIniciado(e);
		if (e.pontosAtributo <= 0) {
			throw new ApiException(409, "CRONICAS_SEM_PONTO_ATRIBUTO",
				"Nao ha pontos de atributo para gastar.");
		}
		int atual = valorAtributo(e, campo);
		if (atual >= MAX_ATRIBUTO) {
			throw new ApiException(409, "CRONICAS_ATRIBUTO_MAXIMO", "Atributo ja esta no maximo.");
		}
		long hpAntes = hpMax(e);
		long mpAntes = mpMax(e);
		definirAtributo(e, campo, atual + 1);
		e.pontosAtributo -= 1;
		e.hp = Math.min(hpMax(e), e.hp + Math.max(0L, hpMax(e) - hpAntes));
		e.mp = Math.min(mpMax(e), e.mp + Math.max(0L, mpMax(e) - mpAntes));
		List<EventoView> log = List.of(ev("atributo", "jogador", 1L, campo));
		return gravar(userId, expectedVersion, now, e, log);
	}

	@Transactional
	public CronicasView iniciarExpedicao(String userId, int expectedVersion, String zonaId, Long apostaOuro,
			Boolean confirmarRisco) {
		Instant now = clock.instant();
		Estado e = abrir(userId, now).estado();
		exigirIniciado(e);
		if (e.expedicao != null) {
			throw new ApiException(409, "CRONICAS_EM_EXPEDICAO", "Ja existe uma expedicao em andamento.");
		}
		ZonaDef zona = CronicasCatalogo.zona(zonaId)
			.orElseThrow(() -> new ApiException(400, "CRONICAS_ZONA_DESCONHECIDA", "Zona desconhecida."));
		if (!zonaDesbloqueada(zona, e.chefesDerrotados)) {
			throw new ApiException(409, "CRONICAS_ZONA_BLOQUEADA",
				"Derrote o chefe anterior para abrir esta zona.");
		}
		long aposta = apostaOuro == null ? 0L : apostaOuro;
		if (aposta < 0 || aposta > MAX_APOSTA_OURO) {
			throw new ApiException(400, "CRONICAS_APOSTA_INVALIDA", "Aposta de ouro invalida.");
		}
		if (aposta > 0) {
			if (aposta < APOSTA_MINIMA_OURO) {
				throw new ApiException(400, "CRONICAS_APOSTA_INVALIDA", "Aposta de ouro invalida.");
			}
			if (!Boolean.TRUE.equals(confirmarRisco)) {
				throw new ApiException(400, "CRONICAS_RISCO_NAO_CONFIRMADO",
					"Confirme o risco da aposta antes de iniciar a expedicao.");
			}
			if (e.ouro < aposta) {
				throw new ApiException(400, "CRONICAS_OURO_INSUFICIENTE", "Ouro insuficiente para a aposta.");
			}
			e.ouro -= aposta;
		}
		if (e.hp <= 0) {
			e.hp = Math.max(1L, hpMax(e) / 2L);
		}
		limparVeneno(e);
		Expedicao exp = new Expedicao();
		exp.zona = zona.id();
		exp.passo = 1;
		exp.apostaOuro = aposta;
		sortearInimigo(e, zona, exp);
		e.expedicao = exp;
		List<EventoView> log = new ArrayList<>();
		log.add(ev("expedicao", "jogador", aposta, zona.id()));
		log.add(ev("encontro", "inimigo", 0L, exp.inimigoId));
		return gravar(userId, expectedVersion, now, e, log);
	}

	@Transactional
	public CronicasView acao(String userId, int expectedVersion, String acao, String itemId) {
		String comando = acao == null ? "" : acao.trim().toLowerCase(Locale.ROOT);
		if (!Set.of("atacar", "habilidade", "defender", "item", "fugir").contains(comando)) {
			throw new ApiException(400, "CRONICAS_ACAO_INVALIDA", "Acao de combate desconhecida.");
		}
		Instant now = clock.instant();
		String hoje = hoje(now);
		Estado e = abrir(userId, now).estado();
		exigirIniciado(e);
		if (e.expedicao == null) {
			throw new ApiException(409, "CRONICAS_SEM_EXPEDICAO", "Nao ha expedicao em andamento.");
		}
		Expedicao exp = e.expedicao;
		InimigoDef inimigo = CronicasCatalogo.inimigo(exp.inimigoId)
			.orElseThrow(() -> new ApiException(500, "CRONICAS_ESTADO_CORROMPIDO", "Inimigo invalido no estado."));
		List<EventoView> log = new ArrayList<>();
		if ("fugir".equals(comando)) {
			if (inimigo.chefe()) {
				throw new ApiException(409, "CRONICAS_FUGA_BLOQUEADA",
					"Nao e possivel fugir de um chefe.");
			}
			log.add(ev("fuga", "jogador", 0L, exp.zona));
			e.expedicao = null;
			limparVeneno(e);
			return gravar(userId, expectedVersion, now, e, log);
		}
		boolean defendeu = false;
		ClasseDef classe = CronicasCatalogo.classe(e.classe)
			.orElseThrow(() -> new ApiException(409, "CRONICAS_NAO_INICIADO", "Escolha uma classe antes."));
		switch (comando) {
			case "atacar" -> {
				long dano = Math.max(1L, ataque(e) - inimigo.defesa());
				atacarInimigo(e, inimigo, dano, true, false, "ataque", log);
			}
			case "habilidade" -> {
				HabilidadeDef hab = CronicasCatalogo.habilidadeDaClasse(classe);
				if (e.mp < hab.custoMp()) {
					throw new ApiException(400, "CRONICAS_MP_INSUFICIENTE",
						"Mana insuficiente para usar a habilidade.");
				}
				e.mp -= hab.custoMp();
				long dano = CronicasCatalogo.danoHabilidade(classe, e.nivel, ataque(e), inimigo.defesa(),
					e.intelecto, e.agilidade);
				atacarInimigo(e, inimigo, dano, CronicasCatalogo.habilidadePodeCritar(classe),
					CronicasCatalogo.habilidadeIgnoraEsquiva(classe), "habilidade", log);
			}
			case "defender" -> {
				defendeu = true;
				long ganho = Math.min(DEFENDER_MP_GANHO, Math.max(0L, mpMax(e) - e.mp));
				e.mp += ganho;
				log.add(ev("defesa", "jogador", ganho, null));
			}
			case "item" -> {
				ItemDef def = CronicasCatalogo.item(itemId)
					.orElseThrow(() -> new ApiException(400, "CRONICAS_ITEM_DESCONHECIDO",
						"Item desconhecido."));
				if (!def.consumivel()) {
					throw new ApiException(400, "CRONICAS_ITEM_NAO_USAVEL",
						"Este item nao pode ser usado em combate.");
				}
				if (e.inventario.getOrDefault(def.id(), 0) <= 0) {
					throw new ApiException(409, "CRONICAS_ITEM_AUSENTE",
						"Item nao esta no inventario.");
				}
				consumirItem(e, def.id());
				if (def.cura() > 0) {
					long cura = Math.min(def.cura(), Math.max(0L, hpMax(e) - e.hp));
					e.hp += cura;
					log.add(ev("cura", "jogador", cura, def.id()));
				}
				if (def.mana() > 0) {
					long mana = Math.min(def.mana(), Math.max(0L, mpMax(e) - e.mp));
					e.mp += mana;
					log.add(ev("mana", "jogador", mana, def.id()));
				}
			}
			default -> {
				// "fugir" tratado acima; demais acoes ja validadas.
			}
		}
		if (exp.inimigoHp <= 0) {
			resolverVitoria(e, exp, inimigo, hoje, log);
		}
		else {
			turnoInimigo(e, exp, inimigo, defendeu, log);
			if (e.hp > 0 && e.venenoTurnos > 0) {
				long danoVeneno = Math.min(e.hp, e.venenoDano);
				e.hp = Math.max(0L, e.hp - e.venenoDano);
				e.venenoTurnos -= 1;
				log.add(ev("veneno", "jogador", danoVeneno, "dano"));
				if (e.venenoTurnos <= 0) {
					limparVeneno(e);
				}
			}
			if (e.hp <= 0) {
				resolverDerrota(e, log);
			}
		}
		return gravar(userId, expectedVersion, now, e, log);
	}

	@Transactional
	public CronicasView descansar(String userId, int expectedVersion) {
		Instant now = clock.instant();
		Estado e = abrir(userId, now).estado();
		exigirIniciado(e);
		if (e.expedicao != null) {
			throw new ApiException(409, "CRONICAS_EM_EXPEDICAO",
				"Termine a expedicao antes de descansar no acampamento.");
		}
		e.hp = hpMax(e);
		e.mp = mpMax(e);
		limparVeneno(e);
		List<EventoView> log = List.of(ev("descanso", "jogador", 0L, null));
		return gravar(userId, expectedVersion, now, e, log);
	}

	@Transactional
	public CronicasView equipar(String userId, int expectedVersion, String itemId) {
		Instant now = clock.instant();
		Estado e = abrir(userId, now).estado();
		exigirIniciado(e);
		if (e.expedicao != null) {
			throw new ApiException(409, "CRONICAS_EM_EXPEDICAO",
				"Nao troque equipamento durante a expedicao.");
		}
		ItemDef def = CronicasCatalogo.item(itemId)
			.orElseThrow(() -> new ApiException(400, "CRONICAS_ITEM_DESCONHECIDO", "Item desconhecido."));
		if (!def.equipavel()) {
			throw new ApiException(400, "CRONICAS_ITEM_NAO_EQUIPAVEL", "Este item nao pode ser equipado.");
		}
		if (e.inventario.getOrDefault(def.id(), 0) <= 0) {
			throw new ApiException(409, "CRONICAS_ITEM_AUSENTE", "Item nao esta no inventario.");
		}
		String anterior = itemSlot(e, def.tipo());
		if (anterior != null && !anterior.equals(def.id())
				&& e.inventario.getOrDefault(anterior, 0) >= MAX_PILHA) {
			throw new ApiException(409, "CRONICAS_INVENTARIO_CHEIO",
				"Inventario cheio para guardar o item equipado anterior.");
		}
		consumirItem(e, def.id());
		if (anterior != null) {
			adicionarItem(e, anterior, 1);
		}
		definirSlot(e, def.tipo(), def.id());
		e.hp = Math.min(e.hp, hpMax(e));
		e.mp = Math.min(e.mp, mpMax(e));
		List<EventoView> log = List.of(ev("equipar", "jogador", 0L, def.id()));
		return gravar(userId, expectedVersion, now, e, log);
	}

	@Transactional
	public CronicasView desequipar(String userId, int expectedVersion, String slot) {
		String chave = slot == null ? "" : slot.trim().toLowerCase(Locale.ROOT);
		if (!SLOTS.contains(chave)) {
			throw new ApiException(400, "CRONICAS_SLOT_DESCONHECIDO", "Espaco de equipamento desconhecido.");
		}
		Instant now = clock.instant();
		Estado e = abrir(userId, now).estado();
		exigirIniciado(e);
		if (e.expedicao != null) {
			throw new ApiException(409, "CRONICAS_EM_EXPEDICAO",
				"Nao troque equipamento durante a expedicao.");
		}
		String atual = itemPorChave(e, chave);
		if (atual == null) {
			throw new ApiException(409, "CRONICAS_SLOT_VAZIO", "Este espaco ja esta vazio.");
		}
		if (!adicionarItem(e, atual, 1)) {
			throw new ApiException(409, "CRONICAS_INVENTARIO_CHEIO", "Inventario cheio.");
		}
		definirPorChave(e, chave, null);
		e.hp = Math.min(e.hp, hpMax(e));
		e.mp = Math.min(e.mp, mpMax(e));
		List<EventoView> log = List.of(ev("desequipar", "jogador", 0L, atual));
		return gravar(userId, expectedVersion, now, e, log);
	}

	@Transactional
	public CronicasView comprar(String userId, int expectedVersion, String itemId) {
		Instant now = clock.instant();
		Estado e = abrir(userId, now).estado();
		exigirIniciado(e);
		ItemDef def = CronicasCatalogo.item(itemId)
			.orElseThrow(() -> new ApiException(400, "CRONICAS_ITEM_DESCONHECIDO", "Item desconhecido."));
		if (def.precoOuro() <= 0) {
			throw new ApiException(400, "CRONICAS_ITEM_NAO_VENDIDO", "Este item nao esta a venda.");
		}
		if (e.ouro < def.precoOuro()) {
			throw new ApiException(400, "CRONICAS_OURO_INSUFICIENTE", "Ouro insuficiente.");
		}
		if (!podeAdicionar(e, def.id(), 1)) {
			throw new ApiException(409, "CRONICAS_INVENTARIO_CHEIO", "Inventario cheio.");
		}
		e.ouro -= def.precoOuro();
		adicionarItem(e, def.id(), 1);
		List<EventoView> log = List.of(ev("compra", "jogador", def.precoOuro(), def.id()));
		return gravar(userId, expectedVersion, now, e, log);
	}

	@Transactional
	public CronicasView forjar(String userId, int expectedVersion, String receitaId) {
		Instant now = clock.instant();
		Estado e = abrir(userId, now).estado();
		exigirIniciado(e);
		ReceitaDef receita = CronicasCatalogo.receita(receitaId)
			.orElseThrow(() -> new ApiException(400, "CRONICAS_RECEITA_DESCONHECIDA",
				"Receita desconhecida."));
		boolean materiaisOk = receita.materiais()
			.stream()
			.allMatch(mat -> e.inventario.getOrDefault(mat.itemId(), 0) >= mat.qtd());
		if (!materiaisOk) {
			throw new ApiException(400, "CRONICAS_MATERIAIS_INSUFICIENTES",
				"Materiais insuficientes para a receita.");
		}
		if (e.ouro < receita.ouro()) {
			throw new ApiException(400, "CRONICAS_OURO_INSUFICIENTE", "Ouro insuficiente.");
		}
		if (!podeAdicionar(e, receita.itemId(), 1)) {
			throw new ApiException(409, "CRONICAS_INVENTARIO_CHEIO", "Inventario cheio.");
		}
		for (var mat : receita.materiais()) {
			consumirQuantidade(e, mat.itemId(), mat.qtd());
		}
		e.ouro -= receita.ouro();
		adicionarItem(e, receita.itemId(), 1);
		e.crafts += 1;
		List<EventoView> log = List.of(ev("forja", "jogador", 0L, receita.itemId()));
		return gravar(userId, expectedVersion, now, e, log);
	}

	@Transactional
	public ResgateMissaoResult resgatarMissao(String userId, int expectedVersion, String missaoId) {
		MissaoDef missao = CronicasCatalogo.missao(missaoId)
			.orElseThrow(() -> new ApiException(400, "CRONICAS_MISSAO_DESCONHECIDA",
				"Missao desconhecida."));
		Instant now = clock.instant();
		Sessao s = abrir(userId, now);
		Estado e = s.estado();
		exigirIniciado(e);
		if (e.missoesResgatadas.contains(missao.id())) {
			return new ResgateMissaoResult(true, missao.recompensaOuro(), missao.recompensaItemId(),
				missao.recompensaItemQtd(), view(e, s.version(), now, List.of()));
		}
		if (progressoMissao(e, missao) < missao.alvoQtd()) {
			throw new ApiException(409, "CRONICAS_MISSAO_NAO_CONCLUIDA", "Missao ainda nao concluida.");
		}
		if (missao.recompensaItemId() != null
				&& !podeAdicionar(e, missao.recompensaItemId(), missao.recompensaItemQtd())) {
			throw new ApiException(409, "CRONICAS_INVENTARIO_CHEIO",
				"Inventario cheio para receber a recompensa.");
		}
		e.ouro = Math.min(MAX_OURO, e.ouro + missao.recompensaOuro());
		if (missao.recompensaItemId() != null) {
			adicionarItem(e, missao.recompensaItemId(), missao.recompensaItemQtd());
		}
		e.missoesResgatadas.add(missao.id());
		List<EventoView> log = List.of(ev("missao", "jogador", missao.recompensaOuro(), missao.id()));
		CronicasView cronicas = gravar(userId, expectedVersion, now, e, log);
		return new ResgateMissaoResult(false, missao.recompensaOuro(), missao.recompensaItemId(),
			missao.recompensaItemQtd(), cronicas);
	}

	@Transactional
	public ResgateEmissaoResult resgatarConquista(String userId, int expectedVersion, String conquistaId) {
		ConquistaDef conquista = CronicasCatalogo.conquista(conquistaId)
			.orElseThrow(() -> new ApiException(400, "CRONICAS_CONQUISTA_DESCONHECIDA",
				"Conquista desconhecida."));
		Instant now = clock.instant();
		Sessao s = abrir(userId, now);
		Estado e = s.estado();
		exigirIniciado(e);
		String ref = "conquista:" + conquista.id();
		String mensagem = "Conquista das Cronicas: " + conquista.id();
		if (e.conquistasResgatadas.contains(conquista.id())) {
			var grant = emissions.grant(userId, ExperienciaPersistente.CRONICAS, conquista.recompensaMf(), ref,
				mensagem);
			return new ResgateEmissaoResult(grant.amountMf(), true,
				view(e, s.version(), now, List.of()));
		}
		if (!e.chefesDerrotados.contains(conquista.chefeId())) {
			throw new ApiException(409, "CRONICAS_CONQUISTA_NAO_ALCANCADA",
				"Derrote o chefe da conquista primeiro.");
		}
		var grant = emissions.grant(userId, ExperienciaPersistente.CRONICAS, conquista.recompensaMf(), ref,
			mensagem);
		e.conquistasResgatadas.add(conquista.id());
		List<EventoView> log = List.of(ev("conquista", "jogador", grant.amountMf(), conquista.id()));
		CronicasView cronicas = gravar(userId, expectedVersion, now, e, log);
		return new ResgateEmissaoResult(grant.amountMf(), grant.alreadyGranted(), cronicas);
	}

	@Transactional
	public ResgateEmissaoResult resgatarDiaria(String userId, int expectedVersion) {
		Instant now = clock.instant();
		String hoje = hoje(now);
		Sessao s = abrir(userId, now);
		Estado e = s.estado();
		exigirIniciado(e);
		String ref = "diaria:" + hoje;
		String mensagem = "Cacada diaria das Cronicas: " + hoje;
		if (hoje.equals(e.dia) && e.diariaResgatada) {
			var grant = emissions.grant(userId, ExperienciaPersistente.CRONICAS, DIARIA_RECOMPENSA_MF, ref,
				mensagem);
			return new ResgateEmissaoResult(grant.amountMf(), true,
				view(e, s.version(), now, List.of()));
		}
		if (e.abatesDia < ALVO_DIARIA_ABATES) {
			throw new ApiException(409, "CRONICAS_DIARIA_INCOMPLETA",
				"Derrote mais criaturas hoje para completar a cacada diaria.");
		}
		var grant = emissions.grant(userId, ExperienciaPersistente.CRONICAS, DIARIA_RECOMPENSA_MF, ref,
			mensagem);
		e.diariaResgatada = true;
		List<EventoView> log = List.of(ev("diaria", "jogador", grant.amountMf(), hoje));
		CronicasView cronicas = gravar(userId, expectedVersion, now, e, log);
		return new ResgateEmissaoResult(grant.amountMf(), grant.alreadyGranted(), cronicas);
	}

	private Sessao abrir(String userId, Instant now) {
		StateView salvo = states.get(userId, ExperienciaPersistente.CRONICAS);
		Estado estado = carregar(userId, salvo.state(), now, hoje(now));
		return new Sessao(estado, salvo.version());
	}

	private CronicasView gravar(String userId, int expectedVersion, Instant now, Estado e,
			List<EventoView> log) {
		StateView gravado = states.save(userId, ExperienciaPersistente.CRONICAS, expectedVersion,
			serializar(e));
		return view(e, gravado.version(), now, log);
	}

	private void atacarInimigo(Estado e, InimigoDef inimigo, long danoBase, boolean podeCritico,
			boolean ignoraEsquiva, String ref, List<EventoView> log) {
		if (!ignoraEsquiva && inimigo.comportamento() == Comportamento.ESQUIVO
				&& sortear(e, 100) < ESQUIVA_INIMIGA_PERCENT) {
			log.add(new EventoView("dano", "inimigo", 0L, 0L, false, true, ref));
			return;
		}
		boolean critico = false;
		long dano = Math.max(1L, danoBase);
		if (podeCritico && sortear(e, 100) < critico(e)) {
			critico = true;
			dano = Math.max(1L, Math.round(dano * CRITICO_MULT_PERCENT / 100.0));
		}
		e.expedicao.inimigoHp = Math.max(0L, e.expedicao.inimigoHp - dano);
		log.add(new EventoView("dano", "inimigo", dano, 0L, critico, false, ref));
	}

	private void turnoInimigo(Estado e, Expedicao exp, InimigoDef inimigo, boolean defendeu,
			List<EventoView> log) {
		exp.inimigoTurno += 1;
		int turno = exp.inimigoTurno;
		switch (inimigo.comportamento()) {
			case INVESTIDA -> {
				if (turno % 3 == 2) {
					log.add(ev("carregando", "inimigo", 0L, inimigo.id()));
					return;
				}
				double multiplicador = turno % 3 == 0 ? 1.8 : 1.0;
				long dano = CronicasCatalogo.danoInimigo(inimigo.ataque(), defesa(e), multiplicador,
					defendeu);
				aplicarDanoJogador(e, dano, multiplicador > 1 ? "golpe_pesado" : "inimigo", log);
			}
			case REGENERADOR -> {
				if (turno % 3 == 0) {
					long cura = Math.min(CronicasCatalogo.curaRegenerador(inimigo.hp()),
						Math.max(0L, inimigo.hp() - exp.inimigoHp));
					exp.inimigoHp += cura;
					log.add(new EventoView("cura", "inimigo", cura, 0L, false, false, inimigo.id()));
				}
				else {
					long dano = CronicasCatalogo.danoInimigo(inimigo.ataque(), defesa(e), 1.0, defendeu);
					aplicarDanoJogador(e, dano, "inimigo", log);
				}
			}
			case FURIA -> {
				boolean enfurecido = CronicasCatalogo.enfurecido(Comportamento.FURIA, exp.inimigoHp,
					inimigo.hp());
				long dano = CronicasCatalogo.danoInimigo(inimigo.ataque(), defesa(e),
					enfurecido ? 1.5 : 1.0, defendeu);
				aplicarDanoJogador(e, dano, enfurecido ? "furia" : "inimigo", log);
			}
			case VENENOSO -> {
				long dano = CronicasCatalogo.danoInimigo(inimigo.ataque(), defesa(e), 1.0, defendeu);
				aplicarDanoJogador(e, dano, "inimigo", log);
				if (e.hp > 0 && turno % 2 == 0) {
					e.venenoTurnos = VENENO_TURNOS;
					e.venenoDano = VENENO_DANO;
					log.add(new EventoView("veneno", "jogador", VENENO_DANO, 0L, false, false, "aplicado"));
				}
			}
			default -> {
				long dano = CronicasCatalogo.danoInimigo(inimigo.ataque(), defesa(e), 1.0, defendeu);
				aplicarDanoJogador(e, dano, "inimigo", log);
			}
		}
	}

	private void resolverVitoria(Estado e, Expedicao exp, InimigoDef inimigo, String hoje,
			List<EventoView> log) {
		long ouroGanho = inimigo.ouro();
		e.ouro = Math.min(MAX_OURO, e.ouro + ouroGanho);
		e.abates += 1;
		if (!hoje.equals(e.dia)) {
			e.dia = hoje;
			e.abatesDia = 0;
			e.diariaResgatada = false;
		}
		e.abatesDia += 1;
		log.add(new EventoView("vitoria", "inimigo", inimigo.xp(), ouroGanho, false, false, inimigo.id()));
		if (sortear(e, 1000) < inimigo.dropChance() && adicionarItem(e, inimigo.dropId(), 1)) {
			log.add(ev("item", "jogador", 1L, inimigo.dropId()));
		}
		ganharXp(e, inimigo.xp(), log);
		if (inimigo.chefe()) {
			e.chefesDerrotados.add(inimigo.id());
			if (exp.apostaOuro > 0) {
				long pagamento = exp.apostaOuro * 2L;
				e.ouro = Math.min(MAX_OURO, e.ouro + pagamento);
				log.add(ev("aposta_ganha", "jogador", pagamento, null));
			}
			e.expedicao = null;
			limparVeneno(e);
			return;
		}
		exp.passo += 1;
		sortearInimigo(e, CronicasCatalogo.zona(exp.zona)
			.orElseThrow(() -> new ApiException(500, "CRONICAS_ESTADO_CORROMPIDO", "Zona invalida.")), exp);
		log.add(ev("encontro", "inimigo", 0L, exp.inimigoId));
	}

	private static void aplicarDanoJogador(Estado e, long dano, String ref, List<EventoView> log) {
		e.hp = Math.max(0L, e.hp - dano);
		log.add(new EventoView("dano", "jogador", dano, 0L, false, false, ref));
	}

	private static void resolverDerrota(Estado e, List<EventoView> log) {
		long aposta = e.expedicao == null ? 0L : e.expedicao.apostaOuro;
		e.expedicao = null;
		limparVeneno(e);
		e.derrotas += 1;
		e.hp = Math.max(1L, hpMax(e) / 2L);
		e.mp = Math.min(e.mp, mpMax(e));
		log.add(new EventoView("derrota", "jogador", 0L, 0L, false, false, null));
		if (aposta > 0) {
			log.add(new EventoView("aposta_perdida", "jogador", aposta, 0L, false, false, null));
		}
	}

	private static void ganharXp(Estado e, long xp, List<EventoView> log) {
		if (e.nivel >= MAX_NIVEL) {
			e.xp = 0L;
			return;
		}
		e.xp += xp;
		while (e.nivel < MAX_NIVEL && e.xp >= CronicasCatalogo.xpNecessario(e.nivel)) {
			e.xp -= CronicasCatalogo.xpNecessario(e.nivel);
			e.nivel += 1;
			e.pontosAtributo += 1;
			e.hp = hpMax(e);
			e.mp = mpMax(e);
			log.add(ev("nivel", "jogador", e.nivel, null));
		}
		if (e.nivel >= MAX_NIVEL) {
			e.xp = 0L;
		}
	}

	private static void sortearInimigo(Estado e, ZonaDef zona, Expedicao exp) {
		exp.inimigoTurno = 0;
		if (exp.passo >= PASSOS_EXPEDICAO) {
			InimigoDef chefe = CronicasCatalogo.inimigo(zona.chefeId())
				.orElseThrow(() -> new ApiException(500, "CRONICAS_ESTADO_CORROMPIDO", "Chefe invalido."));
			exp.inimigoId = chefe.id();
			exp.inimigoHp = chefe.hp();
			return;
		}
		int indice = sortear(e, zona.monstros().size());
		String monstroId = zona.monstros().get(indice);
		InimigoDef monstro = CronicasCatalogo.inimigo(monstroId)
			.orElseThrow(() -> new ApiException(500, "CRONICAS_ESTADO_CORROMPIDO", "Monstro invalido."));
		exp.inimigoId = monstro.id();
		exp.inimigoHp = monstro.hp();
	}

	private static long proximoRandom(Estado e) {
		long x = e.rngEstado;
		if (x == 0L) {
			x = 0x2545F4914F6CDD1DL;
		}
		x ^= (x << 13);
		x ^= (x >>> 7);
		x ^= (x << 17);
		e.rngEstado = x;
		return x;
	}

	private static int sortear(Estado e, int limite) {
		return (int) Math.floorMod(proximoRandom(e), limite);
	}

	private static int progressoMissao(Estado e, MissaoDef missao) {
		return switch (missao.alvoTipo()) {
			case "chefe" -> e.chefesDerrotados.contains(missao.alvoRef()) ? 1 : 0;
			case "abates" -> (int) Math.min(e.abates, missao.alvoQtd());
			case "crafts" -> (int) Math.min(e.crafts, missao.alvoQtd());
			case "nivel" -> (int) Math.min(e.nivel, missao.alvoQtd());
			default -> 0;
		};
	}

	private static void exigirIniciado(Estado e) {
		if (e.classe == null) {
			throw new ApiException(409, "CRONICAS_NAO_INICIADO", "Escolha uma classe para comecar.");
		}
	}

	private static void limparVeneno(Estado e) {
		e.venenoTurnos = 0;
		e.venenoDano = 0L;
	}

	private static int valorAtributo(Estado e, String campo) {
		return switch (campo) {
			case "forca" -> e.forca;
			case "agilidade" -> e.agilidade;
			case "intelecto" -> e.intelecto;
			case "vitalidade" -> e.vitalidade;
			default -> 0;
		};
	}

	private static void definirAtributo(Estado e, String campo, int valor) {
		switch (campo) {
			case "forca" -> e.forca = valor;
			case "agilidade" -> e.agilidade = valor;
			case "intelecto" -> e.intelecto = valor;
			case "vitalidade" -> e.vitalidade = valor;
			default -> {
			}
		}
	}

	private static long somaBonus(Estado e, ToLongFunction<ItemDef> extrator) {
		long total = 0L;
		for (String id : new String[] { e.arma, e.armadura, e.acessorio }) {
			if (id == null) {
				continue;
			}
			ItemDef def = CronicasCatalogo.item(id).orElse(null);
			if (def != null) {
				total += extrator.applyAsLong(def);
			}
		}
		return total;
	}

	private static long hpMax(Estado e) {
		if (e.classe == null) {
			return 0L;
		}
		return 18L + e.vitalidade * 3L + e.nivel * 2L + somaBonus(e, ItemDef::bonusHp);
	}

	private static long mpMax(Estado e) {
		if (e.classe == null) {
			return 0L;
		}
		return 4L + e.intelecto * 2L + e.nivel + somaBonus(e, ItemDef::bonusMp);
	}

	private static long ataque(Estado e) {
		if (e.classe == null) {
			return 0L;
		}
		return 2L + e.forca + e.nivel + somaBonus(e, ItemDef::ataque);
	}

	private static long defesa(Estado e) {
		if (e.classe == null) {
			return 0L;
		}
		return e.vitalidade / 2L + somaBonus(e, ItemDef::defesa);
	}

	private static int critico(Estado e) {
		if (e.classe == null) {
			return 0;
		}
		long valor = 5L + e.agilidade * 2L + somaBonus(e, def -> def.critico());
		return (int) limitar(valor, 0L, 45L);
	}

	private static int esquiva(Estado e) {
		if (e.classe == null) {
			return 0;
		}
		long valor = e.agilidade + somaBonus(e, def -> def.esquiva());
		return (int) limitar(valor, 0L, 30L);
	}

	private static String itemSlot(Estado e, TipoItem tipo) {
		return switch (tipo) {
			case ARMA -> e.arma;
			case ARMADURA -> e.armadura;
			case ACESSORIO -> e.acessorio;
			default -> null;
		};
	}

	private static void definirSlot(Estado e, TipoItem tipo, String itemId) {
		switch (tipo) {
			case ARMA -> e.arma = itemId;
			case ARMADURA -> e.armadura = itemId;
			case ACESSORIO -> e.acessorio = itemId;
			default -> {
			}
		}
	}

	private static String itemPorChave(Estado e, String chave) {
		return switch (chave) {
			case "arma" -> e.arma;
			case "armadura" -> e.armadura;
			case "acessorio" -> e.acessorio;
			default -> null;
		};
	}

	private static void definirPorChave(Estado e, String chave, String itemId) {
		switch (chave) {
			case "arma" -> e.arma = itemId;
			case "armadura" -> e.armadura = itemId;
			case "acessorio" -> e.acessorio = itemId;
			default -> {
			}
		}
	}

	private static boolean podeAdicionar(Estado e, String itemId, int qtd) {
		if (qtd <= 0) {
			return true;
		}
		int atual = e.inventario.getOrDefault(itemId, 0);
		if (atual + qtd > MAX_PILHA) {
			return false;
		}
		return atual > 0 || e.inventario.size() < MAX_ITENS;
	}

	private static boolean adicionarItem(Estado e, String itemId, int qtd) {
		if (!podeAdicionar(e, itemId, qtd)) {
			return false;
		}
		e.inventario.merge(itemId, qtd, Integer::sum);
		return true;
	}

	private static void consumirItem(Estado e, String itemId) {
		consumirQuantidade(e, itemId, 1);
	}

	private static void consumirQuantidade(Estado e, String itemId, int qtd) {
		int atual = e.inventario.getOrDefault(itemId, 0);
		int restante = atual - qtd;
		if (restante <= 0) {
			e.inventario.remove(itemId);
		}
		else {
			e.inventario.put(itemId, restante);
		}
	}

	private CronicasView view(Estado e, int version, Instant now, List<EventoView> log) {
		boolean iniciado = e.classe != null;
		ClasseDef classe = iniciado ? CronicasCatalogo.classe(e.classe).orElse(null) : null;
		AtributosView atributos = new AtributosView(e.forca, e.agilidade, e.intelecto, e.vitalidade);
		long hpMax = hpMax(e);
		long mpMax = mpMax(e);
		List<ItemQtdView> inventario = e.inventario.entrySet()
			.stream()
			.filter(entrada -> entrada.getValue() > 0)
			.sorted(Map.Entry.comparingByKey())
			.map(entrada -> new ItemQtdView(entrada.getKey(), entrada.getValue()))
			.toList();
		List<HabilidadeView> habilidades = classe == null ? List.of()
				: List.of(new HabilidadeView(classe.habilidadeId(),
					CronicasCatalogo.habilidadeDaClasse(classe).custoMp()));
		List<ZonaView> zonas = new ArrayList<>();
		for (ZonaDef zona : CronicasCatalogo.zonas()) {
			zonas.add(new ZonaView(zona.id(), zonaDesbloqueada(zona, e.chefesDerrotados),
				e.chefesDerrotados.contains(zona.chefeId()), zona.requisitoChefeId(), zona.chefeId()));
		}
		ExpedicaoView expedicao = null;
		if (e.expedicao != null) {
			Expedicao exp = e.expedicao;
			InimigoDef inimigo = CronicasCatalogo.inimigo(exp.inimigoId).orElse(null);
			if (inimigo != null) {
				int proximoTurno = exp.inimigoTurno + 1;
				boolean enfurecido = CronicasCatalogo.enfurecido(inimigo.comportamento(), exp.inimigoHp,
					inimigo.hp());
				boolean esquivo = inimigo.comportamento() == Comportamento.ESQUIVO;
				InimigoView inimigoView = new InimigoView(inimigo.id(), exp.inimigoHp, inimigo.hp(),
					inimigo.ataque(), inimigo.defesa(),
					inimigo.comportamento().name().toLowerCase(Locale.ROOT),
					CronicasCatalogo.intencao(inimigo.comportamento(), proximoTurno), exp.inimigoTurno,
					enfurecido, esquivo);
				expedicao = new ExpedicaoView(exp.zona, exp.passo, PASSOS_EXPEDICAO, inimigo.chefe(),
					exp.apostaOuro, inimigoView);
			}
		}
		VenenoView veneno = e.venenoTurnos > 0 ? new VenenoView(e.venenoTurnos, e.venenoDano) : null;
		List<MissaoView> missoes = new ArrayList<>();
		for (MissaoDef missao : CronicasCatalogo.missoes()) {
			int progresso = progressoMissao(e, missao);
			boolean resgatada = e.missoesResgatadas.contains(missao.id());
			missoes.add(new MissaoView(missao.id(), missao.tipo(), progresso, missao.alvoQtd(),
				progresso >= missao.alvoQtd(), resgatada, missao.recompensaOuro(),
				missao.recompensaItemId(), missao.recompensaItemQtd()));
		}
		List<ConquistaView> conquistas = new ArrayList<>();
		for (ConquistaDef conquista : CronicasCatalogo.conquistas()) {
			conquistas.add(new ConquistaView(conquista.id(), conquista.recompensaMf(),
				e.chefesDerrotados.contains(conquista.chefeId()),
				e.conquistasResgatadas.contains(conquista.id())));
		}
		List<ReceitaView> receitas = new ArrayList<>();
		for (ReceitaDef receita : CronicasCatalogo.receitas()) {
			List<ItemQtdView> materiais = receita.materiais()
				.stream()
				.map(mat -> new ItemQtdView(mat.itemId(), mat.qtd()))
				.toList();
			boolean disponivel = e.ouro >= receita.ouro() && receita.materiais()
				.stream()
				.allMatch(mat -> e.inventario.getOrDefault(mat.itemId(), 0) >= mat.qtd());
			receitas.add(new ReceitaView(receita.id(), receita.itemId(), receita.ouro(), materiais,
				disponivel));
		}
		List<LojaItemView> loja = CronicasCatalogo.loja()
			.stream()
			.map(item -> new LojaItemView(item.id(), item.precoOuro()))
			.toList();
		int abatesHoje = (int) Math.min(e.abatesDia, 1_000_000L);
		DiariaView diaria = new DiariaView(e.dia, abatesHoje, ALVO_DIARIA_ABATES,
			abatesHoje >= ALVO_DIARIA_ABATES, e.diariaResgatada, DIARIA_RECOMPENSA_MF);
		return new CronicasView("cronicas", version, now.toEpochMilli(), e.classe, iniciado, e.nivel,
			MAX_NIVEL, e.xp, CronicasCatalogo.xpNecessario(e.nivel), e.pontosAtributo, atributos, e.hp, hpMax,
			e.mp, mpMax, iniciado ? ataque(e) : 0L, iniciado ? defesa(e) : 0L, iniciado ? critico(e) : 0,
			iniciado ? esquiva(e) : 0, e.ouro, new EquipamentoView(e.arma, e.armadura, e.acessorio),
			inventario, habilidades, zonas, expedicao, veneno, missoes, conquistas, receitas, loja, diaria,
			log);
	}

	private JsonNode serializar(Estado e) {
		ObjectNode node = mapper.createObjectNode();
		node.put("schema", SCHEMA);
		colocarOuNulo(node, "classe", e.classe);
		node.put("nivel", e.nivel);
		node.put("xp", e.xp);
		node.put("pontosAtributo", e.pontosAtributo);
		ObjectNode attrs = node.putObject("atributos");
		attrs.put("forca", e.forca);
		attrs.put("agilidade", e.agilidade);
		attrs.put("intelecto", e.intelecto);
		attrs.put("vitalidade", e.vitalidade);
		node.put("hp", e.hp);
		node.put("mp", e.mp);
		node.put("ouro", e.ouro);
		ObjectNode equip = node.putObject("equipamento");
		colocarOuNulo(equip, "arma", e.arma);
		colocarOuNulo(equip, "armadura", e.armadura);
		colocarOuNulo(equip, "acessorio", e.acessorio);
		ObjectNode inv = node.putObject("inventario");
		for (var entrada : e.inventario.entrySet()) {
			if (entrada.getValue() > 0) {
				inv.put(entrada.getKey(), entrada.getValue());
			}
		}
		ArrayNode chefes = node.putArray("chefesDerrotados");
		for (String chefe : e.chefesDerrotados) {
			chefes.add(chefe);
		}
		node.put("abates", e.abates);
		node.put("crafts", e.crafts);
		node.put("abatesDia", e.abatesDia);
		node.put("dia", e.dia);
		node.put("diariaResgatada", e.diariaResgatada);
		ArrayNode missoes = node.putArray("missoesResgatadas");
		for (String missao : e.missoesResgatadas) {
			missoes.add(missao);
		}
		ArrayNode conquistas = node.putArray("conquistasResgatadas");
		for (String conquista : e.conquistasResgatadas) {
			conquistas.add(conquista);
		}
		if (e.expedicao == null) {
			node.putNull("expedicao");
		}
		else {
			ObjectNode exp = node.putObject("expedicao");
			exp.put("zona", e.expedicao.zona);
			exp.put("passo", e.expedicao.passo);
			exp.put("apostaOuro", e.expedicao.apostaOuro);
			exp.put("inimigoId", e.expedicao.inimigoId);
			exp.put("inimigoHp", e.expedicao.inimigoHp);
			exp.put("inimigoTurno", e.expedicao.inimigoTurno);
		}
		node.put("venenoTurnos", e.venenoTurnos);
		node.put("venenoDano", e.venenoDano);
		node.put("rngEstado", e.rngEstado);
		node.put("derrotas", e.derrotas);
		return node;
	}

	private Estado carregar(String userId, JsonNode node, Instant now, String hoje) {
		Estado e = new Estado();
		boolean valido = node != null && node.isObject() && node.has("schema")
				&& node.path("schema").asInt(-1) == SCHEMA;
		if (!valido) {
			inicializar(e, userId, now, hoje);
			return e;
		}
		e.dia = texto(node, "dia", hoje);
		e.abatesDia = limitar(textoLong(node, "abatesDia", 0L), 0L, 1_000_000L);
		e.diariaResgatada = node.path("diariaResgatada").asBoolean(false);
		if (!hoje.equals(e.dia)) {
			e.dia = hoje;
			e.abatesDia = 0L;
			e.diariaResgatada = false;
		}
		e.rngEstado = textoLong(node, "rngEstado", 0L);
		if (e.rngEstado == 0L) {
			e.rngEstado = semente(now, userId);
		}
		ClasseDef classe = CronicasCatalogo.classe(texto(node, "classe", null)).orElse(null);
		if (classe == null) {
			return e;
		}
		e.classe = classe.id();
		e.nivel = (int) limitar(textoLong(node, "nivel", 1L), 1L, MAX_NIVEL);
		long xpNecessario = CronicasCatalogo.xpNecessario(e.nivel);
		e.xp = e.nivel >= MAX_NIVEL ? 0L : limitar(textoLong(node, "xp", 0L), 0L, xpNecessario - 1);
		e.pontosAtributo = (int) limitar(textoLong(node, "pontosAtributo", 0L), 0L, MAX_NIVEL);
		JsonNode attrs = node.path("atributos");
		e.forca = (int) limitar(textoLong(attrs, "forca", classe.forca()), 1L, MAX_ATRIBUTO);
		e.agilidade = (int) limitar(textoLong(attrs, "agilidade", classe.agilidade()), 1L, MAX_ATRIBUTO);
		e.intelecto = (int) limitar(textoLong(attrs, "intelecto", classe.intelecto()), 1L, MAX_ATRIBUTO);
		e.vitalidade = (int) limitar(textoLong(attrs, "vitalidade", classe.vitalidade()), 1L, MAX_ATRIBUTO);
		e.ouro = limitar(textoLong(node, "ouro", 0L), 0L, MAX_OURO);
		JsonNode equip = node.path("equipamento");
		e.arma = itemDoSlot(texto(equip, "arma", null), TipoItem.ARMA);
		e.armadura = itemDoSlot(texto(equip, "armadura", null), TipoItem.ARMADURA);
		e.acessorio = itemDoSlot(texto(equip, "acessorio", null), TipoItem.ACESSORIO);
		JsonNode inv = node.path("inventario");
		if (inv.isObject()) {
			for (var entrada : inv.properties()) {
				String itemId = entrada.getKey();
				if (e.inventario.size() >= MAX_ITENS && !e.inventario.containsKey(itemId)) {
					continue;
				}
				CronicasCatalogo.item(itemId).ifPresent(def -> {
					long qtd = limitar(entrada.getValue().asLong(0L), 0L, MAX_PILHA);
					if (qtd > 0) {
						e.inventario.put(def.id(), (int) qtd);
					}
				});
			}
		}
		carregarSet(node.path("chefesDerrotados"), e.chefesDerrotados,
			id -> CronicasCatalogo.inimigo(id).filter(InimigoDef::chefe).isPresent());
		carregarSet(node.path("missoesResgatadas"), e.missoesResgatadas,
			id -> CronicasCatalogo.missao(id).isPresent());
		carregarSet(node.path("conquistasResgatadas"), e.conquistasResgatadas,
			id -> CronicasCatalogo.conquista(id).isPresent());
		e.abates = limitar(textoLong(node, "abates", 0L), 0L, 1_000_000_000L);
		e.crafts = limitar(textoLong(node, "crafts", 0L), 0L, 1_000_000_000L);
		e.derrotas = limitar(textoLong(node, "derrotas", 0L), 0L, 1_000_000_000L);
		JsonNode expNode = node.path("expedicao");
		if (expNode.isObject()) {
			ZonaDef zona = CronicasCatalogo.zona(texto(expNode, "zona", null)).orElse(null);
			int passo = (int) limitar(textoLong(expNode, "passo", 0L), 0L, PASSOS_EXPEDICAO);
			InimigoDef inimigo = CronicasCatalogo.inimigo(texto(expNode, "inimigoId", null)).orElse(null);
			if (zona != null && passo >= 1 && inimigo != null && inimigo.zonaId().equals(zona.id())
					&& inimigo.chefe() == (passo >= PASSOS_EXPEDICAO)) {
				long hp = limitar(textoLong(expNode, "inimigoHp", 0L), 0L, inimigo.hp());
				if (hp > 0) {
					Expedicao exp = new Expedicao();
					exp.zona = zona.id();
					exp.passo = passo;
					exp.apostaOuro = limitar(textoLong(expNode, "apostaOuro", 0L), 0L, MAX_APOSTA_OURO);
					exp.inimigoId = inimigo.id();
					exp.inimigoHp = hp;
					exp.inimigoTurno = (int) limitar(textoLong(expNode, "inimigoTurno", 0L), 0L, 1_000_000L);
					e.expedicao = exp;
				}
			}
		}
		if (e.expedicao != null) {
			e.venenoTurnos = (int) limitar(textoLong(node, "venenoTurnos", 0L), 0L, VENENO_TURNOS);
			e.venenoDano = limitar(textoLong(node, "venenoDano", 0L), 0L, VENENO_DANO);
			if (e.venenoTurnos == 0) {
				e.venenoDano = 0L;
			}
		}
		e.hp = limitar(textoLong(node, "hp", hpMax(e)), 0L, hpMax(e));
		e.mp = limitar(textoLong(node, "mp", mpMax(e)), 0L, mpMax(e));
		if (e.hp <= 0) {
			e.hp = Math.max(1L, hpMax(e) / 2L);
		}
		return e;
	}

	private static void inicializar(Estado e, String userId, Instant now, String hoje) {
		e.classe = null;
		e.nivel = 1;
		e.xp = 0L;
		e.pontosAtributo = 0;
		e.hp = 0L;
		e.mp = 0L;
		e.ouro = 0L;
		e.dia = hoje;
		e.rngEstado = semente(now, userId);
	}

	private static String itemDoSlot(String itemId, TipoItem tipo) {
		return CronicasCatalogo.item(itemId)
			.filter(item -> item.tipo() == tipo)
			.map(ItemDef::id)
			.orElse(null);
	}

	private static void carregarSet(JsonNode array, Set<String> destino,
			java.util.function.Predicate<String> valido) {
		if (!array.isArray()) {
			return;
		}
		for (JsonNode item : array) {
			String id = item.asString(null);
			if (id != null && valido.test(id)) {
				destino.add(id);
			}
		}
	}

	private static long semente(Instant now, String userId) {
		long x = now.toEpochMilli() ^ ((long) userId.hashCode() * 0x9E3779B97F4A7C15L);
		x ^= (x >>> 33);
		x *= 0xFF51AFD7ED558CCDL;
		x ^= (x >>> 33);
		return x == 0L ? 0x2545F4914F6CDD1DL : x;
	}

	private static void colocarOuNulo(ObjectNode node, String campo, String valor) {
		if (valor == null) {
			node.putNull(campo);
		}
		else {
			node.put(campo, valor);
		}
	}

	private static String hoje(Instant now) {
		return LocalDate.from(now.atZone(ZONE)).toString();
	}

	private static long textoLong(JsonNode node, String campo, long padrao) {
		JsonNode valor = node.path(campo);
		if (valor.isNumber()) {
			return valor.asLong();
		}
		if (valor.isString()) {
			try {
				return Long.parseLong(valor.asString().trim());
			}
			catch (NumberFormatException invalido) {
				return padrao;
			}
		}
		return padrao;
	}

	private static String texto(JsonNode node, String campo, String padrao) {
		JsonNode valor = node.path(campo);
		return valor.isString() ? valor.asString() : padrao;
	}

	private static long limitar(long valor, long minimo, long maximo) {
		return Math.max(minimo, Math.min(maximo, valor));
	}

	private static EventoView ev(String tipo, String alvo, long valor, String ref) {
		return new EventoView(tipo, alvo, valor, 0L, false, false, ref);
	}
}
