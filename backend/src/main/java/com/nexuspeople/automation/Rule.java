package com.nexuspeople.automation;

import com.nexuspeople.operations.TaskService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

/** Quando, para quem e o que fazer. */
record Rule(@NotBlank(message = "Dê um nome.") @Size(max = 120) String name, boolean active, @NotNull Trigger trigger, @NotNull @Valid Config config,
            @NotEmpty(message = "Inclua ao menos uma ação.") @Size(max = 5) List<@NotNull @Valid Action> actions) {
    enum Trigger {
        EMPLOYEE_CREATED, EMPLOYEE_CHANGED, EMPLOYEE_DATE, DOCUMENT_DATE, IMPORT_DONE, CONNECTOR_FAILED, TASK_OVERDUE, PROCESS_FINISHED, MONTHLY;

        boolean aboutEmployee() { return name().startsWith("EMPLOYEE_"); }
    }

    enum Type { CREATE_TASK, START_PROCESS, NOTIFY }

    /**
     * @param field        campo que mudou (EMPLOYEE_CHANGED) ou data de referência (EMPLOYEE_DATE)
     * @param days         EMPLOYEE_DATE e DOCUMENT_DATE: dias depois da data; negativo, antes. MONTHLY: qual dia útil do mês
     * @param onlyProblems IMPORT_DONE: só quando linhas ficaram de fora
     * @param result       PROCESS_FINISHED: DONE, REJECTED ou vazio para os dois
     * @param category     DOCUMENT_DATE: só esta categoria; vazio, todas
     */
    record Config(@Size(max = 20) String field, @Min(-365) @Max(3650) int days, boolean onlyProblems, UUID templateId, @Size(max = 20) String result,
                  UUID department, UUID unit, UUID position, @Size(max = 20) String status, UUID category) {}

    /** @param days prazo da tarefa, em dias a partir da execução */
    record Action(@NotNull Type type, @Size(max = 200) String text, @Size(max = 5000) String description, @Min(0) @Max(365) int days, UUID assigneeId,
                  TaskService.Priority priority, UUID templateId, @Size(max = 50) List<@NotNull UUID> users) {
        Action { users = users == null ? List.of() : List.copyOf(users); }
    }
}
