package com.nexuspeople.imports;

import com.nexuspeople.datahub.EmployeeField;

import java.util.Map;
import java.util.UUID;

/**
 * Tudo o que a pessoa decide sobre o arquivo.
 *
 * @param columns   posição da coluna → {@link #EXTERNAL_ID} ou nome de {@link EmployeeField}
 * @param values    por campo, texto da planilha → valor do Hub (id, situação ou {@link #CREATE})
 * @param decisions por linha, o que fazer com uma possível duplicidade; ignorar serve para qualquer linha
 * @param sameName  quem tem o mesmo nome de uma única pessoa, sem CPF que contradiga, é essa pessoa
 */
record Options(String sheet, Integer headerLine, Map<Integer, String> columns, DateOrder dateOrder, boolean blankRemoves,
               Map<EmployeeField, Map<String, String>> values, Map<Integer, Decision> decisions, boolean sameName) {
    static final String EXTERNAL_ID = "EXTERNAL_ID";
    static final String CREATE = "CREATE";

    enum DateOrder { DMY, MDY }
    enum Action { CREATE, LINK, SKIP }
    record Decision(Action action, UUID employeeId) {}

    Options {
        columns = columns == null ? Map.of() : Map.copyOf(columns);
        values = values == null ? Map.of() : Map.copyOf(values);
        decisions = decisions == null ? Map.of() : Map.copyOf(decisions);
        dateOrder = dateOrder == null ? DateOrder.DMY : dateOrder;
    }
}
