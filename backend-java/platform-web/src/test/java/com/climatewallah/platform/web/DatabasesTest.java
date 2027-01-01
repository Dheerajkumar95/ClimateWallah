package com.climatewallah.platform.web;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.*;

class DatabasesTest {
    private static final String KEY="cw.data.release";

    @AfterEach
    void forget() { System.clearProperty(KEY); }

    @Test
    void aReleaseOpensOnlyWhenTheDeploymentNamesIt() {
        assertEquals("cw_pay_preview_a1",Databases.writable("cw_pay_preview_a1","pay"));
        assertThrows(IllegalArgumentException.class,()->Databases.writable("cw_pay_release_live1","pay"));
        System.setProperty(KEY,"staging1");
        assertThrows(IllegalArgumentException.class,()->Databases.writable("cw_pay_release_live1","pay"));
        System.setProperty(KEY,"live1");
        assertEquals("cw_pay_release_live1",Databases.writable("cw_pay_release_live1","pay"));
        assertEquals("cw_cert_release_live1",Databases.neighbor("cw_pay_release_live1","cert"));
    }

    @ParameterizedTest
    @ValueSource(strings={"climatewallah","admin","cw_pay_stage_a1","cw_cert_preview_a1","cw_pay_preview_","cw_pay_preview_A","cw_snapshot_a1","x_cw_pay_preview_a1"})
    void otherNamesAreRefused(String name) {
        System.setProperty(KEY,"a1");
        assertThrows(IllegalArgumentException.class,()->Databases.writable(name,"pay"));
    }

    @Test
    void aStageIsReadOnlyAndHasPreviewNeighbors() {
        assertEquals("cw_cert_stage_a1",Databases.readable("cw_cert_stage_a1","cert"));
        assertEquals("cw_identity_preview_a1",Databases.neighbor("cw_cert_stage_a1","identity"));
        assertThrows(IllegalArgumentException.class,()->Databases.readable("cw_pay_stage_a1","cert"));
    }

    @Test
    void mailReachesEverybodyOnlyInARelease() {
        var env=new MockEnvironment().withProperty("CW_MAIL_AUDIENCE","everyone");
        assertFalse(Databases.everyone(env));
        System.setProperty(KEY,"live1");
        assertTrue(Databases.everyone(env));
        assertFalse(Databases.everyone(new MockEnvironment()));
    }
}
