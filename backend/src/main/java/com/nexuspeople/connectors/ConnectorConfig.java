package com.nexuspeople.connectors;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Como falar com a API.
 *
 * @param listPath  caminho até a lista, como "data.items"; vazio procura sozinho
 * @param authName  usuário (BASIC), nome do cabeçalho (HEADER) ou client id (OAUTH)
 * @param pageParam PAGE: parâmetro com o número da página. NEXT: parâmetro que recebe o cursor; vazio quando a API devolve o endereço inteiro
 * @param nextPath  NEXT: caminho até o endereço ou cursor da próxima página
 */
record ConnectorConfig(@NotBlank @Size(max = 2000) String url, @Size(max = 200) String listPath, @NotNull Auth auth, @Size(max = 500) String authName,
                       @Size(max = 2000) String tokenUrl, @Size(max = 500) String scope, @NotNull Paging paging, @Size(max = 100) String pageParam,
                       int firstPage, @Size(max = 200) String nextPath) {
    enum Auth { NONE, BEARER, BASIC, HEADER, OAUTH }
    enum Paging { NONE, PAGE, NEXT }

    ConnectorConfig {
        url = trim(url);
        listPath = trim(listPath);
        authName = trim(authName);
        tokenUrl = trim(tokenUrl);
        scope = trim(scope);
        pageParam = trim(pageParam);
        nextPath = trim(nextPath);
    }

    private static String trim(String text) { return text == null ? "" : text.trim(); }
}
