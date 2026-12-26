package com.nexuspeople.imports;

import java.text.Normalizer;
import java.util.Locale;

final class Text {
    private Text() {}

    /** Forma usada para comparar textos de sistemas diferentes: sem acentos, caixa, pontuação ou espaços repetidos. */
    static String key(String raw) {
        return Normalizer.normalize(raw, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }
}
