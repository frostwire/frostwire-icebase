package demo;

import com.frostwire.icebase.Icebase;
import java.net.URI;
import java.net.http.*;
import java.util.concurrent.Callable;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@EnableAutoConfiguration
@RestController
public class Site {
    @GetMapping("/broken") String broken() { throw new ArithmeticException("PRIVATE_MESSAGE"); }
    @GetMapping("/handled") String handled() { throw new IllegalStateException("PRIVATE_MESSAGE"); }
    @GetMapping("/reject") String reject() { throw new IllegalArgumentException("PRIVATE_MESSAGE"); }
    @GetMapping("/validate") String validate(@RequestParam("i") int i) { return "ok"; }
    @GetMapping("/denied") String denied() { throw new ResponseStatusException(403,null,null); }
    @ResponseStatus(HttpStatus.BAD_REQUEST) static class Invalid extends RuntimeException {}
    @GetMapping("/invalid") String invalid() { throw new Invalid(); }
    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<String> error(IllegalStateException e) { return ResponseEntity.status(500).body("error"); }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<String> bad(IllegalArgumentException e) { return ResponseEntity.status(400).body("bad"); }
    @ExceptionHandler(java.io.IOException.class)
    ResponseEntity<String> disconnect(java.io.IOException e) { return ResponseEntity.status(500).body("gone"); }
    @GetMapping("/gone") String gone() throws java.io.IOException { throw new java.io.IOException("Broken pipe"); }
    @GetMapping("/plain") ResponseEntity<String> plain() { return ResponseEntity.status(503).body("busy"); }
    @GetMapping("/asyncBad") Callable<String> asyncBad() { return () -> { throw new Invalid(); }; }
    @GetMapping("/async") Callable<String> async() { return () -> { throw new UnsupportedOperationException(); }; }
    public static class Form {
        private int amount;
        public void setAmount(int amount) { this.amount = amount; }
        public int getAmount() { return amount; }
    }

    @InitBinder("form")
    void binder(org.springframework.web.bind.WebDataBinder binder) {
        binder.addValidators(new org.springframework.validation.Validator() {
            public boolean supports(Class<?> type) { return type == Form.class; }
            public void validate(Object target, org.springframework.validation.Errors errors) {
                if (((Form)target).amount <= 0) errors.rejectValue("amount","PRIVATE_INVALID");
            }
        });
    }

    @GetMapping("/form") String form(@org.springframework.validation.annotation.Validated
                                     @ModelAttribute("form") Form form) { return "ok"; }
    @GetMapping("/slow") String slow() throws Exception {
        if (Boolean.getBoolean("spring.threads.virtual.enabled") &&
                !(boolean)Thread.class.getMethod("isVirtual").invoke(Thread.currentThread())) throw new AssertionError();
        Thread.sleep(2300);
        return "ok";
    }

    static void check(HttpClient client,int port,String path,int expected) throws Exception {
        var request = java.net.http.HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/"+path+"?i=PRIVATE_QUERY"))
            .header("X-Test","PRIVATE_HEADER").header("Accept",path.equals("stream") ? "text/event-stream" : "*/*").build();
        var result = client.send(request,HttpResponse.BodyHandlers.ofInputStream());
        try (var in = result.body()) {
            String body = new String(in.readNBytes(65536),java.nio.charset.StandardCharsets.UTF_8);
            if (path.equals("stream") && !(body.contains("PRIVATE_FIRST") && body.contains("PRIVATE_LAST")))
                throw new AssertionError("missing SSE events");
        }
        if (result.statusCode()!=expected) throw new AssertionError(path+" "+result.statusCode());
    }

    public static void main(String[] args) {
        try {
            String name = args[0];
            int port;
            var client = HttpClient.newHttpClient();
            if (name.startsWith("war")) port = (int)Class.forName("demo.War").getMethod("start",boolean.class)
                .invoke(null,name.equals("warFirst"));
            else {
                Class<?> stream = Class.forName(name.equals("flux") ? "demo.FluxStream" : "demo.ServletStream");
                var context = new SpringApplication(Site.class,stream).run("--server.port=0","--server.address=127.0.0.1");
                port = context.getEnvironment().getRequiredProperty("local.server.port",Integer.class);
                if (name.equals("three")) Class.forName("demo.Handshake")
                    .getMethod("check",Object.class,HttpClient.class,int.class).invoke(null,context,client,port);
            }
            Icebase.setEnabled(true);
            check(client,port,"validate",400);
            check(client,port,"form",400);
            check(client,port,"PRIVATE_PATH",404);
            check(client,port,"invalid",400);
            check(client,port,"denied",403);
            check(client,port,"reject",400);
            check(client,port,"handled",500);
            check(client,port,"broken",500);
            check(client,port,"gone",500);
            check(client,port,"plain",503);
            if (!name.equals("flux")) {
                check(client,port,"async",500);
                check(client,port,"asyncBad",400);
            }
            check(client,port,"stream",200);
            check(client,port,"slow",200);
            System.exit(0);
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(2);
        }
    }
}
