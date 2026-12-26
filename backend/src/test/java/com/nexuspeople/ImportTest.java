package com.nexuspeople;

import org.dhatim.fastexcel.Workbook;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ImportTest extends IntegrationTest {
    private static final String CPF_A = "529.982.247-25", CPF_B = "111.444.777-35", CPF_C = "012.345.678-90";

    /** Um arquivo em rascunho, com as opções que a tela enviaria. */
    private class Draft {
        final Client client;
        final UUID id;
        JsonNode preview;
        ObjectNode options;

        Draft(Client client, UUID source, String name, byte[] content) {
            this.client = client;
            id = id(client.upload(source, name, content).expect(201).body());
            preview = send(null, null);
            options = (ObjectNode) preview.get("options");
        }

        JsonNode send(Object options, String only) {
            var body = new HashMap<String, Object>();
            body.put("options", options);
            body.put("only", only);
            body.put("page", 0);
            return client.post("/api/imports/" + id + "/preview", body).expect(200).body();
        }

        JsonNode refresh() { return preview = send(options, null); }
        int count(String outcome) { return preview.get("counts").has(outcome) ? preview.get("counts").get(outcome).asInt() : 0; }
        JsonNode line(int number) {
            for (var l : preview.get("lines")) if (l.get("line").asInt() == number) return l;
            throw new AssertionError("linha " + number);
        }
        void choose(String field, String text, String value) { ((ObjectNode) options.get("values")).withObjectProperty(field).put(text, value); }
        void decide(int line, String action, UUID employee) {
            var d = ((ObjectNode) options.get("decisions")).putObject(String.valueOf(line)).put("action", action);
            if (employee != null) d.put("employeeId", employee.toString());
        }
        JsonNode run() {
            client.post("/api/imports/" + id + "/run", Map.of("options", options, "saveTemplate", true)).expect(204);
            return client.get("/api/imports/" + id);
        }
    }

    private Draft csv(Client c, UUID source, String... lines) {
        return new Draft(c, source, "folha.csv", String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
    }

    private static String current(JsonNode field) { return field.get("claims").get(0).get("display").asString(); }

    private UUID only(Client c, String query) {
        var page = c.get("/api/people?q=" + query);
        assertThat(page.get("total").asInt()).isEqualTo(1);
        return id(page.get("items").get(0));
    }

    @Test
    void linhaDeTotalNaoViraPessoaEQualquerLinhaPodeSerIgnorada() {
        var c = newCompany();
        var draft = csv(c, c.newSource("Folha"), "Matrícula;Nome;Admissão", "1;Ana Reis;01/02/2024", "2;Beto Luz;01/02/2024", "TOTAL;2 funcionários;");
        assertThat(draft.count("CREATE")).isEqualTo(2);
        assertThat(draft.line(4).get("outcome").asString()).isEqualTo("SKIPPED");
        draft.decide(3, "SKIP", null);
        draft.refresh();
        assertThat(draft.count("CREATE")).isEqualTo(1);
        assertThat(draft.run().get("skipped").asInt()).isEqualTo(2);
    }

    @Test
    void arquivoAntigoNaoReativaQuemSaiuSemPerguntar() {
        var c = newCompany();
        var folha = c.newSource("Folha");
        String head = "Matrícula;Nome;Admissão;Situação;Demissão";
        csv(c, folha, head, "1;Ana Reis;01/02/2020;Desligado;10/03/2024", "2;Beto Luz;01/02/2020;Desligado;10/03/2024", "3;Caio Sá;01/02/2020;Ativo;").run();
        var draft = csv(c, folha, head, "1;Ana Reis;01/02/2020;Ativo;", "2;Beto Luz;01/06/2025;Ativo;", "3;Caio Sá;01/02/2020;Ativo;");
        assertThat(draft.line(2).get("outcome").asString()).isEqualTo("PENDING");
        assertThat(draft.line(2).get("messages").toString()).contains("desligamento em 10/03/2024", "arquivo antigo");
        assertThat(draft.line(3).get("outcome").asString()).as("readmissão tem admissão nova").isEqualTo("UPDATE");
        draft.run();
        var ana = only(c, "Ana");
        assertThat(c.get("/api/people/" + ana).get("status").asString()).isEqualTo("TERMINATED");
        assertThat(c.get("/api/people/" + only(c, "Beto")).get("status").asString()).isEqualTo("ACTIVE");

        draft = csv(c, folha, head, "1;Ana Reis;01/02/2020;Ativo;");
        draft.decide(2, "LINK", ana);
        draft.refresh();
        assertThat(draft.line(2).get("outcome").asString()).isEqualTo("UPDATE");
    }

    @Test
    void nomeQueNaoBateComAIdentificacaoPedeConferencia() {
        var c = newCompany();
        var folha = c.newSource("Folha");
        csv(c, folha, "Matrícula;Nome;CPF", "1;Ana Reis Lima;" + CPF_A, "2;Beto Luz;" + CPF_B).run();
        var draft = csv(c, folha, "Matrícula;Nome;CPF", "1;Ana Reis Souza;" + CPF_A, "2;Carla Dias;" + CPF_B, "3;Beto Luz;" + CPF_C);
        assertThat(draft.line(2).get("outcome").asString()).as("sobrenome mudou").isEqualTo("UPDATE");
        assertThat(draft.line(3).get("messages").toString()).contains("é de Beto Luz");
        assertThat(draft.line(3).get("outcome").asString()).isEqualTo("PENDING");
        assertThat(draft.line(4).get("messages").toString()).contains("outro CPF");
        draft.options.put("sameName", true);
        draft.refresh();
        assertThat(draft.count("PENDING")).as("aceitar iguais em lote não vale para quem tem outro CPF").isEqualTo(2);
    }

    @Test
    void doisVinculosNoMesmoArquivoSaoUmaPessoa() {
        var c = newCompany();
        var folha = c.newSource("Folha");
        var draft = csv(c, folha, "Matrícula;Nome;CPF;Admissão;Demissão", "10;Ana Reis;" + CPF_A + ";01/02/2018;10/03/2020", "55;Ana Reis;" + CPF_A + ";01/06/2023;");
        assertThat(draft.count("FAILED")).as(draft.preview.toString()).isZero();
        draft.run();
        var ana = only(c, "Ana");
        var person = c.get("/api/people/" + ana);
        assertThat(person.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(person.get("periods").get(0).get("terminatedOn").asString()).isEqualTo("2020-03-10");
        assertThat(person.get("externalIds")).hasSize(2);
        assertThat(c.get("/api/people?onDate=2019-01-01").get("total").asInt()).isEqualTo(1);
        assertThat(c.get("/api/people?onDate=2021-01-01").get("total").asInt()).isZero();
        assertThat(csv(c, folha, "Matrícula;Nome;CPF;Admissão;Demissão", "10;Ana Reis;" + CPF_A + ";01/02/2018;10/03/2020", "55;Ana Reis;" + CPF_A + ";01/06/2023;").count("FAILED")).isZero();
    }

    @Test
    void readmissaoGuardaOVinculoAnteriorEMenorSalarioAvisa() {
        var c = newCompany();
        var folha = c.newSource("Folha");
        csv(c, folha, "Matrícula;Nome;Admissão;Demissão;Salário", "1;Ana Reis;01/02/2018;10/03/2020;5000").run();
        var draft = csv(c, folha, "Matrícula;Nome;Admissão;Salário", "1;Ana Reis;01/06/2023;4000");
        assertThat(draft.line(2).get("messages").toString()).contains("Readmissão", "menor");
        assertThat(draft.preview.toString()).doesNotContain("4000");
        assertThat(c.post("/api/imports/" + draft.id + "/sensitive", Map.of("options", draft.options, "lines", List.of(2))).expect(200).body().toString()).contains("4000");
        assertThat(c.get("/api/audit").toString()).contains("SENSITIVE_VIEWED");
        draft.run();
        var ana = c.get("/api/people/" + only(c, "Ana"));
        assertThat(ana.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(ana.get("periods")).hasSize(1);
    }

    @Test
    void quemSaiuDoArquivoFicaMarcadoEImportacaoAntigaContinuaCompleta() {
        var c = newCompany();
        var folha = c.newSource("Folha");
        var first = csv(c, folha, "Matrícula;Nome;Setor", "1;ANA REIS;RH", "2;Beto Luz;RH", "3;Caio Sá;RH");
        first.choose("DEPARTMENT", "RH", "CREATE");
        first.refresh();
        first.run();
        csv(c, folha, "Matrícula;Nome", "1;Ana Reis", "2;Beto Luz").run();
        assertThat(c.get("/api/people?importId=" + first.id).get("total").asInt()).isEqualTo(3);
        var gone = c.get("/api/people?absentFrom=" + folha);
        assertThat(gone.get("total").asInt()).isEqualTo(1);
        assertThat(gone.toString()).contains("Caio");
        csv(c, folha, "Matrícula;Nome", "3;Caio Sá").run();
        assertThat(c.get("/api/people?absentFrom=" + folha).get("total").asInt()).as("arquivo parcial não acusa ninguém").isEqualTo(1);
    }

    @Test
    void csvBrasileiroDeSistemaAntigo() {
        var c = newCompany();
        var source = c.newSource("Folha");
        c.structure("DEPARTMENTS", "Produção");
        var text = """
                RELATÓRIO DE FUNCIONÁRIOS;;;;;;
                Matrícula;Nome do Funcionário;CPF;Dt. Admissão;Situação;Setor;Salário Base
                00123;"SILVA; JOÃO DA";529.982.247-25;05/03/2021;1 - Trabalhando;PRODUCAO;R$ 4.500,50

                00124;MARIA CONCEIÇÃO;1234567890;31/12/99;Afastado;Produção;3.200
                """;
        var draft = new Draft(c, source, "C:\\exportações\\folha.csv", text.getBytes(Charset.forName("windows-1252")));
        assertThat(draft.preview.get("fileName").asString()).isEqualTo("folha.csv");
        assertThat(draft.options.get("headerLine").asInt()).isEqualTo(2);
        assertThat(draft.options.get("columns")).hasSize(7);
        assertThat(draft.preview.toString()).doesNotContain("529.982", "4.500", "1234567890");
        assertThat(draft.count("CREATE")).as(draft.preview.toString()).isEqualTo(2);
        assertThat(draft.line(5).get("name").asString()).isEqualTo("MARIA CONCEIÇÃO");

        var run = draft.run();
        assertThat(run.get("status").asString()).isEqualTo("DONE");
        assertThat(run.get("created").asInt()).isEqualTo(2);
        var joao = only(c, "00123");
        assertThat(current(c.field(joao, "FULL_NAME"))).isEqualTo("SILVA; JOÃO DA");
        assertThat(current(c.field(joao, "HIRED_ON"))).isEqualTo("2021-03-05");
        assertThat(current(c.field(joao, "DEPARTMENT"))).isEqualTo("Produção");
        var secret = c.post("/api/people/" + joao + "/sensitive", null).body();
        assertThat(secret.get("SALARY").get(source.toString()).asString()).isEqualTo("4500.50");
        var maria = only(c, "00124");
        assertThat(current(c.field(maria, "HIRED_ON"))).isEqualTo("1999-12-31");
        secret = c.post("/api/people/" + maria + "/sensitive", null).body();
        assertThat(secret.get("CPF").get(source.toString()).asString()).as("zero à esquerda recuperado").isEqualTo("01234567890");
        assertThat(secret.get("SALARY").get(source.toString()).asString()).isEqualTo("3200.00");

        assertThat(c.get("/api/people/" + joao + "/history").get(0).get("file").asString()).isEqualTo("folha.csv");
        assertThat(c.get("/api/people?importId=" + draft.id).get("total").asInt()).isEqualTo(2);
        assertThat(c.get("/api/audit?action=IMPORT_DONE").toString()).contains("folha.csv").doesNotContain("SILVA");
        assertThat(c.get("/api/overview").get("onLeave").asInt()).isEqualTo(1);
    }

    @Test
    void xlsxComDatasNumerosEAbas() throws Exception {
        var out = new ByteArrayOutputStream();
        try (var wb = new Workbook(out, "Teste", "1.0")) {
            wb.newWorksheet("Capa");
            var s = wb.newWorksheet("Ativos");
            var headers = List.of("Chapa", "Nome", "CPF", "Admissão", "Salário", "Jornada");
            for (int i = 0; i < headers.size(); i++) s.value(0, i, headers.get(i));
            s.value(1, 0, 77);
            s.value(1, 1, "Ana Excel");
            s.value(1, 2, 1234567890L);
            s.value(1, 3, LocalDate.of(2020, 2, 29));
            s.style(1, 3).format("dd/mm/yyyy").set();
            s.value(1, 4, 4500.1);
            s.style(1, 4).format("\"R$\" #,##0.00").set();
            s.value(1, 5, 44);
        }
        var c = newCompany();
        var source = c.newSource("Folha");
        var draft = new Draft(c, source, "ativos.xlsx", out.toByteArray());
        assertThat(draft.preview.get("sheets")).hasSize(2);
        assertThat(draft.options.get("sheet").asString()).isEqualTo("Ativos");
        assertThat(draft.count("CREATE")).as(draft.preview.toString()).isEqualTo(1);
        draft.run();
        var ana = only(c, "77");
        assertThat(current(c.field(ana, "HIRED_ON"))).isEqualTo("2020-02-29");
        assertThat(current(c.field(ana, "WORK_SCHEDULE"))).isEqualTo("44");
        var secret = c.post("/api/people/" + ana + "/sensitive", null).body();
        assertThat(secret.get("CPF").get(source.toString()).asString()).isEqualTo("01234567890");
        assertThat(secret.get("SALARY").get(source.toString()).asString()).isEqualTo("4500.10");
    }

    @Test
    void reimportarNaoDuplicaEReaproveitaOMapeamento() {
        var c = newCompany();
        var source = c.newSource("Ponto");
        var first = csv(c, source, "Num;Pessoa;Turno", "1;Ana;Manhã", "2;Bia;Tarde");
        assertThat(first.preview.get("problem").asString()).contains("matrícula ou o CPF");
        var columns = (ObjectNode) first.options.get("columns");
        columns.put("0", "EXTERNAL_ID").put("1", "FULL_NAME").put("2", "WORK_SCHEDULE");
        first.refresh();
        assertThat(first.count("CREATE")).isEqualTo(2);
        first.run();

        var same = csv(c, source, "Num;Pessoa;Turno", "1;Ana;Manhã", "2;Bia;Tarde");
        assertThat(same.preview.get("fromTemplate").asBoolean()).isTrue();
        assertThat(same.preview.get("sameFileAt").isNull()).isFalse();
        assertThat(same.count("UNCHANGED")).isEqualTo(2);
        assertThat(same.run().get("unchanged").asInt()).isEqualTo(2);

        var next = csv(c, source, "Num;Pessoa;Turno", "1;Ana;Noite", "3;Caio;Tarde");
        assertThat(next.count("UPDATE")).isEqualTo(1);
        assertThat(next.count("CREATE")).isEqualTo(1);
        var change = next.line(2).get("cells").get(0);
        assertThat(change.get("before").asString()).isEqualTo("Manhã");
        assertThat(change.get("after").asString()).isEqualTo("Noite");
        assertThat(next.preview.get("absent").get(0).get("name").asString()).isEqualTo("Bia");
        next.run();
        assertThat(c.get("/api/people").get("total").asInt()).isEqualTo(3);
    }

    @Test
    void cpfLigaFontesDiferentesEDivergenciaNaoSobrescreve() {
        var c = newCompany();
        var payroll = c.newSource("Folha");
        var time = c.newSource("Ponto");
        csv(c, payroll, "Matricula;Nome;CPF;Jornada", "10;Davi Souza;" + CPF_A + ";44h").run();
        var draft = csv(c, time, "Matricula;Nome;CPF;Jornada", "A-9;Davi Souza;" + CPF_A + ";40h");
        assertThat(draft.count("UPDATE")).isEqualTo(1);
        draft.run();
        var davi = only(c, "A-9");
        assertThat(c.get("/api/people/" + davi).get("externalIds")).hasSize(2);
        assertThat(current(c.field(davi, "WORK_SCHEDULE"))).isEqualTo("44h");
        assertThat(c.field(davi, "WORK_SCHEDULE").get("conflict").asBoolean()).isTrue();
    }

    @Test
    void linhasRuinsFicamDeForaComMotivo() {
        var c = newCompany();
        var source = c.newSource("Folha");
        csv(c, source, "Matricula;Nome;CPF", "1;Um;" + CPF_A, "2;Dois;" + CPF_B).run();
        var draft = csv(c, source, "Matricula;Nome;CPF;Admissao;Demissao",
                "3;Boa;" + CPF_C + ";01/02/2020;",            // 2
                "4;CPF ruim;111.111.111-11;;",                // 3
                "5;Data ruim;;31/02/2020;",                   // 4
                "6;Ordem ruim;;01/02/2020;01/01/2020",        // 5
                ";Sem id;;;",                                 // 6
                "1;Um;" + CPF_B + ";;",                       // 7: matrícula de um, CPF de outro
                "7;Repetida;;;", "7;Repetida diferente;;;",   // 8, 9
                "8;Igual;;;", "8;Igual;;;",                   // 10, 11
                "9;;;;",                                      // 12
                "20;Saiu;;01/02/2020;01/03/2021");            // 13
        assertThat(draft.count("FAILED")).as(draft.preview.toString()).isEqualTo(8);
        assertThat(draft.count("CREATE")).isEqualTo(3);
        assertThat(draft.count("SKIPPED")).isEqualTo(1);
        assertThat(draft.line(7).get("messages").get(0).asString()).isEqualTo("A matrícula é de Um, mas o CPF é de Dois.");
        var run = draft.run();
        assertThat(run.get("failed").asInt()).isEqualTo(8);
        var issues = c.get("/api/imports/" + draft.id + "/issues");
        assertThat(issues).hasSize(8);
        assertThat(issues.toString()).contains("CPF: não é um CPF válido.").doesNotContain("111.111");
        assertThat(c.get("/api/people").get("total").asInt()).isEqualTo(5);
        assertThat(c.get("/api/people?status=TERMINATED").get("items").get(0).get("fullName").asString()).as("situação calculada").isEqualTo("Saiu");
    }

    @Test
    void mesmoNomeExigeDecisao() {
        var c = newCompany();
        var existing = c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "José da Silva"));
        var source = c.newSource("Folha");
        var draft = csv(c, source, "Matricula;Nome", "1;JOSE DA SILVA", "2;Outra", "3;outra", "4;José da Silva");
        assertThat(draft.count("PENDING")).isEqualTo(3);
        assertThat(draft.line(2).get("candidates").get(0).get("id").asString()).isEqualTo(existing.toString());
        draft.decide(2, "LINK", existing);
        draft.decide(4, "CREATE", null);
        draft.decide(5, "LINK", UUID.randomUUID());
        draft.refresh();
        assertThat(draft.count("UPDATE")).isEqualTo(1);
        assertThat(draft.count("CREATE")).isEqualTo(2);
        assertThat(draft.count("PENDING")).isEqualTo(1);
        assertThat(draft.run().get("pending").asInt()).isEqualTo(1);
        assertThat(only(c, "1")).isEqualTo(existing);
        assertThat(c.get("/api/people").get("total").asInt()).isEqualTo(3);
    }

    @Test
    void valoresDesconhecidosPodemSerTraduzidosOuCriados() {
        var c = newCompany();
        var source = c.newSource("Folha");
        var finance = c.structure("DEPARTMENTS", "Financeiro");
        var draft = csv(c, source, "Matricula;Nome;Situacao;Setor;Cargo", "1;Ana;XPTO;FIN/01;Caixa", "2;Bia;Ativo;Financeiro;caixa");
        assertThat(draft.count("FAILED")).isEqualTo(2);
        assertThat(draft.preview.get("unknown")).hasSize(3);
        draft.choose("STATUS", "XPTO", "ON_LEAVE");
        draft.choose("DEPARTMENT", "FIN/01", finance.toString());
        draft.choose("POSITION", "Caixa", "CREATE");
        draft.choose("POSITION", "caixa", "CREATE");
        draft.refresh();
        assertThat(draft.count("CREATE")).as(draft.preview.toString()).isEqualTo(2);
        draft.run();
        assertThat(c.get("/api/structure").get("POSITIONS")).hasSize(1);
        assertThat(c.get("/api/people?department=" + finance).get("total").asInt()).isEqualTo(2);
        var ana = c.field(only(c, "1"), "DEPARTMENT").get("claims").get(0);
        assertThat(ana.get("transformation").asString()).isEqualTo("Na planilha: FIN/01");
        // No arquivo seguinte as traduções já vêm prontas.
        assertThat(csv(c, source, "Matricula;Nome;Situacao;Setor;Cargo", "3;Caio;XPTO;FIN/01;Caixa").count("CREATE")).isEqualTo(1);
    }

    @Test
    void celulaVaziaSoApagaQuandoPedido() {
        var c = newCompany();
        var source = c.newSource("Folha");
        csv(c, source, "Matricula;Nome;Jornada", "1;Ana;44h").run();
        var draft = csv(c, source, "Matricula;Nome;Jornada", "1;Ana;");
        assertThat(draft.count("UNCHANGED")).isEqualTo(1);
        draft.options.put("blankRemoves", true);
        draft.refresh();
        assertThat(draft.count("UPDATE")).isEqualTo(1);
        draft.run();
        assertThat(c.field(only(c, "1"), "WORK_SCHEDULE").get("claims")).isEmpty();
    }

    @Test
    void permissoesEIsolamento() {
        var c = newCompany();
        var source = c.newSource("Folha");
        byte[] file = ("Matricula;Nome;CPF;Setor\n1;Ana;" + CPF_A + ";Novo").getBytes(StandardCharsets.UTF_8);
        var draft = new Draft(c, source, "a.csv", file);
        String path = "/api/imports/" + draft.id;
        var body = Map.of("options", draft.options, "saveTemplate", false);

        newCompany().post(path + "/run", body).expect(404);
        newCompany().upload(source, "a.csv", file).expect(422);
        var colleague = newUser(c, Map.of("roleId", c.role("Departamento Pessoal")));
        colleague.post(path + "/run", body).expect(404); // rascunho é de quem enviou
        colleague.call("GET", path, null).expect(404);
        assertThat(colleague.get("/api/imports")).isEmpty();
        newUser(c, Map.of("roleId", c.role("Analista"))).upload(source, "a.csv", file).expect(403);
        var department = c.structure("DEPARTMENTS", "TI");
        newUser(c, Map.of("roleId", c.role("RH"), "departmentIds", List.of(department))).upload(source, "a.csv", file).expect(403);

        c.post("/api/roles", Map.of("name", "Importador", "permissions", List.of("IMPORTS_RUN", "PEOPLE_VIEW"))).expect(201);
        var limited = new Draft(newUser(c, Map.of("roleId", c.role("Importador"))), source, "a.csv", file);
        assertThat(limited.options.get("columns").toString()).doesNotContain("CPF");
        ((ObjectNode) limited.options.get("columns")).put("2", "CPF");
        limited.client.post("/api/imports/" + limited.id + "/run", Map.of("options", limited.options, "saveTemplate", false)).expect(403);
        ((ObjectNode) limited.options.get("columns")).remove("2");
        limited.choose("DEPARTMENT", "Novo", "CREATE");
        limited.client.post("/api/imports/" + limited.id + "/run", Map.of("options", limited.options, "saveTemplate", false)).expect(403);
    }

    @Test
    void arquivoFicaCifradoESomeNoFim() {
        var c = newCompany();
        var source = c.newSource("Folha");
        var tenant = UUID.fromString(c.get("/api/company").get("id").asString());
        var draft = csv(c, source, "Matricula;Nome", "1;Fulana Secreta");
        byte[] stored = tx.execute(t -> { scope.enter(null, tenant, false); return db.sql("select content from import_file").query((rs, i) -> rs.getBytes(1)).single(); });
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("Fulana");
        draft.run();
        var discarded = csv(c, source, "Matricula;Nome", "2;B");
        c.post("/api/imports/" + discarded.id + "/discard", null).expect(204);
        c.post("/api/imports/" + discarded.id + "/run", Map.of("options", discarded.options, "saveTemplate", false)).expect(404);
        assertThat(tx.<Long>execute(t -> { scope.enter(null, tenant, false); return db.sql("select count(*) from import_file").query(Long.class).single(); })).isZero();
    }

    @Test
    void rascunhoEsquecidoExpira() {
        var c = newCompany();
        var draft = csv(c, c.newSource("Folha"), "Matricula;Nome", "1;A");
        var tenant = UUID.fromString(c.get("/api/company").get("id").asString());
        tx.executeWithoutResult(t -> {
            scope.enter(null, tenant, false);
            db.sql("delete from import_file where import_id = :id").param("id", draft.id).update();
            db.sql("insert into import_file (import_id, tenant_id, content, expires_at) values (:id, :t, '', now() - interval '1 minute')")
                    .param("id", draft.id).param("t", tenant).update();
        });
        db.sql("select purge_expired_imports()").query().listOfRows();
        assertThat(c.get("/api/imports/" + draft.id).get("status").asString()).isEqualTo("EXPIRED");
    }

    @Test
    void arquivosIlegiveisTemExplicacao() {
        var c = newCompany();
        var source = c.newSource("Folha");
        byte[] ole = {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1, 0, 0};
        assertThat(c.upload(source, "a.xls", ole).expect(422).body().get("detail").asString()).contains(".xlsx");
        c.upload(source, "a.xlsx", "PK\3\4lixo".getBytes(StandardCharsets.ISO_8859_1)).expect(422);
        c.upload(source, "a.csv", new byte[0]).expect(422);
        c.upload(source, "a.csv", "Matricula;Nome".getBytes()).expect(422);
        c.upload(source, "a.pdf", new byte[]{'%', 'P', 'D', 'F', 0, 1, 2}).expect(422);
    }
}
