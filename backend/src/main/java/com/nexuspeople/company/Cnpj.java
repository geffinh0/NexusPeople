package com.nexuspeople.company;

import com.nexuspeople.shared.ApiException;

/** Valida CNPJ numérico e alfanumérico (formato vigente desde julho de 2026). Guarda sem pontuação. */
final class Cnpj {
    private Cnpj() {}

    static String normalize(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String value = raw.replaceAll("[.\\-/\\s]", "").toUpperCase();
        if (!value.matches("[0-9A-Z]{12}[0-9]{2}") || value.chars().distinct().count() == 1
                || digit(value, 12) != value.charAt(12) - '0' || digit(value, 13) != value.charAt(13) - '0')
            throw ApiException.invalid("CNPJ inválido.");
        return value;
    }

    private static int digit(String value, int length) {
        int sum = 0;
        for (int i = length - 1, weight = 2; i >= 0; i--, weight = weight == 9 ? 2 : weight + 1)
            sum += (value.charAt(i) - '0') * weight;
        int rest = sum % 11;
        return rest < 2 ? 0 : 11 - rest;
    }
}
