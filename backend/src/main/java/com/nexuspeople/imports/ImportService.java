package com.nexuspeople.imports;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import com.nexuspeople.datahub.EmployeeField;
import com.nexuspeople.datahub.EmployeeHub;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import com.nexuspeople.shared.Vault;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/** Envio, prévia e execução de uma importação. O arquivo fica cifrado e só existe enquanto a importação é rascunho. */
@Service
@Transactional
public class ImportService {
    static final int PAGE_SIZE = 50;
    private static final String MASK = "••••••";
    private static final String CPF_LIKE = "\\d{3}\\.?\\d{3}\\.?\\d{3}-?\\d{2}";

    record Draft(UUID id, UUID sourceId, String sourceName, boolean sourceActive, String fileName, byte[] fileHash, String origin) {}
    record Column(int index, String header, List<String> samples) {}
    record Cell(String label, String before, String after) {}
    record LineView(int line, String externalId, String name, Plan.Outcome outcome, List<String> messages, List<Cell> cells,
                    List<Plan.Candidate> candidates, UUID employeeId) {}
    /** @param problem o que falta para poder prosseguir; enquanto existir, não há plano */
    record Preview(UUID id, String fileName, UUID sourceId, String sourceName, OffsetDateTime sameFileAt, boolean fromTemplate,
                   List<String> sheets, Options options, List<Column> columns, String problem, Map<Plan.Outcome, Long> counts,
                   List<LineView> lines, Map<EmployeeField, List<Plan.Unknown>> unknown, Map<EmployeeField, List<Plan.Translated>> translated, List<Plan.Absent> absent, long absentTotal,
                   YearMonth latestMonth) {}
    /** O que é reaproveitado no próximo arquivo. As colunas vão pelo nome, não pela posição. */
    record Template(Map<String, String> columns, Options.DateOrder dateOrder, boolean blankRemoves, Map<EmployeeField, Map<String, String>> values) {}
    private record Layout(Table table, Table.Row header, List<Table.Row> rows, List<String> names) {}

    private final JdbcClient db;
    private final Vault vault;
    private final Planner planner;
    private final EmployeeHub hub;
    private final Audit audit;
    private final ObjectMapper json;

    ImportService(JdbcClient db, Vault vault, Planner planner, EmployeeHub hub, Audit audit, ObjectMapper json) {
        this.db = db;
        this.vault = vault;
        this.planner = planner;
        this.hub = hub;
        this.audit = audit;
        this.json = json;
    }

    public UUID upload(UUID sourceId, String fileName, byte[] file) { return draft(sourceId, fileName, file, "FILE"); }

    /** Tabela trazida por um conector, com o cabeçalho na primeira linha. */
    public UUID receive(UUID sourceId, String name, byte[] table) { return draft(sourceId, name, table, "API"); }

    public boolean hasMapping(UUID sourceId) {
        return db.sql("select exists (select 1 from import_template where source_id = :source)").param("source", sourceId).query(Boolean.class).single();
    }

    /** Executa sem conferência humana, com o mapeamento guardado e as mesmas regras. O que ficar em dúvida não entra. */
    public void runMapped(UUID id) {
        var draft = draft(id);
        var layout = layout(file(id), null, 1);
        var template = template(draft.sourceId(), layout.names(), true);
        if (template == null) throw ApiException.conflict("As colunas da API mudaram ou ainda não foram mapeadas. Busque os dados, confira e guarde o mapeamento.");
        run(id, suggest(layout, template), false, null);
    }

    private UUID draft(UUID sourceId, String fileName, byte[] file, String origin) {
        assertUnrestricted();
        if (file.length == 0) throw ApiException.invalid("O arquivo está vazio.");
        if (!db.sql("select active and not builtin from data_source where id = :id").param("id", sourceId).query(Boolean.class).optional().orElse(false))
            throw ApiException.invalid("Escolha uma fonte de dados ativa, diferente do cadastro manual.");
        if (layout(file, null, null).rows().isEmpty()) throw ApiException.invalid("O arquivo não tem linhas de dados abaixo do cabeçalho.");
        String name = fileName == null || fileName.isBlank() ? "arquivo" : fileName.replaceAll(".*[/\\\\]", "");
        UUID id = db.sql("""
                insert into import_run (tenant_id, source_id, file_name, file_hash, origin, created_by)
                values (ctx_tenant(), :source, :name, :hash, :origin, ctx_user()) returning id""")
                .param("source", sourceId).param("origin", origin).param("name", name.length() > 200 ? name.substring(name.length() - 200) : name)
                .param("hash", vault.index(new String(file, StandardCharsets.ISO_8859_1), Actor.require().tenantId() + "|import"))
                .query(UUID.class).single();
        db.sql("insert into import_file (import_id, tenant_id, content) values (:id, ctx_tenant(), :content)")
                .param("id", id).param("content", vault.encrypt(file, fileContext(id))).update();
        return id;
    }

    /** @param requested nulo na primeira vez: usa o mapeamento guardado para a fonte ou, na falta dele, sugestões */
    public Preview preview(UUID id, Options requested, Plan.Outcome only, int page, YearMonth reference) {
        var draft = draft(id);
        byte[] file = file(id);
        var layout = layout(file, requested == null ? null : requested.sheet(), requested != null ? requested.headerLine() : draft.origin().equals("API") ? Integer.valueOf(1) : null);
        boolean fromTemplate = false;
        Options options = requested;
        if (options == null) {
            var template = template(draft.sourceId(), layout.names(), false);
            fromTemplate = template != null;
            options = suggest(layout, template);
        } else options = new Options(layout.table().sheet(), layout.header().line(), options.columns(), options.dateOrder(),
                options.blankRemoves(), options.values(), options.decisions(), options.sameName());

        OffsetDateTime sameFile = db.sql("select max(finished_at) from import_run where file_hash = :hash and source_id = :source and status = 'DONE'")
                .param("hash", draft.fileHash()).param("source", draft.sourceId())
                .query((rs, i) -> rs.getObject(1, OffsetDateTime.class)).optional().orElse(null);
        var columns = columns(layout, options);
        String problem = problem(layout, options);
        if (problem != null) return new Preview(id, draft.fileName(), draft.sourceId(), draft.sourceName(), sameFile, fromTemplate,
                layout.table().sheets(), options, columns, problem, Map.of(), List.of(), Map.of(), Map.of(), List.of(), 0, null);

        var latest = latestMonth(draft.sourceId());
        var plan = planner.plan(draft.sourceId(), layout.rows(), options, isPast(options, reference, latest));
        var names = referenceNames();
        var lines = plan.lines().stream().filter(l -> only == null || l.outcome == only).skip((long) Math.max(page, 0) * PAGE_SIZE).limit(PAGE_SIZE)
                .map(l -> view(l, names)).toList();
        return new Preview(id, draft.fileName(), draft.sourceId(), draft.sourceName(), sameFile, fromTemplate, layout.table().sheets(), options,
                columns, null, counts(plan), lines, plan.unknown(), plan.translated(), plan.absent(), plan.absentIds().size(), latest);
    }

    /** Tudo ou nada: se algo inesperado acontecer, nenhuma linha fica gravada. Linhas recusadas pelo plano ficam no resultado. */
    public void run(UUID id, Options options, boolean saveTemplate, YearMonth reference) {
        if (reference != null && (reference.isAfter(YearMonth.now().plusMonths(1)) || reference.isBefore(YearMonth.now().minusYears(5)))) throw ApiException.invalid("Confira o mês da folha.");
        var draft = draft(id);
        if (!draft.sourceActive()) throw ApiException.conflict("Esta fonte está pausada. Reative-a para importar.");
        // Uma importação por vez em cada fonte.
        db.sql("select id from data_source where id = :id for update").param("id", draft.sourceId()).query(UUID.class).single();
        var layout = layout(file(id), options.sheet(), options.headerLine());
        String problem = problem(layout, options);
        if (problem != null) throw ApiException.invalid(problem);
        boolean past = isPast(options, reference, latestMonth(draft.sourceId()));
        var plan = planner.plan(draft.sourceId(), layout.rows(), options, past);
        var counts = counts(plan);
        if (counts.getOrDefault(Plan.Outcome.CREATE, 0L) + counts.getOrDefault(Plan.Outcome.UPDATE, 0L) + counts.getOrDefault(Plan.Outcome.UNCHANGED, 0L) == 0)
            throw ApiException.invalid("Nenhuma linha está pronta para importar. Resolva os erros e as pendências primeiro.");

        if (reference != null) db.sql("update import_run set reference_month = :month where id = :id").param("month", reference.atDay(1)).param("id", id).update();
        if (past) {
            var salaries = new LinkedHashMap<UUID, String>();
            for (var line : plan.lines()) if (line.outcome == Plan.Outcome.UPDATE) salaries.put(line.employeeId, line.values.get(EmployeeField.SALARY));
            hub.recordPastSalaries(draft.sourceId(), id, salaries);
        } else {
            apply(draft, plan);
            saveAbsent(draft.sourceId(), plan);
            hub.received(draft.sourceId());
        }
        saveIssues(id, plan);
        if (saveTemplate) saveTemplate(draft.sourceId(), layout.names(), options);
        db.sql("""
                update import_run set status = 'DONE', finished_at = now(), created = :created, updated = :updated, unchanged = :unchanged,
                    skipped = :skipped, pending = :pending, failed = :failed where id = :id""")
                .param("created", counts.getOrDefault(Plan.Outcome.CREATE, 0L)).param("updated", counts.getOrDefault(Plan.Outcome.UPDATE, 0L))
                .param("unchanged", counts.getOrDefault(Plan.Outcome.UNCHANGED, 0L)).param("skipped", counts.getOrDefault(Plan.Outcome.SKIPPED, 0L))
                .param("pending", counts.getOrDefault(Plan.Outcome.PENDING, 0L)).param("failed", counts.getOrDefault(Plan.Outcome.FAILED, 0L))
                .param("id", id).update();
        deleteFile(id);
        var detail = new LinkedHashMap<String, Object>(Map.of("file", draft.fileName(), "source", draft.sourceName()));
        counts.forEach((outcome, n) -> detail.put(outcome.name(), n));
        audit.record("IMPORT_DONE", "IMPORT", id, detail);
    }

    /** Uma folha mais antiga que a última desta fonte não pode trazer de volta salários, lotações e pessoas daquela época. */
    private static boolean isPast(Options options, YearMonth reference, YearMonth latest) {
        return reference != null && latest != null && reference.isBefore(latest) && options.columns().containsValue(EmployeeField.SALARY.name());
    }

    private YearMonth latestMonth(UUID source) {
        return db.sql("select max(reference_month) from import_run where source_id = :source and status = 'DONE'").param("source", source)
                .query((rs, i) -> java.util.Optional.ofNullable(rs.getObject(1, LocalDate.class)).map(YearMonth::from)).single().orElse(null);
    }

    public void discard(UUID id) {
        var draft = draft(id);
        db.sql("update import_run set status = 'DISCARDED', finished_at = now() where id = :id").param("id", id).update();
        deleteFile(id);
        audit.record("IMPORT_DISCARDED", "IMPORT", id, Map.of("file", draft.fileName(), "source", draft.sourceName()));
    }

    @Scheduled(fixedDelayString = "PT30M")
    void purgeExpired() { db.sql("select purge_expired_imports()").query().listOfRows(); }

    /** Valores sensíveis das linhas de uma página da prévia, para quem pode vê-los. A consulta fica registrada. */
    public Map<Integer, Map<String, String>> reveal(UUID id, Options options, Collection<Integer> numbers) {
        var draft = draft(id);
        var layout = layout(file(id), options.sheet(), options.headerLine());
        String problem = problem(layout, options);
        if (problem != null) throw ApiException.invalid(problem);
        var result = new TreeMap<Integer, Map<String, String>>();
        for (var line : planner.plan(draft.sourceId(), layout.rows(), options, false).lines()) {
            if (!numbers.contains(line.number)) continue;
            var values = new LinkedHashMap<String, String>();
            line.values.forEach((field, value) -> { if (field.sensitive && !value.isEmpty()) values.put(field.label, value); });
            result.put(line.number, values);
        }
        audit.record("SENSITIVE_VIEWED", "IMPORT", id, Map.of("file", draft.fileName(), "rows", result.size()));
        return result;
    }

    /** Só um arquivo que traz a maior parte das pessoas da fonte diz algo sobre quem faltou. */
    private void saveAbsent(UUID sourceId, Plan plan) {
        var absent = plan.absentIds();
        if (absent.size() * 2L > plan.linked()) return;
        db.sql("delete from source_absence where source_id = :source and not employee_id = any(:absent)").param("source", sourceId).param("absent", absent.toArray(UUID[]::new)).update();
        db.sql("insert into source_absence (tenant_id, source_id, employee_id) select ctx_tenant(), :source, id from unnest(:absent) id on conflict do nothing")
                .param("source", sourceId).param("absent", absent.toArray(UUID[]::new)).update();
    }

    private void apply(Draft draft, Plan plan) {
        var lines = plan.lines().stream().filter(l -> l.current == null).filter(l -> l.outcome == Plan.Outcome.CREATE || l.outcome == Plan.Outcome.UPDATE || l.outcome == Plan.Outcome.UNCHANGED).toList();
        var created = new HashMap<String, String>();
        for (var line : lines) line.toCreate.forEach((field, name) ->
                line.values.put(field, created.computeIfAbsent(field + "|" + Text.key(name), k -> reference(field, name))));
        try {
            var people = hub.recordAll(new EmployeeHub.Origin(draft.sourceId(), draft.origin(), draft.id()),
                    lines.stream().map(l -> new EmployeeHub.Entry(l.employeeId, l.values, l.transformations)).toList());
            var links = new LinkedHashMap<String, UUID>();
            for (int i = 0; i < lines.size(); i++) if (lines.get(i).externalId != null) links.put(lines.get(i).externalId, people.get(i));
            for (var past : plan.lines()) {
                int i = past.current == null || past.outcome != Plan.Outcome.UPDATE ? -1 : lines.indexOf(past.current);
                if (i < 0) continue;
                hub.addPeriod(people.get(i), LocalDate.parse(past.values.get(EmployeeField.HIRED_ON)), LocalDate.parse(past.values.get(EmployeeField.TERMINATED_ON)));
                if (past.externalId != null) links.put(past.externalId, people.get(i));
            }
            hub.linkAll(draft.sourceId(), links);
        } catch (ApiException e) {
            throw new ApiException(e.status(), "Nada foi importado. " + e.getMessage());
        }
    }

    private String reference(EmployeeField field, String name) {
        UUID id = db.sql("insert into " + field.referenceTable() + " (tenant_id, name) values (ctx_tenant(), :name) on conflict do nothing returning id")
                .param("name", name).query(UUID.class).optional().orElse(null);
        if (id == null) return db.sql("select id from " + field.referenceTable() + " where lower(name) = lower(:name)").param("name", name).query(UUID.class).single().toString();
        audit.record("STRUCTURE_CREATED", field.name(), id, Map.of("name", name));
        return id.toString();
    }

    private void saveIssues(UUID id, Plan plan) {
        for (var line : plan.lines()) {
            if (line.outcome != Plan.Outcome.FAILED && line.outcome != Plan.Outcome.PENDING) continue;
            db.sql("""
                    insert into import_issue (tenant_id, import_id, line, kind, external_id, name, messages)
                    values (ctx_tenant(), :id, :line, :kind, :external, :name, :messages)""")
                    .param("id", id).param("line", line.number).param("kind", line.outcome.name()).param("external", line.externalId)
                    .param("name", line.values.get(EmployeeField.FULL_NAME)).param("messages", line.messages.toArray(String[]::new)).update();
        }
    }

    private static void assertUnrestricted() {
        var me = Actor.require();
        if (!me.departmentIds().isEmpty() || !me.unitIds().isEmpty())
            throw ApiException.forbidden("Importar altera colaboradores de toda a empresa; quem tem acesso restrito não pode fazer isso.");
    }

    private Draft draft(UUID id) {
        assertUnrestricted();
        return db.sql("""
                select i.id, i.source_id, s.name as source_name, s.active as source_active, i.file_name, i.file_hash, i.origin
                from import_run i join data_source s on s.id = i.source_id
                where i.id = :id and i.status = 'DRAFT' and i.created_by = ctx_user() for update of i""")
                .param("id", id).query(Draft.class).optional().orElseThrow(ApiException::notFound);
    }

    private byte[] file(UUID id) {
        return vault.decrypt(db.sql("select content from import_file where import_id = :id and expires_at > now()").param("id", id)
                .query((rs, i) -> rs.getBytes(1)).optional()
                .orElseThrow(() -> ApiException.conflict("Este rascunho expirou. Envie o arquivo de novo.")), fileContext(id));
    }

    private void deleteFile(UUID id) { db.sql("delete from import_file where import_id = :id").param("id", id).update(); }

    private static String fileContext(UUID id) { return Actor.require().tenantId() + "|" + id + "|file"; }

    private static Layout layout(byte[] file, String sheet, Integer headerLine) {
        var table = Table.read(file, sheet);
        if (table.rows().isEmpty()) throw ApiException.invalid("O arquivo está vazio.");
        int line = headerLine != null && table.rows().stream().anyMatch(r -> r.line() == headerLine) ? headerLine : Guess.headerLine(table.rows());
        var header = table.rows().stream().filter(r -> r.line() == line).findFirst().orElseThrow();
        var rows = table.rows().stream().filter(r -> r.line() > line).toList();
        if (rows.size() > Table.MAX_ROWS) throw ApiException.invalid("O arquivo passa de 10.000 linhas. Divida a exportação em partes.");
        int width = Math.max(header.cells().size(), rows.stream().limit(200).mapToInt(r -> r.cells().size()).max().orElse(0));
        var names = new ArrayList<String>();
        var used = new HashMap<String, Integer>();
        for (int i = 0; i < width; i++) {
            String name = header.cell(i).isBlank() ? "Coluna " + (i + 1) : header.cell(i).replaceAll("\\s+", " ").strip();
            int times = used.merge(name, 1, Integer::sum);
            names.add(times == 1 ? name : name + " (" + times + ")");
        }
        return new Layout(table, header, rows, names);
    }

    private static List<Column> columns(Layout layout, Options options) {
        var result = new ArrayList<Column>();
        for (int i = 0; i < layout.names().size(); i++) {
            int column = i;
            var samples = layout.rows().stream().limit(500).map(r -> r.cell(column)).filter(v -> !v.isBlank()).distinct().limit(3).toList();
            if (samples.isEmpty() && layout.header().cell(i).isBlank()) continue;
            String target = options.columns().get(i);
            boolean hide = isSensitive(target) || isSensitive(Guess.target(layout.names().get(i))) || samples.stream().anyMatch(v -> v.matches(CPF_LIKE));
            result.add(new Column(i, layout.names().get(i), hide ? samples.stream().map(v -> MASK).limit(1).toList()
                    : samples.stream().map(v -> v.length() > 60 ? v.substring(0, 60) + "…" : v).toList()));
        }
        return result;
    }

    private static boolean isSensitive(String target) {
        return target != null && !target.equals(Options.EXTERNAL_ID) && EmployeeField.valueOf(target).sensitive;
    }

    private static Options suggest(Layout layout, Template template) {
        var columns = new HashMap<Integer, String>();
        var used = new HashSet<String>();
        if (template != null) for (int i = 0; i < layout.names().size(); i++) {
            String target = template.columns().get(layout.names().get(i));
            if (target != null && allowed(target) && used.add(target)) columns.put(i, target);
        }
        else for (int i = 0; i < layout.names().size(); i++) {
            String target = Guess.target(layout.names().get(i));
            if (target != null && allowed(target) && used.add(target)) columns.put(i, target);
        }
        var dates = new ArrayList<String>();
        columns.forEach((i, target) -> {
            if (!target.equals(Options.EXTERNAL_ID) && EmployeeField.valueOf(target).type == EmployeeField.Type.DATE)
                layout.rows().forEach(r -> dates.add(r.cell(i)));
        });
        return new Options(layout.table().sheet(), layout.header().line(), columns, template != null ? template.dateOrder() : Guess.dateOrder(dates),
                template != null && template.blankRemoves(), template == null ? Map.of() : template.values(), Map.of(), false);
    }

    private static boolean allowed(String target) { return !isSensitive(target) || Actor.require().can(Permission.PEOPLE_SENSITIVE); }

    /** Lança quando a pessoa pede algo que não pode; devolve texto quando só falta completar o mapeamento. */
    private static String problem(Layout layout, Options options) {
        var targets = options.columns().values();
        for (var entry : options.columns().entrySet()) {
            if (entry.getKey() < 0 || entry.getKey() >= layout.names().size()) throw ApiException.invalid("O mapeamento não corresponde às colunas do arquivo.");
            String target = entry.getValue();
            if (!target.equals(Options.EXTERNAL_ID) && Arrays.stream(EmployeeField.values()).noneMatch(f -> f.name().equals(target)))
                throw ApiException.invalid("Destino de coluna desconhecido.");
            if (!allowed(target)) throw ApiException.forbidden("Você não tem permissão para importar dados sensíveis.");
        }
        if (options.values().values().stream().anyMatch(m -> m.containsValue(Options.CREATE)) && !Actor.require().can(Permission.ORG_MANAGE))
            throw ApiException.forbidden("Você não tem permissão para criar unidades, departamentos, cargos ou centros de custo.");
        var repeated = targets.stream().collect(Collectors.groupingBy(t -> t, Collectors.counting())).entrySet().stream().filter(e -> e.getValue() > 1).findFirst();
        if (repeated.isPresent()) {
            String target = repeated.get().getKey();
            return "Duas colunas apontam para " + (target.equals(Options.EXTERNAL_ID) ? "Matrícula" : EmployeeField.valueOf(target).label) + ". Deixe só uma.";
        }
        if (!targets.contains(Options.EXTERNAL_ID) && !targets.contains(EmployeeField.CPF.name()))
            return "Indique qual coluna tem a matrícula ou o CPF. É assim que cada linha é ligada à pessoa certa.";
        return targets.stream().allMatch(t -> t.equals(Options.EXTERNAL_ID)) ? "Indique ao menos uma coluna com informações para importar." : null;
    }

    /** @param tolerant sem mapeamento para exatamente estas colunas, aceita o mais recente cujas colunas usadas continuam todas aqui */
    private Template template(UUID sourceId, List<String> names, boolean tolerant) {
        return db.sql("select options from import_template where source_id = :source" + (tolerant ? "" : " and signature = :signature")
                        + " order by signature = :signature desc, updated_at desc")
                .param("source", sourceId).param("signature", String.join("\n", names)).query(String.class).list().stream()
                .map(t -> json.readValue(t, Template.class)).filter(t -> names.containsAll(t.columns().keySet())).findFirst().orElse(null);
    }

    private void saveTemplate(UUID sourceId, List<String> names, Options options) {
        var columns = new LinkedHashMap<String, String>();
        options.columns().forEach((i, target) -> columns.put(names.get(i), target));
        db.sql("""
                insert into import_template (tenant_id, source_id, signature, options) values (ctx_tenant(), :source, :signature, cast(:options as jsonb))
                on conflict (tenant_id, source_id, signature) do update set options = excluded.options, updated_at = now()""")
                .param("source", sourceId).param("signature", String.join("\n", names))
                .param("options", json.writeValueAsString(new Template(columns, options.dateOrder(), options.blankRemoves(), options.values()))).update();
    }

    private static Map<Plan.Outcome, Long> counts(Plan plan) {
        var counts = new EnumMap<Plan.Outcome, Long>(Plan.Outcome.class);
        plan.lines().forEach(l -> counts.merge(l.outcome, 1L, Long::sum));
        return counts;
    }

    private static LineView view(Plan.Line line, Map<String, String> names) {
        var cells = new ArrayList<Cell>();
        for (var field : EmployeeField.values()) {
            boolean show = line.outcome == Plan.Outcome.UPDATE ? line.changed.contains(field) : line.values.containsKey(field) || line.toCreate.containsKey(field);
            if (!show || field == EmployeeField.FULL_NAME && line.outcome != Plan.Outcome.UPDATE) continue;
            String after = line.toCreate.containsKey(field) ? line.toCreate.get(field) + " (novo)" : display(field, line.values.get(field), names);
            cells.add(new Cell(field.label, display(field, line.before.get(field), names), after));
        }
        return new LineView(line.number, line.externalId, line.values.get(EmployeeField.FULL_NAME), line.outcome, line.messages, cells, line.candidates, line.employeeId);
    }

    private static String display(EmployeeField field, String value, Map<String, String> names) {
        if (value == null || value.isEmpty()) return value;
        return field.sensitive ? MASK : field.type == EmployeeField.Type.REFERENCE ? names.getOrDefault(value, "—") : value;
    }

    private Map<String, String> referenceNames() {
        var names = new HashMap<String, String>();
        db.sql("""
                select id, name from unit union all select id, name from department
                union all select id, name from job_position union all select id, name from cost_center""")
                .query(rs -> { names.put(rs.getString("id"), rs.getString("name")); });
        return names;
    }
}
