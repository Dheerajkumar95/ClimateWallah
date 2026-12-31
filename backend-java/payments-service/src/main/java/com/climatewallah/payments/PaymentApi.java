package com.climatewallah.payments;

import java.util.*;
import java.time.*;
import java.math.*;
import java.io.*;
import jakarta.servlet.http.*;
import com.mongodb.client.*;
import com.mongodb.client.model.*;
import org.bson.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MultipartFile;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;
import static org.springframework.http.HttpStatus.*;
import static com.climatewallah.payments.Billing.*;

@RestController
@Profile("payments-preview")
@RequestMapping("/api")
final class PaymentApi extends Secured {
    private final Checkout checkout;
    PaymentApi(Billing b,Checkout checkout){super(b);this.checkout=checkout;}
    @PostMapping("/client/projects/{project_id}/payment-order")
    Document project(@PathVariable String project_id,@RequestAttribute("actor") Actor a,@RequestBody Document d){
        a.only("client");return checkout.create(a,d,project_id,false);
    }
    @PostMapping("/client/audits/{project_id}/payment-order")
    Document energy(@PathVariable String project_id,@RequestAttribute("actor") Actor a,@RequestBody Document d){
        a.only("client");return checkout.create(a,d,project_id,true);
    }
    @PostMapping("/professional/auditor-order")
    Document auditPlan(@RequestAttribute("actor") Actor a,@RequestBody Document d){
        a.only("auditor");return checkout.create(a,d,null,false);
    }
    @PostMapping("/reviewer/plan-order")
    Document reviewerPlan(@RequestAttribute("actor") Actor a,@RequestBody Document d){
        a.only("reviewer");return checkout.create(a,d,null,false);
    }
    @PostMapping("/payments/verify")
    Document verify(@RequestAttribute("actor") Actor a,@RequestBody Document d){
        a.only("client");checkout.verify(a,d);
        var row=found(b.orders.find(and(eq("owner_id",a.id()),eq("provider_order_id",d.get("razorpay_order_id")))).first());
        return pick(row,"kind project_id").append("verified",true);
    }
    @PostMapping("/reviewer/payments/verify")
    Document verifyPro(@RequestAttribute("actor") Actor a,@RequestBody Document d){
        a.only("reviewer","auditor");checkout.verify(a,d);
        return new Document("verified",true).append("subscription",Prices.subscription(b.person(a),false));
    }
    private Document status(Actor a,String id,String kind){
        var row=found(b.orders.find(and(eq("id",id),eq("owner_id",a.id()),eq("kind",kind))).first());
        return Checkout.response(row).append("status",row.get("status")).append("paid_at",row.get("paid_at"));
    }
    @GetMapping("/payments/orders/{internal_id}/status")
    Document clientStatus(@RequestAttribute("actor") Actor a,@PathVariable String internal_id){
        a.only("client");return status(a,internal_id,"client_review_fee");
    }
    @GetMapping("/reviewer/payments/orders/{internal_id}/status")
    Document proStatus(@RequestAttribute("actor") Actor a,@PathVariable String internal_id){
        a.only("reviewer","auditor");return status(a,internal_id,a.role()+"_monthly_plan");
    }
    @GetMapping("/client/payment-history")
    List<Document> history(@RequestAttribute("actor") Actor a){
        a.only("client");
        return b.orders.find(and(eq("owner_id",a.id()),eq("kind","client_review_fee"),eq("provider","razorpay"),
                in("status","created","applying","failed","apply_failed"))).projection(projection("id quote.label amount_paise status provider_order_id created_at"))
                .sort(new Document("created_at",-1)).limit(50).into(new ArrayList<>());
    }
    /** Orders captured before invoice numbers were stored keep the reference that the customer already sees. */
    private static String invoice(Document order){
        return order.get("invoice_number") instanceof String number&&!number.isBlank()?number
                :"CW-"+Objects.toString(order.get("id"),"").substring(0,Math.min(8,Objects.toString(order.get("id"),"").length())).toUpperCase(Locale.ROOT);
    }
    private List<Document> invoices(Actor a){
        var out=new ArrayList<Document>();
        for(var row:b.orders.find(and(eq("owner_id",a.id()),eq("status","paid"))).sort(new Document("paid_at",-1)).limit(500))
            out.add(pick(row,"id invoice_number kind project_id amount_paise currency provider transaction_id paid_at refunded_paise")
                    .append("invoice_number",invoice(row)).append("service_label",doc(row,"quote").get("label")));
        return out;
    }
    @GetMapping("/client/invoices")
    List<Document> client(@RequestAttribute("actor") Actor a){a.only("client");return invoices(a);}
    @GetMapping("/reviewer/invoices")
    List<Document> professional(@RequestAttribute("actor") Actor a){a.only("reviewer","auditor");return invoices(a);}
    @GetMapping("/client/invoices/{order_id}/pdf")
    ResponseEntity<byte[]> receipt(@RequestAttribute("actor") Actor a,@PathVariable String order_id)throws IOException{
        a.only("client");return pdf(a,order_id);
    }
    @GetMapping("/reviewer/invoices/{order_id}/pdf")
    ResponseEntity<byte[]> planReceipt(@RequestAttribute("actor") Actor a,@PathVariable String order_id)throws IOException{
        a.only("reviewer","auditor");return pdf(a,order_id);
    }
    private String rupees(Document d,String field){return "INR "+BigDecimal.valueOf(number(d,field,0),2).toPlainString();}
    private ResponseEntity<byte[]> pdf(Actor a,String id)throws IOException{
        var o=found(b.orders.find(and(eq("id",id),eq("owner_id",a.id()),eq("status","paid"))).first());
        var quote=doc(o,"quote");
        try(var pdf=new org.apache.pdfbox.pdmodel.PDDocument()){
            var page=new org.apache.pdfbox.pdmodel.PDPage();pdf.addPage(page);
            var font=new org.apache.pdfbox.pdmodel.font.PDType1Font(org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA);
            try(var stream=new org.apache.pdfbox.pdmodel.PDPageContentStream(pdf,page)){
                stream.beginText();stream.newLineAtOffset(48,735);stream.setFont(font,18);
                stream.showText("ClimateWallah   /   Payment receipt   /   Preview");
                stream.setFont(font,11);
                for(String line:List.of("Invoice     "+invoice(o),"Paid     "+o.get("paid_at"),
                        "Account     "+a.id(),"Service     "+quote.get("label"),"Reference     "+o.get("transaction_id"),
                        "Subtotal     "+rupees(quote,"subtotal_paise"),"GST     "+rupees(quote,"gst_paise"),
                        "Collected     "+rupees(o,"amount_paise"),"Refunded     "+rupees(o,"refunded_paise"))){
                    stream.newLineAtOffset(0,-29);stream.showText(line.replaceAll("[^ -~]","?"));
                }
                stream.endText();
            }
            var bytes=new ByteArrayOutputStream();pdf.save(bytes);
            return ResponseEntity.ok().header("Content-Type","application/pdf").header("Content-Disposition","attachment; filename=\""+(o.get("invoice_number") instanceof String number&&number.matches("[A-Za-z0-9-]{1,60}")?number:"ClimateWallah-Receipt")+".pdf\"").body(bytes.toByteArray());
        }
    }
}
