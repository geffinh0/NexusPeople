package com.nexuspeople.assistant;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import com.nexuspeople.analytics.AnalyticsController;
import com.nexuspeople.analytics.ReportController;
import com.nexuspeople.company.StructureController;
import com.nexuspeople.datahub.PeopleFilter;
import com.nexuspeople.datahub.SourceController;
import com.nexuspeople.imports.ImportController;
import com.nexuspeople.operations.ProcessController;
import com.nexuspeople.operations.TaskController;
import com.nexuspeople.operations.TaskService;
import com.nexuspeople.shared.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;

/**
 * O que o assistente pode consultar. Cada consulta passa pelo mesmo endpoint que a tela usa, com a permissão e o recorte de
 * quem pergunta. Nada aqui altera dados, e nome, CPF ou salário de colaborador não entram no que é devolvido.
 */
@Component
class AssistantTools {
    record Link(String text, String href) {}
    record Proposal(String title, String description, LocalDate dueOn, TaskService.Priority priority) {}

    /** O que a tela mostra junto da resposta. Vem das consultas, não do texto do modelo. */
    static final class Trace {
        final Set<String> consulted = new java.util.LinkedHashSet<>();
        final List<Link> links = new ArrayList<>();
        final List<Proposal> proposals = new ArrayList<>();

        void link(String text, String href) {
            if (links.size() < 6 && links.stream().noneMatch(l -> l.href().equals(href))) links.add(new Link(text, href));
        }
    }

    record Tool(String name, String label, String description, Permission permission, Map<String, Object> properties, List<String> required,
                BiFunction<JsonNode, Trace, Object> run) {}

    private record Period(YearMonth from, YearMonth to, UUID department, UUID unit) {}
    private record Count(List<ReportController.Column> groupBy, String status, UUID department, UUID unit, UUID position, LocalDate hiredFrom, LocalDate hiredTo,
                         LocalDate terminatedFrom, LocalDate terminatedTo, boolean conflicts, boolean incomplete) {}
    private record TaskQuery(boolean everyone, boolean overdue, LocalDate dueFrom, LocalDate dueTo) {}

    private static final int MAX_GROUPS = 30, MAX_ITEMS = 30;
    private static final Map<String, Object> DAY = Map.of("type", "string", "format", "date", "description", "AAAA-MM-DD");
    private static final Map<String, Object> ID = Map.of("type", "string", "format", "uuid", "description", "id obtido em consultar_estrutura");
    private static final Map<String, Object> FLAG = Map.of("type", "boolean");

    private final ObjectMapper json;
    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final AnalyticsController analytics;
    private final ReportController reports;
    private final StructureController structure;
    private final TaskController tasks;
    private final ProcessController processes;
    private final SourceController sources;
    private final ImportController imports;
    private final List<Tool> all;

    AssistantTools(ObjectMapper json, JdbcClient db, TransactionTemplate tx, AnalyticsController analytics, ReportController reports, StructureController structure,
                   TaskController tasks, ProcessController processes, SourceController sources, ImportController imports) {
        this.json = json;
        this.db = db;
        this.tx = tx;
        this.analytics = analytics;
        this.reports = reports;
        this.structure = structure;
        this.tasks = tasks;
        this.processes = processes;
        this.sources = sources;
        this.imports = imports;
        all = List.of(
                new Tool("consultar_estrutura", "Estrutura", "Lista unidades, departamentos e cargos com seus ids. Use quando a pergunta citar um deles pelo nome.",
                        Permission.PEOPLE_VIEW, Map.of(), List.of(), this::structure),
                new Tool("consultar_indicadores", "Indicadores", "Quadro no início e no fim, admissões, desligamentos e turnover (%) de um período de até 60 meses: total, "
                        + "mês a mês, por unidade, departamento e cargo. O turnover já vem calculado: (admissões + desligamentos) ÷ 2, dividido pela média do quadro; terminationRate conta só os desligamentos. "
                        + "Pessoas sem data de admissão ficam fora e são contadas em undated.",
                        Permission.PEOPLE_VIEW, properties("from", Map.of("type", "string", "description", "AAAA-MM"), "to", Map.of("type", "string", "description", "AAAA-MM"),
                        "department", ID, "unit", ID), List.of("from", "to"), this::indicators),
                new Tool("contar_colaboradores", "Pessoas", "Conta colaboradores por filtros, no total ou agrupados. É assim que se responde quantos são e como se distribuem. "
                        + "Não devolve nomes: a tela mostra à pessoa um atalho para a lista ou o relatório correspondente.",
                        Permission.PEOPLE_VIEW, properties("groupBy", Map.of("type", "array", "maxItems", 3, "items", Map.of("type", "string", "enum",
                                List.of("STATUS", "UNIT", "DEPARTMENT", "POSITION", "COST_CENTER", "WORK_SCHEDULE", "HIRED_YEAR"))),
                        "status", Map.of("type", "string", "enum", List.of("PRESENT", "ACTIVE", "ON_LEAVE", "UPCOMING", "TERMINATED", "WITHDRAWN"), "description", "situação hoje: no quadro (ativos e afastados), ativo, afastado, admissão prevista, desligado ou não admitido"),
                        "department", ID, "unit", ID, "position", ID, "hiredFrom", DAY, "hiredTo", DAY, "terminatedFrom", DAY, "terminatedTo", DAY,
                        "conflicts", Map.of("type", "boolean", "description", "só quem tem divergência entre fontes"),
                        "incomplete", Map.of("type", "boolean", "description", "só cadastros incompletos")), List.of(), this::count),
                new Tool("consultar_tarefas", "Tarefas", "Tarefas abertas, das mais urgentes para as menos. everyone=false traz só as de quem pergunta.",
                        Permission.TASKS_USE, properties("everyone", FLAG, "overdue", FLAG, "dueFrom", DAY, "dueTo", DAY), List.of("everyone"), this::tasks),
                new Tool("consultar_processos", "Processos", "Processos em andamento, com etapas feitas, próximo prazo e se há atraso.",
                        Permission.TASKS_USE, Map.of(), List.of(), this::processes),
                new Tool("consultar_integracoes", "Integrações", "Fontes de dados, se estão com dados vencidos, última busca por API e importações recentes com linhas que não entraram.",
                        Permission.SOURCES_VIEW, Map.of(), List.of(), this::integrations),
                new Tool("propor_tarefa", "Proposta de tarefa", "Mostra à pessoa uma tarefa pronta para ela conferir e criar. Não cria nada: só ela pode confirmar. "
                        + "Use quando ela pedir uma tarefa, ou quando houver uma ação clara a tomar.",
                        Permission.TASKS_USE, properties("title", Map.of("type", "string"), "description", Map.of("type", "string"), "dueOn", DAY,
                        "priority", Map.of("type", "string", "enum", List.of("LOW", "NORMAL", "HIGH", "URGENT"))), List.of("title"), this::propose));
    }

    /** Só o que a pessoa pode usar chega a ser oferecido; as permissões são conferidas de novo a cada consulta. */
    List<Tool> available() { return all.stream().filter(t -> Actor.require().can(t.permission())).toList(); }

    String run(String name, Object input, Trace trace) {
        var tool = available().stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow(() -> ApiException.forbidden("Consulta não disponível para esta pessoa."));
        Object result = tool.run().apply(json.valueToTree(input), trace);
        trace.consulted.add(tool.label());
        return json.writeValueAsString(result);
    }

    private Object structure(JsonNode in, Trace trace) {
        var all = json.valueToTree(structure.all());
        var result = new LinkedHashMap<String, Object>();
        for (String kind : List.of("UNITS", "DEPARTMENTS", "POSITIONS")) result.put(kind, pick(all.get(kind), 300, "id", "name"));
        return result;
    }

    private Object indicators(JsonNode in, Trace trace) {
        var q = read(in, Period.class);
        if (q.from() == null || q.to() == null) throw ApiException.invalid("Informe o início e o fim do período.");
        JsonNode a = json.valueToTree(analytics.analytics(q.from(), q.to(), q.department(), q.unit()));
        var groups = new LinkedHashMap<String, Object>();
        for (var g : a.get("groups").properties()) groups.put(g.getKey(), pick(g.getValue(), MAX_GROUPS, "name", "opening", "closing", "hires", "terminations", "turnover", "terminationRate"));
        trace.link("Abrir a visão geral", "/");
        return Map.of("total", a.get("total"), "months", a.get("months"), "groups", groups, "undated", a.get("undated"));
    }

    private Object count(JsonNode in, Trace trace) {
        var q = read(in, Count.class);
        var filter = new PeopleFilter(null, q.status(), q.department(), q.unit(), q.position(), null, null, null, q.conflicts(), q.incomplete(), false,
                q.hiredFrom(), q.hiredTo(), q.terminatedFrom(), q.terminatedTo(), null, null, null);
        var url = new LinkedHashMap<String, Object>();
        for (var p : in.properties()) if (!p.getKey().equals("groupBy") && !p.getValue().isNull() && !p.getValue().asString().equals("false")) url.put(p.getKey(), p.getValue().asString());
        boolean grouped = q.groupBy() != null && !q.groupBy().isEmpty();
        JsonNode r = json.valueToTree(reports.run(new ReportController.Definition(List.of(ReportController.Column.STATUS), grouped ? q.groupBy() : null, filter)));
        if (!grouped) {
            trace.link("Ver as pessoas", "/pessoas" + (url.isEmpty() ? "" : "?" + url.entrySet().stream().map(e -> e.getKey() + "=" + encode(e.getValue().toString()))
                    .collect(java.util.stream.Collectors.joining("&"))));
            return Map.of("total", r.get("total"));
        }
        trace.link("Abrir como relatório", "/relatorios?definicao=" + encode(json.writeValueAsString(Map.of("columns", List.of("FULL_NAME", "DEPARTMENT", "POSITION"),
                "groupBy", q.groupBy(), "filter", url))));
        var rows = new ArrayList<JsonNode>();
        r.get("rows").forEach(rows::add);
        return Map.of("headers", r.get("headers"), "groups", r.get("total"), "rows", rows);
    }

    private Object tasks(JsonNode in, Trace trace) {
        var q = read(in, TaskQuery.class);
        JsonNode page = json.valueToTree(tasks.list(q.everyone() ? "all" : "mine", "open", q.overdue(), false, null, null, q.dueFrom(), q.dueTo(), 0));
        trace.link(q.overdue() ? "Ver tarefas atrasadas" : "Ver tarefas", "/tarefas?scope=" + (q.everyone() ? "all" : "mine") + (q.overdue() ? "&overdue=true" : ""));
        // O nome do colaborador fica de fora.
        return Map.of("total", page.get("total"), "items", pick(page.get("items"), MAX_ITEMS, "title", "status", "priority", "dueOn", "overdue", "approval", "blocked", "assignee", "process"));
    }

    private Object processes(JsonNode in, Trace trace) {
        JsonNode list = json.valueToTree(processes.list(false, null, false));
        trace.link("Ver processos", "/processos");
        return Map.of("total", list.size(), "items", pick(list, MAX_ITEMS, "name", "template", "steps", "done", "nextDue", "overdue"));
    }

    private Object integrations(JsonNode in, Trace trace) {
        var result = new LinkedHashMap<String, Object>();
        result.put("sources", pick(json.valueToTree(sources.list()), MAX_ITEMS, "name", "method", "active", "lastReceivedAt", "stale", "freshnessDays", "people"));
        // A mensagem de erro pode trazer texto do sistema externo; só a situação basta.
        result.put("apiRuns", tx.execute(t -> db.sql("""
                select distinct on (r.connector_id) s.name as source, r.status, r.started_at::text as started_at, c.failures as consecutive_failures from connector_run r join connector c on c.id = r.connector_id
                join data_source s on s.id = c.source_id order by r.connector_id, r.started_at desc""").query().listOfRows()));
        var problems = new ArrayList<JsonNode>();
        for (var i : json.valueToTree(imports.list(null))) if (i.get("failed").asInt() + i.get("pending").asInt() > 0) problems.add(i);
        result.put("importsWithProblems", problems.stream().limit(10).map(i -> pick(i, "sourceName", "status", "finishedAt", "failed", "pending")).toList());
        trace.link("Abrir integrações", "/integracoes");
        return result;
    }

    private Object propose(JsonNode in, Trace trace) {
        var p = read(in, Proposal.class);
        if (p.title() == null || p.title().isBlank() || p.title().length() > 200) throw ApiException.invalid("O título precisa ter de 1 a 200 caracteres.");
        if (trace.proposals.size() >= 5) throw ApiException.invalid("No máximo cinco propostas por resposta.");
        trace.proposals.add(p);
        return Map.of("resultado", "Proposta mostrada à pessoa. A tarefa só existirá se ela confirmar.");
    }

    private <T> T read(JsonNode in, Class<T> type) {
        try {
            return json.treeToValue(in, type);
        } catch (tools.jackson.core.JacksonException e) {
            throw ApiException.invalid("Parâmetros inválidos: confira nomes, datas e ids.");
        }
    }

    private List<Map<String, JsonNode>> pick(JsonNode list, int max, String... fields) { return list.valueStream().limit(max).map(i -> pick(i, fields)).toList(); }

    private static Map<String, JsonNode> pick(JsonNode item, String... fields) {
        var result = new LinkedHashMap<String, JsonNode>();
        for (String f : fields) if (item.hasNonNull(f)) result.put(f, item.get(f));
        return result;
    }

    private static Map<String, Object> properties(Object... pairs) {
        var result = new LinkedHashMap<String, Object>(); // ordem fixa: a mesma requisição reaproveita o cache
        for (int i = 0; i < pairs.length; i += 2) result.put((String) pairs[i], pairs[i + 1]);
        return result;
    }

    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
}
