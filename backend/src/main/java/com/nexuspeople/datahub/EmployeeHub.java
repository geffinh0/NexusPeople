package com.nexuspeople.datahub;

import com.nexuspeople.access.Actor;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Vault;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class EmployeeHub {
    record Claim(EmployeeField field, UUID sourceId, String value, String compareKey, boolean selected, boolean decided) {}

    private final JdbcClient db;
    private final Vault vault;

    EmployeeHub(JdbcClient db, Vault vault) {
        this.db = db;
        this.vault = vault;
    }

    public UUID create(UUID sourceId, String method, Map<EmployeeField, String> values) {
        String name = EmployeeField.FULL_NAME.normalize(values.get(EmployeeField.FULL_NAME));
        if (name == null) throw ApiException.invalid("Informe o nome completo.");
        UUID id = db.sql("insert into employee (tenant_id, full_name) values (ctx_tenant(), :name) returning id")
                .param("name", name).query(UUID.class).single();
        var complete = new EnumMap<>(values);
        if (EmployeeField.STATUS.normalize(values.get(EmployeeField.STATUS)) == null) complete.put(EmployeeField.STATUS, "ACTIVE");
        record(id, sourceId, method, complete);
        return id;
    }

    /** Registra o que a fonte declara. Campo ausente no mapa não é tocado; vazio retira a declaração da fonte. */
    public void record(UUID employeeId, UUID sourceId, String method, Map<EmployeeField, String> values) {
        lock(employeeId);
        var claims = claims(employeeId);
        for (var entry : values.entrySet()) {
            var field = entry.getKey();
            String value = field.normalize(entry.getValue());
            if (value != null && field.type == EmployeeField.Type.REFERENCE) assertReference(field, value);
            var previous = claims.stream().filter(c -> c.field() == field && c.sourceId().equals(sourceId)).findFirst();
            String key = value == null ? null : compareKey(field, value);

            if (value == null) {
                if (previous.isEmpty()) continue;
                db.sql("delete from employee_claim where employee_id = :e and field = :f and source_id = :s")
                        .param("e", employeeId).param("f", field.name()).param("s", sourceId).update();
            } else if (previous.isPresent() && previous.get().compareKey().equals(key)) {
                // Mesmo valor confirmado pela fonte: só a data de recebimento muda.
                db.sql("update employee_claim set received_at = now(), method = :m where employee_id = :e and field = :f and source_id = :s")
                        .param("m", method).param("e", employeeId).param("f", field.name()).param("s", sourceId).update();
                continue;
            } else {
                db.sql("""
                        insert into employee_claim (tenant_id, employee_id, field, source_id, value, compare_key, method)
                        values (ctx_tenant(), :e, :f, :s, :v, :k, :m)
                        on conflict (employee_id, field, source_id) do update
                        set value = excluded.value, compare_key = excluded.compare_key, method = excluded.method, received_at = now()""")
                        .param("e", employeeId).param("f", field.name()).param("s", sourceId)
                        .param("v", seal(employeeId, field, value)).param("k", key).param("m", method).update();
            }
            // Um dado novo reabre qualquer decisão tomada sobre os valores antigos.
            db.sql("update employee_claim set decided = false where employee_id = :e and field = :f")
                    .param("e", employeeId).param("f", field.name()).update();
            UUID winner = resolve(employeeId, field);
            log(employeeId, field, sourceId, value == null ? "REMOVED" : "REPORTED",
                    value == null ? null : seal(employeeId, field, value), sourceId.equals(winner));
        }
        db.sql("update data_source set last_received_at = now() where id = :id").param("id", sourceId).update();
        consolidate(employeeId);
    }

    /** Decisão de uma pessoa sobre qual fonte vale em um campo divergente sem fonte oficial. */
    public void decide(UUID employeeId, EmployeeField field, UUID sourceId) {
        lock(employeeId);
        var claims = claims(employeeId).stream().filter(c -> c.field() == field).toList();
        var chosen = claims.stream().filter(c -> c.sourceId().equals(sourceId)).findFirst().orElseThrow(ApiException::notFound);
        var official = authority(field);
        if (official.isPresent() && claims.stream().anyMatch(c -> c.sourceId().equals(official.get())))
            throw ApiException.conflict("Este campo tem fonte oficial definida; o valor dela prevalece.");
        select(employeeId, field, sourceId, true);
        log(employeeId, field, sourceId, "RESOLVED", chosen.value(), true);
        consolidate(employeeId);
    }

    /** Reaplica as regras depois que a fonte oficial de um campo muda. Só visita quem tem mais de uma fonte no campo. */
    public void reapply(EmployeeField field) {
        var affected = db.sql("""
                select employee_id from employee_claim where tenant_id = ctx_tenant() and field = :f
                group by employee_id having count(*) > 1 order by employee_id""").param("f", field.name()).query(UUID.class).list();
        for (UUID id : affected) {
            lock(id);
            var before = selected(id, field);
            UUID winner = resolve(id, field);
            if (before.isPresent() && !before.get().sourceId().equals(winner))
                log(id, field, winner, "RESOLVED", selected(id, field).orElseThrow().value(), true);
            consolidate(id);
        }
    }

    String open(UUID employeeId, EmployeeField field, String stored) {
        return field.sensitive ? vault.decrypt(stored, context(employeeId, field)) : stored;
    }

    private String seal(UUID employeeId, EmployeeField field, String value) {
        return field.sensitive ? vault.encrypt(value, context(employeeId, field)) : value;
    }

    private static String context(UUID employeeId, EmployeeField field) {
        return Actor.require().tenantId() + "|" + employeeId + "|" + field;
    }

    private String compareKey(EmployeeField field, String value) {
        return field.sensitive ? HexFormat.of().formatHex(index(field, value)) : value;
    }

    private byte[] index(EmployeeField field, String value) { return vault.index(value, Actor.require().tenantId() + "|" + field); }

    /** Devolve a fonte que passa a valer para o campo, ou nulo se nenhuma o informa. */
    private UUID resolve(UUID employeeId, EmployeeField field) {
        var claims = claims(employeeId).stream().filter(c -> c.field() == field).toList();
        if (claims.isEmpty()) return null;
        var official = authority(field).flatMap(s -> claims.stream().filter(c -> c.sourceId().equals(s)).findFirst());
        // claims() vem da mais recente para a mais antiga; vale para quando a fonte em uso deixou de informar o campo.
        var winner = official.or(() -> claims.stream().filter(Claim::selected).findFirst()).orElse(claims.getFirst());
        select(employeeId, field, winner.sourceId(), winner.decided());
        return winner.sourceId();
    }

    private void select(UUID employeeId, EmployeeField field, UUID sourceId, boolean decided) {
        db.sql("update employee_claim set selected = false, decided = false where employee_id = :e and field = :f and source_id <> :s")
                .param("e", employeeId).param("f", field.name()).param("s", sourceId).update();
        db.sql("update employee_claim set selected = true, decided = :d where employee_id = :e and field = :f and source_id = :s")
                .param("d", decided).param("e", employeeId).param("f", field.name()).param("s", sourceId).update();
    }

    /** Atualiza a visão consolidada (employee) a partir das declarações selecionadas. */
    private void consolidate(UUID employeeId) {
        var claims = claims(employeeId);
        var current = new EnumMap<EmployeeField, String>(EmployeeField.class);
        claims.stream().filter(Claim::selected).forEach(c -> current.put(c.field(), c.value()));
        if (!current.containsKey(EmployeeField.FULL_NAME)) throw ApiException.invalid("O nome completo não pode ficar vazio.");

        var official = authorities();
        var conflicts = new ArrayList<String>();
        claims.stream().collect(Collectors.groupingBy(Claim::field)).forEach((field, list) -> {
            boolean differs = list.stream().map(Claim::compareKey).distinct().count() > 1;
            boolean settled = list.stream().anyMatch(c -> c.selected() && (c.decided() || c.sourceId().equals(official.get(field))));
            if (differs && !settled) conflicts.add(field.name());
        });

        String cpf = current.get(EmployeeField.CPF);
        try {
            db.sql("""
                    update employee set full_name = :name, status = coalesce(:status, 'ACTIVE'),
                        hired_on = cast(:hired as date), terminated_on = cast(:terminated as date),
                        unit_id = cast(:unit as uuid), department_id = cast(:department as uuid),
                        job_position_id = cast(:position as uuid), cost_center_id = cast(:costCenter as uuid),
                        cpf_index = cast(:cpf as bytea), open_conflicts = :conflicts, updated_at = now()
                    where id = :id""")
                    .param("name", current.get(EmployeeField.FULL_NAME)).param("status", current.get(EmployeeField.STATUS))
                    .param("hired", current.get(EmployeeField.HIRED_ON)).param("terminated", current.get(EmployeeField.TERMINATED_ON))
                    .param("unit", current.get(EmployeeField.UNIT)).param("department", current.get(EmployeeField.DEPARTMENT))
                    .param("position", current.get(EmployeeField.POSITION)).param("costCenter", current.get(EmployeeField.COST_CENTER))
                    .param("cpf", cpf == null ? null : index(EmployeeField.CPF, open(employeeId, EmployeeField.CPF, cpf)), java.sql.Types.BINARY)
                    .param("conflicts", conflicts.stream().sorted().toArray(String[]::new)).param("id", employeeId).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("Já existe outro colaborador com este CPF.");
        }
    }

    private void lock(UUID employeeId) {
        db.sql("select id from employee where id = :id for update").param("id", employeeId).query(UUID.class).optional()
                .orElseThrow(ApiException::notFound);
    }

    private List<Claim> claims(UUID employeeId) {
        return db.sql("""
                select field, source_id, value, compare_key, selected, decided from employee_claim
                where employee_id = :e order by received_at desc, source_id""").param("e", employeeId).query(Claim.class).list();
    }

    private Optional<Claim> selected(UUID employeeId, EmployeeField field) {
        return claims(employeeId).stream().filter(c -> c.field() == field && c.selected()).findFirst();
    }

    Map<EmployeeField, UUID> authorities() {
        var result = new EnumMap<EmployeeField, UUID>(EmployeeField.class);
        db.sql("select field, source_id from source_authority").query(rs -> {
            result.put(EmployeeField.valueOf(rs.getString("field")), rs.getObject("source_id", UUID.class));
        });
        return result;
    }

    private Optional<UUID> authority(EmployeeField field) { return Optional.ofNullable(authorities().get(field)); }

    private void assertReference(EmployeeField field, String id) {
        if (!db.sql("select exists (select 1 from " + field.referenceTable() + " where id = cast(:id as uuid))")
                .param("id", id).query(Boolean.class).single()) throw ApiException.invalid(field.label + ": não foi encontrado.");
    }

    private void log(UUID employeeId, EmployeeField field, UUID sourceId, String kind, String value, boolean applied) {
        db.sql("""
                insert into employee_change (tenant_id, employee_id, field, source_id, kind, value, applied, actor_id)
                values (ctx_tenant(), :e, :f, :s, :kind, :value, :applied, ctx_user())""")
                .param("e", employeeId).param("f", field.name()).param("s", sourceId).param("kind", kind)
                .param("value", value).param("applied", applied).update();
    }
}
