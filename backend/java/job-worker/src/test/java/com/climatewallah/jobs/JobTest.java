package com.climatewallah.jobs;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class JobTest {
    @Test void expiryAndSchema() {
        UUID id=UUID.randomUUID();
        assertThrows(IllegalArgumentException.class,()->new Job(id,Job.Kind.OTP,id,1,null));
        var j=new Job(id,Job.Kind.AI_REPORT,id,1,null);
        assertEquals(j,Job.decode(j.encode()));
        assertThrows(IllegalArgumentException.class,()->Job.decode(j.encode().append("otp","must-not-publish")));
        assertThrows(IllegalArgumentException.class,()->Job.decode(j.encode().append("v",2)));
    }
}
