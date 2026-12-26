package com.nexuspeople.datahub;

import com.nexuspeople.shared.ApiException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** Campos do modelo canônico de colaborador. A normalização garante que valores equivalentes de fontes diferentes sejam iguais. */
public enum EmployeeField {
    FULL_NAME("Nome completo", Type.TEXT, false, "full_name"),
    CPF("CPF", Type.CPF, true, null),
    EMAIL("E-mail corporativo", Type.EMAIL, false, null),
    STATUS("Situação", Type.STATUS, false, "status"),
    HIRED_ON("Admissão", Type.DATE, false, "hired_on"),
    TERMINATED_ON("Desligamento", Type.DATE, false, "terminated_on"),
    UNIT("Unidade", Type.REFERENCE, false, "unit_id"),
    DEPARTMENT("Departamento", Type.REFERENCE, false, "department_id"),
    POSITION("Cargo", Type.REFERENCE, false, "job_position_id"),
    COST_CENTER("Centro de custo", Type.REFERENCE, false, "cost_center_id"),
    WORK_SCHEDULE("Jornada", Type.TEXT, false, null),
    SALARY("Salário", Type.MONEY, true, null);

    public enum Type { TEXT, CPF, EMAIL, STATUS, DATE, REFERENCE, MONEY }

    public final String label;
    public final Type type;
    public final boolean sensitive;
    /** Coluna de employee que espelha o valor consolidado, quando existe. */
    final String column;

    EmployeeField(String label, Type type, boolean sensitive, String column) {
        this.label = label;
        this.type = type;
        this.sensitive = sensitive;
        this.column = column;
    }

    public String referenceTable() { return type == Type.REFERENCE ? column.substring(0, column.length() - 3) : null; }

    /** Nulo quando a fonte não informa o campo. */
    public String normalize(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String value = raw.strip().replaceAll("\\s+", " ");
        return switch (type) {
            case TEXT -> value.length() <= 200 ? value : invalid("ultrapassa 200 caracteres");
            case EMAIL -> value.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+") && value.length() <= 200
                    ? value.toLowerCase(Locale.ROOT) : invalid("não é um e-mail válido");
            case CPF -> cpf(value);
            case STATUS -> Set.of("ACTIVE", "ON_LEAVE", "TERMINATED").contains(value) ? value : invalid("não é uma situação válida");
            case DATE -> date(value);
            case REFERENCE -> uuid(value);
            case MONEY -> money(value);
        };
    }

    private String date(String value) {
        try {
            var date = LocalDate.parse(value);
            return date.getYear() >= 1900 && date.getYear() <= 2200 ? date.toString() : invalid("está fora do intervalo aceito");
        } catch (DateTimeParseException e) {
            return invalid("não é uma data válida");
        }
    }

    private String uuid(String value) {
        try {
            return UUID.fromString(value).toString();
        } catch (IllegalArgumentException e) {
            return invalid("não foi encontrado");
        }
    }

    private String money(String value) {
        return value.matches("\\d{1,10}(\\.\\d{1,2})?") ? new BigDecimal(value).setScale(2).toPlainString() : invalid("não é um valor válido");
    }

    private String cpf(String value) {
        String digits = value.replaceAll("[.\\-\\s]", "");
        if (!digits.matches("\\d{11}") || digits.chars().distinct().count() == 1
                || digit(digits, 9) != digits.charAt(9) - '0' || digit(digits, 10) != digits.charAt(10) - '0')
            return invalid("não é um CPF válido");
        return digits;
    }

    private static int digit(String digits, int length) {
        int sum = 0;
        for (int i = 0; i < length; i++) sum += (digits.charAt(i) - '0') * (length + 1 - i);
        return sum * 10 % 11 % 10;
    }

    private String invalid(String why) { throw ApiException.invalid(label + ": " + why + "."); }
}
