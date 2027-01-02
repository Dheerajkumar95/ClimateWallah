package com.climatewallah.energy;

import java.io.*;
import java.util.*;
import java.util.zip.ZipInputStream;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.usermodel.*;
import org.bson.Document;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

final class EnergyWorkbook {
    private EnergyWorkbook() {}

    private static void checkArchive(byte[] bytes) throws IOException {
        try (var zip=new ZipInputStream(new ByteArrayInputStream(bytes))) {
            byte[] buf=new byte[8192];
            int count=0,total=0;
            for (var entry=zip.getNextEntry();entry!=null;entry=zip.getNextEntry()) {
                if (++count>500) throw new IOException();
                int n;
                while ((n=zip.read(buf))!=-1) {
                    total+=n;
                    if (total>25_000_000) throw new IOException();
                }
            }
            if (count==0) throw new IOException();
        }
    }

    private static boolean editable(XSSFCell cell) {
        if (cell==null || cell.getCellType()==CellType.FORMULA) return false;
        var color=cell.getCellStyle().getFillForegroundXSSFColor();
        if (color==null || !color.isRGB()) return false;
        return "FFFFF2CC".equals(color.getARGBHex()) || "FFF2F2F2".equals(color.getARGBHex());
    }

    private static Object value(XSSFCell cell) {
        if (cell==null) return null;
        return switch (cell.getCellType()) {
            case BOOLEAN -> cell.getBooleanCellValue();
            case NUMERIC -> DateUtil.isCellDateFormatted(cell)
                    ? cell.getLocalDateTimeCellValue().toString().replace('T',' ') : cell.getNumericCellValue();
            case STRING -> cell.getStringCellValue();
            case ERROR -> FormulaError.forInt(cell.getErrorCellValue()).getString();
            default -> null;
        };
    }

    static Document parse(byte[] bytes) {
        try {
            checkArchive(bytes);
            try (var uploaded=new XSSFWorkbook(new ByteArrayInputStream(bytes));
                 var resource=new ClassPathResource("template.xlsx").getInputStream();
                 var template=new XSSFWorkbook(resource)) {
                if (uploaded.getNumberOfSheets()!=template.getNumberOfSheets()) throw new IOException();
                var result=new Document();
                for (int i=0;i<template.getNumberOfSheets();i++) {
                    var sheet=uploaded.getSheetAt(i);
                    var original=template.getSheetAt(i);
                    String name=original.getSheetName();
                    if (!name.equals(sheet.getSheetName())) throw new IOException();
                    if (name.startsWith("0_")) continue;
                    var rows=new ArrayList<List<Document>>();
                    // The supplied workbook styles empty rows through row 1000.
                    int last=-1;
                    for (var physical:sheet) {
                        if (physical.getPhysicalNumberOfCells()==0) continue;
                        if (physical.getRowNum()>=500 || physical.getLastCellNum()>50) throw new IOException();
                        last=Math.max(last,physical.getRowNum());
                    }
                    for (int r=0;r<=last;r++) {
                        var row=sheet.getRow(r);

                        var base=original.getRow(r);
                        var cells=new ArrayList<Document>();
                        for (int c=0;c<50;c++) {
                            var item=row==null?null:row.getCell(c);
                            if (item!=null && item.getCellType()==CellType.FORMULA) continue;
                            var source=base==null?null:base.getCell(c);
                            boolean input=editable(source);
                            var v=value(item);
                            if (v==null && !input) continue;
                            cells.add(new Document("cell",new CellReference(r,c).formatAsString()).append("value",v)
                                    .append("template_value",r>=4 && Objects.equals(v,value(source))).append("input",input));
                        }
                        if (!cells.isEmpty()) rows.add(cells);
                    }
                    result.put(name,rows);
                }
                if (result.toJson().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>8_000_000) throw new IOException();
                return result;
            }
        } catch (IOException | RuntimeException ex) {
            throw new ResponseStatusException(BAD_REQUEST,"Invalid workbook or template");
        }
    }

    static byte[] export(Document book) throws IOException {
        try (var source=new ClassPathResource("template.xlsx").getInputStream();
             var template=new XSSFWorkbook(source);var output=new ByteArrayOutputStream()) {
            for (String name:book.keySet()) {
                var sheet=template.getSheet(name);
                if (sheet==null || !(book.get(name) instanceof List<?> rows)) continue;
                for (var row:rows) if (row instanceof List<?> cells) {
                    for (var item:cells) {
                        if (!(item instanceof Document cell) || !Boolean.TRUE.equals(cell.get("input"))) continue;
                        var ref=new CellReference(cell.getString("cell"));
                        var line=sheet.getRow(ref.getRow());
                        var target=line==null?null:line.getCell(ref.getCol());
                        if (!editable(target)) continue;
                        Object value=cell.get("value");
                        if (value==null) target.setBlank();
                        else if (value instanceof Number n) target.setCellValue(n.doubleValue());
                        else if (value instanceof Boolean b) target.setCellValue(b);
                        else target.setCellValue(value.toString());
                    }
                }
            }
            template.write(output);
            return output.toByteArray();
        }
    }
}
