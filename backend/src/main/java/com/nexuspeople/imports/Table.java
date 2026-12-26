package com.nexuspeople.imports;

import com.nexuspeople.shared.ApiException;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.dhatim.fastexcel.reader.Cell;
import org.dhatim.fastexcel.reader.CellType;
import org.dhatim.fastexcel.reader.ReadableWorkbook;
import org.dhatim.fastexcel.reader.ReadingOptions;
import org.dhatim.fastexcel.reader.Sheet;
import org.dhatim.fastexcel.reader.SheetVisibility;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Conteúdo de um arquivo CSV ou XLSX como texto. Datas do Excel viram ISO (2024-01-31) e números usam vírgula decimal,
 * como em um CSV brasileiro, para que o restante da importação trate os dois formatos do mesmo jeito.
 */
record Table(List<String> sheets, String sheet, List<Row> rows) {
    static final int MAX_ROWS = 10_000;
    static final int MAX_COLUMNS = 200;
    private static final long MAX_UNZIPPED = 300L * 1024 * 1024;

    /** @param line número da linha como a pessoa vê na planilha */
    record Row(int line, List<String> cells) {
        String cell(int column) { return column < cells.size() ? cells.get(column) : ""; }
        boolean blank() { return cells.stream().allMatch(String::isBlank); }
    }

    static Table read(byte[] file, String sheet) {
        if (ReadableWorkbook.isOLE2Header(Arrays.copyOf(file, 8)))
            throw ApiException.invalid("Arquivos .xls antigos ou protegidos por senha não são aceitos. Salve como .xlsx ou .csv e envie de novo.");
        return ReadableWorkbook.isOOXMLZipHeader(Arrays.copyOf(file, 4)) ? xlsx(file, sheet) : csv(file);
    }

    private static Table xlsx(byte[] file, String wanted) {
        assertReasonableZip(file);
        try (var workbook = new ReadableWorkbook(new ByteArrayInputStream(file), new ReadingOptions(true, false))) {
            var visible = workbook.getSheets().filter(s -> s.getVisibility() == SheetVisibility.VISIBLE).toList();
            Table first = null;
            for (var s : visible) {
                if (wanted != null && !s.getName().equals(wanted)) continue;
                var table = new Table(visible.stream().map(Sheet::getName).toList(), s.getName(), rows(s, workbook.isDate1904()));
                if (!table.rows().isEmpty()) return table;
                if (first == null) first = table;
            }
            if (first != null) return first;
            throw ApiException.invalid("Não encontrei uma aba com dados neste arquivo.");
        } catch (ApiException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw ApiException.invalid("Não consegui ler este arquivo Excel. Abra-o, salve de novo como .xlsx e envie outra vez.");
        }
    }

    private static List<Row> rows(Sheet sheet, boolean date1904) throws IOException {
        var rows = new ArrayList<Row>();
        try (var stream = sheet.openStream()) {
            for (var it = stream.iterator(); it.hasNext(); ) {
                var source = it.next();
                var cells = new ArrayList<String>();
                for (int i = 0; i < Math.min(source.getCellCount(), MAX_COLUMNS); i++)
                    cells.add(source.getOptionalCell(i).map(c -> text(c, date1904)).orElse(""));
                add(rows, new Row(source.getRowNum(), cells));
            }
        }
        return rows;
    }

    private static String text(Cell cell, boolean date1904) {
        String raw = cell.getRawValue();
        if (cell.getType() == CellType.STRING || raw == null) return cell.getText() == null ? "" : cell.getText().strip();
        if (cell.getType() == CellType.BOOLEAN) return raw.equals("1") || raw.equalsIgnoreCase("true") ? "Sim" : "Não";
        BigDecimal number;
        try {
            number = new BigDecimal(raw);
        } catch (NumberFormatException e) {
            return raw.strip(); // fórmula com resultado em texto, ou erro como #REF!
        }
        if (isDate(cell.getDataFormatString()) && number.signum() > 0 && number.compareTo(BigDecimal.valueOf(200_000)) < 0)
            return (date1904 ? LocalDate.of(1904, 1, 1) : LocalDate.of(1899, 12, 30)).plusDays(number.longValue()).toString();
        // Arredonda o resíduo binário do Excel (4500.1000000000004) sem perder casas reais.
        number = number.setScale(8, RoundingMode.HALF_UP).stripTrailingZeros();
        return (number.scale() < 0 ? number.setScale(0) : number).toPlainString().replace('.', ',');
    }

    private static boolean isDate(String format) {
        if (format == null) return false;
        String codes = format.replaceAll("\"[^\"]*\"|\\[[^]]*]|\\\\.", "").toLowerCase();
        return codes.contains("y") || codes.contains("d");
    }

    private static void assertReasonableZip(byte[] file) {
        long total = 0;
        var buffer = new byte[64 * 1024];
        try (var zip = ZipFile.builder().setByteArray(file).get()) {
            for (var entry : Collections.list(zip.getEntries()))
                try (var content = zip.getInputStream(entry)) {
                    for (int n; (n = content.read(buffer)) > 0; )
                        if ((total += n) > MAX_UNZIPPED) throw ApiException.invalid("A planilha é grande demais. Deixe só a aba com os colaboradores.");
                }
        } catch (IOException e) {
            throw ApiException.invalid("Este arquivo Excel está corrompido. Exporte-o de novo.");
        }
    }

    private static Table csv(byte[] file) {
        String text = decode(file);
        if (text.indexOf('\0') >= 0) throw ApiException.invalid("Formato não reconhecido. Envie um arquivo .xlsx ou .csv.");
        var rows = new ArrayList<Row>();
        char separator = separator(text);
        var cells = new ArrayList<String>();
        var cell = new StringBuilder();
        boolean quoted = false;
        int line = 1;
        for (int i = 0; i <= text.length(); i++) {
            char c = i < text.length() ? text.charAt(i) : '\n';
            if (quoted && i < text.length()) {
                if (c != '"') cell.append(c);
                else if (i + 1 < text.length() && text.charAt(i + 1) == '"') { cell.append('"'); i++; }
                else quoted = false;
            } else if (c == '"' && cell.toString().isBlank()) {
                quoted = true;
                cell.setLength(0);
            } else if (c == separator || c == '\n') {
                if (cells.size() < MAX_COLUMNS) cells.add(cell.toString().strip());
                cell.setLength(0);
                if (c == '\n') {
                    add(rows, new Row(line++, List.copyOf(cells)));
                    cells.clear();
                }
            } else cell.append(c);
        }
        return new Table(List.of(), null, rows);
    }

    private static void add(List<Row> rows, Row row) {
        if (row.blank()) return;
        rows.add(row);
        // Folga para títulos acima do cabeçalho.
        if (rows.size() > MAX_ROWS + 20) throw ApiException.invalid("O arquivo passa de 10.000 linhas. Divida a exportação em partes.");
    }

    /** UTF-8 quando o conteúdo é válido em UTF-8; senão, a codificação que o Excel usa no Windows. */
    private static String decode(byte[] file) {
        String text;
        if (file.length > 1 && (file[0] & 0xFF) == 0xFF && (file[1] & 0xFF) == 0xFE) text = new String(file, StandardCharsets.UTF_16);
        else try {
            text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(file)).toString();
        } catch (CharacterCodingException e) {
            text = new String(file, Charset.forName("windows-1252"));
        }
        return (text.startsWith("\uFEFF") ? text.substring(1) : text).replace("\r\n", "\n").replace('\r', '\n');
    }

    /** O separador que mais aparece, fora de aspas, nas primeiras linhas. */
    private static char separator(String text) {
        var candidates = new char[]{';', ',', '\t', '|'};
        var counts = new int[candidates.length];
        boolean quoted = false;
        for (int i = 0, lines = 0; i < text.length() && lines < 20; i++) {
            char c = text.charAt(i);
            if (c == '"') quoted = !quoted;
            else if (c == '\n') lines++;
            else if (!quoted) for (int k = 0; k < candidates.length; k++) if (c == candidates[k]) counts[k]++;
        }
        int best = 0;
        for (int k = 1; k < counts.length; k++) if (counts[k] > counts[best]) best = k;
        return candidates[best];
    }
}
