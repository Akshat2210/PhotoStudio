package com.gurukripa.photostudio;
import org.junit.Test;
public class ExportRulesTest {
    @Test public void acceptsAtLimit() { ExportRules.validate(12L*1024*1024,8000,5000); }
    @Test(expected=IllegalArgumentException.class) public void rejectsTooManyBytes() { ExportRules.validate(12L*1024*1024+1,10,10); }
    @Test(expected=IllegalArgumentException.class) public void rejectsTooManyPixels() { ExportRules.validate(100,8001,5000); }
    @Test(expected=IllegalArgumentException.class) public void rejectsEmpty() { ExportRules.validate(0,100,100); }
}
