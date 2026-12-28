package demo;

import jakarta.websocket.server.*;
import java.net.URI;
import java.net.http.*;
import org.springframework.web.context.WebApplicationContext;

@ServerEndpoint("/socket")
public class Handshake {
    @jakarta.websocket.OnMessage public String echo(String value) { return value; }

    public static void check(Object app, HttpClient client, int port) throws Exception {
        var context = ((WebApplicationContext)app).getServletContext();
        var server = (ServerContainer)context.getAttribute(ServerContainer.class.getName());
        server.addEndpoint(Handshake.class);
        var received = new java.util.concurrent.CompletableFuture<String>();
        var socket = client.newWebSocketBuilder().buildAsync(URI.create("ws://127.0.0.1:"+port+"/socket"),
            new WebSocket.Listener() {
                @Override public java.util.concurrent.CompletionStage<?> onText(WebSocket socket,CharSequence text,boolean last) {
                    received.complete(text.toString());
                    return null;
                }
            }).get();
        socket.sendText("PRIVATE_SOCKET",true).get();
        if (!received.get(5,java.util.concurrent.TimeUnit.SECONDS).equals("PRIVATE_SOCKET")) throw new AssertionError();
        socket.sendClose(1000,"").get();
    }
}
