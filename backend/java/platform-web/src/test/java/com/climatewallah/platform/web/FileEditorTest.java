package com.climatewallah.platform.web;

import com.climatewallah.platform.web.FileEditor.Source;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.List;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.filespecification.*;
import org.apache.pdfbox.pdmodel.encryption.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.*;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class FileEditorTest {
    private static Document step(String action,Object... values) {
        var step=new Document("action",action);
        for (int i=0;i<values.length;i+=2) step.append((String)values[i],values[i+1]);
        return step;
    }
    private static FileEditor.Edited edit(Source source,Document... steps) { return FileEditor.apply(source,List.of(steps),id->null); }
    private static void refused(int status,String reason,Source source,Document... steps) {
        var error=assertThrows(ResponseStatusException.class,()->edit(source,steps));
        assertEquals(status,error.getStatusCode().value(),error.getReason());
        assertTrue(error.getReason().contains(reason),error.getReason());
    }

    /** Each page says "Page n secret-n" near its top left corner. */
    private static PDDocument pages(int count,int rotation) throws IOException {
        var pdf=new PDDocument();
        for (int i=1;i<=count;i++) {
            var page=new PDPage(new PDRectangle(400,200));
            page.setRotation(rotation);
            pdf.addPage(page);
            try (var content=new PDPageContentStream(pdf,page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA),20);
                content.newLineAtOffset(20,160);
                content.showText("Page "+i+" secret-"+i);
                content.endText();
            }
        }
        return pdf;
    }
    private static byte[] bytes(PDDocument pdf) throws IOException {
        try (pdf) {
            var out=new ByteArrayOutputStream();
            pdf.save(out);
            return out.toByteArray();
        }
    }
    private static Source plan(int count) throws IOException { return new Source("Plan.pdf",bytes(pages(count,0))); }
    private static String text(byte[] data) throws IOException {
        try (var pdf=Loader.loadPDF(data)) { return new PDFTextStripper().getText(pdf); }
    }
    private static BufferedImage shown(byte[] data,int page) throws IOException {
        try (var pdf=Loader.loadPDF(data)) { return new PDFRenderer(pdf).renderImage(page-1,1); }
    }
    private static Color at(BufferedImage image,double x,double y) {
        return new Color(image.getRGB((int)(x*image.getWidth()),(int)(y*image.getHeight())));
    }

    /** Every string and every unpacked stream of the file, also those that no page shows. */
    private static String everything(byte[] data) throws IOException {
        var all=new StringBuilder();
        try (var pdf=Loader.loadPDF(data)) {
            for (var key:pdf.getDocument().getXrefTable().keySet()) collect(pdf.getDocument().getObjectFromPool(key).getObject(),all,0);
        }
        return all.toString();
    }
    private static void collect(COSBase item,StringBuilder all,int depth) throws IOException {
        if (item instanceof COSString s) all.append(s.getString()).append('\n');
        if (item instanceof COSStream s) try (var in=s.createInputStream()) { all.append(new String(in.readAllBytes(),StandardCharsets.ISO_8859_1)).append('\n'); }
        if (depth>12) return;
        if (item instanceof COSDictionary d) for (var value:d.getValues()) if (!(value instanceof COSObject)) collect(value,all,depth+1);
        if (item instanceof COSArray a) for (var value:a) if (!(value instanceof COSObject)) collect(value,all,depth+1);
    }

    @Test void pagesTurnMoveAndLeave() throws Exception {
        var result=edit(plan(3),step("rotate","pages",List.of(1),"angle",90),step("move","page",1,"to",3),step("delete","pages",List.of(1)));
        assertEquals("Plan (edited).pdf",result.name());
        assertEquals(List.of("Page 1: turned by 90°","Page 1: moved to place 3","Page 1: removed"),result.changes());
        try (var pdf=Loader.loadPDF(result.data())) {
            assertEquals(2,pdf.getNumberOfPages());
            assertEquals(90,pdf.getPage(1).getRotation());
        }
        assertEquals("Page3secret-3Page1secret-1",text(result.data()).replaceAll("\\s",""));
        assertFalse(everything(result.data()).contains("secret-2"));
        refused(422,"At least one page",plan(2),step("delete","pages",List.of(1,2)));
        refused(422,"page of this file",plan(2),step("rotate","pages",List.of(3),"angle",90));
        refused(422,"90, 180",plan(2),step("rotate","pages",List.of(1),"angle",45));
    }

    @Test void drawingsStandWhereThePersonPutThem() throws Exception {
        for (int rotation:new int[]{0,90,180,270}) {
            var pdf=pages(1,rotation);
            // A page that does not start at zero.
            pdf.getPage(0).setMediaBox(new PDRectangle(-50,-30,500,300));
            pdf.getPage(0).setCropBox(new PDRectangle(-10,10,400,180));
            var source=new Source("a.pdf",bytes(pdf));
            var image=shown(edit(source,step("highlight","page",1,"boxes",List.of(List.of(.1,.7,.1,.1))),
                    step("mark","page",1,"shape","line","from",List.of(.5,.9),"to",List.of(.9,.9),"color","blue"),
                    step("text","page",1,"at",List.of(.6,.5),"text","Checked","size",.04)).data(),1);
            // The edge of a letter can lie here.
            assertTrue(at(image,.15,.75).getRed()>150 && at(image,.15,.75).getBlue()<90,"rotation "+rotation);
            assertEquals(Color.WHITE,at(image,.25,.75));
            assertTrue(at(image,.7,.9).getRed()<120,"rotation "+rotation);
            var box=at(image,.6+4d/image.getWidth(),.5+4d/image.getHeight());
            assertTrue(box.getRed()>240 && box.getBlue()<215,"note box "+box+" rotation "+rotation);
        }
    }

    @Test void notesKeepTheirWordsInIndianScripts() throws Exception {
        var result=edit(plan(1),step("text","page",1,"at",List.of(.1,.4),"text","जाँच पूरी हुई\nSecond line","size",.04),
                step("text","page",1,"at",List.of(.1,.7),"text","फिर से देखा","size",.04,"ai",true));
        assertEquals(List.of("Page 1: note added “जाँच पूरी हुई Second line”","Page 1: note added “फिर से देखा” (suggested by AI)"),result.changes());
        assertTrue(text(result.data()).contains("Second line"));
        var image=shown(result.data(),1);
        int ink=0;
        for (int y=80;y<100;y++) for (int x=40;x<140;x++) if (new Color(image.getRGB(x,y)).getRed()<120) ink++;
        assertTrue(ink>60,"letters "+ink);
        refused(422,"no room",plan(1),step("text","page",1,"at",List.of(.99,.4),"text","x","size",.04));
        refused(422,"does not fit",plan(1),step("text","page",1,"at",List.of(.1,.4),"text","word ".repeat(100),"size",.08));
        refused(422,"500 letters",plan(1),step("text","page",1,"at",List.of(.1,.4),"text"," ","size",.04));
    }

    @Test void hiddenAndRemovedContentLeavesTheFile() throws Exception {
        var pdf=pages(3,0);
        var picture=new BufferedImage(30,30,BufferedImage.TYPE_INT_RGB);
        for (int i=0;i<900;i++) picture.setRGB(i%30,i/30,0xABCDEF);
        // All pages share one list of pictures, and only page 1 shows this one.
        var shared=new PDResources();
        shared.add(LosslessFactory.createFromImage(pdf,picture));
        for (int i=0;i<3;i++) {
            var page=pdf.getPage(i);
            page.getResources().getCOSObject().setItem(COSName.XOBJECT,shared.getCOSObject().getDictionaryObject(COSName.XOBJECT));
        }
        var link=new PDAnnotationLink();
        var target=new PDPageFitDestination();
        target.setPage(pdf.getPage(0));
        link.setDestination(target);
        link.setRectangle(new PDRectangle(0,0,20,20));
        pdf.getPage(2).getAnnotations().add(link);
        var outline=new PDDocumentOutline();
        var entry=new PDOutlineItem();
        entry.setTitle("secret-1 chapter");
        entry.setDestination(pdf.getPage(0));
        outline.addLast(entry);
        pdf.getDocumentCatalog().setDocumentOutline(outline);
        pdf.getDocumentInformation().setTitle("secret-1 title");
        var attached=new PDEmbeddedFile(pdf,new ByteArrayInputStream("secret-1 attached".getBytes()));
        var spec=new PDComplexFileSpecification();
        spec.setFile("x.txt");
        spec.setEmbeddedFile(attached);
        var tree=new PDEmbeddedFilesNameTreeNode();
        tree.setNames(Map.of("x",spec));
        var names=new PDDocumentNameDictionary(pdf.getDocumentCatalog());
        names.setEmbeddedFiles(tree);
        pdf.getDocumentCatalog().setNames(names);
        var source=new Source("Bill.pdf",bytes(pdf));
        var before=everything(source.data());
        for (var trace:List.of("secret-1 chapter","secret-1 title","secret-1 attached","\u00ab\u00cd\u00ef".repeat(20))) assertTrue(before.contains(trace));

        var result=edit(source,step("text","page",1,"at",List.of(.1,.6),"text","Kept note","size",.04),
                step("hide","page",1,"boxes",List.of(List.of(0,0,1,.3))),step("delete","pages",List.of(2)));
        assertEquals("Page 1: 1 area hidden",result.changes().get(1));
        var after=everything(result.data());
        for (var trace:List.of("secret-1","secret-2","Page 1","\u00ab\u00cd\u00ef".repeat(20))) assertFalse(after.contains(trace),trace);
        assertTrue(text(result.data()).contains("Page 3 secret-3"),"other pages keep their text");
        var image=shown(result.data(),1);
        assertEquals(Color.BLACK,at(image,.2,.15));
        assertEquals(Color.WHITE,at(image,.9,.5));
        var note=at(image,.1+4/400d,.6+3/200d);
        assertTrue(note.getRed()>235 && note.getBlue()<225,"the note stays visible "+note);
    }

    @Test void croppedPageShowsTheChosenArea() throws Exception {
        for (int rotation:new int[]{0,90,180,270}) {
            var source=new Source("a.pdf",bytes(pages(1,rotation)));
            var marked=edit(source,step("highlight","page",1,"boxes",List.of(List.of(.5,.5,.5,.5)))).data();
            var image=shown(edit(new Source("a.pdf",marked),step("crop","page",1,"box",List.of(.5,.5,.5,.5))).data(),1);
            for (double x:new double[]{.1,.9}) for (double y:new double[]{.1,.9})
                assertEquals(new Color(255,235,59),at(image,x,y),"rotation "+rotation);
        }
    }

    @Test void filesOfTheProjectCanBeAdded() throws Exception {
        var photo=photo("site.png",60,30);
        var files=Map.of("p",photo,"q",new Source("Other.pdf",bytes(pages(2,90))));
        var result=FileEditor.apply(plan(1),List.of(step("insert","after",0,"file","p"),step("insert","after",2,"file","q")),files::get);
        assertEquals(List.of("1 page added from “site.png”","2 pages added from “Other.pdf”"),result.changes());
        try (var pdf=Loader.loadPDF(result.data())) {
            assertEquals(4,pdf.getNumberOfPages());
            assertEquals(90,pdf.getPage(3).getRotation());
        }
        assertEquals("Page1secret-1Page1secret-1Page2secret-2",text(result.data()).replaceAll("\\s",""));
        refused(422,"can be added",plan(1),step("insert","after",0,"file","unknown"));
    }

    @Test void protectedFilesAreRefused() throws Exception {
        for (String password:List.of("open","")) {
            var pdf=pages(1,0);
            var rights=new AccessPermission();
            rights.setCanModify(false);
            pdf.protect(new StandardProtectionPolicy("owner",password,rights));
            refused(422,password.isEmpty()?"does not allow":"password",new Source("a.pdf",bytes(pdf)),step("rotate","pages",List.of(1),"angle",90));
        }
        var signed=pages(1,0);
        var form=new org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm(signed);
        signed.getDocumentCatalog().setAcroForm(form);
        var field=new org.apache.pdfbox.pdmodel.interactive.form.PDSignatureField(form);
        field.setValue(new org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature());
        form.getFields().add(field);
        refused(409,"digital signature",new Source("a.pdf",bytes(signed)),step("rotate","pages",List.of(1),"angle",90));
        refused(422,"could not be edited",new Source("a.pdf","%PDF-broken".getBytes()),step("rotate","pages",List.of(1),"angle",90));
        refused(422,"Only PDF files",new Source("a.docx",new byte[9]));
    }

    private static Source photo(String name,int w,int h) throws IOException {
        var image=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
        var g=image.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0,0,w,h);
        g.setColor(Color.RED);
        g.fillRect(0,0,w/2,h/2);
        g.dispose();
        var out=new ByteArrayOutputStream();
        ImageIO.write(image,name.toLowerCase().endsWith("png")?"png":"jpg",out);
        return new Source(name,out.toByteArray());
    }
    private static BufferedImage read(FileEditor.Edited edited) throws IOException { return ImageIO.read(new ByteArrayInputStream(edited.data())); }

    @Test void photosTurnCropAndShrink() throws Exception {
        var photo=photo("Site.PNG",1000,500);
        for (var turn:Map.of(90,List.of(.9,.1),180,List.of(.9,.9),270,List.of(.1,.9)).entrySet()) {
            var image=read(edit(photo,step("rotate","pages",List.of(1),"angle",turn.getKey())));
            assertEquals(turn.getKey()==180?1000:500,image.getWidth());
            assertEquals(Color.RED,at(image,turn.getValue().get(0),turn.getValue().get(1)),"turn "+turn.getKey());
        }
        var result=edit(photo,step("crop","box",List.of(0,0,.5,.5)),step("resize","side",400));
        assertEquals("Site (edited).PNG",result.name());
        assertEquals(List.of("Cropped","Reduced to 400 × 200 pixels"),result.changes());
        assertEquals(Color.RED,at(read(result),.5,.5));
    }

    @Test void photosTakeNotesLightAndBlackAreas() throws Exception {
        var photo=photo("a.jpg",1000,500);
        var result=edit(photo,step("hide","boxes",List.of(List.of(0,0,.2,.2))),step("highlight","boxes",List.of(List.of(.8,.8,.1,.1))),
                step("text","at",List.of(.55,.55),"text","ठीक है","size",.05),step("draw","points",List.of(List.of(.6,.1),List.of(.9,.1))));
        assertEquals("a (edited).jpg",result.name());
        assertEquals(List.of("1 area hidden","1 area highlighted","Note added “ठीक है”","Freehand line drawn"),result.changes());
        var image=read(result);
        assertTrue(at(image,.1,.1).getRed()<8);
        assertTrue(at(image,.4,.4).getRed()>240,"outside stays");
        assertTrue(at(image,.85,.85).getBlue()<90);
        assertTrue(at(image,.75,.1).getGreen()<90);
        assertTrue(at(image,.556,.56).getBlue()<215);
        var gray=at(read(edit(photo,step("adjust","brightness",-30,"contrast",0,"gray",true))),.1,.1);
        assertTrue(Math.abs(gray.getRed()-gray.getBlue())<4 && gray.getRed()<76,gray.toString());
        refused(422,"not available for a photo",photo,step("delete","pages",List.of(1)));
        refused(422,"already this small",photo,step("resize","side",1000));
        refused(422,"Choose a position",photo,step("hide","boxes",List.of(List.of(0,0,2,1))));
        refused(422,"Save this version",photo,Collections.nCopies(61,step("rotate","angle",90)).toArray(Document[]::new));
    }
}
