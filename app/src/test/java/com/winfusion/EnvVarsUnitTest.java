package com.winfusion;

import com.winfusion.core.env.EnvVars;

import org.junit.Assert;
import org.junit.Test;

public class EnvVarsUnitTest {

    @Test
    public void legacyFormatIsParsed() {
        EnvVars env = new EnvVars("A=one B=two=three");
        Assert.assertEquals("one", env.get("A"));
        Assert.assertEquals("two=three", env.get("B"));
    }

    @Test
    public void jsonFormatPreservesSpaces() {
        EnvVars env = new EnvVars();
        env.put("MANGOHUD_CONFIG", "fps, position=top left");
        env.put("PATH_VALUE", "/path with spaces/bin");

        EnvVars restored = new EnvVars(env.toString());

        Assert.assertEquals("fps, position=top left", restored.get("MANGOHUD_CONFIG"));
        Assert.assertEquals("/path with spaces/bin", restored.get("PATH_VALUE"));
    }

}
