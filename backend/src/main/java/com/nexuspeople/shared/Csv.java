package com.nexuspeople.shared;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

/** Linhas de CSV como o Excel em português espera: ponto e vírgula, datas brasileiras e tudo entre aspas. */
public final class Csv {
    private Csv() {}

    public static String line(List<?> cells) { return cells.stream().map(Csv::cell).collect(Collectors.joining(";")) + "\r\n"; }

    /** O apóstrofo impede que o Excel execute como fórmula um texto vindo de fora. */
    private static String cell(Object value) {
        String text = value == null ? "" : value instanceof LocalDate d ? "%02d/%02d/%d".formatted(d.getDayOfMonth(), d.getMonthValue(), d.getYear()) : value.toString();
        if (!text.isEmpty() && "=+-@\t\r".indexOf(text.charAt(0)) >= 0) text = "'" + text;
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }
}
