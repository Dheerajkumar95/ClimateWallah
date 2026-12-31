package com.climatewallah.energy;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.qrcode.QRCodeWriter;
import java.io.*;
import java.util.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.*;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.bson.Document;
import org.springframework.http.ResponseEntity;

final class EnergyPdf implements AutoCloseable {
    private final PDDocument pdf=new PDDocument();
    private final PDFont regular=new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    private final PDFont bold=new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
    private PDPageContentStream stream;
    private float y;

    private void space(float height) throws IOException {
        if (stream!=null && y-height>=48) return;
        if (stream!=null) stream.close();
        var page=new PDPage(PDRectangle.A4);
        pdf.addPage(page);
        stream=new PDPageContentStream(pdf,page);
        y=790;
        text("CLIMATEWALLAH",bold,11,44,y);
        text("Page "+pdf.getNumberOfPages(),regular,9,500,28);
        y-=30;
    }

    private void text(String value,PDFont font,int size,float x,float pos) throws IOException {
        stream.beginText();
        stream.setFont(font,size);
        if (font==bold) stream.setNonStrokingColor(0.05f,0.33f,0.25f);
        else stream.setNonStrokingColor(0.12f,0.18f,0.22f);
        stream.newLineAtOffset(x,pos);
        stream.showText(value);
        stream.endText();
    }

    private void paragraph(Object value,boolean heading) throws IOException {
        PDFont font=heading?bold:regular;
        int size=heading?14:10;
        if (heading) { space(50); y-=8; }
        var line=new StringBuilder();
        float width=0;
        String raw=Objects.toString(value,"Not available").replaceAll("\\s+"," ");
        for (int i=0;i<raw.length();) {
            int cp=raw.codePointAt(i);
            i+=Character.charCount(cp);
            String symbol=Character.toString(cp);
            float advance;
            try { advance=font.getStringWidth(symbol)*size/1000; }
            catch (IllegalArgumentException ex) { symbol="?"; advance=font.getStringWidth(symbol)*size/1000; }
            if (width+advance>505 || (width>445 && cp==' ')) {
                space(size+6);
                text(line.toString(),font,size,44,y);
                y-=size+6;
                line.setLength(0);
                width=0;
            }
            line.append(symbol);
            width+=advance;
        }
        space(size+6);
        text(line.toString().strip(),font,size,44,y);
        y-=size+6;
    }

    private void line(Object value) throws IOException { paragraph(value,false); }
    private void title(String value) throws IOException { paragraph(value,true); }
    private void fields(Document data,String names) throws IOException {
        for (String key:names.split(" ")) {
            var label=Character.toUpperCase(key.charAt(0))+key.substring(1).replace('_',' ');
            line(label+"   "+Objects.toString(data.get(key),"Not available"));
        }
    }

    private static String number(Object raw) {
        return raw instanceof Number n ? String.format(Locale.US,"%,.2f",n.doubleValue()) : "N/A";
    }

    private void monthly(List<Document> rows) throws IOException {
        title("Monthly consumption");
        for (var row:rows) {
            line(row.get("month")+"     |     "+number(row.get("kwh"))+" kWh     |     Demand "+
                    number(row.get("recorded_demand"))+" "+Objects.toString(row.get("demand_unit"),"")+
                    "     |     INR "+number(row.get("payable")));
        }
    }

    ResponseEntity<byte[]> analysis(Document report) throws IOException {
        title("AI Energy Audit");
        fields(report,"name city start generated_at method");
        title("Energy and cost summary");
        fields(report.get("summary",Document.class),"confirmed_bills total_kwh total_payable epi_screening area_basis applicable_area_m2");
        monthly(report.getList("monthly",Document.class,List.of()));
        for (var rec:report.getList("recommendations",Document.class,List.of())) {
            title(rec.getString("title"));
            line(rec.get("detail"));
            if (rec.get("estimated_saving_inr")!=null) line("Scenario savings   INR "+number(rec.get("estimated_saving_inr"))+"   "+rec.get("period"));
            for (var evidence:rec.getList("evidence",Object.class,List.of())) line(evidence);
        }
        if (report.get("narrative") instanceof Document narrative) {
            title("AI explanation");
            line(narrative.get("summary"));
            for (var item:narrative.getList("next_steps",String.class,List.of())) line(item);
        }
        var missing=report.getList("missing_information",Object.class,List.of());
        if (!missing.isEmpty()) title("Information still needed");
        for (var item:missing) line(item);
        title("Method and assumptions");
        fields(report.get("assumptions",Document.class),"demand_headroom_fraction tod_shift_fraction tariff_basis scope");
        line("This generated assessment is separate from an auditor-attested professional review.");
        line(report.get("id"));
        return finish("climatewallah-energy-audit.pdf");
    }

    ResponseEntity<byte[]> preliminary(Document audit,List<Document> rows,Document result) throws IOException {
        title("Preliminary Energy Assessment");
        line(audit.get("name"));
        line("Confirmed inputs only. This is not a statutory audit or official BEE certification.");
        fields(result,"confirmed_bills missing_months total_kwh total_payable complete epi_screening");
        monthly(rows);
        for (var finding:result.getList("findings",Document.class))
            line(finding.get("month")+" | "+finding.get("type")+" | "+finding.get("detail"));
        return finish("energy-assessment.pdf");
    }

    ResponseEntity<byte[]> review(Document record,String origin) throws IOException {
        title("Professional Review Record");
        line(record.get("building"));
        line("Private professional assessment. This is not a statutory audit, official BEE rating or cryptographically signed certificate.");
        fields(record,"id created_at auditor_name credential scope observations limitations");
        if (record.get("analysis") instanceof Document summary)
            fields(summary,"confirmed_bills missing_months total_kwh total_payable complete epi_screening");
        if (record.get("signature_images") instanceof Document images) {
            space(125);
            line("Auditor-authorized signature and seal images. These are not cryptographic digital signatures.");
            float x=44;
            for (String key:List.of("signature","seal")) {
                var image=PDImageXObject.createFromByteArray(pdf,Base64.getDecoder().decode(images.getString(key)),key);
                float scale=Math.min(100f/image.getWidth(),65f/image.getHeight());
                stream.drawImage(image,x,y-65,image.getWidth()*scale,image.getHeight()*scale);
                x+=125;
            }
            y-=85;
            fields(record,"signed_at");
        }
        if (origin.matches("https?://[a-zA-Z0-9.:-]+/?") && record.getString("id").matches("[a-zA-Z0-9_-]+")) {
            String url=origin.replaceFirst("/$","")+"/energy/verify/"+record.get("id");
            space(140);
            title("Verify record status");
            try {
                var qr=new QRCodeWriter().encode(url,BarcodeFormat.QR_CODE,0,0);
                float scale=90f/qr.getWidth();
                stream.setNonStrokingColor(0f,0f,0f);
                for (int j=0;j<qr.getHeight();j++) for (int i=0;i<qr.getWidth();i++)
                    if (qr.get(i,j)) stream.addRect(44+i*scale,y-(j+1)*scale,scale,scale);
                stream.fill();
                y-=100;
                line(url);
            } catch (com.google.zxing.WriterException failure) { throw new IOException(failure); }
        }
        return finish("professional-review.pdf");
    }

    private ResponseEntity<byte[]> finish(String filename) throws IOException {
        stream.close();
        stream=null;
        var out=new ByteArrayOutputStream();
        pdf.save(out);
        return ResponseEntity.ok().header("Content-Type","application/pdf").header("Cache-Control","no-store")
                .header("X-Content-Type-Options","nosniff").header("Content-Disposition","attachment; filename=\""+filename+"\"")
                .body(out.toByteArray());
    }

    public void close() throws IOException {
        try { if (stream!=null) stream.close(); } finally { pdf.close(); }
    }
}
