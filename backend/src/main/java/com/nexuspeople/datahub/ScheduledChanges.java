package com.nexuspeople.datahub;

import com.nexuspeople.access.Actor;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Vault;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Mudanças que ainda vão valer. No dia, {@link ScheduledChangeRunner} as registra como se a pessoa que marcou estivesse digitando. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class ScheduledChanges {
    static final ZoneId BRAZIL = ZoneId.of("America/Sao_Paulo");

    /** O que foi marcado, já decifrado. */
    record Content(Map<EmployeeField, String> values, String reason) {}
    record Item(String label, String display) {}
    /** @param status PENDING, ou FAILED quando não deu para aplicar */
    record View(UUID id, LocalDate effectiveOn, List<Item> items, String reason, String status, String message, String actor) {}

    private final JdbcClient db;
    private final Vault vault;
    private final ObjectMapper json;

    ScheduledChanges(JdbcClient db, Vault vault, ObjectMapper json) {
        this.db = db;
        this.vault = vault;
        this.json = json;
    }

    void add(UUID person, UUID source, Map<EmployeeField, String> raw, LocalDate day, String reason, UUID leave) {
        var today = LocalDate.now(BRAZIL);
        if (day.isAfter(today.plusYears(1))) throw ApiException.invalid("A mudança está a mais de um ano. Confira a data.");
        if (db.sql("select anonymized_at is not null from employee where id = :id").param("id", person).query(Boolean.class).single())
            throw ApiException.conflict("Este cadastro foi anonimizado e não pode mais ser alterado.");
        var values = new EnumMap<EmployeeField, String>(EmployeeField.class);
        raw.forEach((field, value) -> {
            if (leave == null && !field.schedulable()) throw ApiException.invalid(field.label + ": não dá para marcar com data futura.");
            String clean = field.normalize(value);
            if (clean != null && field.type == EmployeeField.Type.REFERENCE && !db.sql("select exists (select 1 from " + field.referenceTable() + " where id = cast(:id as uuid))").param("id", clean).query(Boolean.class).single())
                throw ApiException.invalid(field.label + ": não foi encontrado.");
            values.put(field, clean);
        });
        UUID id = UUID.randomUUID();
        db.sql("insert into scheduled_change (id, tenant_id, employee_id, source_id, leave_id, effective_on, content, created_by) values (:id, ctx_tenant(), :person, :source, :leave, :day, :content, ctx_user())")
                .param("id", id).param("person", person).param("source", source).param("leave", leave, java.sql.Types.OTHER).param("day", day)
                .param("content", vault.encrypt(json.writeValueAsString(new Content(values, reason)), context(id))).update();
    }

    Content open(UUID id, String content) { return json.readValue(vault.decrypt(content, context(id)), new TypeReference<>() {}); }

    /** As que esperam a data e as que não deram certo. O início de afastamento aparece junto dos afastamentos. */
    List<View> of(UUID person, Map<String, String> names, boolean reveal) {
        var result = new ArrayList<View>();
        db.sql("select c.*, m.display_name from scheduled_change c left join membership m on m.user_id = c.created_by where c.employee_id = :id"
                + " and (c.status = 'PENDING' and c.leave_id is null or c.status = 'FAILED') order by c.effective_on, c.created_at").param("id", person).query(rs -> {
            var id = rs.getObject("id", UUID.class);
            var content = open(id, rs.getString("content"));
            var items = content.values().entrySet().stream().map(e -> new Item(e.getKey().label, e.getValue() == null ? null : e.getKey().sensitive && !reveal ? PeopleController.MASK
                    : e.getKey().type == EmployeeField.Type.REFERENCE ? names.getOrDefault(e.getValue(), "—") : e.getValue())).toList();
            result.add(new View(id, rs.getObject("effective_on", LocalDate.class), items, content.reason(), rs.getString("status"), rs.getString("message"), rs.getString("display_name")));
        });
        return result;
    }

    void cancel(UUID person, UUID id) {
        if (db.sql("update scheduled_change set status = 'CANCELLED', finished_at = now() where id = :id and employee_id = :person and status in ('PENDING', 'FAILED')").param("id", id).param("person", person).update() == 0)
            throw ApiException.conflict("Esta mudança já foi aplicada ou retirada.");
    }

    private static String context(UUID id) { return Actor.require().tenantId() + "|" + id + "|scheduled"; }
}
