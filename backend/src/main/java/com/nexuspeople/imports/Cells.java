package com.nexuspeople.imports;

import com.nexuspeople.datahub.EmployeeField;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.regex.Pattern;

/** Converte o texto de uma célula para a forma que {@link EmployeeField#normalize} espera. O que não reconhece passa adiante e é recusado lá. */
final class Cells {
    private static final Pattern DATE = Pattern.compile("(\\d{1,2})[/.-](\\d{1,2})[/.-](\\d{4}|\\d{2})( .*)?");
    private static final Pattern ISO = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})([T ].*)?");

    private Cells() {}

    static String convert(EmployeeField field, String raw, Options.DateOrder order) {
        return switch (field.type) {
            case DATE -> date(raw, order);
            case MONEY -> money(raw);
            // O Excel descarta zeros à esquerda quando o CPF está como número.
            case CPF -> raw.matches("\\d{8,10}") ? "0".repeat(11 - raw.length()) + raw : raw;
            default -> raw;
        };
    }

    private static String date(String raw, Options.DateOrder order) {
        if (raw.matches("[0/.\\- :]+")) return ""; // "00/00/0000" e afins significam vazio em muitos sistemas
        var iso = ISO.matcher(raw);
        if (iso.matches()) return iso.group(1);
        var m = DATE.matcher(raw);
        if (!m.matches()) return raw;
        int a = Integer.parseInt(m.group(1)), b = Integer.parseInt(m.group(2)), year = Integer.parseInt(m.group(3));
        if (m.group(3).length() == 2) year += year <= LocalDate.now().getYear() % 100 + 1 ? 2000 : 1900;
        try {
            return (order == Options.DateOrder.DMY ? LocalDate.of(year, b, a) : LocalDate.of(year, a, b)).toString();
        } catch (DateTimeException e) {
            return raw;
        }
    }

    /** "R$ 4.500,50", "4500,5", "4500.50" e "4,500.50": o último separador seguido de 1 ou 2 dígitos é o decimal. */
    private static String money(String raw) {
        String s = raw.replaceAll("[R$\\s\\u00A0]", "");
        int last = Math.max(s.lastIndexOf(','), s.lastIndexOf('.'));
        if (last < 0) return s;
        String decimals = s.substring(last + 1);
        // "1.234" e "1.234.567": ponto seguido de três dígitos é milhar.
        if (decimals.length() == 3 && s.charAt(last) == '.' && s.matches("\\d{1,3}(\\.\\d{3})+")) return s.replace(".", "");
        return s.substring(0, last).replaceAll("[.,]", "") + "." + decimals;
    }
}
