package com.frostwire.icebase;

import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FxWatchTest extends LiveServer {
    @Test void blockedStartup() throws Exception { blocked(true,false); }
    @Test void blockedLaterPost() throws Exception { blocked(false,false); }

    @Test void emptyStackAfterExit() throws Exception { blocked(false,true); }

    private void blocked(boolean first, boolean idle) throws Exception {
        String jar = System.getProperty("client.jar");
        assertEquals(0,ToolProvider.getSystemJavaCompiler().run(null,null,null,
            "-cp",jar,"-d",dir.toString(),"../tests/java/Platform.java"));
        Process p = new ProcessBuilder(System.getProperty("java.home")+"/bin/java",
            "-cp",jar+java.io.File.pathSeparator+dir,"-Dicebase.url="+url,"-Dicebase.app=app",
            "-Dicebase.preview=true","-Dicebase.spool="+dir,"-Dfirst="+first,
            "-Didle="+idle,"-Dicebase.stuck.seconds=1",
            "javafx.application.Platform").redirectErrorStream(true).start();
        try {
            assertTrue(p.waitFor(9,TimeUnit.SECONDS));
            String log = new String(p.getInputStream().readAllBytes());
            assertEquals(0,p.exitValue(),log);
            assertTrue(log.contains("java.lang.IllegalArgumentException"),log);
            assertTrue(log.contains("session_id"),log);
            if (idle) assertFalse(log.contains("watchdog"),log);
        } finally { p.destroyForcibly(); }
    }
}
