package com.socialcoisa.rede.dailygames;

import java.text.Normalizer;
import java.util.Locale;

/** Pure rules for letter guesses (5-letter word, double and Ache Facil 7-letter words). */
public final class WordRules {
    private WordRules() {}

    public static String normalize(String input) {
        if (input == null) return "";
        return Normalizer.normalize(input.trim(), Normalizer.Form.NFD)
            .replaceAll("\\p{M}", "").toUpperCase(Locale.ROOT);
    }

    /** Avalia um palpite contra uma resposta do mesmo tamanho, sem contar letras a mais. */
    public static String[] evaluate(String answer, String guess) {
        if (answer == null || guess == null || answer.isEmpty() || answer.length() > 26
            || guess.length() != answer.length()
            || !answer.matches("[A-Z]+") || !guess.matches("[A-Z]+"))
            throw new IllegalArgumentException("Palavra deve ter o mesmo numero de letras.");
        int length = answer.length();
        String[] result = new String[length];
        int[] remaining = new int[26];
        for (int i = 0; i < length; i++) {
            if (answer.charAt(i) == guess.charAt(i)) result[i] = "CORRECT";
            else remaining[answer.charAt(i) - 'A']++;
        }
        for (int i = 0; i < length; i++) if (result[i] == null) {
            int letter = guess.charAt(i) - 'A';
            if (remaining[letter] > 0) { result[i] = "PRESENT"; remaining[letter]--; }
            else result[i] = "ABSENT";
        }
        return result;
    }
}
