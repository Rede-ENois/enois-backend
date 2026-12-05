package com.socialcoisa.rede.network.application;

import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

import com.socialcoisa.rede.network.application.port.out.StorageCatalogRepository;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * A cota de bytes por participante — a conta de quem <b>usa</b> o Storage (brief §10, "quotas";
 * §7, "não permitir que o armazenamento do Énóis consuma espaço além do limite configurado").
 *
 * <p><b>O teto de quem cede é outro.</b> O nó tem disco livre e espaço declarado (§7), e é a
 * colocação que os mede. Sem a cota de quem usa, um participante com credencial S3 enche o disco e
 * a cota dos nós, e o upload dos outros passa a responder {@code 507 STORAGE_NO_CEDENT_SPACE} — o
 * vizinho paga pelo vizinho.</p>
 *
 * <p><b>O que conta.</b> O que o participante já tem no catálogo ({@code bytesOwnedBy}: versões
 * correntes, sem lápide) mais o que ele tem reservado em partes de multipart abertas, quando a
 * instalação tem essa conta. {@code 0} em {@code rede.storage.max-bytes-per-owner} desliga o teto.</p>
 *
 * <p><b>A conta é um ponto só</b> ({@link #exigir}), usada na abertura, no envio de cada parte e na
 * conclusão, para as três não divergirem. O que cada participante já ocupa fica em memória — é
 * cache, não fonte da verdade: a fonte é o banco.</p>
 */
@Service
public class StorageOwnerQuota {

	/** O teto desta instalação em bytes; {@code 0} quando desligada (doc 20 §10). */
	private final long maxBytesPerOwner;

	/**
	 * O que cada participante já ocupa, <b>nesta instância</b>, a partir do que o banco respondeu na
	 * primeira leitura. É cache, não fonte da verdade: a fonte é {@code bytesOwnedBy}.
	 */
	private final Map<String, Long> usadoPorDono = new java.util.concurrent.ConcurrentHashMap<>();

	/**
	 * O banco, para a única conta que a cota não consegue fazer sozinha: o que o multipart tem
	 * <b>reservado</b> por conta, em partes abertas. Nulo = instalação sem banco para essa conta
	 * (teste unitário), e aí o reservado é zero.
	 */
	@Nullable
	private final JdbcTemplate jdbc;

	private final StorageCatalogRepository catalog;

	StorageOwnerQuota(StorageCatalogRepository catalog,
			@Value("${rede.storage.max-bytes-per-owner:0}") long maxBytesPerOwner, @Nullable JdbcTemplate jdbc) {
		this.catalog = catalog;
		this.maxBytesPerOwner = Math.max(0, maxBytesPerOwner);
		this.jdbc = jdbc;
	}

	/** A cota com o tamanho da gravação já na conta, e o que está reservado em partes abertas. */
	void exigir(String actorId, long acrescimo) {
		exigir(actorId, acrescimo, reservadoEmPartes(actorId));
	}

	/** O reservado em partes abertas desta conta — zero quando a instalação não tem multipart. */
	long reservadoEmPartes(String actorId) {
		if (jdbc == null || maxBytesPerOwner <= 0 || actorId == null || actorId.isBlank()) {
			return 0;
		}
		Long valor = jdbc.queryForObject("""
			select coalesce(sum(p.bytes), 0) from network_storage_multipart_parts p
			join network_storage_multipart_uploads u on u.upload_id = p.upload_id
			where u.owner_user_id = ?
			""", Long.class, actorId);
		return valor == null ? 0 : Math.max(0, valor);
	}

	/**
	 * A cota de uma conta, com o que ela ocupa e o que ela reserva.
	 *
	 * <p><b>Antes</b> a abertura ({@code beginUpload}) só perguntava {@code usado >= limite}: o espaço
	 * reservado em partes de multipart aberto era invisível ali, então quem tinha a cota inteira em
	 * partes ainda abria um upload e só descobria na conclusão — depois de o corpo ter percorrido a
	 * rede e sido montado em disco. O {@code >=} também deixava passar a abertura de uma conta
	 * exatamente no limite, que só podia terminar em {@code 507} de qualquer forma.</p>
	 *
	 * <p><b>Agora</b> a mesma conta ({@code usado + reservado + esta parte}) vale na abertura e no
	 * envio da parte, e a abertura recusa já quando o reservado sozinho não deixa espaço. A mensagem
	 * carrega os dois números quando há reservado — o participante precisa saber que o espaço que
	 * falta está num upload aberto, e não em objeto gravado.</p>
	 */
	void exigir(String actorId, long acrescimo, long reservado) {
		if (maxBytesPerOwner <= 0 || actorId == null || actorId.isBlank()) {
			return;
		}
		long usado = usadoPorDono.computeIfAbsent(actorId, catalog::bytesOwnedBy);
		// `>=` no que não cresce: uma conta já cheia — ou com o espaço todo reservado em partes —
		// não abre upload que só pode terminar em 507. Com uma gravação em curso, a conta é `>`:
		// cabe exatamente o que sobra.
		boolean cheio = acrescimo <= 0 ? usado + Math.max(0, reservado) >= maxBytesPerOwner
			: usado + Math.max(0, reservado) + acrescimo > maxBytesPerOwner;
		if (cheio) {
			String emPartes = reservado > 0
				? ", tem " + reservado + " em partes abertas" : "";
			throw new ApiException(507, "STORAGE_OWNER_QUOTA_EXCEEDED",
				"O participante ja ocupa " + usado + " bytes" + emPartes + (acrescimo > 0
					? ", esta gravacao soma " + acrescimo : "")
					+ " e a cota desta instalacao e " + maxBytesPerOwner + " bytes.");
		}
	}

	/**
	 * Quanto o participante ocupa e quanto pode ocupar — a leitura que faltava.
	 *
	 * <p>Até o ciclo 80 a cota só existia na <b>recusa</b>: quem recebia {@code 507} ficava sabendo os
	 * números daquele instante, e mais ninguém. O brief §18 pede que o participante "consulte espaço
	 * utilizado" e que a interface informe "quais recursos estão sendo utilizados"; sem esta leitura,
	 * ele só descobria o limite ao bater nele, e não tinha como planejar (apagar antes de encher,
	 * pedir mais cota ao operador).</p>
	 *
	 * <p><b>Lido do banco, não do cache.</b> O cache de {@code usadoPorDono} é otimização do caminho
	 * de gravação e conta só o que esta instância viu; um painel que respondesse por ele mostraria um
	 * número diferente do que a próxima recusa vai usar, conforme a instância que atendeu. A leitura
	 * é uma consulta indexada por {@code created_by}.</p>
	 *
	 * @param limite  a cota em bytes; {@code 0} quando desligada
	 * @param usado   o que hoje conta contra ela ({@code bytesOwnedBy}: correntes, sem lápide)
	 * @param livre   o que ainda cabe; {@code null} quando a cota está desligada, porque "sem limite"
	 *                não é um número — {@code 0} ali diria "cheio"
	 */
	public record Cota(long limite, long usado, Long livre) {
	}

	/** A cota deste participante, para o painel. Ver {@link Cota}. */
	public Cota cotaDe(String actorId) {
		long usado = actorId == null || actorId.isBlank() ? 0L : catalog.bytesOwnedBy(actorId);
		if (maxBytesPerOwner <= 0) {
			return new Cota(0L, usado, null);
		}
		return new Cota(maxBytesPerOwner, usado, Math.max(0L, maxBytesPerOwner - usado));
	}

	/**
	 * A cota com as partes abertas de um multipart já na conta.
	 *
	 * <p><b>Por que existe.</b> A cota era conferida na abertura do upload e na conclusão, e nunca nas
	 * partes: um participante com cota de 1 MB abria um multipart, mandava 10 000 partes de 5 MiB (o
	 * máximo que o protocolo aceita) e nunca concluía — 50 GiB de disco reservados, com a cota só
	 * olhando quando já era tarde. O {@code abort} existe, mas quem abusa não o chama.</p>
	 *
	 * <p><b>O que conta.</b> O que já está no catálogo ({@code bytesOwnedBy}) mais o que já está
	 * reservado em partes abertas desta conta, menos a parte que este envio substitui. O espaço é
	 * reservado no envio da parte, não na conclusão — é ali que ele passa a ocupar disco.</p>
	 */
	void exigirDasPartes(String actorId, long reservedPartsBytes, long estaParte) {
		// A conta é a mesma da abertura e da conclusão — um ponto só, para as três não divergirem.
		exigir(actorId, Math.max(0, estaParte), Math.max(0, reservedPartsBytes));
	}

	/**
	 * O que o participante passou a ocupar. Chamado só quando o corpo foi de fato gravado e medido —
	 * a cota segue os bytes do catálogo, não os tentados.
	 */
	void somarUso(String actorId, long bytes) {
		if (maxBytesPerOwner <= 0 || actorId == null || actorId.isBlank()) {
			return;
		}
		usadoPorDono.merge(actorId, bytes, Long::sum);
	}

	/**
	 * O que o participante deixou de ocupar. Chamado quando o objeto sai da conta do banco — exclusão,
	 * expiração, retenção ou versão substituída.
	 *
	 * <p><b>Antes:</b> o cache só somava. O número inicial vem de {@code bytesOwnedBy} (que exclui
	 * lápide e versão substituída), mas a partir do primeiro upload ele era a única fonte, e nada o
	 * descontava. Quem enchia a cota, apagava tudo e tentava de novo recebia {@code 507} até o
	 * processo reiniciar, com o número do que já não existia.</p>
	 *
	 * <p>A conta nunca fica negativa: um {@code DELETED} marcado duas vezes (corrida com a varredura)
	 * não pode transformar o desconto em crédito para um upload futuro. Negativo é "não sei", e é
	 * melhor esquecer o valor e reler o banco na próxima vez ({@code remove}).</p>
	 */
	void esquecer(String actorId) {
		if (maxBytesPerOwner <= 0 || actorId == null || actorId.isBlank()) {
			return;
		}
		// Esquecer é mais seguro do que descontar: o que sai da conta são as bytes daquela linha, e
		// quem descontasse pelo tamanho da versão corrente erraria na versão substituída (tamanho
		// diferente, dono diferente). A releitura no próximo upload é uma consulta indexada por
		// `created_by`, e acontece uma vez por participante que acabou de mudar a própria conta.
		usadoPorDono.remove(actorId);
	}
}