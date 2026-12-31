package com.climatewallah.platform.web;

import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ServiceFeeTest {
    private static final Document SETTINGS = new Document("paid_mode",true).append("gst_rate",18).append("energy_standard_paise",500000)
            .append("area_tiers",List.of(new Document("id","s").append("label","Small").append("max_sqft",20000).append("base_paise",99900)));

    @Test void ownerSeesThePriceAndOthersASentence() {
        var project = new Document("building_info",new Document("target_area",0).append("built_up_area","1000").append("built_up_unit","sq.m"));
        var quote = ServiceFee.quote(SETTINGS,new Document("price_multiplier",1.5),project,false,true);
        assertEquals(149850L,quote.get("subtotal_paise"));
        assertEquals(176823L,quote.get("total_paise"));
        assertEquals(18.0,quote.get("gst_rate"));
        assertSame(quote,assertThrows(PaymentRequired.class,()->ServiceFee.require(quote,true)).detail());
        assertEquals("The project owner must complete payment first.",assertThrows(PaymentRequired.class,()->ServiceFee.require(quote,false)).detail());
    }

    @Test void nothingIsDueWhenPaidFreeOrOff() {
        var paid = new Document("review_payment",new Document("status","paid").append("quote",new Document("service","standard")));
        ServiceFee.require(ServiceFee.quote(SETTINGS,null,paid,true,false),true);
        ServiceFee.require(ServiceFee.quote(new Document(SETTINGS).append("paid_mode",false),null,new Document(),true,false),true);
        ServiceFee.require(ServiceFee.quote(SETTINGS,null,new Document(),true,true),true);
        assertThrows(PaymentRequired.class,()->ServiceFee.require(ServiceFee.quote(SETTINGS,null,new Document(),true,false),true));
    }

    @Test void anUnknownAreaNeedsAPersonalQuote() {
        var quote = ServiceFee.quote(SETTINGS,null,new Document(),false,false);
        assertEquals(true,quote.get("custom_quote"));
        assertThrows(PaymentRequired.class,()->ServiceFee.require(quote,true));
    }
}
