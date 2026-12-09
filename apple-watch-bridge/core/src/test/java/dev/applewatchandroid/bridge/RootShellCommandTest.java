package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;

import java.util.List;
import org.junit.Test;

public final class RootShellCommandTest {
    @Test
    public void buildsUidShellArgvWithScriptAsSingleArgument() {
        String script = "CLASSPATH='/data/app/a.apk' app_process /system/bin Main";

        assertEquals(
                List.of("su", "0", "-c", script),
                RootShellCommand.arguments(script));
    }
}
