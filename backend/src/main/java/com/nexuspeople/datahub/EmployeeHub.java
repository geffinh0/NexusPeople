package com.nexuspeople.datahub;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Vault;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Ponto único de entrada de dados de colaboradores. Formulários, importações e conectores registram aqui o que uma
 * fonte declara; o Hub guarda cada declaração separadamente e decide qual valor vale:
 *
 * <ol>
 *   <li>o da fonte oficial do campo, se ela informou o campo;</li>
 *   <li>senão, o valor que já estava em uso. Fontes diferentes geram divergência, nunca sobrescrita silenciosa.</li>
 * </ol>
 *
 * <p>As regras rodam em memória e a gravação é feita em lotes, para suportar arquivos com milhares de linhas.
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class EmployeeHub {
    private static final int BATCH = 500;

    public record Claim(EmployeeField field, UUID sourceId, String value, String compareKey, boolean selected, boolean decided) {
        Claim with(boolean selected, boolean decided) { return new Claim(field, sourceId, value, compareKey, selected, decided); }
    }

    /** De onde vem o dado e por qual caminho. */
    public record Origin(UUID sourceId, String method, UUID importId) {
        public static Origin manual(UUID sourceId) { return new Origin(sourceId, "MANUAL", null); }
    }

    private record Change(EmployeeField field, String kind, String value, boolean applied) {}

    private final JdbcClient db;
    private final Vault vault;

    EmployeeHub(JdbcClient db, Vault vault) {
        this.db = db;
        this.vault = vault;
    }

    /**
     * O que um registro da fonte diz sobre uma pessoa.
     *
     * @param employeeId      nulo para cadastrar alguém novo
     * @param values          campo ausente não é tocado; vazio retira a declaração da fonte
     * @param transformations por campo, o que foi feito com o valor original (nunca inclui valores sensíveis)
     */
    public record Entry(UUID employeeId, Map<EmployeeField, String> values, Map<EmployeeField, String> transformations) {}

    /** O estado de uma pessoa enquanto as regras são aplicadas. */
    private record State(UUID employeeId, List<Claim> before, List<Claim> claims, List<Change> changes) {}

    public UUID create(Origin origin, Map<EmployeeField, String> values) {
        return recordAll(origin, List.of(new Entry(null, values, Map.of()))).getFirst();
    }

    public void record(UUID employeeId, Origin origin, Map<EmployeeField, String> values) {
        recordAll(origin, List.of(new Entry(employeeId, values, Map.of())));
    }

    /** Registra o que a fonte declara sobre várias pessoas, cada uma no máximo uma vez. Devolve os ids na mesma ordem. */
    public List<UUID> recordAll(Origin origin, List<Entry> entries) {
        var ids = new ArrayList<UUID>();
        for (int i = 0; i < entries.size(); i += BATCH) {
            if (i == BATCH) db.sql("select prepare_first_load()").query().listOfRows();
            ids.addAll(recordBatch(origin, entries.subList(i, Math.min(i + BATCH, entries.size()))));
        }
        return ids;
    }

    private List<UUID> recordBatch(Origin origin, List<Entry> entries) {
        var ids = new ArrayList<UUID>();
        var newIds = new ArrayList<UUID>();
        var newNames = new ArrayList<String>();
        for (var entry : entries) {
            if (entry.employeeId() != null) { ids.add(entry.employeeId()); continue; }
            String name = EmployeeField.FULL_NAME.normalize(entry.values().get(EmployeeField.FULL_NAME));
            if (name == null) throw ApiException.invalid("Informe o nome completo.");
            newIds.add(UUID.randomUUID());
            newNames.add(name);
            ids.add(newIds.getLast());
        }
        if (!newIds.isEmpty()) db.sql("insert into employee (id, tenant_id, full_name) select id, ctx_tenant(), name from unnest(:ids, :names) as x (id, name)")
                .param("ids", newIds.toArray(UUID[]::new)).param("names", newNames.toArray(String[]::new)).update();
        var known = entries.stream().map(Entry::employeeId).filter(Objects::nonNull).toList();
        lock(known);
        assertIdentified(known);

        var official = authorities();
        var claims = claims(ids);
        UUID source = origin.sourceId();
        var references = new EnumMap<EmployeeField, Set<String>>(EmployeeField.class);
        var states = new ArrayList<State>();
        var confirmed = new Rows();
        var removed = new Rows();
        var transformations = new HashMap<UUID, Map<EmployeeField, String>>();
        for (int i = 0; i < entries.size(); i++) {
            var entry = entries.get(i);
            var state = new State(ids.get(i), List.copyOf(claims.get(ids.get(i))), claims.get(ids.get(i)), new ArrayList<>());
            var values = new EnumMap<>(entry.values());
            for (var e : values.entrySet()) apply(state, source, e.getKey(), e.getKey().normalize(e.getValue()), official, confirmed, removed, references);
            if (state.changes().isEmpty()) continue;
            states.add(state);
            transformations.put(state.employeeId(), entry.transformations());
        }
        references.forEach(this::assertReferences);

        confirm(origin, confirmed);
        deselect(states);
        if (!removed.isEmpty()) db.sql("""
                delete from employee_claim c using unnest(:employees, :fields) as x (employee, field)
                where c.employee_id = x.employee and c.field = x.field and c.source_id = :s""")
                .param("employees", removed.employees()).param("fields", removed.fields()).param("s", source).update();
        var reported = new Rows();
        for (var state : states) for (var change : state.changes()) {
            if (!change.kind().equals("REPORTED")) continue;
            var c = state.claims().stream().filter(x -> x.field() == change.field() && x.sourceId().equals(source)).findFirst().orElseThrow();
            reported.add(state.employeeId(), c.field(), c.value(), c.compareKey(), transformations.get(state.employeeId()).get(c.field()),
                    String.valueOf(c.selected()), String.valueOf(c.decided()));
        }
        if (!reported.isEmpty()) db.sql("""
                insert into employee_claim (tenant_id, employee_id, field, source_id, value, compare_key, method, import_id, transformation, selected, decided)
                select ctx_tenant(), employee, field, :s, value, key, :m, cast(:import as uuid), transformation, selected::boolean, decided::boolean
                from unnest(:employees, :fields, :values, :keys, :transformations, :selected, :decided)
                    as x (employee, field, value, key, transformation, selected, decided)
                on conflict (employee_id, field, source_id) do update
                set value = excluded.value, compare_key = excluded.compare_key, method = excluded.method,
                    import_id = excluded.import_id, transformation = excluded.transformation,
                    selected = excluded.selected, decided = excluded.decided, received_at = now()""")
                .param("s", source).param("m", origin.method()).param("import", text(origin.importId()))
                .param("employees", reported.employees()).param("fields", reported.fields()).param("values", reported.texts(0))
                .param("keys", reported.texts(1)).param("transformations", reported.texts(2))
                .param("selected", reported.texts(3)).param("decided", reported.texts(4)).update();
        select(states);
        store(states, official);
        log(source, origin.importId(), states);
        if (origin.importId() != null) db.sql("insert into import_person (tenant_id, import_id, employee_id) select ctx_tenant(), :import, id from unnest(:ids) id on conflict do nothing")
                .param("import", origin.importId()).param("ids", ids.toArray(UUID[]::new)).update();
        return ids;
    }

    private void apply(State state, UUID source, EmployeeField field, String value, Map<EmployeeField, UUID> official,
                       Rows confirmed, Rows removed, Map<EmployeeField, Set<String>> references) {
        var claims = state.claims();
        var previous = claims.stream().filter(c -> c.field() == field && c.sourceId().equals(source)).findFirst();
        if (value == null) {
            if (previous.isEmpty()) return;
            claims.remove(previous.get());
            removed.add(state.employeeId(), field);
            state.changes().add(new Change(field, "REMOVED", null, source.equals(settle(claims, field, official))));
            return;
        }
        String key = compareKey(field, value);
        // Entre fontes, acentos e maiúsculas do nome não importam; na mesma fonte, corrigi-los é uma mudança.
        if (previous.isPresent() && previous.get().compareKey().equals(key) && (field != EmployeeField.FULL_NAME || previous.get().value().equals(value))) {
            confirmed.add(state.employeeId(), field); // Mesmo valor: só a data de recebimento muda.
            return;
        }
        if (field.type == EmployeeField.Type.REFERENCE) references.computeIfAbsent(field, f -> new HashSet<>()).add(value);
        previous.ifPresent(claims::remove);
        var claim = new Claim(field, source, seal(state.employeeId(), field, value), key, previous.isPresent() && previous.get().selected(), false);
        claims.addFirst(claim);
        state.changes().add(new Change(field, "REPORTED", claim.value(), source.equals(settle(claims, field, official))));
    }

    private void confirm(Origin origin, Rows rows) {
        if (rows.isEmpty()) return;
        db.sql("""
                update employee_claim c set received_at = now(), method = :m, import_id = coalesce(cast(:import as uuid), import_id)
                from unnest(:employees, :fields) as x (employee, field)
                where c.employee_id = x.employee and c.field = x.field and c.source_id = :s""")
                .param("m", origin.method()).param("import", text(origin.importId())).param("s", origin.sourceId())
                .param("employees", rows.employees()).param("fields", rows.fields()).update();
    }

    /** A partir de quando valem as mudanças de lotação desta transação. Sem isto, valem de hoje em diante. */
    public void effectiveOn(LocalDate day) {
        db.sql("select set_config('nexus.effective_on', :day, true)").param("day", day.toString()).query().listOfRows();
    }

    /** Por que os dados desta transação mudaram, para o histórico: promoção, dissídio, correção. */
    public void because(String reason) {
        db.sql("select set_config('nexus.change_reason', :reason, true)").param("reason", reason).query().listOfRows();
    }

    /**
     * Junta dois cadastros da mesma pessoa. O que fica mantém o que já sabia; do outro vêm só as informações que faltavam
     * em cada fonte, além das matrículas, tarefas, processos e histórico.
     */
    public void merge(UUID keep, UUID gone) {
        lock(List.of(keep, gone).stream().sorted().toList());
        assertIdentified(List.of(keep, gone));
        record Moved(EmployeeField field, UUID sourceId, String value, String method, boolean selected) {}
        var moved = db.sql("select field, source_id, value, method, selected from employee_claim where employee_id = :id and field <> 'FULL_NAME'"
                        + " and not exists (select 1 from employee_claim k where k.employee_id = :keep and k.field = employee_claim.field and k.source_id = employee_claim.source_id)")
                .param("id", gone).param("keep", keep).query(Moved.class).list().stream()
                .map(m -> new Moved(m.field(), m.sourceId(), open(gone, m.field(), m.value()), m.method(), m.selected())).toList();
        if (!Actor.require().can(Permission.PEOPLE_SENSITIVE) && moved.stream().anyMatch(m -> m.field().sensitive))
            throw ApiException.forbidden("Um dos cadastros tem dados sensíveis; só quem pode vê-los consegue juntar.");
        db.sql("select absorb_employee(:gone, :keep)").param("gone", gone).param("keep", keep).query().listOfRows();
        record Path(UUID sourceId, String method) {}
        var paths = new LinkedHashMap<Path, Map<EmployeeField, String>>();
        for (var m : moved) paths.computeIfAbsent(new Path(m.sourceId(), m.method()), p -> new EnumMap<>(EmployeeField.class)).put(m.field(), m.value());
        paths.forEach((path, values) -> record(keep, new Origin(path.sourceId(), path.method(), null), values));
    }

    /** Guarda um vínculo já encerrado, anterior ao atual. */
    public void addPeriod(UUID employeeId, LocalDate hired, LocalDate terminated) {
        db.sql("""
                insert into employee_period (tenant_id, employee_id, hired_on, terminated_on)
                select tenant_id, id, :hired, :terminated from employee where id = :id and (hired_on is null or hired_on > :terminated)
                on conflict (employee_id, hired_on) do update set terminated_on = excluded.terminated_on""")
                .param("id", employeeId).param("hired", hired).param("terminated", terminated).update();
    }

    /** Falso quando a matrícula já está ligada a alguém nesta fonte. */
    public boolean link(UUID employeeId, UUID sourceId, String externalId) {
        assertIdentified(List.of(employeeId));
        return db.sql("""
                insert into employee_external_id (tenant_id, source_id, external_id, employee_id)
                values (ctx_tenant(), :source, :external, :id) on conflict do nothing""")
                .param("source", sourceId).param("external", externalId).param("id", employeeId).update() == 1;
    }

    /** Marca que a fonte entregou dados agora. */
    public void received(UUID sourceId) {
        db.sql("update data_source set last_received_at = now() where id = :id").param("id", sourceId).update();
    }

    /** Liga várias matrículas de uma vez. A chave é a matrícula. */
    public void linkAll(UUID sourceId, Map<String, UUID> employees) {
        if (employees.isEmpty()) return;
        db.sql("""
                insert into employee_external_id (tenant_id, source_id, external_id, employee_id)
                select ctx_tenant(), :source, external, employee from unnest(:externals, :employees) as x (external, employee)
                on conflict do nothing""")
                .param("source", sourceId).param("externals", employees.keySet().toArray(String[]::new))
                .param("employees", employees.values().toArray(UUID[]::new)).update();
    }

    /** Decisão de uma pessoa sobre qual fonte vale em um campo divergente sem fonte oficial. */
    public void decide(UUID employeeId, EmployeeField field, UUID sourceId) {
        lock(List.of(employeeId));
        assertIdentified(List.of(employeeId));
        var official = authorities();
        var claims = claims(List.of(employeeId)).get(employeeId);
        var before = List.copyOf(claims);
        var chosen = claims.stream().filter(c -> c.field() == field && c.sourceId().equals(sourceId)).findFirst()
                .orElseThrow(ApiException::notFound);
        if (claims.stream().anyMatch(c -> c.field() == field && c.sourceId().equals(official.get(field))))
            throw ApiException.conflict("Este campo tem fonte oficial definida; o valor dela prevalece.");
        claims.replaceAll(c -> c.field() == field ? c.with(c == chosen, c == chosen) : c);
        var states = List.of(new State(employeeId, before, claims, List.of(new Change(field, "RESOLVED", chosen.value(), true))));
        deselect(states);
        select(states);
        store(states, official);
        log(sourceId, null, states);
    }

    /** Reaplica as regras depois que a fonte oficial de um campo muda. Só visita quem tem mais de uma fonte no campo. */
    public void reapply(EmployeeField field) {
        var official = authorities();
        var affected = db.sql("""
                select employee_id from employee_claim where tenant_id = ctx_tenant() and field = :f
                group by employee_id having count(*) > 1 order by employee_id""").param("f", field.name()).query(UUID.class).list();
        for (int i = 0; i < affected.size(); i += BATCH) {
            var ids = affected.subList(i, Math.min(i + BATCH, affected.size()));
            lock(ids);
            var states = new ArrayList<State>();
            var switched = new HashMap<UUID, List<State>>();
            claims(ids).forEach((id, claims) -> {
                var previous = List.copyOf(claims);
                var before = current(claims, field).orElseThrow();
                boolean officialReported = claims.stream().anyMatch(c -> c.field() == field && c.sourceId().equals(official.get(field)));
                if (officialReported) settle(claims, field, official); // sem ela, a escolha anterior continua valendo
                var after = current(claims, field).orElseThrow();
                var state = new State(id, previous, claims, List.of(new Change(field, "RESOLVED", after.value(), true)));
                states.add(state);
                if (!before.sourceId().equals(after.sourceId())) switched.computeIfAbsent(after.sourceId(), k -> new ArrayList<>()).add(state);
            });
            deselect(states);
            select(states);
            store(states, official);
            switched.forEach((source, list) -> log(source, null, list));
        }
    }

    public String open(UUID employeeId, EmployeeField field, String stored) {
        return field.sensitive ? vault.decrypt(stored, context(employeeId, field)) : stored;
    }

    /** Chave que permite comparar valores já normalizados sem revelar os sensíveis. */
    public String compareKey(EmployeeField field, String value) {
        return field.sensitive ? HexFormat.of().formatHex(index(field, value)) : field == EmployeeField.FULL_NAME ? EmployeeField.plain(value) : value;
    }

    public Map<EmployeeField, UUID> authorities() {
        var result = new EnumMap<EmployeeField, UUID>(EmployeeField.class);
        db.sql("select field, source_id from source_authority").query(rs -> {
            result.put(EmployeeField.valueOf(rs.getString("field")), rs.getObject("source_id", UUID.class));
        });
        return result;
    }

    private String seal(UUID employeeId, EmployeeField field, String value) {
        return field.sensitive ? vault.encrypt(value, context(employeeId, field)) : value;
    }

    private static String context(UUID employeeId, EmployeeField field) {
        return Actor.require().tenantId() + "|" + employeeId + "|" + field;
    }

    private byte[] index(EmployeeField field, String value) { return vault.index(value, Actor.require().tenantId() + "|" + field); }

    /**
     * Escolhe a declaração que vale para o campo e desfaz decisões anteriores, já que os dados mudaram. A lista vem da
     * mais recente para a mais antiga: isso só conta quando a fonte em uso deixou de informar o campo.
     *
     * @return a fonte que passa a valer, ou nulo se nenhuma informa o campo
     */
    private static UUID settle(List<Claim> claims, EmployeeField field, Map<EmployeeField, UUID> official) {
        var candidates = claims.stream().filter(c -> c.field() == field).toList();
        if (candidates.isEmpty()) return null;
        var winner = candidates.stream().filter(c -> c.sourceId().equals(official.get(field))).findFirst()
                .or(() -> candidates.stream().filter(Claim::selected).findFirst()).orElse(candidates.getFirst());
        claims.replaceAll(c -> c.field() == field ? c.with(c == winner, false) : c);
        return winner.sourceId();
    }

    private static Optional<Claim> current(List<Claim> claims, EmployeeField field) {
        return claims.stream().filter(c -> c.field() == field && c.selected()).findFirst();
    }

    /** Antes de qualquer outra gravação, para nunca haver duas declarações valendo no mesmo campo. */
    private void deselect(List<State> states) {
        var rows = new Rows();
        for (var state : states) for (var c : state.before())
            if (c.selected() && after(state, c).filter(Claim::selected).isEmpty()) rows.add(state.employeeId(), c.field(), c.sourceId().toString());
        if (!rows.isEmpty()) db.sql("""
                update employee_claim c set selected = false, decided = false from unnest(:employees, :fields, :sources) as x (employee, field, source)
                where c.employee_id = x.employee and c.field = x.field and c.source_id = x.source::uuid""")
                .param("employees", rows.employees()).param("fields", rows.fields()).param("sources", rows.texts(0)).update();
    }

    private void select(List<State> states) {
        var rows = new Rows();
        for (var state : states) for (var c : state.before()) after(state, c).ifPresent(now -> {
            if (now.selected() && (!c.selected() || now.decided() != c.decided()))
                rows.add(state.employeeId(), c.field(), c.sourceId().toString(), String.valueOf(now.decided()));
        });
        if (!rows.isEmpty()) db.sql("""
                update employee_claim c set selected = true, decided = x.decided::boolean
                from unnest(:employees, :fields, :sources, :decided) as x (employee, field, source, decided)
                where c.employee_id = x.employee and c.field = x.field and c.source_id = x.source::uuid""")
                .param("employees", rows.employees()).param("fields", rows.fields()).param("sources", rows.texts(0)).param("decided", rows.texts(1)).update();
    }

    private static Optional<Claim> after(State state, Claim c) {
        return state.claims().stream().filter(x -> x.field() == c.field() && x.sourceId().equals(c.sourceId())).findFirst();
    }

    /** Atualiza a visão consolidada (employee). */
    private void store(List<State> states, Map<EmployeeField, UUID> official) {
        if (states.isEmpty()) return;
        var people = new ArrayList<String[]>();
        for (var state : states) {
            var current = new EnumMap<EmployeeField, Claim>(EmployeeField.class);
            state.claims().stream().filter(Claim::selected).forEach(c -> current.put(c.field(), c));
            if (!current.containsKey(EmployeeField.FULL_NAME)) throw ApiException.invalid("O nome completo não pode ficar vazio.");
            var cpf = current.get(EmployeeField.CPF);
            people.add(new String[]{state.employeeId().toString(), current.get(EmployeeField.FULL_NAME).value(), value(current, EmployeeField.STATUS),
                    value(current, EmployeeField.HIRED_ON), value(current, EmployeeField.TERMINATED_ON), value(current, EmployeeField.UNIT),
                    value(current, EmployeeField.DEPARTMENT), value(current, EmployeeField.POSITION), value(current, EmployeeField.COST_CENTER),
                    cpf == null ? null : cpf.compareKey(), String.join(",", conflicts(state.claims(), official))});
        }
        var update = db.sql("""
                update employee e set full_name = x.name, status = coalesce(x.status, 'ACTIVE'), hired_on = x.hired::date, terminated_on = x.terminated::date,
                    unit_id = x.unit::uuid, department_id = x.department::uuid, job_position_id = x.position::uuid, cost_center_id = x.cost_center::uuid,
                    cpf_index = decode(x.cpf, 'hex'), open_conflicts = string_to_array(x.conflicts, ','), updated_at = now()
                from unnest(:c0, :c1, :c2, :c3, :c4, :c5, :c6, :c7, :c8, :c9, :c10)
                    as x (id, name, status, hired, terminated, unit, department, position, cost_center, cpf, conflicts)
                where e.id = x.id::uuid""");
        for (int i = 0; i <= 10; i++) {
            int column = i;
            update = update.param("c" + i, people.stream().map(r -> r[column]).toArray(String[]::new));
        }
        try {
            update.update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("Já existe outro colaborador com este CPF.");
        }
    }

    private static List<String> conflicts(List<Claim> claims, Map<EmployeeField, UUID> official) {
        var conflicts = new ArrayList<String>();
        claims.stream().collect(Collectors.groupingBy(Claim::field)).forEach((field, list) -> {
            boolean differs = list.stream().map(Claim::compareKey).distinct().count() > 1;
            boolean settled = list.stream().anyMatch(c -> c.selected() && (c.decided() || c.sourceId().equals(official.get(field))));
            if (differs && !settled) conflicts.add(field.name());
        });
        return conflicts.stream().sorted().toList();
    }

    private static String value(Map<EmployeeField, Claim> current, EmployeeField field) {
        return current.containsKey(field) ? current.get(field).value() : null;
    }

    private void assertIdentified(List<UUID> employees) {
        if (db.sql("select exists (select 1 from employee where id = any(:ids) and anonymized_at is not null)").param("ids", employees.toArray(UUID[]::new)).query(Boolean.class).single())
            throw ApiException.conflict("Este cadastro foi anonimizado e não pode mais ser alterado.");
    }

    /** Apaga em definitivo o que identifica as pessoas cujo prazo de guarda terminou. As regras estão na função do banco. */
    public void anonymize(List<UUID> employees) {
        lock(employees);
        String pattern = String.join("|", employees.stream().flatMap(id -> traces(id).stream()).distinct().toList());
        db.sql("select anonymize_employees(:ids, :pattern)").param("ids", employees.toArray(UUID[]::new)).param("pattern", pattern.isEmpty() ? null : pattern).query().listOfRows();
    }

    /** Expressões que acham a pessoa nos textos livres: nome completo, CPF, telefone e e-mail, com ou sem acento e pontuação. */
    private List<String> traces(UUID id) {
        var found = new ArrayList<String>();
        db.sql("select field, value from employee_claim where employee_id = :id and field in ('FULL_NAME', 'CPF', 'PHONE', 'EMAIL')"
                + " union select field, value from employee_change where employee_id = :id and value is not null and field in ('FULL_NAME', 'CPF', 'PHONE', 'EMAIL')"
                + " union select 'FULL_NAME', name from candidate where employee_id = :id union select 'EMAIL', email from candidate where employee_id = :id and email is not null"
                + " union select 'PHONE', phone from candidate where employee_id = :id and phone is not null").param("id", id).query(rs -> {
            var field = EmployeeField.valueOf(rs.getString(1));
            String value = open(id, field, rs.getString(2));
            if (field == EmployeeField.FULL_NAME) name(id, value).ifPresent(found::add);
            else if (field == EmployeeField.EMAIL) found.add("(?<![[:alnum:]._%+-])" + escape(value) + "(?![[:alnum:]])");
            else {
                String digits = value.replaceAll("\\D", "");
                // Poucos números apareceriam por acaso em outros textos.
                if (digits.length() >= 10) found.add("(?<!\\d)" + String.join("[ .()/-]{0,3}", digits.split("")) + "(?!\\d)");
            }
        });
        return found;
    }

    /** Nome de uma palavra só ou igual ao de outra pessoa do cadastro não identifica ninguém, e apagá-lo tiraria texto de quem não devia. */
    private java.util.Optional<String> name(UUID id, String value) {
        String key = EmployeeField.plain(value).strip().replaceAll("\\s+", " ");
        if (!key.contains(" ") || db.sql("select exists (select 1 from employee where id <> :id and anonymized_at is null and search_key(full_name) = :name)")
                .param("id", id).param("name", key).query(Boolean.class).single()) return java.util.Optional.empty();
        var pattern = new StringBuilder("(?<![[:alnum:]])");
        for (char c : key.toCharArray()) pattern.append(switch (c) {
            case ' ' -> "\\s+"; case 'a' -> "[aáàâãä]"; case 'e' -> "[eéèêë]"; case 'i' -> "[iíìîï]"; case 'o' -> "[oóòôõö]"; case 'u' -> "[uúùûü]"; case 'c' -> "[cç]"; case 'n' -> "[nñ]";
            default -> escape(String.valueOf(c));
        });
        return java.util.Optional.of(pattern.append("(?![[:alnum:]])").toString());
    }

    private static String escape(String text) { return text.replaceAll("([^\\p{L}\\p{N}\\s])", "\\\\$1"); }

    private void lock(List<UUID> employees) {
        if (employees.isEmpty()) return;
        if (db.sql("select id from employee where id = any(:ids) order by id for update").param("ids", employees.toArray(UUID[]::new))
                .query(UUID.class).list().size() != employees.size()) throw ApiException.notFound();
    }

    private Map<UUID, List<Claim>> claims(List<UUID> employees) {
        var result = new LinkedHashMap<UUID, List<Claim>>();
        employees.forEach(id -> result.put(id, new ArrayList<>()));
        db.sql("""
                select employee_id, field, source_id, value, compare_key, selected, decided from employee_claim
                where employee_id = any(:ids) order by received_at desc, source_id""").param("ids", employees.toArray(UUID[]::new)).query(rs -> {
            result.get(rs.getObject("employee_id", UUID.class)).add(new Claim(EmployeeField.valueOf(rs.getString("field")),
                    rs.getObject("source_id", UUID.class), rs.getString("value"), rs.getString("compare_key"), rs.getBoolean("selected"), rs.getBoolean("decided")));
        });
        return result;
    }

    private void assertReferences(EmployeeField field, Set<String> ids) {
        if (db.sql("select count(*) from " + field.referenceTable() + " where id = any(cast(:ids as uuid[]))")
                .param("ids", ids.toArray(String[]::new)).query(Integer.class).single() != ids.size()) throw ApiException.invalid(field.label + ": não foi encontrado.");
    }

    private void log(UUID sourceId, UUID importId, List<State> states) {
        var rows = new Rows();
        for (var state : states) for (var c : state.changes()) rows.add(state.employeeId(), c.field(), c.kind(), c.value(), String.valueOf(c.applied()));
        if (rows.isEmpty()) return;
        db.sql("""
                insert into employee_change (tenant_id, employee_id, field, source_id, kind, value, applied, actor_id, import_id)
                select ctx_tenant(), employee, field, :s, kind, value, applied::boolean, ctx_user(), cast(:import as uuid)
                from unnest(:employees, :fields, :kinds, :values, :applied) as x (employee, field, kind, value, applied)""")
                .param("s", sourceId).param("import", text(importId)).param("employees", rows.employees()).param("fields", rows.fields())
                .param("kinds", rows.texts(0)).param("values", rows.texts(1)).param("applied", rows.texts(2)).update();
    }

    /** O salário que alguém tinha em um mês que já passou: entra no histórico daquela competência e não muda o cadastro. */
    public void recordPastSalaries(UUID sourceId, UUID importId, Map<UUID, String> salaries) {
        if (salaries.isEmpty()) return;
        lock(new ArrayList<>(salaries.keySet()));
        assertIdentified(new ArrayList<>(salaries.keySet()));
        var rows = new Rows();
        salaries.forEach((person, value) -> rows.add(person, EmployeeField.SALARY, seal(person, EmployeeField.SALARY, EmployeeField.SALARY.normalize(value))));
        db.sql("""
                insert into employee_change (tenant_id, employee_id, field, source_id, kind, value, applied, actor_id, import_id)
                select ctx_tenant(), employee, field, :s, 'REPORTED', value, true, ctx_user(), :import from unnest(:employees, :fields, :values) as x (employee, field, value)""")
                .param("s", sourceId).param("import", importId).param("employees", rows.employees()).param("fields", rows.fields()).param("values", rows.texts(0)).update();
    }

    private static String text(UUID id) { return id == null ? null : id.toString(); }

    /** Linhas (pessoa, campo, textos...) enviadas ao banco como vetores paralelos em um único comando. */
    private static final class Rows {
        private final List<UUID> employees = new ArrayList<>();
        private final List<String> fields = new ArrayList<>();
        private final List<String[]> texts = new ArrayList<>();

        void add(UUID employee, EmployeeField field, String... values) {
            employees.add(employee);
            fields.add(field.name());
            texts.add(values);
        }

        boolean isEmpty() { return employees.isEmpty(); }
        UUID[] employees() { return employees.toArray(UUID[]::new); }
        String[] fields() { return fields.toArray(String[]::new); }
        String[] texts(int column) { return texts.stream().map(t -> t[column]).toArray(String[]::new); }
    }
}
