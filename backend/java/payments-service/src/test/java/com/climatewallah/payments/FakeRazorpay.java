package com.climatewallah.payments;

import com.sun.net.httpserver.*;
import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.bson.Document;
import static com.climatewallah.payments.Billing.*;

/**
 * A stateful stand-in for the payment provider on loopback, following its public API documentation: refund limits,
 * idempotency keys, lookups by receipt and reference, and answers that get lost after the work was done.
 * The same server answers for the identity service and shows the checkout page of the sandbox run.
 */
final class FakeRazorpay implements AutoCloseable {
    enum Fault { REFUSED, LOST, DOWN }
    final Map<String,Document> orders=new ConcurrentHashMap<>(),payments=new ConcurrentHashMap<>(),refunds=new ConcurrentHashMap<>(),
            payouts=new ConcurrentHashMap<>(),keys=new ConcurrentHashMap<>();
    final Map<String,Fault> faults=new ConcurrentHashMap<>();
    final List<String> calls=Collections.synchronizedList(new ArrayList<>());
    volatile String refundState="pending",payoutState="processing";
    volatile Document page,proof;
    private final HttpServer server;

    FakeRazorpay() {
        try { server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0); }
        catch (IOException e) { throw new IllegalStateException(e); }
        server.createContext("/",this::answer);
        server.start();
    }
    int port() { return server.getAddress().getPort(); }
    void reset() {
        for (var rows:List.of(orders,payments,refunds,payouts,keys)) rows.clear();
        faults.clear();
        calls.clear();
        refundState="pending";
        payoutState="processing";
        page=proof=null;
    }
    Document pay(String order,String status) {
        var row=new Document("id",name("pay")).append("order_id",order).append("amount",orders.get(order).get("amount")).append("currency","INR").append("status",status);
        payments.put(row.getString("id"),row);
        return row;
    }
    private static String name(String kind) { return kind+"_"+uid().replace("-","").substring(0,14); }

    private void answer(HttpExchange x) throws IOException {
        String path=x.getRequestURI().getPath(),type="application/json",text;
        int code=200;
        byte[] body=x.getRequestBody().readAllBytes();
        if (path.equals("/internal/payments/authorize")) {
            String id=x.getRequestHeaders().getFirst("Authorization").substring(7);
            text=new Document("id",id).append("role",id.equals("other")?"client":id).toJson();
        } else if (path.equals("/pay")) {
            type="text/html;charset=utf-8";
            text=page==null?"No open payment":SandboxPage.html(page);
        } else if (path.equals("/proof")) {
            proof=Document.parse(new String(body,StandardCharsets.UTF_8));
            text="{}";
        } else {
            String call=x.getRequestMethod()+" "+path.substring(4).replaceAll("/(order|pay|pout)_\\w+","/id");
            calls.add(call);
            var fault=faults.remove(call);
            Document out=null;
            if (fault!=Fault.DOWN && fault!=Fault.REFUSED)
                try { out=work(x,path.substring(3),body.length==0?null:Document.parse(new String(body,StandardCharsets.UTF_8))); }
                catch (NoSuchElementException refused) { fault=Fault.REFUSED; }
            code=fault==null?200:fault==Fault.REFUSED?400:504;
            text=code==200?out.toJson():"{\"error\":{\"code\":\"BAD_REQUEST_ERROR\"}}";
        }
        byte[] raw=text.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().add("Content-Type",type);
        x.sendResponseHeaders(code,raw.length);
        try (var stream=x.getResponseBody()) { stream.write(raw); }
    }
    private static void need(boolean ok) { if (!ok) throw new NoSuchElementException(); }
    private static Document list(java.util.stream.Stream<Document> rows) {
        var found=rows.toList();
        return new Document("entity","collection").append("count",found.size()).append("items",found);
    }
    private synchronized Document work(HttpExchange x,String path,Document data) {
        var part=path.split("/");
        var query=new HashMap<String,String>();
        if (x.getRequestURI().getQuery()!=null) for (String pair:x.getRequestURI().getQuery().split("&")) query.put(pair.split("=")[0],pair.split("=")[1]);
        if (data==null) return switch (part[1]) {
            case "orders" -> part.length==2?list(orders.values().stream())
                    :list(payments.values().stream().filter(p -> part[2].equals(p.get("order_id"))));
            case "payments" -> {
                need(payments.containsKey(part[2]));
                yield part.length==3?payments.get(part[2]):list(refunds.values().stream().filter(r -> part[2].equals(r.get("payment_id"))));
            }
            case "payouts" -> {
                if (part.length==3) { need(payouts.containsKey(part[2])); yield payouts.get(part[2]); }
                need(query.containsKey("account_number"));
                yield list(payouts.values().stream().filter(p -> query.get("reference_id").equals(p.get("reference_id"))));
            }
            default -> throw new NoSuchElementException();
        };
        String key=x.getRequestHeaders().getFirst(part[1].equals("payouts")?"X-Payout-Idempotency":"X-Refund-Idempotency");
        if (key!=null) {
            need(key.length()>=4 && key.length()<=36);
            var before=keys.get(key);
            if (before!=null) { need(before.get("request").equals(data)); return doc(before,"reply"); }
        }
        var out=new Document(data);
        switch (part[1]) {
            case "orders" -> {
                need(integer(data,"amount",100,Long.MAX_VALUE)>0 && data.getString("receipt").length()<=40);
                orders.put(out.append("id",name("order")).append("status","created").getString("id"),out);
            }
            case "payments" -> {
                var payment=payments.get(part[2]);
                need(payment!=null && "captured".equals(payment.get("status")));
                long returned=refunds.values().stream().filter(r -> part[2].equals(r.get("payment_id"))).mapToLong(r -> number(r,"amount",0)).sum();
                need(returned+number(data,"amount",0)<=number(payment,"amount",0));
                refunds.put(out.append("id",name("rfnd")).append("payment_id",part[2]).append("currency","INR").append("status",refundState).getString("id"),out);
            }
            case "payouts" -> {
                need(key!=null && "INR".equals(data.get("currency")) && Set.of("IMPS","UPI").contains(data.get("mode")) && data.getString("narration").length()<=30);
                payouts.put(out.append("id",name("pout")).append("status",payoutState).getString("id"),out);
            }
            case "contacts" -> out.append("id",name("cont"));
            case "fund_accounts" -> out.append("id",name("fa"));
            default -> throw new NoSuchElementException();
        }
        if (key!=null) keys.put(key,new Document("request",data).append("reply",out));
        return out;
    }
    @Override public void close() { server.stop(0); }
}
