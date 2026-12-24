package org.java_websocket.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Collections;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.java_websocket.WebSocket;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.drafts.Draft;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.extensions.permessage_deflate.PerMessageDeflateExtension;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.handshake.ServerHandshake;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Every connection has its own compressor, so broadcasts must not share compressed frames. */
public class BroadcastPerMessageDeflateTest {

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @Timeout(30)
  public void broadcastReachesAllClients(boolean serverNoContextTakeover) throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch opened = new CountDownLatch(2);
    WebSocketServer server = new WebSocketServer(new InetSocketAddress("127.0.0.1", 0), 1,
        Collections.singletonList(createDraft(serverNoContextTakeover))) {
      @Override
      public void onOpen(WebSocket conn, ClientHandshake handshake) {
        // give each connection a different compression history
        conn.send("unicast " + opened.getCount());
        opened.countDown();
      }

      @Override
      public void onClose(WebSocket conn, int code, String reason, boolean remote) {
      }

      @Override
      public void onMessage(WebSocket conn, String message) {
      }

      @Override
      public void onError(WebSocket conn, Exception ex) {
      }

      @Override
      public void onStart() {
        started.countDown();
      }
    };
    server.start();
    try {
      assertTrue(started.await(10, TimeUnit.SECONDS));
      URI uri = new URI("ws://127.0.0.1:" + server.getPort());
      Client first = new Client(uri, createDraft(serverNoContextTakeover));
      Client second = new Client(uri, createDraft(serverNoContextTakeover));
      assertTrue(first.connectBlocking(10, TimeUnit.SECONDS));
      assertTrue(second.connectBlocking(10, TimeUnit.SECONDS));
      assertTrue(opened.await(10, TimeUnit.SECONDS));

      for (int i = 0; i < 3; i++) {
        server.broadcast("broadcast " + i);
      }

      for (Client client : new Client[]{first, second}) {
        assertTrue(client.next().startsWith("unicast "));
        for (int i = 0; i < 3; i++) {
          assertEquals("broadcast " + i, client.next());
        }
      }
    } finally {
      server.stop(1000);
    }
  }

  private static Draft createDraft(boolean serverNoContextTakeover) {
    PerMessageDeflateExtension extension = new PerMessageDeflateExtension();
    extension.setThreshold(0);
    extension.setServerNoContextTakeover(serverNoContextTakeover);
    return new Draft_6455(extension);
  }

  private static class Client extends WebSocketClient {

    private final BlockingQueue<String> events = new LinkedBlockingQueue<>();

    Client(URI uri, Draft draft) {
      super(uri, draft);
    }

    String next() throws InterruptedException {
      return String.valueOf(events.poll(5, TimeUnit.SECONDS));
    }

    @Override
    public void onOpen(ServerHandshake handshake) {
    }

    @Override
    public void onMessage(String message) {
      events.add(message);
    }

    @Override
    public void onClose(int code, String reason, boolean remote) {
      events.add("closed: " + code + " " + reason);
    }

    @Override
    public void onError(Exception ex) {
      events.add("error: " + ex);
    }
  }
}
