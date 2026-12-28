package com.frostwire.icebase;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AdapterTest {
    @Test void oneLongCollectionDoesNotMakeARequestStick() {
        Config config = new Config(Icebase.configure().server(true));
        assertEquals(30000,config.requestThreshold);
        Requests requests = new Requests(config);
        List<String> reports = new ArrayList<>();
        ServerEvents events = new ServerEvents(new Wire(config),reports::add);
        Requests.Call call = requests.begin(() -> false);
        long resumed = call.start + 45000;
        requests.resume(resumed);
        for (int i=0;i<4;i++) requests.sample(resumed+i*300,events);
        requests.end(call,false);
        assertTrue(reports.isEmpty());
    }

    @Test void countsAndWrappedFailures() {
        Requests requests = new Requests(new Config(Icebase.configure().server(true)));
        ServletCall call = new ServletCall(requests, () -> { throw new AssertionError(); },
            () -> null, () -> null, () -> false, () -> null, () -> 503);
        call.finish(null);
        Json first = new Json(), second = new Json();
        requests.beat(first);
        requests.beat(second);
        assertEquals("{\"requests\":1,\"failed_requests\":1,\"stuck_requests\":0}",first.toString());
        assertEquals("{\"requests\":0,\"failed_requests\":0,\"stuck_requests\":0}",second.toString());

        SeenFailures seen = new SeenFailures();
        Exception cause = new IllegalArgumentException();
        assertFalse(seen.duplicate(new RuntimeException(cause)));
        assertTrue(seen.duplicate(cause));
        assertTrue(seen.duplicate(new Exception(cause)));
        assertFalse(seen.duplicate(new IllegalArgumentException()));
    }

    @Test void optionalApisCanBeMissing() {
        Icebase.watchServer(new Object());
        Icebase.watchPool(null);
        Icebase.watchEventLoop(null);
        assertFalse(new Config(Icebase.configure().server(false)).server);
    }
}
