package com.socialcoisa.rede.events.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.calendar.application.CalendarSourceService;
import com.socialcoisa.rede.events.application.port.out.EventRepository;
import com.socialcoisa.rede.events.domain.Event;
import com.socialcoisa.rede.notifications.application.NotificationService;
import com.socialcoisa.rede.shared.application.CacheInvalidator;
import com.socialcoisa.rede.shared.sanctions.SanctionGateReader;
import com.socialcoisa.rede.shared.security.SuspiciousText;

/** A vitrine de eventos filtra autor banido em lote, sem uma consulta por evento. */
class EventListBatchTests {

	@Test
	void listaEventosFiltraBanidosComUmaConsultaEmLote() {
		EventRepository repository = mock(EventRepository.class);
		SanctionGateReader sanctions = mock(SanctionGateReader.class);
		Instant now = Instant.parse("2026-12-27T12:00:00Z");
		EventService service = new EventService(repository, sanctions, new SuspiciousText("probe"),
			Clock.fixed(now, ZoneOffset.UTC), mock(CacheInvalidator.class), mock(CalendarSourceService.class),
			mock(NotificationService.class));
		Event visivel = event("e_visivel", "u_visivel");
		Event banido = event("e_banido", "u_banido");
		when(repository.findAll(any(), any(), any(), any(), anyBoolean(), anyInt()))
			.thenReturn(List.of(visivel, banido));
		when(sanctions.bannedAmong(any())).thenReturn(Set.of("u_banido"));

		var page = service.list("ONLINE", null, null, null, 10, false, false);

		assertThat(page.items()).extracting(Event::id).containsExactly("e_visivel");
		verify(sanctions).bannedAmong(any());
		verify(sanctions, never()).banned(anyString());
	}

	private static Event event(String id, String author) {
		return Event.create(id, "Evento " + id, "2026-12-28", "12:00", "ONLINE", "Host", null, null, null,
			author, Instant.parse("2026-12-01T12:00:00Z"));
	}
}
