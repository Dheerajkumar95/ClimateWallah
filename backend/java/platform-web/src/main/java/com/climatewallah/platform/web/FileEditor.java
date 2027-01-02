package com.climatewallah.platform.web;

import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Function;
import javax.imageio.*;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.*;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.pdmodel.graphics.blend.BlendMode;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.graphics.image.*;
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState;
import org.apache.pdfbox.rendering.*;
import org.apache.pdfbox.util.Matrix;
import org.bson.Document;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * Applies a list of editing steps to a copy of a PDF or photo. The caller keeps the original.
 *
 * Files are evidence, so the steps are a closed list and every step stays recognizable. Added words always stand in a pale note box.
 * There is no step that paints over content in the color of the page or replaces words of the document.
 *
 * Positions are fractions of the page as the person sees it, from the top left corner. Each step works on the result of the steps
 * before it, also for page numbers.
 */
public final class FileEditor {
    public record Source(String name,byte[] data) {}
    public record Edited(String name,byte[] data,List<String> changes) {}

    private static final int STEPS=60,PAGES=500,PHOTO_SIDE=4000;
    private static final double RASTER=12_000_000;
    private static final Color NOTE=new Color(255,249,196),NOTE_EDGE=new Color(202,138,4);
    private static final Map<String,Color> COLORS=Map.of("red",new Color(200,30,30),"blue",new Color(29,78,216),
            "green",new Color(21,128,61),"black",Color.BLACK,"yellow",new Color(255,235,59));
    /** One edit at a time keeps the memory of a small server within its limit. */
    private static final Semaphore TURN=new Semaphore(1);

    private FileEditor() {}

    public static boolean supports(String name) { return name!=null && name.matches("(?i)(?s).+[.](pdf|jpe?g|png|webp)"); }
    static boolean pdf(String name) { return name.toLowerCase(Locale.ROOT).endsWith(".pdf"); }

    public static Edited apply(Source source,List<Document> steps,Function<String,Source> files) {
        need(supports(source.name()),"Only PDF files and photos can be edited.");
        need(steps.size()<=STEPS,"Save this version first. One version can hold "+STEPS+" changes.");
        boolean mine=false;
        try {
            mine=TURN.tryAcquire(20,TimeUnit.SECONDS);
            if (!mine) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Other files are being edited. Try again in a moment.");
            var changes=new ArrayList<String>();
            byte[] data=pdf(source.name())?document(source.data(),steps,files,changes):photo(source,steps,changes);
            return new Edited(label(source.name()),data,changes);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        } catch (InvalidPasswordException locked) {
            throw problem("This PDF needs a password. Upload a copy without a password.");
        } catch (IOException | IllegalArgumentException | IllegalStateException | ClassCastException | NullPointerException damaged) {
            throw problem("This file could not be edited. Check that it opens correctly.");
        } finally { if (mine) TURN.release(); }
    }

    /** The name shows everywhere, also in a download, that this is not the first file. */
    private static String label(String name) {
        int dot=name.lastIndexOf('.');
        String base=name.substring(0,dot),ext=name.substring(dot);
        if (ext.equalsIgnoreCase(".webp")) ext=".jpg";
        if (base.endsWith(" (edited)")) return base+ext;
        int end=Math.min(base.length(),180);
        if (end>0 && Character.isHighSurrogate(base.charAt(end-1))) end--;
        return base.substring(0,end)+" (edited)"+ext;
    }

    // Input checks

    private static ResponseStatusException problem(String reason) { return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,reason); }
    private static void need(boolean ok,String reason) { if (!ok) throw problem(reason); }

    private static int whole(Object value,int min,int max,String reason) {
        need(value instanceof Number n && n.doubleValue()==Math.rint(n.doubleValue()) && n.doubleValue()>=min && n.doubleValue()<=max,reason);
        return ((Number)value).intValue();
    }
    private static double part(Object value) {
        need(value instanceof Number n && n.doubleValue()>=0 && n.doubleValue()<=1,"Choose a position on the page.");
        return ((Number)value).doubleValue();
    }
    private static Point2D.Double point(Object value,double w,double h) {
        need(value instanceof List<?> xy && xy.size()==2,"Choose a position on the page.");
        var xy=(List<?>)value;
        return new Point2D.Double(part(xy.get(0))*w,part(xy.get(1))*h);
    }
    private static Rectangle2D.Double area(Object value,double w,double h) {
        need(value instanceof List<?> box && box.size()==4,"Choose an area on the page.");
        var box=(List<?>)value;
        double x=part(box.get(0)),y=part(box.get(1)),wide=Math.min(part(box.get(2)),1-x),high=Math.min(part(box.get(3)),1-y);
        need(wide>=.002 && high>=.002,"Choose a larger area.");
        return new Rectangle2D.Double(x*w,y*h,wide*w,high*h);
    }
    private static List<Rectangle2D.Double> areas(Document step,double w,double h) {
        need(step.get("boxes") instanceof List<?> all && !all.isEmpty() && all.size()<=50,"Choose an area on the page.");
        return ((List<?>)step.get("boxes")).stream().map(box->area(box,w,h)).toList();
    }
    private static Color color(Document step,String fallback) {
        var color=COLORS.get(Objects.toString(step.get("color"),fallback));
        need(color!=null,"Choose one of the listed colors.");
        return color;
    }
    private static int angle(Document step) {
        int angle=whole(step.get("angle"),90,270,"Turn by 90, 180 or 270 degrees.");
        need(angle%90==0,"Turn by 90, 180 or 270 degrees.");
        return angle;
    }
    private static String words(Document step) {
        need(step.get("text") instanceof String s && !s.isBlank() && s.length()<=500,"Enter a note of up to 500 letters.");
        return step.getString("text").strip();
    }
    private static String brief(String text) {
        String line=text.replaceAll("\\s+"," ");
        return "“"+(line.length()>80?line.substring(0,line.offsetByCodePoints(0,Math.min(80,line.codePointCount(0,line.length()))))+"…":line)+"”";
    }
    private static String count(int n,String one) { return n+" "+one+(n==1?"":"s"); }
    private static void note(List<String> changes,Document step,String text) {
        changes.add(Boolean.TRUE.equals(step.get("ai"))?text+" (suggested by AI)":text);
    }

    // Drawing that is the same on a page and on a photo

    private interface Ink {
        void fill(Shape shape,Color color,boolean seeThrough) throws IOException;
        void line(Shape shape,Color color,float width) throws IOException;
        void words(String text,double x,double y,double size,Color color) throws IOException;
    }
    /** A note box: its lines and its place. It moves up when it would leave the page at the bottom. */
    private record Box(List<String> lines,double x,double y,double w,double h,float size) {
        static Box of(PdfText writer,String text,double x,double y,double size,double w,double h) throws IOException {
            double pad=size*.4,room=w-x-2*pad;
            need(room>=size*2,"There is no room for the note here. Place it further to the left.");
            var lines=new ArrayList<String>();
            for (String line:text.split("\\R",-1)) lines.addAll(writer.wrap(line,(float)size,false,(float)room));
            double wide=0,high=lines.size()*size*1.35+2*pad;
            for (String line:lines) wide=Math.max(wide,writer.width(line,(float)size,false));
            need(high<=h,"The note does not fit on the page. Shorten it or choose a smaller size.");
            return new Box(lines,x,Math.min(y,h-high),Math.min(w-x,wide+2*pad),high,(float)size);
        }
        void draw(PDPageContentStream page,PdfText writer,double left,double top,Color color) throws IOException {
            page.setNonStrokingColor(NOTE);
            page.addRect((float)left,(float)(top-h),(float)w,(float)h);
            page.fill();
            page.setStrokingColor(NOTE_EDGE);
            page.setLineWidth(size/16);
            page.addRect((float)left+size/32,(float)(top-h)+size/32,(float)w-size/16,(float)h-size/16);
            page.stroke();
            for (int i=0;i<lines.size();i++)
                writer.draw(page,lines.get(i),(float)left+size*.4f,(float)top-size*(1.4f+1.35f*i),size,false,color);
        }
    }

    /** Returns the description of the change, or nothing when the step is not a drawing. */
    private static String drawing(Document step,double w,double h,Ink ink) throws IOException {
        double side=Math.max(w,h);
        float pen=(float)(side/350);
        switch (Objects.toString(step.get("action"),"")) {
            case "text" -> {
                need(step.get("size") instanceof Number n && n.doubleValue()>=.008 && n.doubleValue()<=.08,"Choose one of the listed sizes.");
                String text=words(step);
                var at=point(step.get("at"),w,h);
                ink.words(text,at.x,at.y,((Number)step.get("size")).doubleValue()*side,color(step,"blue"));
                return "note added "+brief(text);
            }
            case "highlight" -> {
                var areas=areas(step,w,h);
                for (var area:areas) ink.fill(area,color(step,"yellow"),true);
                return count(areas.size(),"area")+" highlighted";
            }
            case "mark" -> {
                String kind=Objects.toString(step.get("shape"),"");
                Shape shape=switch (kind) {
                    case "rectangle" -> area(step.get("box"),w,h);
                    case "ellipse" -> {
                        var a=area(step.get("box"),w,h);
                        yield new Ellipse2D.Double(a.x,a.y,a.width,a.height);
                    }
                    case "line","arrow" -> {
                        var from=point(step.get("from"),w,h);
                        var to=point(step.get("to"),w,h);
                        need(from.distance(to)>pen*3,"Draw a longer line.");
                        var path=new Path2D.Double(new Line2D.Double(from,to));
                        if (kind.equals("arrow")) {
                            double turn=Math.atan2(to.y-from.y,to.x-from.x),head=Math.min(pen*7,from.distance(to)/2);
                            for (double a:new double[]{turn+2.6,turn-2.6}) {
                                path.moveTo(to.x,to.y);
                                path.lineTo(to.x+head*Math.cos(a),to.y+head*Math.sin(a));
                            }
                        }
                        yield path;
                    }
                    default -> throw problem("Choose one of the listed shapes.");
                };
                ink.line(shape,color(step,"red"),pen);
                return kind+" drawn";
            }
            case "draw" -> {
                need(step.get("points") instanceof List<?> all && all.size()>=2 && all.size()<=2000,"Draw a longer line.");
                var path=new Path2D.Double();
                for (var value:(List<?>)step.get("points")) {
                    var p=point(value,w,h);
                    if (path.getCurrentPoint()==null) path.moveTo(p.x,p.y); else path.lineTo(p.x,p.y);
                }
                ink.line(path,color(step,"red"),pen);
                return "freehand line drawn";
            }
            default -> { return null; }
        }
    }

    // Photos

    private static byte[] photo(Source source,List<Document> steps,List<String> changes) throws IOException {
        var image=PagePreview.picture(source.data(),PHOTO_SIDE);
        for (var step:steps) {
            if (step.containsKey("page")) whole(step.get("page"),1,1,"A photo has one page.");
            int w=image.getWidth(),h=image.getHeight();
            var g=image.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL,RenderingHints.VALUE_STROKE_PURE);
                String done=drawing(step,w,h,new PhotoInk(image,g));
                if (done!=null) {
                    note(changes,step,capital(done));
                    continue;
                }
                switch (Objects.toString(step.get("action"),"")) {
                    case "hide" -> {
                        var areas=areas(step,w,h);
                        g.setColor(Color.BLACK);
                        for (var area:areas) g.fill(outer(area));
                        note(changes,step,capital(count(areas.size(),"area")+" hidden"));
                    }
                    case "rotate" -> {
                        int angle=angle(step);
                        image=turn(image,angle);
                        note(changes,step,"Turned by "+angle+"°");
                    }
                    case "crop" -> {
                        var r=area(step.get("box"),w,h).getBounds().intersection(new Rectangle(w,h));
                        need(r.width>=16 && r.height>=16,"Choose a larger area.");
                        image=scaled(image.getSubimage(r.x,r.y,r.width,r.height),r.width,r.height);
                        note(changes,step,"Cropped");
                    }
                    case "adjust" -> {
                        int light=whole(step.getOrDefault("brightness",0),-100,100,"Choose a brightness from -100 to 100.");
                        int contrast=whole(step.getOrDefault("contrast",0),-100,100,"Choose a contrast from -100 to 100.");
                        boolean gray=Boolean.TRUE.equals(step.get("gray"));
                        need(light!=0 || contrast!=0 || gray,"Change the light, the contrast or the colors.");
                        adjust(image,light,contrast,gray);
                        var parts=new ArrayList<String>();
                        if (light!=0) parts.add(String.format(Locale.ROOT,"brightness %+d",light));
                        if (contrast!=0) parts.add(String.format(Locale.ROOT,"contrast %+d",contrast));
                        if (gray) parts.add("black and white");
                        note(changes,step,capital(String.join(", ",parts)));
                    }
                    case "resize" -> {
                        int side=whole(step.get("side"),400,PHOTO_SIDE,"Choose a size from 400 to "+PHOTO_SIDE+" pixels.");
                        double scale=(double)side/Math.max(w,h);
                        need(scale<1,"The photo is already this small.");
                        image=scaled(image,Math.max(1,(int)Math.round(w*scale)),Math.max(1,(int)Math.round(h*scale)));
                        note(changes,step,"Reduced to "+image.getWidth()+" × "+image.getHeight()+" pixels");
                    }
                    default -> throw problem("This change is not available for a photo.");
                }
            } finally { g.dispose(); }
        }
        var out=new ByteArrayOutputStream();
        if (source.name().toLowerCase(Locale.ROOT).endsWith(".png")) {
            if (!ImageIO.write(image,"png",out)) throw new IOException();
        } else jpeg(image,out);
        return out.toByteArray();
    }

    private static String capital(String text) { return Character.toUpperCase(text.charAt(0))+text.substring(1); }

    /** Whole pixels, one more on each side, so that no edge of a letter remains. */
    private static Rectangle outer(Rectangle2D area) {
        var r=area.getBounds();
        r.grow(1,1);
        return r;
    }

    private static void jpeg(BufferedImage image,OutputStream out) throws IOException {
        var writer=ImageIO.getImageWritersByFormatName("jpeg").next();
        try (var stream=new MemoryCacheImageOutputStream(out)) {
            var quality=writer.getDefaultWriteParam();
            quality.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            quality.setCompressionQuality(.92f);
            writer.setOutput(stream);
            writer.write(null,new IIOImage(image,null,null),quality);
        } finally { writer.dispose(); }
    }

    private static BufferedImage scaled(BufferedImage from,int w,int h) {
        var image=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
        var g=image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(from,0,0,w,h,null);
        g.dispose();
        return image;
    }

    private static BufferedImage turn(BufferedImage from,int angle) {
        int w=from.getWidth(),h=from.getHeight();
        var image=new BufferedImage(angle==180?w:h,angle==180?h:w,BufferedImage.TYPE_INT_RGB);
        var g=image.createGraphics();
        g.drawImage(from,switch (angle) {
            case 90 -> new AffineTransform(0,1,-1,0,h,0);
            case 180 -> new AffineTransform(-1,0,0,-1,w,h);
            default -> new AffineTransform(0,-1,1,0,0,w);
        },null);
        g.dispose();
        return image;
    }

    private static void adjust(BufferedImage image,int light,int contrast,boolean gray) {
        double gain=contrast<0?1+contrast/100d*.9:1+contrast/100d*2;
        var tone=new int[256];
        for (int i=0;i<256;i++) tone[i]=(int)Math.max(0,Math.min(255,Math.round((i-128)*gain+128+light*1.28)));
        var row=new int[image.getWidth()];
        for (int y=0;y<image.getHeight();y++) {
            image.getRGB(0,y,row.length,1,row,0,row.length);
            for (int x=0;x<row.length;x++) {
                int r=row[x]>>16&255,g=row[x]>>8&255,b=row[x]&255;
                if (gray) r=g=b=(299*r+587*g+114*b)/1000;
                row[x]=tone[r]<<16|tone[g]<<8|tone[b];
            }
            image.setRGB(0,y,row.length,1,row,0,row.length);
        }
    }

    private record PhotoInk(BufferedImage image,Graphics2D g) implements Ink {
        @Override public void fill(Shape shape,Color color,boolean seeThrough) {
            if (!seeThrough) {
                g.setColor(color);
                g.fill(shape);
                return;
            }
            var r=shape.getBounds().intersection(new Rectangle(image.getWidth(),image.getHeight()));
            for (int y=r.y;y<r.y+r.height;y++) for (int x=r.x;x<r.x+r.width;x++) {
                int c=image.getRGB(x,y);
                image.setRGB(x,y,(c>>16&255)*color.getRed()/255<<16|(c>>8&255)*color.getGreen()/255<<8|(c&255)*color.getBlue()/255);
            }
        }
        @Override public void line(Shape shape,Color color,float width) {
            g.setColor(color);
            g.setStroke(new BasicStroke(width,BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND));
            g.draw(shape);
        }
        /** The page writer knows the Indian scripts, so the note is written on a small page and copied. */
        @Override public void words(String text,double x,double y,double size,Color color) throws IOException {
            try (var pdf=new PDDocument()) {
                var writer=new PdfText(pdf);
                var box=Box.of(writer,text,x,y,size,image.getWidth(),image.getHeight());
                var page=new PDPage(new PDRectangle((float)box.w(),(float)box.h()));
                pdf.addPage(page);
                try (var content=new PDPageContentStream(pdf,page)) { box.draw(content,writer,0,box.h(),color); }
                // Fonts are complete only after saving.
                var saved=new ByteArrayOutputStream();
                pdf.save(saved);
                try (var ready=Loader.loadPDF(saved.toByteArray())) {
                    g.drawImage(new PDFRenderer(ready).renderImage(0,1),(int)Math.round(box.x()),(int)Math.round(box.y()),null);
                }
            }
        }
    }

    // PDF

    private static PDDocument open(byte[] data) throws IOException {
        var pdf=Loader.loadPDF(data);
        try {
            if (pdf.isEncrypted()) {
                need(pdf.getCurrentAccessPermission().canModify(),"The author of this PDF does not allow changes.");
                pdf.setAllSecurityToBeRemoved(true);
            }
            need(pdf.getNumberOfPages()>0 && pdf.getNumberOfPages()<=PAGES,"Choose a PDF with up to "+PAGES+" pages.");
            return pdf;
        } catch (RuntimeException refused) {
            pdf.close();
            throw refused;
        }
    }

    private static byte[] document(byte[] data,List<Document> steps,Function<String,Source> files,List<String> changes) throws IOException {
        var open=new ArrayList<PDDocument>();
        try {
            var pdf=open(data);
            open.add(pdf);
            if (steps.isEmpty()) return data;
            if (!pdf.getSignatureDictionaries().isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This PDF has a digital signature. A change would make the signature invalid, so it cannot be edited.");
            boolean removes=steps.stream().anyMatch(s->Set.of("hide","delete").contains(Objects.toString(s.get("action"),"")));
            var form=pdf.getDocumentCatalog().getAcroForm();
            if (removes && form!=null) form.flatten();
            for (var step:steps) step(pdf,step,files,open,changes);
            var out=new ByteArrayOutputStream();
            if (removes) {
                try (var clean=new PDDocument()) {
                    // New notes hold fonts that are written when their document is saved.
                    pdf.save(OutputStream.nullOutputStream());
                    copyVisible(pdf,clean);
                    clean.save(out);
                }
            } else pdf.save(out);
            return out.toByteArray();
        } finally { for (var pdf:open) pdf.close(); }
    }

    private static void step(PDDocument pdf,Document step,Function<String,Source> files,List<PDDocument> open,List<String> changes)
            throws IOException {
        int total=pdf.getNumberOfPages();
        String action=Objects.toString(step.get("action"),"");
        switch (action) {
            case "rotate" -> {
                int angle=angle(step);
                var pages=pages(step,total);
                for (int n:pages) {
                    var page=pdf.getPage(n-1);
                    page.setRotation(Math.floorMod(page.getRotation()+angle,360));
                }
                note(changes,step,numbers(pages)+": turned by "+angle+"°");
            }
            case "delete" -> {
                var pages=pages(step,total);
                need(pages.size()<total,"At least one page must remain.");
                for (int n:pages.descendingSet()) pdf.removePage(n-1);
                note(changes,step,numbers(pages)+": removed");
            }
            case "move" -> {
                int from=page(step.get("page"),total),to=page(step.get("to"),total);
                need(from!=to,"Choose another place for the page.");
                var page=pdf.getPage(from-1);
                inherit(page);
                pdf.getPages().remove(page);
                if (to==total) pdf.getPages().add(page); else pdf.getPages().insertBefore(page,pdf.getPage(to-1));
                note(changes,step,"Page "+from+": moved to place "+to);
            }
            case "insert" -> {
                int after=whole(step.get("after"),0,total,"Choose a page of this file.");
                need(step.get("file") instanceof String,"Choose a file to add.");
                var other=files.apply(step.getString("file"));
                need(other!=null && supports(other.name()),"Only PDF files and photos can be added.");
                var added=pdf(other.name())?imported(pdf,other.data(),open):List.of(picture(pdf,other));
                need(total+added.size()<=PAGES,"Choose a PDF with up to "+PAGES+" pages.");
                for (int i=0;i<added.size();i++) {
                    if (after+i==pdf.getNumberOfPages()) pdf.addPage(added.get(i));
                    else pdf.getPages().insertBefore(added.get(i),pdf.getPage(after+i));
                }
                note(changes,step,count(added.size(),"page")+" added from "+brief(other.name()));
            }
            default -> {
                int n=page(step.get("page"),total);
                var page=pdf.getPage(n-1);
                var box=page.getCropBox();
                boolean turned=page.getRotation()%180!=0;
                float w=turned?box.getHeight():box.getWidth(),h=turned?box.getWidth():box.getHeight();
                String prefix="Page "+n+": ";
                if (action.equals("hide")) {
                    var areas=areas(step,w,h);
                    blacken(pdf,n-1,areas,w,h);
                    note(changes,step,prefix+count(areas.size(),"area")+" hidden");
                } else if (action.equals("crop")) {
                    var a=area(step.get("box"),w,h);
                    need(a.width>=20 && a.height>=20,"Choose a larger area.");
                    var view=view(page,w,h);
                    var p=view.transformPoint((float)a.x,(float)(h-a.y-a.height));
                    var q=view.transformPoint((float)(a.x+a.width),(float)(h-a.y));
                    var visible=new PDRectangle(Math.min(p.x,q.x),Math.min(p.y,q.y),Math.abs(p.x-q.x),Math.abs(p.y-q.y));
                    page.setCropBox(visible);
                    note(changes,step,prefix+"cropped");
                } else try (var content=new PDPageContentStream(pdf,page,PDPageContentStream.AppendMode.APPEND,true,true)) {
                    content.transform(view(page,w,h));
                    String done=drawing(step,w,h,new PageInk(content,new PdfText(pdf),w,h));
                    need(done!=null,"This change is not available for a PDF.");
                    note(changes,step,prefix+done);
                }
            }
        }
    }

    private static int page(Object value,int total) { return whole(value,1,total,"Choose a page of this file."); }
    private static TreeSet<Integer> pages(Document step,int total) {
        need(step.get("pages") instanceof List<?> all && !all.isEmpty() && all.size()<=PAGES,"Choose a page of this file.");
        var pages=new TreeSet<Integer>();
        for (var n:(List<?>)step.get("pages")) pages.add(page(n,total));
        return pages;
    }
    private static String numbers(SortedSet<Integer> pages) {
        if (pages.size()>12) return count(pages.size(),"page");
        return (pages.size()==1?"Page ":"Pages ")+String.join(", ",pages.stream().map(String::valueOf).toList());
    }

    /** From the page as the person sees it, with the origin at the bottom left, to the coordinates of the page content. */
    private static Matrix view(PDPage page,float w,float h) {
        var box=page.getCropBox();
        float x=box.getLowerLeftX(),y=box.getLowerLeftY();
        return switch (Math.floorMod(page.getRotation(),360)) {
            case 90 -> new Matrix(0,1,-1,0,x+h,y);
            case 180 -> new Matrix(-1,0,0,-1,x+w,y+h);
            case 270 -> new Matrix(0,-1,1,0,x,y+w);
            default -> new Matrix(1,0,0,1,x,y);
        };
    }

    private record PageInk(PDPageContentStream page,PdfText writer,double w,double h) implements Ink {
        private void path(Shape shape) throws IOException {
            var c=new double[6];
            double x=0,y=0;
            for (var it=shape.getPathIterator(null);!it.isDone();it.next()) switch (it.currentSegment(c)) {
                case PathIterator.SEG_MOVETO -> page.moveTo((float)(x=c[0]),(float)(h-(y=c[1])));
                case PathIterator.SEG_LINETO -> page.lineTo((float)(x=c[0]),(float)(h-(y=c[1])));
                case PathIterator.SEG_CUBICTO -> page.curveTo((float)c[0],(float)(h-c[1]),(float)c[2],(float)(h-c[3]),(float)(x=c[4]),(float)(h-(y=c[5])));
                case PathIterator.SEG_CLOSE -> page.closePath();
                default -> throw new IllegalStateException();
            }
        }
        @Override public void fill(Shape shape,Color color,boolean seeThrough) throws IOException {
            if (seeThrough) {
                var state=new PDExtendedGraphicsState();
                state.setBlendMode(BlendMode.MULTIPLY);
                page.setGraphicsStateParameters(state);
            }
            page.setNonStrokingColor(color);
            path(shape);
            page.fill();
        }
        @Override public void line(Shape shape,Color color,float width) throws IOException {
            page.setStrokingColor(color);
            page.setLineWidth(width);
            page.setLineCapStyle(1);
            page.setLineJoinStyle(1);
            path(shape);
            page.stroke();
        }
        @Override public void words(String text,double x,double y,double size,Color color) throws IOException {
            var box=Box.of(writer,text,x,y,size,w,h);
            box.draw(page,writer,box.x(),h-box.y(),color);
        }
    }

    /** A black box above text leaves the text in the file. So the page becomes a picture, and the picture is blackened. */
    private static void blacken(PDDocument pdf,int index,List<Rectangle2D.Double> areas,float w,float h) throws IOException {
        // The renderer needs the fonts of notes that were just added.
        float scale=(float)Math.min(Math.min(200/72d,Math.sqrt(RASTER/(w*h))),5000d/Math.max(w,h));
        var saved=new ByteArrayOutputStream();
        pdf.save(saved);
        BufferedImage image;
        try (var ready=Loader.loadPDF(saved.toByteArray())) { image=new PDFRenderer(ready).renderImage(index,scale,ImageType.RGB); }
        var g=image.createGraphics();
        g.setColor(Color.BLACK);
        g.scale(image.getWidth()/(double)w,image.getHeight()/(double)h);
        for (var area:areas) g.fill(outer(area));
        g.dispose();
        var old=pdf.getPage(index);
        var page=new PDPage(new PDRectangle(w,h));
        pdf.getPages().insertBefore(page,old);
        pdf.getPages().remove(old);
        try (var content=new PDPageContentStream(pdf,page)) {
            content.drawImage(JPEGFactory.createFromImage(pdf,image,.9f),0,0,w,h);
        }
    }

    /** Values that a page takes from its group must be written on the page before it leaves the group. */
    private static void inherit(PDPage page) {
        page.setResources(page.getResources());
        page.setMediaBox(page.getMediaBox());
        page.setCropBox(page.getCropBox());
        page.setRotation(page.getRotation());
    }

    private static List<PDPage> imported(PDDocument pdf,byte[] data,List<PDDocument> open) throws IOException {
        var other=open(data);
        open.add(other);
        var form=other.getDocumentCatalog().getAcroForm();
        if (form!=null) form.flatten();
        var pages=new ArrayList<PDPage>();
        for (var page:other.getPages()) pages.add(visible(page));
        return pages;
    }

    private static PDPage picture(PDDocument pdf,Source source) throws IOException {
        var image=PagePreview.picture(source.data(),2400);
        var paper=image.getWidth()>image.getHeight()?new PDRectangle(PDRectangle.A4.getHeight(),PDRectangle.A4.getWidth()):PDRectangle.A4;
        var page=new PDPage(paper);
        float scale=Math.min((paper.getWidth()-36)/image.getWidth(),(paper.getHeight()-36)/image.getHeight());
        float w=image.getWidth()*scale,h=image.getHeight()*scale;
        try (var content=new PDPageContentStream(pdf,page)) {
            content.drawImage(JPEGFactory.createFromImage(pdf,image,.9f),(paper.getWidth()-w)/2,(paper.getHeight()-h)/2,w,h);
        }
        return page;
    }

    private static final Set<String> NOTES=Set.of("Text","FreeText","Line","Square","Circle","Polygon","PolyLine","Highlight","Underline",
            "Squiggly","StrikeOut","Stamp","Caret","Ink");

    /** Only what the person can see on the page. Links, scripts, attached files and references to other pages stay behind. */
    private static PDPage visible(PDPage page) {
        var dict=new COSDictionary();
        dict.setItem(COSName.TYPE,COSName.PAGE);
        for (var key:List.of(COSName.CONTENTS,COSName.getPDFName("Group"),COSName.getPDFName("UserUnit")))
            if (page.getCOSObject().getItem(key)!=null) dict.setItem(key,page.getCOSObject().getItem(key));
        var copy=new PDPage(dict);
        copy.setResources(page.getResources());
        copy.setMediaBox(page.getMediaBox());
        copy.setCropBox(page.getCropBox());
        copy.setRotation(page.getRotation());
        var notes=new COSArray();
        if (page.getCOSObject().getDictionaryObject(COSName.ANNOTS) instanceof COSArray all)
            for (int i=0;i<all.size();i++) if (all.getObject(i) instanceof COSDictionary note && NOTES.contains(note.getNameAsString(COSName.SUBTYPE,""))) {
                var kept=new COSDictionary(note);
                for (String key:List.of("A","AA","Dest","P","Parent","IRT","Popup")) kept.removeItem(COSName.getPDFName(key));
                notes.add(kept);
            }
        if (notes.size()>0) dict.setItem(COSName.ANNOTS,notes);
        return copy;
    }

    /** A removed page or area must not stay in the file through a list of contents, a form, an attachment or a shared picture. */
    private static void copyVisible(PDDocument pdf,PDDocument clean) throws IOException {
        var layers=pdf.getDocumentCatalog().getOCProperties();
        if (layers!=null) clean.getDocumentCatalog().setOCProperties(layers);
        for (int i=0;i<pdf.getNumberOfPages();i++) {
            var page=pdf.getPage(i);
            var resources=page.getResources();
            var pictures=resources==null?null:resources.getCOSObject().getDictionaryObject(COSName.XOBJECT);
            if (pictures instanceof COSDictionary all && all.size()>0) {
                var used=new COSDictionary();
                boolean borrowed=false;
                Object last=null;
                for (var token:new PDFStreamParser(page).parse()) {
                    if (token instanceof Operator op && op.getName().equals("Do") && last instanceof COSName name && all.getItem(name)!=null) {
                        used.setItem(name,all.getItem(name));
                        borrowed|=resources.getXObject(name) instanceof PDFormXObject form && form.getCOSObject().getDictionaryObject(COSName.RESOURCES)==null;
                    }
                    last=token;
                }
                if (borrowed) {
                    // An old kind of drawing reads the shared list by itself, so its entries cannot be told apart.
                    var box=page.getCropBox();
                    boolean turned=page.getRotation()%180!=0;
                    blacken(pdf,i,List.of(),turned?box.getHeight():box.getWidth(),turned?box.getWidth():box.getHeight());
                    page=pdf.getPage(i);
                } else {
                    var own=new COSDictionary(resources.getCOSObject());
                    own.setItem(COSName.XOBJECT,used);
                    page.setResources(new PDResources(own));
                }
            }
            clean.addPage(visible(page));
        }
    }
}
