package org.java_websocket.example;

import java.net.URI;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.extensions.IExtension;
import org.java_websocket.extensions.permessage_deflate.PerMessageDeflateExtension;
import org.java_websocket.handshake.ServerHandshake;

/**
 * Non-interactive counterpart of {@link AutobahnClientTest}: runs every case of a fuzzingserver on
 * localhost:9001 and writes the reports. Used by the CI.
 */
public class AutobahnClientRunner extends WebSocketClient {

  private final CountDownLatch done = new CountDownLatch(1);
  private String lastMessage;

  private AutobahnClientRunner(String path, Draft_6455 draft) {
    super(URI.create("ws://127.0.0.1:9001/" + path), draft);
  }

  @Override
  public void onOpen(ServerHandshake handshake) {
  }

  @Override
  public void onMessage(String message) {
    lastMessage = message;
    send(message);
  }

  @Override
  public void onMessage(ByteBuffer blob) {
    send(blob);
  }

  @Override
  public void onClose(int code, String reason, boolean remote) {
    done.countDown();
  }

  @Override
  public void onError(Exception ex) {
    ex.printStackTrace();
  }

  private static String run(String path) throws InterruptedException {
    PerMessageDeflateExtension deflate = new PerMessageDeflateExtension();
    deflate.setThreshold(0);
    // Same frame limit as the other Autobahn test programs
    AutobahnClientRunner client = new AutobahnClientRunner(path,
        new Draft_6455(Collections.<IExtension>singletonList(deflate), 32 * 1024 * 1024));
    client.setConnectionLostTimeout(0);
    client.connect();
    if (!client.done.await(300, TimeUnit.SECONDS)) {
      System.out.println("Timeout: " + path);
      client.close();
    }
    return client.lastMessage;
  }

  public static void main(String[] args) throws InterruptedException {
    int cases = Integer.parseInt(run("getCaseCount"));
    System.out.println("Running " + cases + " cases");
    for (int i = 1; i <= cases; i++) {
      run("runCase?case=" + i + "&agent=Java-WebSocket");
    }
    run("updateReports?agent=Java-WebSocket");
    System.exit(0);
  }
}
