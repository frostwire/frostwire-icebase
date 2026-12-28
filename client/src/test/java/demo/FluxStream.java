package demo;

import java.time.Duration;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.*;

@RestController
public class FluxStream {
    @GetMapping(value="/stream",produces="text/event-stream")
    Flux<String> stream() {
        return Flux.just("PRIVATE_FIRST").concatWith(Mono.delay(Duration.ofMillis(2200)).map(n -> "PRIVATE_LAST"));
    }
}
