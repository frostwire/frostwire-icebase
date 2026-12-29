package com.frostwire.icebase;

import java.io.*;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FxWatchTest extends LiveServer {
    @Test void macExitStillReachesPreviousHandler() throws Exception {
        Thread dispatcher = new Thread("InvokeLaterDispatcher");
        String message = "Main Java thread is detached";
        String mac = "com.sun.glass.ui.mac.MacApplication";
        String method = "_submitForLaterInvocation";
        var submit = new StackTraceElement(mac,method,null,-2);
        var other = new StackTraceElement(mac,"other",null,-2);
        checkCrash(false,dispatcher,new RuntimeException(message),submit);
        checkCrash(true,new Thread("app"),new RuntimeException(message),submit);
        checkCrash(true,dispatcher,new IllegalStateException(message),submit);
        checkCrash(true,dispatcher,new RuntimeException(message+"!"),submit);
        checkCrash(true,dispatcher,new RuntimeException(message),other,submit);
        checkCrash(true,dispatcher,new RuntimeException(message),new StackTraceElement("app.Main",method,null,-2));
        checkCrash(true,dispatcher,new RuntimeException(message));
    }

    private void checkCrash(boolean reported, Thread thread, RuntimeException error,
                            StackTraceElement... frames) throws Exception {
        error.setStackTrace(frames);
        Reporter reporter = new Reporter(new Config(options().preview(true)));
        var forwarded = new java.util.ArrayList<Throwable>();
        reporter.uncaught(thread,error,(t,e) -> {
            assertSame(thread,t);
            forwarded.add(e);
        });
        assertEquals(java.util.List.of(error),forwarded);
        PrintStream old = System.err;
        var log = new ByteArrayOutputStream();
        try {
            System.setErr(new PrintStream(log));
            reporter.step(false);
        } finally { System.setErr(old); }
        String output = log.toString();
        assertEquals(reported,output.contains("\"report_type\":\"crash\""),output);
        assertTrue(output.contains("\"crash_reports\":" + (reported ? 1 : 0)),output);
    }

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
