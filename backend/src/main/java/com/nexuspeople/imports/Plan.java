package com.nexuspeople.imports;

import com.nexuspeople.datahub.EmployeeField;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** O que vai acontecer com cada linha. A prévia mostra este plano e a execução o cumpre. */
record Plan(List<Line> lines, Map<EmployeeField, List<Unknown>> unknown, Map<EmployeeField, List<Translated>> translated, List<Absent> absent,
            List<UUID> absentIds, long linked) {
    enum Outcome { CREATE, UPDATE, UNCHANGED, PENDING, SKIPPED, FAILED }

    record Unknown(String text, long lines) {}
    /** Texto da planilha que não é o nome usado no Hub e o valor que ele assumiu; a pessoa pode corrigir. */
    record Translated(String text, String value, long lines) {}
    record Absent(UUID id, String name) {}
    record Candidate(UUID id, String name) {}

    static final class Line {
        final int number;
        final Map<EmployeeField, String> values = new EnumMap<>(EmployeeField.class);
        final Map<EmployeeField, String> transformations = new EnumMap<>(EmployeeField.class);
        final Map<EmployeeField, String> toCreate = new EnumMap<>(EmployeeField.class); // referência que será criada na execução
        final List<String> messages = new ArrayList<>();
        final List<EmployeeField> changed = new ArrayList<>();
        final Map<EmployeeField, String> before = new EnumMap<>(EmployeeField.class); // o que esta fonte dizia
        final List<Candidate> candidates = new ArrayList<>();
        String externalId;
        UUID employeeId;
        /** Preenchido quando esta linha é um vínculo antigo da pessoa de outra linha do mesmo arquivo. */
        Line current;
        Outcome outcome;

        Line(int number) { this.number = number; }

        void fail(String message) {
            outcome = Outcome.FAILED;
            if (!messages.contains(message)) messages.add(message);
        }

        boolean failed() { return outcome == Outcome.FAILED; }
    }
}
