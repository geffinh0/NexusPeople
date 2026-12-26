package com.nexuspeople.access;

public enum Permission {
    PEOPLE_VIEW("Pessoas", "Consultar colaboradores"),
    PEOPLE_EDIT("Pessoas", "Cadastrar e atualizar colaboradores"),
    PEOPLE_RESOLVE("Pessoas", "Resolver divergências entre fontes"),
    PEOPLE_SENSITIVE("Pessoas", "Ver e informar dados sensíveis (CPF, salário)"),
    PAYROLL_TOTALS("Pessoas", "Ver o total de salários da empresa e por departamento, sem ver o de cada pessoa"),
    DOCUMENTS_VIEW("Documentos", "Ver documentos de colaboradores"),
    DOCUMENTS_ATTACH("Documentos", "Anexar documentos ao cadastro e alterar os que a própria pessoa enviou"),
    DOCUMENTS_MANAGE("Documentos", "Alterar e excluir qualquer documento e definir categorias"),
    DOCUMENTS_RESTRICTED("Documentos", "Ver documentos de categorias restritas, como atestados"),
    SOURCES_VIEW("Integrações", "Consultar fontes de dados"),
    SOURCES_MANAGE("Integrações", "Gerenciar fontes e definir a fonte oficial de cada campo"),
    IMPORTS_RUN("Integrações", "Importar planilhas de colaboradores"),
    REPORTS_EXPORT("Análises", "Exportar relatórios"),
    VIEWS_SHARE("Análises", "Compartilhar painéis e relatórios com a empresa"),
    TASKS_USE("Operação", "Criar tarefas e tratar aquelas de que participa"),
    TASKS_MANAGE("Operação", "Ver e gerenciar todas as tarefas, processos e modelos"),
    APPROVALS_DECIDE("Operação", "Aprovar ou recusar pedidos sob sua responsabilidade"),
    RECRUITING_MANAGE("Operação", "Gerenciar vagas e candidatos"),
    RECRUITING_TAKE_PART("Operação", "Ver os candidatos e dar parecer nas vagas em que foi incluído"),
    RECRUITING_DELETE("Operação", "Excluir candidatos em definitivo"),
    AUTOMATIONS_MANAGE("Operação", "Criar automações para a empresa"),
    ASSISTANT_USE("Operação", "Fazer perguntas ao assistente"),
    ORG_MANAGE("Administração", "Gerenciar unidades, departamentos, cargos e centros de custo"),
    USERS_VIEW("Administração", "Consultar usuários e perfis"),
    USERS_MANAGE("Administração", "Convidar usuários e alterar acessos"),
    ROLES_MANAGE("Administração", "Criar e editar perfis de acesso"),
    PRIVACY_VIEW("Administração", "Acompanhar a privacidade: pedidos de titulares e prazos de guarda, sem alterar"),
    PRIVACY_MANAGE("Administração", "Cuidar da privacidade: responder a titulares, baixar dados e pedir eliminação"),
    PRIVACY_ERASE("Administração", "Confirmar a eliminação de dados pedida por outra pessoa"),
    COMPANY_MANAGE("Administração", "Editar dados da empresa"),
    AUDIT_VIEW("Administração", "Consultar a auditoria de toda a empresa");

    public final String group;
    public final String label;

    Permission(String group, String label) {
        this.group = group;
        this.label = label;
    }
}
