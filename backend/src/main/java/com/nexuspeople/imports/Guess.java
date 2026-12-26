package com.nexuspeople.imports;

import com.nexuspeople.datahub.EmployeeField;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** Sugere onde está o cabeçalho, o que é cada coluna e o que significa cada situação. A pessoa sempre pode corrigir. */
final class Guess {
    private static final Map<String, String> ALIASES = new LinkedHashMap<>();
    private static final Map<String, String> STATUS = new HashMap<>();
    private static final Pattern DAY_FIRST_DATE = Pattern.compile("(\\d{1,2})[/.-](\\d{1,2})[/.-]\\d{2,4}.*");

    static {
        alias(Options.EXTERNAL_ID, "matricula", "registro", "chapa", "re", "codigo", "cod", "id", "matricula funcionario", "codigo funcionario",
                "cod funcionario", "id funcionario", "numero registro", "numero matricula", "codigo empregado", "cod empregado", "codigo colaborador",
                "id colaborador", "matricula colaborador", "numero cadastro", "cadastro", "cracha");
        alias(EmployeeField.FULL_NAME, "nome", "nome completo", "funcionario", "colaborador", "empregado", "nome funcionario", "nome colaborador",
                "nome empregado", "trabalhador");
        alias(EmployeeField.CPF, "cpf", "numero cpf", "cpf funcionario", "cpf colaborador", "documento cpf");
        alias(EmployeeField.EMAIL, "email", "e mail", "email corporativo", "e mail corporativo", "email empresa", "email profissional", "e mail profissional");
        alias(EmployeeField.STATUS, "situacao", "status", "situacao funcionario", "situacao colaborador", "situacao atual", "descricao situacao");
        alias(EmployeeField.HIRED_ON, "admissao", "data admissao", "dt admissao", "data contratacao", "inicio contrato");
        alias(EmployeeField.TERMINATED_ON, "demissao", "desligamento", "rescisao", "data demissao", "data desligamento", "data rescisao", "dt demissao",
                "dt desligamento", "dt rescisao", "fim contrato");
        alias(EmployeeField.UNIT, "unidade", "filial", "estabelecimento", "local", "loja", "nome filial", "local trabalho", "descricao filial");
        alias(EmployeeField.DEPARTMENT, "departamento", "setor", "area", "secao", "depto", "lotacao", "descricao departamento", "nome departamento",
                "descricao secao", "descricao setor");
        alias(EmployeeField.POSITION, "cargo", "funcao", "descricao cargo", "nome cargo", "descricao funcao");
        alias(EmployeeField.COST_CENTER, "centro custo", "ccusto", "cc", "c custo", "descricao centro custo");
        alias(EmployeeField.WORK_SCHEDULE, "jornada", "horario", "escala", "turno", "jornada trabalho", "carga horaria", "horario trabalho");
        alias(EmployeeField.SALARY, "salario", "salario base", "salario atual", "vlr salario", "valor salario", "salario nominal", "remuneracao");
        alias(EmployeeField.PHONE, "telefone", "celular", "fone", "telefone celular", "contato");
        alias(EmployeeField.BIRTH_DATE, "nascimento", "data nascimento", "dt nascimento", "aniversario");
        alias(EmployeeField.EMERGENCY_CONTACT, "contato emergencia", "telefone emergencia");
        alias(EmployeeField.MANAGER, "gestor", "gestor direto", "gestor imediato", "lider", "supervisor", "chefia imediata", "coordenador");
        alias(EmployeeField.TRIAL_FIRST_ENDS_ON, "fim primeiro periodo experiencia", "vencimento 1 experiencia", "1 vencimento experiencia", "primeiro vencimento experiencia");
        alias(EmployeeField.TRIAL_ENDS_ON, "fim experiencia", "termino experiencia", "vencimento experiencia", "experiencia ate", "2 vencimento experiencia", "vencimento 2 experiencia");
        alias(EmployeeField.VACATION_LIMIT, "limite ferias", "limite gozo", "limite para gozo", "limite gozo ferias", "data limite ferias", "limite concessivo", "fim periodo concessivo", "vencimento ferias");
        alias(EmployeeField.VACATION_STARTS_ON, "inicio ferias", "ferias programadas", "data ferias", "inicio gozo");
        alias(EmployeeField.MEDICAL_EXAM_DUE, "vencimento exame", "vencimento aso", "validade aso", "proximo exame", "vencimento periodico", "data vencimento exame");
        alias(EmployeeField.LEAVE_ENDS_ON, "retorno previsto", "previsao retorno", "data retorno", "fim afastamento");
        alias(EmployeeField.TERMINATION_REASON, "motivo desligamento", "motivo demissao", "motivo rescisao", "tipo desligamento", "tipo rescisao");
        alias(EmployeeField.TRANSPORT_VOUCHER, "vale transporte", "vt");
        alias(EmployeeField.MEAL_VOUCHER, "vale refeicao", "vale alimentacao", "vr", "va");
        alias(EmployeeField.HEALTH_PLAN, "plano saude", "convenio medico", "assistencia medica");

        status("ACTIVE", "active", "ativo", "ativa", "trabalhando", "normal", "em atividade", "admitido", "ferias", "em ferias");
        status("ON_LEAVE", "on leave", "afastado", "afastada", "licenca", "em licenca", "auxilio doenca", "licenca maternidade", "inss", "afastado inss");
        status("TERMINATED", "terminated", "desligado", "desligada", "demitido", "demitida", "rescindido", "rescisao", "inativo", "inativa");
        status("WITHDRAWN", "withdrawn", "nao admitido", "nao admitida", "desistente", "desistencia", "admissao cancelada");
    }

    private Guess() {}

    private static void alias(Object target, String... names) { for (var n : names) ALIASES.put(header(n), target.toString()); }
    private static void status(String status, String... names) { for (var n : names) STATUS.put(n, status); }

    private static String header(String raw) { return Text.key(raw).replaceAll("\\b(de|do|da|dos|das|no|na|nº|n)\\b", " ").replaceAll("\\s+", " ").strip(); }

    /** Destino provável de uma coluna, ou nulo. */
    static String target(String header) {
        String found = ALIASES.get(header(header));
        // Campo aninhado de uma API: "setor.nome" é o setor.
        return found != null || !header.matches(".+\\.(nome|name|descricao|description)") ? found : ALIASES.get(header(header.substring(0, header.lastIndexOf('.'))));
    }

    /** Situação provável para o texto da planilha, com ou sem código na frente ("1 - Trabalhando"), ou nulo. */
    static String status(String raw) {
        String key = Text.key(raw);
        return STATUS.getOrDefault(key, STATUS.get(key.replaceAll("^\\d+ ", "")));
    }

    /** A linha, entre as primeiras, com mais nomes de coluna conhecidos; sem nenhum, a primeira que tenha a maior largura. */
    static int headerLine(List<Table.Row> rows) {
        var first = rows.subList(0, Math.min(rows.size(), 20));
        Table.Row best = first.getFirst();
        long bestScore = -1;
        for (var row : first) {
            long known = row.cells().stream().map(Guess::target).filter(Objects::nonNull).distinct().count();
            long filled = row.cells().stream().filter(c -> !c.isBlank()).count();
            long score = (known >= 2 ? known * 1000 : 0) + filled;
            if (score > bestScore) { best = row; bestScore = score; }
        }
        return best.line();
    }

    /** Mês/dia só quando os dados provam: alguma data tem a segunda parte maior que 12 e nenhuma tem a primeira. */
    static Options.DateOrder dateOrder(List<String> samples) {
        boolean dayFirst = false, monthFirst = false;
        for (var s : samples) {
            var m = DAY_FIRST_DATE.matcher(s);
            if (!m.matches()) continue;
            dayFirst |= Integer.parseInt(m.group(1)) > 12;
            monthFirst |= Integer.parseInt(m.group(2)) > 12;
        }
        return monthFirst && !dayFirst ? Options.DateOrder.MDY : Options.DateOrder.DMY;
    }
}
