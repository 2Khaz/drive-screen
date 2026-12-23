package io.github.khaz.drivescreen;

import org.junit.Test;
import static org.junit.Assert.*;

public class NativeRulesTest {
    @Test public void browserPairingUsesStandardPkceAndIndependentOpaqueTickets() throws Exception {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", NativeRules.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"));
        String first=NativeRules.random(),second=NativeRules.random();
        assertTrue(first.matches("[\\w-]{43}"));assertNotEquals(first,second);
    }
    @Test public void onlyValidatedIdsCanBecomeAuthenticatedGoogleRequests() {
        assertEquals("https://www.googleapis.com/drive/v3/files/file_One-123?alt=media", NativeRules.mediaUrl("file_One-123"));
        for(String bad:new String[]{"", "../private", "id?access_token=oops", "https://example.test", "id\r\nHeader: value", "a".repeat(129)}) {
            try{NativeRules.mediaUrl(bad);fail("invalid id accepted");}catch(IllegalArgumentException expected){}
        }
    }
}
