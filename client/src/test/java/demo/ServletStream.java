package demo;

import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
public class ServletStream {
    @GetMapping(value="/stream",produces="text/event-stream")
    SseEmitter stream() throws Exception {
        SseEmitter emitter = new SseEmitter(10000L);
        emitter.send("PRIVATE_FIRST");
        new Thread(() -> {
            try {
                Thread.sleep(2200);
                emitter.send("PRIVATE_LAST");
                emitter.complete();
            } catch (Exception e) { emitter.completeWithError(e); }
        }).start();
        return emitter;
    }
}
