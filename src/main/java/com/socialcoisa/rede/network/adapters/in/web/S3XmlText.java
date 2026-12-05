package com.socialcoisa.rede.network.adapters.in.web;

import java.util.ArrayList;
import java.util.List;

/**
 * A leitura simples dos documentos XML que o cliente manda: {@code <Bloco>…</Bloco>} em ordem e o
 * texto entre duas marcações.
 *
 * <p><b>Sem regex.</b> As expressões que estavam aqui tinham {@code .*?} dos dois lados sobre o
 * corpo inteiro do chamador — retrocesso que o CodeQL marca e que erra em qualquer formatação que
 * não a esperada. A varredura por {@code indexOf} é {@code O(n)} por construção.</p>
 */
final class S3XmlText {

	private S3XmlText() {
	}

	/** Os trechos de cada {@code <Bloco>…</Bloco>} do XML, na ordem. */
	static List<String> trechosDe(String texto, String bloco) {
		List<String> trechos = new ArrayList<>();
		int cursor = 0;
		while (true) {
			int abre = texto.indexOf("<" + bloco + ">", cursor);
			if (abre < 0) {
				break;
			}
			int fecha = texto.indexOf("</" + bloco + ">", abre);
			if (fecha < 0) {
				break;
			}
			trechos.add(texto.substring(abre + bloco.length() + 2, fecha));
			cursor = fecha + bloco.length() + 3;
		}
		return trechos;
	}

	/** O texto entre {@code abre}/{@code fecha}, ou {@code null} se algum faltar. */
	static String entre(String trecho, String abre, String fecha) {
		int i = trecho.indexOf(abre);
		if (i < 0) {
			return null;
		}
		int f = trecho.indexOf(fecha, i + abre.length());
		if (f < 0) {
			return null;
		}
		return trecho.substring(i + abre.length(), f);
	}

}