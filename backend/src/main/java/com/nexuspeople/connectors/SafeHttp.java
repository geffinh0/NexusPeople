package com.nexuspeople.connectors;

import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.NexusProperties;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.util.Timeout;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * Saída para endereços digitados por usuários. Só HTTPS e só para a internet pública: o endereço é conferido na mesma
 * resolução de DNS usada pela conexão, e redirecionamentos não são seguidos. Sistemas da rede interna precisam ser
 * liberados por quem administra o servidor (NEXUS_INTERNAL_HOSTS).
 */
@Component
class SafeHttp {
    static final int MAX_BYTES = 20 * 1024 * 1024;

    record Reply(int status, byte[] body, String retryAfter) {}

    /** O endereço aponta para onde não pode. */
    private static final class Blocked extends UnknownHostException {}

    private final Set<String> internalHosts;
    private final CloseableHttpClient client;

    SafeHttp(NexusProperties properties) {
        internalHosts = Set.copyOf(properties.internalHosts() == null ? List.of() : properties.internalHosts());
        var dns = new SystemDefaultDnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                var found = super.resolve(host);
                if (!internalHosts.contains(host.toLowerCase())) for (var a : found) if (!isPublic(a)) throw new Blocked();
                return found;
            }
        };
        client = HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create().setDnsResolver(dns)
                        .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(5)).setSocketTimeout(Timeout.ofSeconds(20)).build()).build())
                .setDefaultRequestConfig(RequestConfig.custom().setResponseTimeout(Timeout.ofSeconds(20)).build())
                .setUserAgent("NexusPeople").disableRedirectHandling().disableCookieManagement().disableAutomaticRetries().disableAuthCaching().build();
    }

    /** Recusa logo o que nunca vai funcionar, para a pessoa saber ao salvar. */
    URI check(String text) {
        URI uri;
        try {
            uri = URI.create(text);
        } catch (IllegalArgumentException e) {
            throw ApiException.invalid("O endereço não é válido.");
        }
        if (uri.getHost() == null || uri.getUserInfo() != null) throw ApiException.invalid("O endereço não é válido.");
        boolean internal = internalHosts.contains(uri.getHost().toLowerCase());
        if (!"https".equals(uri.getScheme()) && !(internal && "http".equals(uri.getScheme()))) throw ApiException.invalid("O endereço precisa começar com https://.");
        return uri;
    }

    /** Tenta de novo quando a falha costuma ser passageira. */
    Reply send(ClassicHttpRequest request, Instant deadline) {
        for (int attempt = 1; ; attempt++) {
            Reply reply = null;
            ApiException failure = null;
            try {
                reply = client.execute(request, response -> {
                    var retry = response.getFirstHeader("Retry-After");
                    return new Reply(response.getCode(), response.getEntity() == null ? new byte[0] : read(response.getEntity().getContent(), deadline),
                            retry == null ? null : retry.getValue());
                });
                if (reply.status() != 429 && reply.status() < 500) return reply;
            } catch (Blocked e) {
                throw ApiException.invalid("Este endereço fica em uma rede interna. Quem administra o servidor precisa liberá-lo.");
            } catch (UnknownHostException e) {
                throw failed("O endereço da API não foi encontrado.");
            } catch (IOException e) {
                failure = failed(e instanceof javax.net.ssl.SSLException ? "A conexão segura com a API falhou." : "A API não respondeu.");
            }
            long wait = attempt * attempt * 1000L;
            if (reply != null && reply.retryAfter() != null && reply.retryAfter().matches("\\d{1,4}")) wait = Math.max(wait, Long.parseLong(reply.retryAfter()) * 1000);
            if (attempt == 3 || Instant.now().plusMillis(wait).isAfter(deadline)) {
                if (failure != null) throw failure;
                return reply;
            }
            try {
                Thread.sleep(Duration.ofMillis(wait));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw failed("A busca foi interrompida.");
            }
        }
    }

    static ApiException failed(String message) { return new ApiException(HttpStatus.BAD_GATEWAY, message); }

    static ApiException late() { return failed("A API demorou demais. Se ela tem muitos registros, agende a busca: em segundo plano há mais tempo."); }

    private static byte[] read(java.io.InputStream in, Instant deadline) throws IOException {
        var out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        for (int n; (n = in.read(buffer)) >= 0; ) {
            out.write(buffer, 0, n);
            if (out.size() > MAX_BYTES) throw failed("A resposta da API é grande demais. Use páginas menores.");
            if (Instant.now().isAfter(deadline)) throw late();
        }
        return out.toByteArray();
    }

    static boolean isPublic(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress() || a.isMulticastAddress()) return false;
        byte[] b = a.getAddress();
        int first = b[0] & 0xff, second = b[1] & 0xff, third = b[2] & 0xff;
        if (a instanceof Inet6Address)
            // Só 2000::/3 é público; fora dele, e nos túneis que embutem um IPv4 (6to4 e Teredo), não.
            return (first & 0xe0) == 0x20 && !(first == 0x20 && second == 0x02) && !(first == 0x20 && second == 0x01 && third == 0 && b[3] == 0);
        return first != 0 && first < 240 && !(first == 100 && second >= 64 && second < 128) && !(first == 192 && second == 0 && third == 0)
                && !(first == 198 && (second == 18 || second == 19));
    }
}
