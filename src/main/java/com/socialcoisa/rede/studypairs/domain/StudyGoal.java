package com.socialcoisa.rede.studypairs.domain;

import java.text.Normalizer;
import java.time.LocalDate;
import java.time.temporal.IsoFields;
import java.util.Locale;
import java.util.regex.Pattern;

import com.socialcoisa.rede.shared.text.SlugText;
import com.socialcoisa.rede.shared.text.TextNormalizer;

/**
 * The two keys the module matches on.
 *
 * The goal key folds case and accents ("Aprender Rust" and "aprender rúst" become
 * "aprender-rust"), so people who wrote the same goal differently still find each other. The week
 * key is the ISO week ("2026-W44"); the caller picks the date in America/Sao_Paulo.
 */
public final class StudyGoal {

	public static final int MAX_LENGTH = 120;

	private static final Pattern NOT_SLUG = Pattern.compile("[^a-z0-9]+");

	private StudyGoal() {
	}

	/** Normalized slug of the goal; empty when the text has no letter or digit. */
	public static String key(String goal) {
		String slug = TextNormalizer.withoutMarks(
				Normalizer.normalize(goal == null ? "" : goal, Normalizer.Form.NFD).toLowerCase(Locale.ROOT))
			.replaceAll(NOT_SLUG.pattern(), "-");
		slug = SlugText.trimTrailingDashes(slug.startsWith("-") ? slug.substring(1) : slug);
		return slug.length() > MAX_LENGTH ? slug.substring(0, MAX_LENGTH) : slug;
	}

	public static String weekKey(LocalDate date) {
		return String.format("%d-W%02d", date.get(IsoFields.WEEK_BASED_YEAR),
			date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
	}
}
