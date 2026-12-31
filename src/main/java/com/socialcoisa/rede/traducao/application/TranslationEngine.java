package com.socialcoisa.rede.traducao.application;

/** Motor de tradução de texto puro. A implementação padrão fala com o LibreTranslate interno. */
public interface TranslationEngine {

	boolean available();

	/**
	 * Traduz o texto (já com os trechos protegidos trocados por tokens) do idioma de origem para o
	 * destino. {@code sourceLanguage} pode ser {@code und} (detecção automática no motor).
	 */
	String translate(String text, String sourceLanguage, String targetLanguage);
}
