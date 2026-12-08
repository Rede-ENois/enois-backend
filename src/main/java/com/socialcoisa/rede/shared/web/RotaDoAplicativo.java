package com.socialcoisa.rede.shared.web;

import java.util.List;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.RequestMappingInfoHandlerMapping;

/**
 * Pergunta pública à superfície do roteador ({@link RouteSurface}), para camadas que respondem antes
 * do {@link FallbackSurfaceFilter} e precisam saber se o caminho é do aplicativo: rota real nunca é
 * decoy, e caminho fora da superfície segue com o comportamento de antes.
 */
public interface RotaDoAplicativo {

	/** O caminho é servido pelo aplicativo? Em caso de dúvida, a resposta conservadora é sim. */
	boolean conhecido(String caminho);

	/** A superfície do roteador, ligada ao bean interno. */
	@Component
	class DaSuperficie implements RotaDoAplicativo {

		private final RouteSurface superficie;

		DaSuperficie(ObjectProvider<List<RequestMappingInfoHandlerMapping>> mappings) {
			this.superficie = new RouteSurface(mappings);
		}

		@Override
		public boolean conhecido(String caminho) {
			return superficie.conhecido(caminho);
		}
	}
}
