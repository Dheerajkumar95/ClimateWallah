package com.climatewallah.platform.web;

import java.awt.Color;
import java.awt.Font;
import java.awt.font.*;
import java.io.*;
import java.lang.Character.UnicodeScript;
import java.text.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.pdfbox.cos.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.documentinterchange.markedcontent.PDPropertyList;
import org.apache.pdfbox.pdmodel.font.*;
import org.apache.pdfbox.util.Matrix;

/**
 * Writes names and comments in the script the user typed them in. Western text keeps Helvetica. Other text uses the Noto Sans fonts
 * of this library. PDFBox places one glyph per letter, which breaks the joined letters of Indian scripts, so the text layout of the
 * Java runtime selects and positions these glyphs. The original words stay in the file for search, copy and screen readers.
 */
public final class PdfText {
    private static final Map<UnicodeScript,String> INDIC=Map.of(UnicodeScript.DEVANAGARI,"Devanagari",UnicodeScript.BENGALI,"Bengali",
            UnicodeScript.GUJARATI,"Gujarati",UnicodeScript.TAMIL,"Tamil",UnicodeScript.TELUGU,"Telugu",UnicodeScript.KANNADA,"Kannada",
            UnicodeScript.MALAYALAM,"Malayalam",UnicodeScript.GURMUKHI,"Gurmukhi",UnicodeScript.ORIYA,"Oriya");
    private static final String WESTERN="",LATIN="NotoSans-Regular";
    private static final FontRenderContext EXACT=new FontRenderContext(null,true,true);
    private static final float EM=1000;
    private static final Map<String,Font> LAYOUT=new ConcurrentHashMap<>();

    private record Run(String font,String text) {}

    private final PDDocument pdf;
    private final PDFont regular=new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    private final PDFont bold=new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
    private final Map<String,PDType0Font> embedded=new HashMap<>();

    public PdfText(PDDocument pdf) { this.pdf=pdf; }

    private static InputStream file(String name) {
        return Objects.requireNonNull(PdfText.class.getResourceAsStream("/fonts/"+name+".ttf"),name);
    }

    private static Font layout(String name) {
        return LAYOUT.computeIfAbsent(name,key -> {
            try (var data=file(key)) { return Font.createFont(Font.TRUETYPE_FONT,data).deriveFont(EM); }
            catch (IOException | java.awt.FontFormatException damaged) { throw new IllegalStateException(damaged); }
        });
    }

    private boolean western(int letter) {
        if (letter<127) return letter>=32;
        try { return regular.encode(Character.toString(letter)).length>0; }
        catch (IOException | IllegalArgumentException missing) { return false; }
    }

    /** One line without control characters. A letter without a font becomes a question mark. */
    private List<Run> runs(String line) {
        var runs=new ArrayList<Run>();
        var text=new StringBuilder();
        String current=WESTERN;
        for (int letter:Normalizer.normalize(line,Normalizer.Form.NFC).codePoints().toArray()) {
            if (Character.isISOControl(letter)) letter=' ';
            boolean joiner=letter==0x200C || letter==0x200D;
            String font;
            // Spaces, joiners and the danda belong to the word before them.
            boolean shared=letter==' ' || joiner || letter==0x964 || letter==0x965;
            if (shared && !current.equals(WESTERN) && layout(current).canDisplay(letter)) font=current;
            else if (INDIC.get(UnicodeScript.of(letter)) instanceof String script) font="NotoSans"+script+"-Regular";
            else if (letter==0x964 || letter==0x965) font="NotoSansDevanagari-Regular";
            else font=western(letter)?WESTERN:LATIN;
            if (joiner && font.equals(LATIN)) continue;
            if (!font.equals(WESTERN) && !joiner && !layout(font).canDisplay(letter)) {
                font=WESTERN;
                letter='?';
            }
            if (!font.equals(current) && !text.isEmpty()) {
                runs.add(new Run(current,text.toString()));
                text.setLength(0);
            }
            current=font;
            text.appendCodePoint(letter);
        }
        if (!text.isEmpty()) runs.add(new Run(current,text.toString()));
        return runs;
    }

    private static GlyphVector shape(Run run) {
        return layout(run.font()).layoutGlyphVector(EXACT,run.text().toCharArray(),0,run.text().length(),Font.LAYOUT_LEFT_TO_RIGHT);
    }

    private float width(Run run,float size,boolean heavy) throws IOException {
        if (run.font().equals(WESTERN)) return (heavy?bold:regular).getStringWidth(run.text())*size/1000;
        var glyphs=shape(run);
        return (float)glyphs.getGlyphPosition(glyphs.getNumGlyphs()).getX()*size/EM;
    }

    public float width(String text,float size,boolean heavy) throws IOException {
        float sum=0;
        for (var run:runs(text)) sum+=width(run,size,heavy);
        return sum;
    }

    /** Breaks a paragraph between words, or inside a word that is longer than a line. An empty text gives one empty line. */
    public List<String> wrap(String text,float size,boolean heavy,float limit) throws IOException {
        var lines=new ArrayList<String>();
        var line=new StringBuilder();
        for (String word:text.replaceAll("[\\p{Cntrl}]+"," ").split("(?<= )")) {
            if (width(line+word.stripTrailing(),size,heavy)<=limit) {
                line.append(word);
                continue;
            }
            if (!line.toString().isBlank()) lines.add(line.toString().stripTrailing());
            line.setLength(0);
            if (width(word.stripTrailing(),size,heavy)>limit) {
                var letters=BreakIterator.getCharacterInstance(Locale.ROOT);
                letters.setText(word);
                for (int from=letters.first(),to=letters.next();to!=BreakIterator.DONE;from=to,to=letters.next()) {
                    String next=word.substring(from,to);
                    if (!line.isEmpty() && width(line+next.stripTrailing(),size,heavy)>limit) {
                        lines.add(line.toString());
                        line.setLength(0);
                    }
                    line.append(next);
                }
            } else line.append(word);
        }
        lines.add(line.toString().stripTrailing());
        return lines;
    }

    /** Writes one line. The caller wraps it first. */
    public void draw(PDPageContentStream page,String text,float x,float y,float size,boolean heavy,Color color) throws IOException {
        page.setNonStrokingColor(color);
        for (var run:runs(text)) {
            if (run.font().equals(WESTERN)) {
                page.beginText();
                page.setFont(heavy?bold:regular,size);
                page.newLineAtOffset(x,y);
                page.showText(run.text());
                page.endText();
            } else glyphs(page,run,x,y,size,heavy,color);
            x+=width(run,size,heavy);
        }
    }

    @SuppressWarnings("deprecation") // PDFBox has no other way to write a chosen glyph.
    private void glyphs(PDPageContentStream page,Run run,float x,float y,float size,boolean heavy,Color color) throws IOException {
        var font=embedded.get(run.font());
        if (font==null) {
            try (var data=file(run.font())) { font=PDType0Font.load(pdf,data,true); }
            embedded.put(run.font(),font);
        }
        var shape=shape(run);
        var words=new COSDictionary();
        words.setString(COSName.ACTUAL_TEXT,run.text());
        page.beginMarkedContent(COSName.getPDFName("Span"),PDPropertyList.create(words));
        page.saveGraphicsState();
        page.beginText();
        page.setFont(font,size);
        if (heavy) {
            // The library holds one weight for each script. A thin outline makes it bold.
            page.setStrokingColor(color);
            page.setLineWidth(size/32);
            page.setRenderingMode(org.apache.pdfbox.pdmodel.graphics.state.RenderingMode.FILL_STROKE);
        }
        var used=new HashSet<Integer>();
        for (int i=0;i<shape.getNumGlyphs();i++) {
            int glyph=shape.getGlyphCode(i);
            if (glyph<0 || glyph>=0xFFFE) continue;
            used.add(glyph);
            var at=shape.getGlyphPosition(i);
            page.setTextMatrix(Matrix.getTranslateInstance(x+(float)at.getX()*size/EM,y-(float)at.getY()*size/EM));
            page.appendRawCommands(String.format(Locale.ROOT,"<%04X> Tj\n",glyph));
        }
        font.addGlyphsToSubset(used);
        page.endText();
        page.restoreGraphicsState();
        page.endMarkedContent();
    }
}
