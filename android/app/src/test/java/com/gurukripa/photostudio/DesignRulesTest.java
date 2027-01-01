package com.gurukripa.photostudio;

import org.junit.Test;
import static org.junit.Assert.*;

public class DesignRulesTest {
    @Test public void preservesLeadingZeroes() { assertEquals("00017",DesignRules.validate(" 00017 ")); }
    @Test public void permitsEmptyDesign() { assertEquals("",DesignRules.validate(null)); }
    @Test(expected=IllegalArgumentException.class) public void rejectsLongDesign() { DesignRules.validate("x".repeat(51)); }
    @Test(expected=IllegalArgumentException.class) public void rejectsControlCharacters() { DesignRules.validate("a\nb"); }
    @Test public void qrContainsOnlyConfiguredPrefixAndId() { assertEquals("ID:00017",DesignRules.qrContent("00017","ID:")); }
    @Test(expected=IllegalArgumentException.class) public void qrRequiresId() { DesignRules.qrContent("",""); }
    @Test public void defaultAndCustomQrAreSeparateFromDesign() {
        assertEquals("00017_default",DesignRules.defaultQr("00017"));
        assertEquals("ID:custom-1",DesignRules.codeContent("custom-1","ID:"));
    }
    @Test(expected=IllegalArgumentException.class) public void customQrCannotBeEmpty() { DesignRules.codeContent("", "ID:"); }
}
