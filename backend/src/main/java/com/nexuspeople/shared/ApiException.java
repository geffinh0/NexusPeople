package com.nexuspeople.shared;

import org.springframework.http.HttpStatus;

/** Erro previsto, com mensagem pronta para ser exibida à pessoa usuária. */
public class ApiException extends RuntimeException {
    private final HttpStatus status;

    public ApiException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus status() { return status; }

    public static ApiException invalid(String message) { return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message); }
    public static ApiException conflict(String message) { return new ApiException(HttpStatus.CONFLICT, message); }
    public static ApiException forbidden(String message) { return new ApiException(HttpStatus.FORBIDDEN, message); }
    public static ApiException notFound() { return new ApiException(HttpStatus.NOT_FOUND, "Registro não encontrado."); }
}
