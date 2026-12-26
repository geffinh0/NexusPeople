package com.nexuspeople.documents;

import com.nexuspeople.shared.ApiException;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Confere um arquivo pelo conteúdo, não pelo que o navegador diz que ele é. */
record DocumentFile(String name, byte[] content) {
    static DocumentFile of(MultipartFile file) {
        if (file == null) throw ApiException.invalid("Escolha um arquivo.");
        if (file.isEmpty()) throw ApiException.invalid("O arquivo está vazio. Abra-o para conferir e envie de novo.");
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException e) {
            throw ApiException.invalid("Não foi possível ler o arquivo. Envie de novo.");
        }
        String extension = extension(content, clean(file.getOriginalFilename()));
        if (extension == null) throw ApiException.invalid(clean(file.getOriginalFilename()).toLowerCase(Locale.ROOT).matches(".*\\.(pdf|jpe?g|png|docx|xlsx)")
                ? "O conteúdo do arquivo não corresponde ao tipo dele, ou tem macros. Abra-o para conferir e salve de novo como PDF, JPG, PNG, DOCX ou XLSX."
                : "Envie PDF, JPG, PNG, DOCX ou XLSX, sem macros.");
        String name = clean(file.getOriginalFilename()).replaceFirst("\\.[A-Za-z0-9]{1,5}$", "");
        return new DocumentFile((name.isBlank() ? "documento" : name.substring(0, Math.min(name.length(), 120)).strip()) + "." + extension, content);
    }

    /** Nome sem caminho nem caracteres que confundam o sistema de arquivos de quem baixar. */
    private static String clean(String raw) {
        if (raw == null) return "";
        return raw.substring(Math.max(raw.lastIndexOf('/'), raw.lastIndexOf('\\')) + 1).replaceAll("[\\p{Cntrl}\\p{Cf}\"<>:|?*;]", " ").replaceAll("\\s+", " ").strip();
    }

    private static String extension(byte[] c, String name) {
        if (starts(c, "%PDF-".getBytes(StandardCharsets.US_ASCII))) return "pdf";
        if (starts(c, new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF})) return "jpg";
        if (starts(c, new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A})) return "png";
        // Em um ZIP, os nomes internos ficam em claro: dá para reconhecer o documento sem descompactar nada.
        if (!starts(c, new byte[]{'P', 'K', 3, 4}) || !contains(c, "[Content_Types].xml") || contains(c, "vbaProject")) return null;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".docx") && contains(c, "word/") ? "docx" : lower.endsWith(".xlsx") && contains(c, "xl/") ? "xlsx" : null;
    }

    private static boolean starts(byte[] content, byte[] prefix) {
        return content.length > prefix.length && java.util.Arrays.equals(content, 0, prefix.length, prefix, 0, prefix.length);
    }

    private static boolean contains(byte[] content, String text) { return new String(content, StandardCharsets.ISO_8859_1).contains(text); }
}
