package com.lcj.exportpool.util;

import com.lcj.exportpool.entity.AttendanceRecordEntity;
import com.lcj.exportpool.model.ExportTaskContext;
import lombok.extern.slf4j.Slf4j;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Slf4j
public class CsvWriterUtil {

    /**
     * 基于 AttendanceRecordEntity 写单页 CSV
     * @param pageFile    单页文件路径，例如 .../page-00001.csv
     * @param rows        本页的实体列表
     * @param writeHeader 是否写表头（一般每个页文件都写 header，合并时跳过）
     */
    public static void writePageCsvFromEntity(Path pageFile,
                                              List<AttendanceRecordEntity> rows,
                                              boolean writeHeader) throws IOException {
        Files.createDirectories(pageFile.getParent());
        try (BufferedWriter writer = Files.newBufferedWriter(
                pageFile,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING)) {

            if (writeHeader) {
                // 这里你可以根据实际导出字段调整
                writer.write("id,userId,userNo,userName,deviceId,campusId,buildingId,direction,punchTime,result");
                writer.newLine();
            }

            for (AttendanceRecordEntity r : rows) {
                String sb = nullSafe(r.getId()) + ',' +
                        nullSafe(r.getUserId()) + ',' +
                        nullSafe(r.getUserNo()) + ',' +
                        escapeCsv(r.getUserName()) + ',' +
                        nullSafe(r.getDeviceId()) + ',' +
                        nullSafe(r.getCampusId()) + ',' +
                        nullSafe(r.getBuildingId()) + ',' +
                        nullSafe(r.getDirection()) + ',' +
                        nullSafe(r.getPunchTime()) + ',' +
                        nullSafe(r.getResult());

                writer.write(sb);
                writer.newLine();
            }
        }
    }


    public static void mergeCsvFiles(ExportTaskContext ctx, Path finalFile) throws IOException {
        Files.deleteIfExists(finalFile);
        Files.createDirectories(finalFile.getParent());

        try (BufferedWriter writer = Files.newBufferedWriter(
                finalFile,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING)) {

            boolean headerWritten = false;

            for (int pageNo = 1; pageNo <= ctx.getTotalPages(); pageNo++) {
                Path pageFile = ctx.getTmpDir().resolve(String.format("page-%05d.csv", pageNo));
                if (!Files.exists(pageFile)) {
                    log.warn("pageFile not exists: {}", pageFile);
                    continue;
                }

                try (BufferedReader reader = Files.newBufferedReader(pageFile, StandardCharsets.UTF_8)) {
                    String line;
                    boolean isFirstLineOfThisFile = true;

                    while ((line = reader.readLine()) != null) {
                        if (isFirstLineOfThisFile) {
                            isFirstLineOfThisFile = false;
                            if (!headerWritten) {
                                writer.write(line);
                                writer.newLine();
                                headerWritten = true;
                            }
                            // 无论是否写入 header，这一行都不再写第二次
                            continue;
                        }

                        writer.write(line);
                        writer.newLine();
                    }
                }
            }
        }

    }


    /**
     * 简单的空值安全输出
     */
    private static String nullSafe(Object value) {
        return value == null ? "" : value.toString();
    }

    private static String escapeCsv(Object value) {
        if (value == null) return "";
        String s = value.toString();
        boolean needQuote = s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r");
        if (s.contains("\"")) {
            s = s.replace("\"", "\"\"");
        }
        return needQuote ? ("\"" + s + "\"") : s;
    }


    /**
     * 扫描 tmpDir 下已有的 page-xxxxx.csv，返回已完成的页号集合。
     * 例如 page-00001.csv -> 1
     */
    public static Set<Integer> scanFinishedPages(Path tmpDir) {
        Set<Integer> finished = new HashSet<>();
        if (!Files.exists(tmpDir) || !Files.isDirectory(tmpDir)) {
            return finished;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(tmpDir, "page-*.csv")) {
            for (Path p : stream) {
                String fileName = p.getFileName().toString();  // page-00012.csv
                try {
                    String numPart = fileName.substring("page-".length(), fileName.length() - ".csv".length());
                    int page = Integer.parseInt(numPart);
                    finished.add(page);
                } catch (Exception ignore) {
                    // 非法文件名忽略
                }
            }
        } catch (IOException e) {
            // 可打印 warn 日志
            log.warn("Failed to scan tmpDir: {}", tmpDir, e);
        }
        return finished;
    }

}