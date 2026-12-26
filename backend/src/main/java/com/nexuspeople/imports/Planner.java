package com.nexuspeople.imports;

import com.nexuspeople.datahub.EmployeeField;
import com.nexuspeople.datahub.EmployeeHub;
import com.nexuspeople.shared.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Decide o destino de cada linha. Identifica pessoas pela matrícula nesta fonte e, depois, pelo CPF. Nome igual nunca
 * identifica: só levanta uma possível duplicidade para alguém decidir.
 */
@Component
class Planner {
    private static final Set<String> PLAIN_STATUS = Set.of("ativo", "afastado", "desligado");

    private final JdbcClient db;
    private final EmployeeHub hub;

    Planner(JdbcClient db, EmployeeHub hub) {
        this.db = db;
        this.hub = hub;
    }

    private record Known(Map<String, UUID> byExternalId, Map<UUID, String> externalIds, Map<String, UUID> byCpf, Map<UUID, String> names,
                         Map<String, List<UUID>> byName, Map<UUID, Map<EmployeeField, String>> reported,
                         Map<UUID, String> cpfs, Map<UUID, String> salaries) {}

    /**
     * Requer a transação da empresa.
     *
     * @param past a folha é de um mês anterior ao da última desta fonte: só os salários interessam, para o histórico
     */
    Plan plan(UUID sourceId, List<Table.Row> rows, Options options, boolean past) {
        var fields = new LinkedHashMap<Integer, EmployeeField>();
        Integer idColumn = null;
        for (var c : options.columns().entrySet()) {
            if (c.getValue().equals(Options.EXTERNAL_ID)) idColumn = c.getKey();
            else fields.put(c.getKey(), EmployeeField.valueOf(c.getValue()));
        }
        var references = references(fields.values());
        var unknown = new EnumMap<EmployeeField, Map<String, Long>>(EmployeeField.class);
        var translated = new EnumMap<EmployeeField, Map<String, Plan.Translated>>(EmployeeField.class);
        var known = known(sourceId);
        var cells = new HashMap<Integer, List<String>>();

        var lines = new ArrayList<Plan.Line>();
        for (var row : rows) {
            var line = new Plan.Line(row.line());
            lines.add(line);
            cells.put(row.line(), row.cells());
            if (idColumn != null) line.externalId = externalId(row.cell(idColumn), line);
            var decision = options.decisions().get(line.number);
            boolean skipped = decision != null && decision.action() == Options.Action.SKIP, total = isTotal(row);
            var unresolved = skipped || total ? new EnumMap<EmployeeField, Map<String, Long>>(EmployeeField.class) : unknown;
            fields.forEach((column, field) -> read(line, field, row.cell(column), options, references, unresolved, translated));
            if (skipped || total) {
                line.outcome = Plan.Outcome.SKIPPED;
                line.messages.clear();
                line.messages.add(skipped ? "Ignorada por você." : "Parece uma linha de total, não uma pessoa.");
            } else checkDates(line, fields.containsValue(EmployeeField.STATUS));
        }
        markPastPeriods(lines);
        markRepeated(lines, cells);
        var usedNames = new HashMap<String, Integer>();
        for (var line : lines) if (line.outcome == null && line.current == null) match(line, known, options, usedNames, past);
        refuseSamePerson(lines);
        for (var line : lines) if (line.current != null) followCurrent(line);
        if (past) lines.forEach(Planner::keepOnlySalary);

        var present = new HashSet<UUID>();
        lines.forEach(l -> { if (l.employeeId != null) present.add(l.employeeId); if (l.externalId != null) present.add(known.byExternalId().get(l.externalId)); });
        var absent = known.externalIds().keySet().stream().filter(id -> !past && !present.contains(id))
                .map(id -> new Plan.Absent(id, known.names().get(id))).sorted(Comparator.comparing(Plan.Absent::name)).toList();
        var unknownList = new EnumMap<EmployeeField, List<Plan.Unknown>>(EmployeeField.class);
        unknown.forEach((f, texts) -> unknownList.put(f, texts.entrySet().stream().map(e -> new Plan.Unknown(e.getKey(), e.getValue()))
                .sorted(Comparator.comparing(Plan.Unknown::lines).reversed().thenComparing(Plan.Unknown::text)).limit(200).toList()));
        var translatedList = new EnumMap<EmployeeField, List<Plan.Translated>>(EmployeeField.class);
        translated.forEach((f, texts) -> translatedList.put(f, texts.values().stream()
                .sorted(Comparator.comparing(Plan.Translated::lines).reversed().thenComparing(Plan.Translated::text)).limit(200).toList()));
        return new Plan(lines, unknownList, translatedList, absent.stream().limit(100).toList(), absent.stream().map(Plan.Absent::id).toList(), known.externalIds().size());
    }

    private static void keepOnlySalary(Plan.Line line) {
        if (line.failed() || line.outcome == Plan.Outcome.PENDING || line.outcome == Plan.Outcome.SKIPPED && line.current == null) return;
        boolean salary = !line.values.getOrDefault(EmployeeField.SALARY, "").isEmpty();
        line.messages.clear();
        line.changed.clear();
        line.toCreate.clear();
        if (line.employeeId == null || line.current != null || !salary) {
            line.outcome = Plan.Outcome.SKIPPED;
            line.messages.add(line.employeeId == null ? "Não está no cadastro, e uma folha antiga não cadastra ninguém." : line.current != null ? "Vínculo anterior: uma folha antiga só guarda o salário do vínculo mais recente." : "Sem salário.");
            return;
        }
        line.outcome = Plan.Outcome.UPDATE;
        line.changed.add(EmployeeField.SALARY);
        line.messages.add("O salário entra no histórico desse mês. O cadastro não muda.");
    }

    /** Rodapé de folha: "Total", "Total geral: 48 funcionários", "TOTAIS". */
    private static boolean isTotal(Table.Row row) {
        return row.cells().stream().filter(c -> !c.isBlank()).limit(2).anyMatch(c -> Text.key(c).matches("(sub ?)?tota(l|is)( .*)?"));
    }

    /**
     * A mesma pessoa com dois vínculos no arquivo: cada um terminou antes de o seguinte começar. O mais recente é a linha
     * da pessoa; os outros viram vínculos anteriores.
     */
    private static void markPastPeriods(List<Plan.Line> lines) {
        var byCpf = new HashMap<String, List<Plan.Line>>();
        for (var line : lines) {
            String cpf = line.values.getOrDefault(EmployeeField.CPF, "");
            if (line.outcome == null && !cpf.isEmpty()) byCpf.computeIfAbsent(cpf, k -> new ArrayList<>()).add(line);
        }
        for (var group : byCpf.values()) {
            if (group.size() < 2 || group.stream().anyMatch(l -> l.values.getOrDefault(EmployeeField.HIRED_ON, "").isEmpty())
                    || group.stream().map(l -> String.valueOf(l.externalId)).distinct().count() < group.size()) continue;
            group.sort(Comparator.comparing(l -> l.values.get(EmployeeField.HIRED_ON)));
            boolean apart = true;
            for (int i = 0; i + 1 < group.size(); i++) {
                String left = group.get(i).values.getOrDefault(EmployeeField.TERMINATED_ON, "");
                apart &= !left.isEmpty() && left.compareTo(group.get(i + 1).values.get(EmployeeField.HIRED_ON)) < 0;
            }
            if (apart) for (var line : group.subList(0, group.size() - 1)) line.current = group.getLast();
        }
    }

    private static void followCurrent(Plan.Line line) {
        var current = line.current;
        line.employeeId = current.employeeId;
        line.messages.clear();
        if (current.failed() || current.outcome == Plan.Outcome.PENDING || current.outcome == Plan.Outcome.SKIPPED) {
            line.outcome = current.outcome;
            line.messages.add("É um vínculo anterior da pessoa da linha " + current.number + " e segue o que acontecer com ela.");
        } else {
            line.outcome = Plan.Outcome.UPDATE;
            line.messages.add("Vínculo anterior da pessoa da linha " + current.number + ": o período e a matrícula ficam guardados no cadastro dela.");
        }
    }

    private static String externalId(String raw, Plan.Line line) {
        String value = raw.strip();
        if (value.length() > 100) line.fail("Matrícula: ultrapassa 100 caracteres.");
        return value.isEmpty() ? null : value;
    }

    private void read(Plan.Line line, EmployeeField field, String raw, Options options, Map<EmployeeField, Map<String, String>> references,
                      Map<EmployeeField, Map<String, Long>> unknown, Map<EmployeeField, Map<String, Plan.Translated>> translated) {
        String text = raw.strip().replaceAll("\\s+", " ");
        String value = text;
        if (!text.isEmpty() && (field.type == EmployeeField.Type.REFERENCE || field.type == EmployeeField.Type.STATUS)) {
            String chosen = options.values().getOrDefault(field, Map.of()).get(text);
            if (Options.CREATE.equals(chosen) && field.type == EmployeeField.Type.REFERENCE) {
                if (text.length() > 200) line.fail(field.label + ": ultrapassa 200 caracteres.");
                // Quem já existe com este nome é usado, em vez de criado de novo.
                value = references.get(field).get(Text.key(text));
                if (value == null) {
                    translated.computeIfAbsent(field, f -> new HashMap<>()).merge(text, new Plan.Translated(text, Options.CREATE, 1), (a, b) -> new Plan.Translated(text, a.value(), a.lines() + 1));
                    line.toCreate.put(field, text);
                    return;
                }
            } else if (chosen != null && !chosen.isBlank()) value = chosen;
            else value = field.type == EmployeeField.Type.STATUS ? Guess.status(text) : references.get(field).get(Text.key(text));
            if (value == null) {
                unknown.computeIfAbsent(field, f -> new HashMap<>()).merge(text, 1L, Long::sum);
                line.fail(field.label + ": \"" + text + "\" não corresponde a nada no NEXUS PEOPLE.");
                return;
            }
            if (chosen != null || field.type == EmployeeField.Type.STATUS && !PLAIN_STATUS.contains(Text.key(text))) {
                line.transformations.put(field, "Na planilha: " + text);
                translated.computeIfAbsent(field, f -> new HashMap<>()).merge(text, new Plan.Translated(text, value, 1), (a, b) -> new Plan.Translated(text, a.value(), a.lines() + 1));
            }
        } else if (!text.isEmpty()) {
            value = Cells.convert(field, text, options.dateOrder());
            if (!field.sensitive && !value.isEmpty() && !value.equals(text) && !text.equals(brazilian(value))) line.transformations.put(field, "Na planilha: " + text);
        }
        try {
            String normalized = field.normalize(value);
            if (normalized != null) line.values.put(field, normalized);
            else if (options.blankRemoves() && field != EmployeeField.FULL_NAME && field != EmployeeField.STATUS) line.values.put(field, "");
        } catch (ApiException e) {
            line.fail(e.getMessage());
        }
    }

    /** 2024-01-31 → 31/01/2024: mudar só a escrita da data não é uma transformação que interesse a alguém. */
    private static String brazilian(String iso) { return iso.replaceAll("^(\\d{4})-(\\d{2})-(\\d{2})$", "$3/$2/$1"); }

    private static void checkDates(Plan.Line line, boolean statusInFile) {
        String hired = line.values.getOrDefault(EmployeeField.HIRED_ON, ""), terminated = line.values.getOrDefault(EmployeeField.TERMINATED_ON, "");
        if (terminated.isEmpty()) return;
        if (!hired.isEmpty() && terminated.compareTo(hired) < 0) line.fail("O desligamento é anterior à admissão.");
        boolean past = !LocalDate.parse(terminated).isAfter(LocalDate.now());
        if (!statusInFile && past) {
            line.values.put(EmployeeField.STATUS, "TERMINATED");
            line.transformations.put(EmployeeField.STATUS, "Calculado a partir da data de desligamento");
        } else if (past && !"TERMINATED".equals(line.values.getOrDefault(EmployeeField.STATUS, "TERMINATED"))) {
            line.messages.add("Tem data de desligamento, mas a situação não é Desligado.");
        }
    }

    /** Linhas idênticas contam uma vez. Linhas diferentes com a mesma identificação são recusadas: não há como saber qual vale. */
    private void markRepeated(List<Plan.Line> lines, Map<Integer, List<String>> cells) {
        var groups = new HashMap<String, List<Plan.Line>>();
        for (var line : lines) {
            if (line.outcome == Plan.Outcome.SKIPPED || line.current != null) continue;
            if (line.externalId != null) groups.computeIfAbsent("m" + line.externalId, k -> new ArrayList<>()).add(line);
            String cpf = line.values.get(EmployeeField.CPF);
            if (cpf != null && !cpf.isEmpty()) groups.computeIfAbsent("c" + cpf, k -> new ArrayList<>()).add(line);
        }
        groups.forEach((key, group) -> {
            if (group.size() < 2) return;
            var first = group.getFirst();
            String numbers = String.join(", ", group.stream().map(l -> String.valueOf(l.number)).limit(5).toList());
            boolean identical = group.stream().allMatch(l -> l.values.equals(first.values) && l.toCreate.equals(first.toCreate)
                    && Objects.equals(l.externalId, first.externalId) && l.failed() == first.failed());
            for (var line : group) {
                if (!identical) line.fail((key.startsWith("m") ? "Matrícula repetida" : "CPF repetido") + " com dados diferentes nas linhas " + numbers + ".");
                else if (line != first && line.outcome == null) {
                    line.outcome = Plan.Outcome.SKIPPED;
                    line.messages.add(cells.get(line.number).equals(cells.get(first.number)) ? "Repetição idêntica da linha " + first.number + "."
                            : "Nas colunas usadas, tem os mesmos dados da linha " + first.number + "; a diferença está em uma coluna que não será importada.");
                }
            }
        });
    }

    /** Duas linhas que chegaram à mesma pessoa por caminhos diferentes (uma pela matrícula, outra pelo CPF). */
    private static void refuseSamePerson(List<Plan.Line> lines) {
        var byPerson = new HashMap<UUID, List<Plan.Line>>();
        for (var line : lines) if (line.employeeId != null && !line.failed()) byPerson.computeIfAbsent(line.employeeId, k -> new ArrayList<>()).add(line);
        for (var group : byPerson.values()) if (group.size() > 1)
            for (var line : group) line.fail("Mais de uma linha é da mesma pessoa: " + String.join(", ", group.stream().map(l -> String.valueOf(l.number)).toList()) + ".");
    }

    private void match(Plan.Line line, Known known, Options options, Map<String, Integer> usedNames, boolean past) {
        var decision = options.decisions().get(line.number);
        String cpf = line.values.get(EmployeeField.CPF);
        UUID byId = line.externalId == null ? null : known.byExternalId().get(line.externalId);
        UUID byCpf = cpf == null || cpf.isEmpty() ? null : known.byCpf().get(hub.compareKey(EmployeeField.CPF, cpf));
        if (line.externalId == null && (cpf == null || cpf.isEmpty())) { line.fail("Sem matrícula nem CPF, não dá para saber de quem é a linha."); return; }
        if (byId != null && byCpf != null && !byId.equals(byCpf)) {
            line.fail("A matrícula é de " + known.names().get(byId) + ", mas o CPF é de " + known.names().get(byCpf) + ".");
            return;
        }
        String name = line.values.get(EmployeeField.FULL_NAME);
        UUID found = byId != null ? byId : byCpf != null && (line.externalId == null || !known.externalIds().containsKey(byCpf)) ? byCpf : null;
        if (found != null) {
            if (name == null || similar(name, known.names().get(found))) { update(line, found, known, past || decision != null && decision.action() == Options.Action.LINK && found.equals(decision.employeeId())); return; }
            line.candidates.add(new Plan.Candidate(found, known.names().get(found)));
            pendingOr(line, decision, known, (byId != null ? "Esta matrícula é de " : "Este CPF é de ") + known.names().get(found) + ", mas a linha traz outro nome. É a mesma pessoa?", false);
            return;
        }
        if (byCpf != null) {
            line.candidates.add(new Plan.Candidate(byCpf, known.names().get(byCpf)));
            pendingOr(line, decision, known, "Este CPF já tem outra matrícula nesta fonte (" + known.externalIds().get(byCpf) + "). Pode ser uma readmissão.", false);
            return;
        }
        if (name == null) { line.fail("Pessoa nova sem nome."); return; }
        String key = Text.key(name);
        for (UUID id : known.byName().getOrDefault(key, List.of())) if (line.candidates.size() < 5) line.candidates.add(new Plan.Candidate(id, known.names().get(id)));
        Integer earlier = usedNames.putIfAbsent(key, line.number);
        if (!line.candidates.isEmpty()) {
            boolean otherCpf = cpf != null && !cpf.isEmpty() && line.candidates.stream().anyMatch(c -> known.cpfs().containsKey(c.id()));
            if (decision == null && options.sameName() && line.candidates.size() == 1 && !otherCpf && earlier == null) decision = new Options.Decision(Options.Action.LINK, line.candidates.getFirst().id());
            pendingOr(line, decision, known, otherCpf ? "Já existe alguém com este nome, mas com outro CPF. Provavelmente é outra pessoa; confira." : "Já existe alguém com este nome. É a mesma pessoa?", true);
        }
        else if (earlier != null) pendingOr(line, decision, known, "O mesmo nome aparece na linha " + earlier + " com outra identificação.", true);
        else line.outcome = Plan.Outcome.CREATE;
    }

    /** O primeiro nome ou dois outros em comum. Sobrenome de casamento não assusta; matrícula ou CPF digitado errado, sim. */
    private static boolean similar(String a, String b) {
        var one = List.of(Text.key(a).split(" "));
        var other = List.of(Text.key(b).split(" "));
        return one.getFirst().equals(other.getFirst()) || one.stream().filter(w -> w.length() > 2 && other.contains(w)).distinct().count() > 1;
    }

    private void pendingOr(Plan.Line line, Options.Decision decision, Known known, String question, boolean mayCreate) {
        line.messages.add(question);
        if (decision == null) line.outcome = Plan.Outcome.PENDING;
        else if (decision.action() == Options.Action.SKIP) line.outcome = Plan.Outcome.SKIPPED;
        else if (decision.action() == Options.Action.CREATE && mayCreate) line.outcome = Plan.Outcome.CREATE;
        else if (decision.action() == Options.Action.LINK && line.candidates.stream().anyMatch(c -> c.id().equals(decision.employeeId()))) update(line, decision.employeeId(), known, true);
        else line.outcome = Plan.Outcome.PENDING;
    }

    /** @param confirmed alguém já disse que a pessoa da linha é esta, ou a pergunta não cabe */
    private void update(Plan.Line line, UUID employeeId, Known known, boolean confirmed) {
        line.employeeId = employeeId;
        var before = known.reported().getOrDefault(employeeId, Map.of());
        if (comesBack(line, before)) {
            String left = before.get(EmployeeField.TERMINATED_ON);
            line.messages.add("Esta fonte já tinha informado o desligamento" + (left == null ? "" : " em " + brazilian(left)) + ", e o arquivo traz a pessoa sem ele. Pode ser um arquivo antigo.");
            if (!confirmed) {
                line.candidates.add(new Plan.Candidate(employeeId, known.names().get(employeeId)));
                line.outcome = Plan.Outcome.PENDING;
                return;
            }
        }
        String left = before.get(EmployeeField.TERMINATED_ON), hired = line.values.getOrDefault(EmployeeField.HIRED_ON, "");
        if (left != null && hired.compareTo(left) > 0 && line.values.getOrDefault(EmployeeField.TERMINATED_ON, "").isEmpty()) {
            line.values.put(EmployeeField.TERMINATED_ON, ""); // readmissão: o vínculo antigo vai para o histórico
            line.values.putIfAbsent(EmployeeField.STATUS, "ACTIVE");
            line.messages.add("Readmissão: o vínculo encerrado em " + brazilian(left) + " fica guardado como anterior.");
        }
        String salary = line.values.getOrDefault(EmployeeField.SALARY, ""), stored = known.salaries().get(employeeId);
        if (!salary.isEmpty() && stored != null && new BigDecimal(salary).compareTo(new BigDecimal(hub.open(employeeId, EmployeeField.SALARY, stored))) < 0)
            line.messages.add("O salário é menor que o informado antes por esta fonte. Confira.");
        line.values.forEach((field, value) -> {
            String previous = before.get(field);
            if (value.isEmpty() ? previous != null : !(field == EmployeeField.FULL_NAME ? value : hub.compareKey(field, value)).equals(previous)) {
                line.changed.add(field);
                if (previous != null && !field.sensitive) line.before.put(field, previous);
            }
        });
        line.changed.addAll(line.toCreate.keySet());
        boolean newLink = line.externalId != null && !known.byExternalId().containsKey(line.externalId);
        line.outcome = line.changed.isEmpty() && !newLink ? Plan.Outcome.UNCHANGED : Plan.Outcome.UPDATE;
    }

    /** A linha desfaz um desligamento sem trazer uma admissão nova. Uma readmissão tem admissão posterior à saída. */
    private static boolean comesBack(Plan.Line line, Map<EmployeeField, String> before) {
        String left = before.get(EmployeeField.TERMINATED_ON), status = line.values.get(EmployeeField.STATUS), leaves = line.values.get(EmployeeField.TERMINATED_ON);
        if (left == null && !"TERMINATED".equals(before.get(EmployeeField.STATUS)) || leaves != null && !leaves.isEmpty()) return false;
        String hired = line.values.getOrDefault(EmployeeField.HIRED_ON, ""), started = before.getOrDefault(EmployeeField.HIRED_ON, "");
        if (!hired.isEmpty() && (left != null ? hired.compareTo(left) > 0 : !started.isEmpty() && hired.compareTo(started) > 0)) return false;
        return status != null && !status.equals("TERMINATED") && !status.equals("WITHDRAWN") || leaves != null;
    }

    private Known known(UUID sourceId) {
        var known = new Known(new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>());
        db.sql("select id, full_name, encode(cpf_index, 'hex') as cpf from employee").query(rs -> {
            UUID id = rs.getObject("id", UUID.class);
            known.names().put(id, rs.getString("full_name"));
            known.byName().computeIfAbsent(Text.key(rs.getString("full_name")), k -> new ArrayList<>()).add(id);
            if (rs.getString("cpf") != null) {
                known.byCpf().put(rs.getString("cpf"), id);
                known.cpfs().put(id, rs.getString("cpf"));
            }
        });
        db.sql("select external_id, employee_id from employee_external_id where source_id = :s").param("s", sourceId).query(rs -> {
            known.byExternalId().put(rs.getString("external_id"), rs.getObject("employee_id", UUID.class));
            known.externalIds().put(rs.getObject("employee_id", UUID.class), rs.getString("external_id"));
        });
        db.sql("select employee_id, field, case when field = 'FULL_NAME' then value else compare_key end as compare_key from employee_claim where source_id = :s").param("s", sourceId).query(rs -> {
            known.reported().computeIfAbsent(rs.getObject("employee_id", UUID.class), k -> new EnumMap<>(EmployeeField.class))
                    .put(EmployeeField.valueOf(rs.getString("field")), rs.getString("compare_key"));
        });
        db.sql("select employee_id, value from employee_claim where source_id = :s and field = 'SALARY'").param("s", sourceId)
                .query(rs -> { known.salaries().put(rs.getObject("employee_id", UUID.class), rs.getString("value")); });
        return known;
    }

    /** Nome ou código → id. Um texto que serve a dois itens não é resolvido sozinho. */
    private Map<EmployeeField, Map<String, String>> references(Iterable<EmployeeField> fields) {
        var result = new EnumMap<EmployeeField, Map<String, String>>(EmployeeField.class);
        for (var field : fields) {
            if (field.type != EmployeeField.Type.REFERENCE) continue;
            var index = new HashMap<String, String>();
            var ambiguous = new HashSet<String>();
            db.sql("select id, name, code from " + field.referenceTable()).query(rs -> {
                String id = rs.getString("id"), code = rs.getString("code");
                for (String text : code == null ? List.of(rs.getString("name")) : List.of(rs.getString("name"), code)) {
                    String other = index.put(Text.key(text), id);
                    if (other != null && !other.equals(id)) ambiguous.add(Text.key(text));
                }
            });
            index.keySet().removeAll(ambiguous);
            result.put(field, index);
        }
        return result;
    }
}
