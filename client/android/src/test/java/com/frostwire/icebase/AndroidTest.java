package com.frostwire.icebase;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

class AndroidTest {
    private static final String ID = "r8-map-id-"+"a9".repeat(32);
    private static ByteArrayInputStream stream(String s) { return new ByteArrayInputStream(s.getBytes(US_ASCII)); }

    @Test void onlyMain() throws Exception {
        String trace = "----- pid 12 at timestamp -----\n\"worker\" prio=5 tid=3\n  at demo.Private.read(File:4)\n"
            +"\"main\" prio=5 tid=1 Native\n  | group=\"main\"\n  native: #00 pc 01 /private\n"
            +"  at demo.Window.draw("+ID+":123)\n  - locked <0x123>\n  at android.os.Looper.loop(Looper.java:13)\n"
            +"\"other\" tid=2\n  at other.Bad.read(Secret:33)";
        var frames = Anr.read(stream(trace));
        assertEquals(2,frames.length);
        assertEquals("demo.Window",frames[0].getClassName());
        assertEquals(123,frames[0].getLineNumber());
        assertEquals(ID,Wire.mapId(frames));
        assertNull(frames[1].getFileName());
        // ART prints every loaded library on one line, before the threads.
        String libraries="Libraries: "+"/data/app/demo/lib/arm64/libdemo.so ".repeat(200)+"(200)\n";
        assertEquals(2,Anr.read(stream(libraries+trace)).length);
        assertEquals(0,Anr.read(null).length);
        assertEquals(0,Anr.read(stream("x".repeat(1000000)+trace)).length);
        assertEquals(0,Anr.read(stream("\"main\" tid=1\n  at /bad.run(A:2)\n  at a.b(")).length);
        assertEquals(64,Anr.read(stream("\"main\" tid=1\n"+"  at a.b(A:1)\n".repeat(1000))).length);
    }

    @Test void reasonsAndAttribution() {
        String[] descriptions = {"Input dispatching timed out", "Broadcast of Intent", "executing service",
            "Context.startForegroundService() did not then call Service.startForeground()", "ContentProvider not responding",null};
        String[] words = {"input","broadcast","service","foreground_service","content_provider","other"};
        for (int i=0;i<words.length;i++) assertEquals(words[i],Anr.reason(descriptions[i]));
        History h = new History(12,100,90,"1.2","42");
        assertNull(h.release(99,12));
        assertNull(h.release(150,13));
        assertArrayEquals(new String[]{"1.2","42"},h.release(150,12));
        assertFalse(h.fresh(90));
        assertTrue(h.fresh(150));
        assertEquals("foreground",History.importance(100));
        assertEquals("cached",History.importance(400));
    }

    private static byte[] bytes(int... values) {
        byte[] data = new byte[values.length];
        for (int i=0;i<values.length;i++) data[i]=(byte)values[i];
        return data;
    }
    private static byte[] join(byte[]... chunks) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : chunks) out.writeBytes(part);
        return out.toByteArray();
    }
    private static byte[] field(int tag,byte[] data) {
        assertTrue(data.length<128);
        return join(tag==16 ? bytes(130,1) : bytes(tag*8+2),bytes(data.length),data);
    }
    private static byte[] thread(int id,String file) {
        byte[] frame = join(bytes(8,172,2),field(4,"draw".getBytes()),field(6,file.getBytes()),field(8,"ab12".getBytes()));
        return field(16,join(field(2,field(4,frame)),bytes(8,id)));
    }

    @Test void apkLibraries() {
        for (String file : List.of("/data/split_config.arm64_v8a.apk!libdemo.so","bad name","")) {
            var frames=Tombstone.read(new ByteArrayInputStream(join(bytes(48,7),thread(7,file))));
            assertEquals(1,frames.size());
            assertEquals(file.contains("!") ? "libdemo.so" : "unknown",frames.get(0).library);
        }
    }

    @Test void completeThreadBeforeReadLimit() {
        byte[] data=join(bytes(48,7),thread(7,"libdemo.so"),bytes(58,128,128,64),new byte[1024*1024]);
        assertEquals(1,Tombstone.read(new ByteArrayInputStream(data)).size());
    }

    @Test void nativeFrames() throws Exception {
        byte[] data = join(thread(2,"private.so"),thread(7,"/data/app/libdemo.so"),bytes(48,7));
        String json=Tombstone.json(new ByteArrayInputStream(data)).toString();
        assertEquals("[{\"library\":\"libdemo.so\",\"function\":\"draw\",\"build_id\":\"ab12\",\"rel_pc\":\"12c\"}]",json);
        var frames = Tombstone.read(new ByteArrayInputStream(data));
        assertEquals(1,frames.size());
        var f = frames.get(0);
        assertEquals("libdemo.so",f.library);
        assertEquals("draw",f.function);
        assertEquals(300,f.pc);
        assertEquals("ab12",f.build);
        for (int i=0;i<data.length;i++)
            assertTrue(Tombstone.read(new ByteArrayInputStream(data,0,i)).isEmpty());
        for (byte[] bad : List.of(bytes(130,1,255,255,255,255,127),bytes(0),bytes(7),
                bytes(8,255,255,255,255,255,255,255,255,255,255,1),new byte[3000000]))
            assertTrue(Tombstone.read(new ByteArrayInputStream(bad)).isEmpty());
    }

    @Test void sleepFreezerDebuggerAndAgreement() {
        var stack = new StackTraceElement[]{new StackTraceElement("demo.Ui","draw",null,1)};
        Probe p = new Probe();
        p.tick(100,100,true,stack);
        assertNull(p.tick(6100,6100,true,stack));
        assertNull(p.tick(6350,16350,true,stack));
        for (int i=1;i<=21;i++) assertNull(p.tick(6350+i*250,16350+i*250,true,stack));
        assertNull(p.tick(11850,21850,false,stack));
        for (int i=1;i<=21;i++) assertNull(p.tick(11850+i*250,21850+i*250,true,stack));
        assertNotNull(p.tick(17350,27350,true,stack));
        assertNull(p.tick(17600,27600,true,stack));
    }

    @Test void sessionBoundary() {
        ActivityState state = new ActivityState();
        assertFalse(state.active());
        state.activity(1,10);
        state.activity(1,20);
        state.activity(-1,30);
        assertTrue(state.active());
        state.working(true,35);
        state.activity(-1,40);
        assertTrue(state.active());
        state.working(false,50);
        assertFalse(state.active());
        state.activity(1,1800050);
        assertTrue(state.takeRotation());
        assertFalse(state.takeRotation());
    }
}
