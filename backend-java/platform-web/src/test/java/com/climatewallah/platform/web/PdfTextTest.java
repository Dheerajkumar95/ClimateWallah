package com.climatewallah.platform.web;

import java.awt.Color;
import java.io.*;
import java.util.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PdfTextTest {
    static final List<String> NAMES=List.of("किर्लोस्कर ऊर्जा भवन, पुणे 411001","প্রকল্প শক্তি কর্মসূচি","પ્રમાણપત્ર ઊર્જા કાર્યક્રમ","திட்டம் கொள்கை சென்னை",
            "ప్రాజెక్ట్ శక్తి కార్యక్రమం","ಯೋಜನೆ ಶಕ್ತಿ ಕಾರ್ಯಕ್ರಮ","പദ്ധതി ഊർജ്ജം കാര്യക്രമം","ਪ੍ਰੋਜੈਕਟ ਊਰਜਾ","ପ୍ରକଳ୍ପ ଶକ୍ତି କାର୍ଯ୍ୟ","₹ 1,250 Ångström Café – Łódź");

    static byte[] write(List<String> lines) throws IOException {
        try (var pdf=new PDDocument();var out=new ByteArrayOutputStream()) {
            var page=new PDPage();
            pdf.addPage(page);
            var writer=new PdfText(pdf);
            try (var stream=new PDPageContentStream(pdf,page)) {
                float y=740;
                for (String line:lines) {
                    writer.draw(stream,line,45,y,14,false,Color.BLACK);
                    writer.draw(stream,line,320,y,14,true,Color.BLACK);
                    y-=30;
                }
            }
            pdf.save(out);
            return out.toByteArray();
        }
    }

    private static String words(PDPage page) {
        var names=new StringBuilder();
        var list=(COSDictionary)page.getResources().getCOSObject().getDictionaryObject(COSName.PROPERTIES);
        for (var key:list.keySet()) names.append(((COSDictionary)list.getDictionaryObject(key)).getString(COSName.ACTUAL_TEXT)).append('\n');
        return names.toString();
    }

    @Test void everyScriptIsDrawnAndKeepsItsWords() throws Exception {
        byte[] bytes=write(NAMES);
        assertTrue(bytes.length<300_000,"fonts are reduced to the used letters: "+bytes.length);
        if (System.getProperty("cw.test.output") instanceof String folder) java.nio.file.Files.write(java.nio.file.Path.of(folder,"scripts.pdf"),bytes);
        try (var pdf=Loader.loadPDF(bytes)) {
            String text=words(pdf.getPage(0));
            for (String name:List.of("किर्लोस्कर ऊर्जा भवन","প্রকল্প শক্তি কর্মসূচি","திட்டம் கொள்கை சென்னை","ପ୍ରକଳ୍ପ ଶକ୍ତି କାର୍ଯ୍ୟ")) assertTrue(text.contains(name),name);
            var image=new PDFRenderer(pdf).renderImage(0);
            for (int row=0;row<NAMES.size();row++) for (int left:new int[]{45,320}) {
                int ink=0;
                for (int x=left;x<left+200;x++) for (int y=792-740+row*30-14;y<792-740+row*30+6;y++) if ((image.getRGB(x,y)&0xFF)<128) ink++;
                assertTrue(ink>100,NAMES.get(row)+" "+ink);
            }
        }
    }

    @Test void conjunctsAreJoined() throws Exception {
        try (var pdf=new PDDocument()) {
            var writer=new PdfText(pdf);
            assertTrue(writer.width("र्क",10,false)<writer.width("र",10,false)+writer.width("क",10,false),"the first letter moves above the second");
        }
    }

    @Test void longTextIsWrappedByItsWidth() throws Exception {
        try (var pdf=new PDDocument()) {
            var writer=new PdfText(pdf);
            for (String text:List.of("ऊर्जा दक्षता और जल संरक्षण की समीक्षा पूरी हुई। ".repeat(12),"Plain words with spaces ".repeat(20),"x".repeat(400),"शक्ति".repeat(80))) {
                var lines=writer.wrap(text,10,false,500);
                assertTrue(lines.size()>1);
                for (String line:lines) assertTrue(writer.width(line,10,false)<=500,line);
                assertEquals(text.replace(" ",""),String.join("",lines).replace(" ",""));
            }
            assertEquals(List.of(""),writer.wrap("",10,false,500));
            assertEquals(List.of("one two"),writer.wrap("one\n\ttwo",10,false,500));
        }
    }

    @Test void unknownLettersDoNotStopTheDocument() throws Exception {
        assertTrue(write(List.of("שלום 中文 🙂 plain","\u200D\u200C\u0001","क\u200D्ष")).length>0);
    }
}
