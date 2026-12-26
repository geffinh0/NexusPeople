package com.nexuspeople.analytics;

import com.nexuspeople.datahub.PeopleFilter;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.dhatim.fastexcel.Workbook;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Relatórios montados pela pessoa: colunas, filtros e agrupamento. CPF e salário não são colunas: dados sensíveis só
 * saem pela consulta individual, que é auditada.
 */
@RestController
@RequestMapping("/api/reports")
@Transactional
public class ReportController {
    private static final int PREVIEW = 100, MAX = 50_000;

    public enum Column {
        FULL_NAME("Nome completo", "e.full_name", false), EXTERNAL_IDS("Matrículas",
                "(select string_agg(s.name || ': ' || x.external_id, ', ' order by s.name) from employee_external_id x join data_source s on s.id = x.source_id where x.employee_id = e.id)", false),
        STATUS("Situação", "case e.status when 'ACTIVE' then 'Ativo' when 'ON_LEAVE' then 'Afastado' else 'Desligado' end", true),
        HIRED_ON("Admissão", "e.hired_on", false), TERMINATED_ON("Desligamento", "e.terminated_on", false),
        UNIT("Unidade", "u.name", true), DEPARTMENT("Departamento", "d.name", true), POSITION("Cargo", "p.name", true), COST_CENTER("Centro de custo", "cc.name", true),
        EMAIL("E-mail corporativo", claim("EMAIL"), false), WORK_SCHEDULE("Jornada", claim("WORK_SCHEDULE"), true),
        HIRED_YEAR("Ano de admissão", "extract(year from e.hired_on)::int::text", true),
        UPDATED_AT("Atualizado em", "(e.updated_at at time zone 'America/Sao_Paulo')::date", false);

        final String label, sql;
        final boolean groupable;

        Column(String label, String sql, boolean groupable) { this.label = label; this.sql = sql; this.groupable = groupable; }

        private static String claim(String field) { return "(select c.value from employee_claim c where c.employee_id = e.id and c.field = '" + field + "' and c.selected)"; }
    }

    /** @param groupBy com valores, o relatório vira uma contagem por combinação e as colunas são ignoradas */
    public record Definition(@Size(max = 20) List<Column> columns, @Size(max = 3) List<Column> groupBy, PeopleFilter filter) {}
    record Option(Column id, String label, boolean groupable) {}
    record Result(List<String> headers, List<List<Object>> rows, long total) {}
    enum Format { CSV, XLSX }

    private final JdbcClient db;
    private final Audit audit;

    ReportController(JdbcClient db, Audit audit) {
        this.db = db;
        this.audit = audit;
    }

    @GetMapping("/columns")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    public List<Option> columns() { return Arrays.stream(Column.values()).map(c -> new Option(c, c.label, c.groupable)).toList(); }

    @PostMapping("/run")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    @Transactional(readOnly = true)
    public Result run(@Valid @RequestBody Definition body) { return query(body, PREVIEW); }

    @PostMapping("/export")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW') and hasAuthority('REPORTS_EXPORT')")
    public ResponseEntity<byte[]> export(@RequestParam Format format, @Valid @RequestBody Definition body) throws IOException {
        var result = query(body, MAX);
        if (result.total() > MAX) throw ApiException.invalid("O relatório passa de 50 mil linhas. Use filtros.");
        audit.record("REPORT_EXPORTED", "REPORT", null, Map.of("columns", String.join(", ", result.headers()), "rows", result.rows().size(), "format", format.name()));
        String name = "relatorio-" + LocalDate.now() + (format == Format.CSV ? ".csv" : ".xlsx");
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name).build().toString())
                .contentType(MediaType.APPLICATION_OCTET_STREAM).body(format == Format.CSV ? csv(result) : xlsx(result));
    }

    private Result query(Definition body, int limit) {
        boolean grouped = body.groupBy() != null && !body.groupBy().isEmpty();
        var columns = grouped ? body.groupBy() : body.columns();
        if (columns == null || columns.isEmpty()) throw ApiException.invalid("Escolha ao menos uma coluna.");
        if (columns.stream().distinct().count() < columns.size()) throw ApiException.invalid("Há colunas repetidas.");
        if (grouped && columns.stream().anyMatch(c -> !c.groupable)) throw ApiException.invalid("Uma das colunas não pode ser usada para agrupar.");
        var filter = body.filter() == null ? PeopleFilter.of(null, null) : body.filter();
        String from = """
                 from employee e left join department d on d.id = e.department_id left join unit u on u.id = e.unit_id
                left join job_position p on p.id = e.job_position_id left join cost_center cc on cc.id = e.cost_center_id""" + filter.where();
        String selected = columns.stream().map(c -> c.sql).collect(Collectors.joining(", "));
        String positions = IntStream.rangeClosed(1, columns.size()).mapToObj(String::valueOf).collect(Collectors.joining(", "));
        String sql = grouped ? "select " + selected + ", count(*)" + from + " group by " + positions
                : "select " + selected + from;
        long total = db.sql(grouped ? "select count(*) from (" + sql + ") x" : "select count(*)" + from).params(filter.params()).query(Long.class).single();
        var rows = db.sql(sql + (grouped ? " order by count(*) desc, " + positions : " order by lower(e.full_name), e.id") + " limit " + limit).params(filter.params())
                .query((rs, i) -> {
                    var row = new ArrayList<Object>();
                    for (int c = 1; c <= columns.size(); c++) row.add(rs.getObject(c) instanceof java.sql.Date date ? date.toLocalDate() : rs.getObject(c));
                    if (grouped) row.add(rs.getLong(columns.size() + 1));
                    return (List<Object>) row;
                }).list();
        var headers = new ArrayList<>(columns.stream().map(c -> c.label).toList());
        if (grouped) headers.add("Colaboradores");
        return new Result(headers, rows, total);
    }

    private static byte[] csv(Result result) {
        var out = new StringBuilder("\uFEFF"); // para o Excel reconhecer os acentos
        out.append(result.headers().stream().map(ReportController::cell).collect(Collectors.joining(";"))).append("\r\n");
        for (var row : result.rows()) out.append(row.stream().map(ReportController::cell).collect(Collectors.joining(";"))).append("\r\n");
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** O apóstrofo impede que o Excel execute como fórmula um texto vindo de fora. */
    private static String cell(Object value) {
        String text = value == null ? "" : value instanceof LocalDate d ? "%02d/%02d/%d".formatted(d.getDayOfMonth(), d.getMonthValue(), d.getYear()) : value.toString();
        if (!text.isEmpty() && "=+-@\t\r".indexOf(text.charAt(0)) >= 0) text = "'" + text;
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }

    private static byte[] xlsx(Result result) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var workbook = new Workbook(out, "NexusPeople", "1.0")) {
            var sheet = workbook.newWorksheet("Relatório");
            for (int c = 0; c < result.headers().size(); c++) {
                sheet.value(0, c, result.headers().get(c));
                sheet.style(0, c).bold().set();
                sheet.width(c, 24);
            }
            sheet.freezePane(0, 1);
            for (int r = 0; r < result.rows().size(); r++) for (int c = 0; c < result.headers().size(); c++) {
                switch (result.rows().get(r).get(c)) {
                    case null -> { }
                    case LocalDate d -> { sheet.value(r + 1, c, d); sheet.style(r + 1, c).format("dd/mm/yyyy").set(); }
                    case Number n -> sheet.value(r + 1, c, n);
                    case Object o -> sheet.value(r + 1, c, o.toString());
                }
            }
        }
        return out.toByteArray();
    }
}
