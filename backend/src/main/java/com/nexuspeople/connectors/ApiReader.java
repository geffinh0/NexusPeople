package com.nexuspeople.connectors;

import com.nexuspeople.shared.ApiException;
import org.apache.hc.client5.http.entity.UrlEncodedFormEntity;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.io.support.ClassicRequestBuilder;
import org.apache.hc.core5.http.message.BasicNameValuePair;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Lê todos os registros de uma API e os transforma em uma tabela, para seguirem o caminho de qualquer importação. */
@Component
class ApiReader {
    private static final int MAX_RECORDS = 10_000;
    private static final int MAX_PAGES = 500;

    record Records(List<String> columns, List<Map<String, String>> rows) {
        byte[] csv() {
            var csv = new StringBuilder("\uFEFF");
            line(csv, columns);
            for (var row : rows) line(csv, columns.stream().map(c -> row.getOrDefault(c, "")).toList());
            return csv.toString().getBytes(StandardCharsets.UTF_8);
        }

        private static void line(StringBuilder csv, List<String> cells) {
            for (int i = 0; i < cells.size(); i++) csv.append(i == 0 ? "\"" : ";\"").append(cells.get(i).replace("\"", "\"\"")).append('"');
            csv.append("\r\n");
        }
    }

    private final SafeHttp http;
    private final ObjectMapper json;

    ApiReader(SafeHttp http, ObjectMapper json) {
        this.http = http;
        this.json = json;
    }

    /** @param firstPageOnly para testar a conexão sem ler tudo */
    Records read(ConnectorConfig config, String secret, Instant deadline, boolean firstPageOnly) {
        String authorization = config.auth() == ConnectorConfig.Auth.OAUTH ? "Bearer " + token(config, secret, deadline) : null;
        var base = http.check(config.url());
        var rows = new ArrayList<Map<String, String>>();
        var columns = new LinkedHashSet<String>();
        var visited = new LinkedHashSet<URI>();
        JsonNode previous = null;
        URI next = config.paging() == ConnectorConfig.Paging.PAGE ? with(base, config.pageParam(), String.valueOf(config.firstPage())) : base;
        for (int page = 1; next != null && visited.add(next); page++) {
            if (page > MAX_PAGES) throw SafeHttp.failed("A API passou de " + MAX_PAGES + " páginas. Use páginas maiores.");
            if (Instant.now().isAfter(deadline)) throw SafeHttp.late();
            var body = get(next, config, secret, authorization, deadline);
            var list = list(body, config.listPath());
            // Há APIs que ignoram o número da página e devolvem sempre a mesma.
            if (list.isEmpty() || list.equals(previous)) break;
            previous = list;
            for (var item : list) {
                if (!item.isObject()) throw SafeHttp.failed("A lista da API não contém registros.");
                var row = new LinkedHashMap<String, String>();
                flatten("", item, row);
                columns.addAll(row.keySet());
                rows.add(row);
            }
            if (rows.size() > MAX_RECORDS) throw SafeHttp.failed("A API passou de 10.000 registros. Filtre pelo endereço, por exemplo só os ativos.");
            if (firstPageOnly) break;
            next = switch (config.paging()) {
                case NONE -> null;
                case PAGE -> with(base, config.pageParam(), String.valueOf(config.firstPage() + page));
                case NEXT -> following(base, next, at(body, config.nextPath()), config.pageParam());
            };
        }
        return new Records(List.copyOf(columns), rows);
    }

    private URI following(URI base, URI current, JsonNode value, String param) {
        if (value == null || !value.isValueNode() || value.isNull() || value.asString().isBlank()) return null;
        if (!param.isEmpty()) return with(base, param, value.asString());
        URI next;
        try {
            next = current.resolve(value.asString());
        } catch (IllegalArgumentException e) {
            throw SafeHttp.failed("O endereço da próxima página não é válido.");
        }
        // A credencial só vai para o servidor que a pessoa configurou.
        if (!sameServer(base, next)) throw SafeHttp.failed("A API indicou a próxima página em outro servidor.");
        return next;
    }

    static boolean sameServer(URI a, URI b) { return a.getScheme().equals(b.getScheme()) && a.getHost().equalsIgnoreCase(b.getHost()) && a.getPort() == b.getPort(); }

    private JsonNode get(URI uri, ConnectorConfig config, String secret, String authorization, Instant deadline) {
        var request = ClassicRequestBuilder.get(uri).addHeader("Accept", "application/json").build();
        switch (config.auth()) {
            case NONE -> {}
            case BEARER -> request.setHeader("Authorization", "Bearer " + secret);
            case BASIC -> request.setHeader("Authorization", basic(config.authName(), secret));
            case HEADER -> request.setHeader(config.authName(), secret);
            case OAUTH -> request.setHeader("Authorization", authorization);
        }
        return parse(send(request, deadline));
    }

    private String token(ConnectorConfig config, String secret, Instant deadline) {
        var form = new ArrayList<>(List.of(new BasicNameValuePair("grant_type", "client_credentials")));
        if (!config.scope().isEmpty()) form.add(new BasicNameValuePair("scope", config.scope()));
        var request = ClassicRequestBuilder.post(http.check(config.tokenUrl())).addHeader("Accept", "application/json")
                .addHeader("Authorization", basic(config.authName(), secret)).setEntity(new UrlEncodedFormEntity(form, StandardCharsets.UTF_8)).build();
        var token = parse(send(request, deadline)).path("access_token");
        if (!token.isString()) throw SafeHttp.failed("O servidor de autorização não devolveu um token.");
        return token.asString();
    }

    private static String basic(String user, String password) {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    private byte[] send(ClassicHttpRequest request, Instant deadline) {
        var reply = http.send(request, deadline);
        int s = reply.status();
        if (s == 200) return reply.body();
        throw SafeHttp.failed(s == 401 || s == 403 ? "A API recusou a credencial (" + s + ")." : s == 404 ? "A API não encontrou este endereço (404)."
                : s == 429 ? "A API limitou o número de pedidos (429)." : s >= 300 && s < 400 ? "A API redirecionou para outro endereço (" + s + "). Informe o endereço final."
                : "A API respondeu com erro " + s + ".");
    }

    private JsonNode parse(byte[] body) {
        try {
            return json.readTree(body);
        } catch (JacksonException e) {
            throw SafeHttp.failed("A resposta da API não está em JSON.");
        }
    }

    private static JsonNode at(JsonNode node, String path) {
        for (String part : path.split("\\.")) node = node == null ? null : node.get(part);
        return node;
    }

    private static JsonNode list(JsonNode body, String path) {
        if (!path.isEmpty()) {
            var list = at(body, path);
            if (list == null || !list.isArray()) throw SafeHttp.failed("Não há uma lista em \"" + path + "\" na resposta da API.");
            return list;
        }
        if (body.isArray()) return body;
        var found = body.isObject() ? body.properties().stream().filter(p -> p.getValue().isArray()).toList() : List.<Map.Entry<String, JsonNode>>of();
        if (found.size() == 1) return found.getFirst().getValue();
        throw SafeHttp.failed(found.isEmpty() ? "Não encontrei uma lista na resposta da API. Informe o caminho até ela."
                : "A resposta tem mais de uma lista (" + String.join(", ", found.stream().map(Map.Entry::getKey).limit(8).toList()) + "). Informe o caminho da certa.");
    }

    /** {"setor": {"nome": "TI"}} vira a coluna "setor.nome". Listas de objetos dentro do registro não cabem em uma tabela e ficam de fora. */
    private static void flatten(String prefix, JsonNode node, Map<String, String> row) {
        for (var p : node.properties()) {
            String name = prefix + p.getKey();
            var v = p.getValue();
            if (v.isObject()) flatten(name + ".", v, row);
            else if (v.isArray()) {
                var texts = new ArrayList<String>();
                for (var x : v) if (x.isValueNode()) texts.add(x.asString());
                if (texts.size() == v.size() && !texts.isEmpty()) row.put(name, String.join(", ", texts));
            } else row.put(name, text(v));
        }
    }

    private static String text(JsonNode v) {
        if (v.isNull()) return "";
        // Vírgula decimal: 12.345 seria lido como doze mil.
        if (v.isNumber()) return v.decimalValue().toPlainString().replace('.', ',');
        String text = v.asString();
        return text.matches("\\d{4}-\\d\\d-\\d\\dT.*") ? text.substring(0, 10) : text;
    }

    private static URI with(URI uri, String param, String value) {
        return UriComponentsBuilder.fromUri(uri).replaceQueryParam(param, "{v}").encode().buildAndExpand(value).toUri();
    }
}
