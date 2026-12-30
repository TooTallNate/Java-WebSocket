/*
 * Copyright (c) 2010-2020 Nathan Rajlich
 *
 *  Permission is hereby granted, free of charge, to any person
 *  obtaining a copy of this software and associated documentation
 *  files (the "Software"), to deal in the Software without
 *  restriction, including without limitation the rights to use,
 *  copy, modify, merge, publish, distribute, sublicense, and/or sell
 *  copies of the Software, and to permit persons to whom the
 *  Software is furnished to do so, subject to the following
 *  conditions:
 *
 *  The above copyright notice and this permission notice shall be
 *  included in all copies or substantial portions of the Software.
 *
 *  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
 *  EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES
 *  OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 *  NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT
 *  HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 *  WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
 *  FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR
 *  OTHER DEALINGS IN THE SOFTWARE.
 */

package org.java_websocket.issues;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.SocketFactory;
import org.java_websocket.WebSocket;
import org.java_websocket.client.DnsResolver;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.drafts.Draft;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.exceptions.InvalidHandshakeException;
import org.java_websocket.framing.CloseFrame;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.handshake.Handshakedata;
import org.java_websocket.handshake.ServerHandshake;
import org.java_websocket.server.WebSocketServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
public class Issue347Test {

  /**
   * Accepts TCP connections, but never answers the handshake
   */
  private ServerSocket silentServer;

  @BeforeEach
  public void startSilentServer() throws IOException {
    silentServer = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    silentServer.setSoTimeout(10000);
  }

  @AfterEach
  public void stopSilentServer() throws IOException {
    silentServer.close();
  }

  @Test
  public void closeWhileWaitingForTheHandshakeResponse() throws Exception {
    RecordingClient client = new RecordingClient("ws", silentServer.getLocalPort());
    client.connect();
    try (Socket accepted = silentServer.accept()) {
      awaitHandshakeRequest(accepted);
      client.close();
      client.assertClosedWithoutOpening(CloseFrame.NEVER_CONNECTED, "");
      assertClosedByPeer(accepted);
    }
  }

  @Test
  public void closeWithCodeWhileWaitingForTheHandshakeResponse() throws Exception {
    RecordingClient client = new RecordingClient("ws", silentServer.getLocalPort());
    client.connect();
    try (Socket accepted = silentServer.accept()) {
      awaitHandshakeRequest(accepted);
      client.close(CloseFrame.GOING_AWAY, "bye");
      client.assertClosedWithoutOpening(CloseFrame.NEVER_CONNECTED, "bye");
      assertClosedByPeer(accepted);
    }
  }

  @Test
  public void closeWhileWaitingForTheTlsHandshake() throws Exception {
    RecordingClient client = new RecordingClient("wss", silentServer.getLocalPort());
    client.connect();
    try (Socket accepted = silentServer.accept()) {
      awaitHandshakeRequest(accepted);
      client.close();
      client.assertClosedWithoutOpening(CloseFrame.NEVER_CONNECTED, "");
      assertClosedByPeer(accepted);
    }
  }

  @Test
  public void closeWhileTheSocketConnects() throws Exception {
    BlockingSocket socket = new BlockingSocket();
    RecordingClient client = new RecordingClient("ws", silentServer.getLocalPort());
    client.setSocketFactory(new SingleSocketFactory(socket));
    client.connect();
    assertTrue(socket.connecting.await(10, TimeUnit.SECONDS));
    client.close();
    client.assertClosedWithoutOpening(CloseFrame.NEVER_CONNECTED, "");
    assertTrue(socket.isClosed());
  }

  @Test
  public void closeConnectionWhileTheSocketConnects() throws Exception {
    BlockingSocket socket = new BlockingSocket();
    RecordingClient client = new RecordingClient("ws", silentServer.getLocalPort());
    client.setSocketFactory(new SingleSocketFactory(socket));
    client.connect();
    assertTrue(socket.connecting.await(10, TimeUnit.SECONDS));
    client.closeConnection(CloseFrame.GOING_AWAY, "bye");
    client.assertClosedWithoutOpening(CloseFrame.GOING_AWAY, "bye");
    assertTrue(socket.isClosed());
  }

  @Test
  public void closeWhileTheHandshakeResponseIsProcessed() throws Exception {
    AcceptingServer server = new AcceptingServer();
    server.start();
    try {
      assertTrue(server.started.await(10, TimeUnit.SECONDS));
      ClosingDraft draft = new ClosingDraft();
      RecordingClient client = new RecordingClient("ws", server.getPort(), draft);
      draft.client.set(client);
      client.connect();
      client.assertClosedWithoutOpening(CloseFrame.NEVER_CONNECTED, "");
    } finally {
      server.stop();
    }
  }

  @Test
  public void closeConnectionWhileTheHandshakeResponseIsChecked() throws Exception {
    AcceptingServer server = new AcceptingServer();
    server.start();
    try {
      assertTrue(server.started.await(10, TimeUnit.SECONDS));
      final AtomicInteger closeCalls = new AtomicInteger();
      RecordingClient client = new RecordingClient("ws", server.getPort()) {
        @Override
        public void onWebsocketHandshakeReceivedAsClient(WebSocket conn, ClientHandshake request,
            ServerHandshake response) {
          closeConnection(CloseFrame.GOING_AWAY, "bye");
        }

        @Override
        public void onClose(int code, String reason, boolean remote) {
          closeCalls.incrementAndGet();
          super.onClose(code, reason, remote);
        }
      };
      client.connect();
      client.assertClosedWithoutOpening(CloseFrame.GOING_AWAY, "bye");
      assertEquals(1, closeCalls.get());
    } finally {
      server.stop();
    }
  }

  @Test
  public void closeConnectionWhileTheHandshakeIsSentStopsTheWriteThread() throws Exception {
    Set<Thread> threadsBefore = Thread.getAllStackTraces().keySet();
    final CountDownLatch sending = new CountDownLatch(1);
    final CountDownLatch closing = new CountDownLatch(1);
    final CountDownLatch requestReceived = new CountDownLatch(1);
    final RecordingClient client = new RecordingClient("ws", silentServer.getLocalPort()) {
      @Override
      public void onWebsocketHandshakeSentAsClient(WebSocket conn, ClientHandshake request) {
        sending.countDown();
        awaitLatch(closing);
      }

      @Override
      public void onClose(int code, String reason, boolean remote) {
        closing.countDown();
        awaitLatch(requestReceived);
        super.onClose(code, reason, remote);
      }
    };
    client.connect();
    assertTrue(sending.await(10, TimeUnit.SECONDS));
    Thread closer = new Thread(new Runnable() {
      @Override
      public void run() {
        client.closeConnection(CloseFrame.GOING_AWAY, "bye");
      }
    });
    closer.start();
    try (Socket accepted = silentServer.accept()) {
      awaitHandshakeRequest(accepted);
      requestReceived.countDown();
      client.assertClosedWithoutOpening(CloseFrame.GOING_AWAY, "bye");
    }
    closer.join();
    for (Thread thread : Thread.getAllStackTraces().keySet()) {
      if (thread.getName().startsWith("WebSocketWriteThread") && !threadsBefore.contains(thread)) {
        thread.join(5000);
        assertFalse(thread.isAlive(), "The write thread is still running");
      }
    }
  }

  @Test
  public void closeWhileTheHostIsResolved() throws Exception {
    BlockingDnsResolver resolver = new BlockingDnsResolver();
    RecordingClient client = new RecordingClient("ws", silentServer.getLocalPort());
    client.setDnsResolver(resolver);
    client.connect();
    assertTrue(resolver.resolving.await(10, TimeUnit.SECONDS));
    client.close();
    resolver.proceed.countDown();
    client.assertClosedWithoutOpening(CloseFrame.NEVER_CONNECTED, "");
    assertNoConnection();
  }

  @Test
  public void closeConnectionWhileTheHostIsResolved() throws Exception {
    BlockingDnsResolver resolver = new BlockingDnsResolver();
    RecordingClient client = new RecordingClient("ws", silentServer.getLocalPort());
    client.setDnsResolver(resolver);
    client.connect();
    assertTrue(resolver.resolving.await(10, TimeUnit.SECONDS));
    client.closeConnection(CloseFrame.GOING_AWAY, "bye");
    resolver.proceed.countDown();
    client.assertClosedWithoutOpening(CloseFrame.GOING_AWAY, "bye");
    assertNoConnection();
  }

  @Test
  public void closeBeforeConnectDoesNotPreventConnecting() throws Exception {
    AcceptingServer server = new AcceptingServer();
    server.start();
    try {
      assertTrue(server.started.await(10, TimeUnit.SECONDS));
      RecordingClient client = new RecordingClient("ws", server.getPort());
      client.close();
      assertTrue(client.connectBlocking(10, TimeUnit.SECONDS));
      client.closeBlocking();
      assertEquals(CloseFrame.NORMAL, client.closeCode);
    } finally {
      server.stop();
    }
  }

  @Test
  public void closeWhileConnectingThroughAHttpProxy() throws Exception {
    RecordingClient client = new RecordingClient("ws", 80);
    client.setProxy(new Proxy(Proxy.Type.HTTP, silentServer.getLocalSocketAddress()));
    client.connect();
    try (Socket accepted = silentServer.accept()) {
      awaitHandshakeRequest(accepted);
      client.close();
      accepted.getOutputStream()
          .write("HTTP/1.1 200 OK\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
      client.assertClosedWithoutOpening(CloseFrame.NEVER_CONNECTED, "");
      assertClosedByPeer(accepted);
    }
  }

  @Test
  public void closeWhenTheClientRunsOnAnotherThread() throws Exception {
    AcceptingServer server = new AcceptingServer();
    server.start();
    try {
      assertTrue(server.started.await(10, TimeUnit.SECONDS));
      final CountDownLatch open = new CountDownLatch(1);
      RecordingClient client = new RecordingClient("ws", server.getPort()) {
        @Override
        public void onOpen(ServerHandshake handshake) {
          open.countDown();
        }
      };
      new Thread(client).start();
      assertTrue(open.await(10, TimeUnit.SECONDS));
      client.close();
      assertTrue(client.closed.await(10, TimeUnit.SECONDS));
      assertEquals(CloseFrame.NORMAL, client.closeCode);
    } finally {
      server.stop();
    }
  }

  @Test
  public void lateCloseDoesNotAffectTheNextConnection() throws Exception {
    AcceptingServer server = new AcceptingServer();
    server.start();
    try {
      assertTrue(server.started.await(10, TimeUnit.SECONDS));
      final CountDownLatch reconnected = new CountDownLatch(1);
      final CountDownLatch closedAgain = new CountDownLatch(2);
      final RecordingClient client = new RecordingClient("ws", server.getPort()) {
        @Override
        public void onClose(int code, String reason, boolean remote) {
          super.onClose(code, reason, remote);
          closedAgain.countDown();
        }
      };
      final Thread closer = new Thread(new Runnable() {
        @Override
        public void run() {
          client.close();
        }
      });
      BlockingSocket socket = new BlockingSocket() {
        @Override
        public void close() throws IOException {
          super.close();
          if (Thread.currentThread() == closer) {
            awaitLatch(reconnected);
          }
        }
      };
      client.setSocketFactory(new SingleSocketFactory(socket));
      client.connect();
      assertTrue(socket.connecting.await(10, TimeUnit.SECONDS));
      closer.start();
      assertTrue(client.closed.await(10, TimeUnit.SECONDS));
      client.setSocketFactory(new SingleSocketFactory(new Socket()));
      assertTrue(client.reconnectBlocking());
      reconnected.countDown();
      closer.join();
      assertFalse(closedAgain.await(300, TimeUnit.MILLISECONDS));
      assertTrue(client.isOpen());
      client.closeBlocking();
    } finally {
      server.stop();
    }
  }

  @Test
  public void waitingCloseDoesNotAffectTheNextConnection() throws Exception {
    AcceptingServer server = new AcceptingServer();
    server.start();
    try {
      assertTrue(server.started.await(10, TimeUnit.SECONDS));
      final RecordingClient client = new RecordingClient("ws", server.getPort());
      assertTrue(client.connectBlocking());
      client.closeBlocking();
      Thread closer = new Thread(new Runnable() {
        @Override
        public void run() {
          client.close();
        }
      });
      synchronized (client.getConnection()) {
        closer.start();
        while (closer.getState() != Thread.State.BLOCKED) {
          Thread.sleep(1);
        }
        assertTrue(client.reconnectBlocking());
      }
      closer.join();
      assertTrue(client.isOpen());
      client.closeBlocking();
    } finally {
      server.stop();
    }
  }

  @Test
  public void reconnectWhileTheHostIsResolved() throws Exception {
    AcceptingServer server = new AcceptingServer();
    server.start();
    try {
      assertTrue(server.started.await(10, TimeUnit.SECONDS));
      final BlockingDnsResolver resolver = new BlockingDnsResolver();
      final RecordingClient client = new RecordingClient("ws", server.getPort());
      client.setDnsResolver(resolver);
      client.connect();
      assertTrue(resolver.resolving.await(10, TimeUnit.SECONDS));
      Thread release = new Thread(new Runnable() {
        @Override
        public void run() {
          while (!client.isClosing()) {
            Thread.yield();
          }
          resolver.proceed.countDown();
        }
      });
      release.setDaemon(true);
      release.start();
      assertTrue(client.reconnectBlocking());
      assertEquals(1, client.opened.size());
      client.closeBlocking();
    } finally {
      server.stop();
    }
  }

  private static void awaitLatch(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private void assertNoConnection() throws IOException {
    silentServer.setSoTimeout(300);
    try (Socket ignored = silentServer.accept()) {
      throw new AssertionError("The client connected after it was closed");
    } catch (SocketTimeoutException e) {
      // expected
    }
  }

  private static void awaitHandshakeRequest(Socket accepted) throws IOException {
    accepted.setSoTimeout(10000);
    assertTrue(accepted.getInputStream().read() != -1);
  }

  private static void assertClosedByPeer(Socket accepted) throws IOException {
    InputStream in = accepted.getInputStream();
    try {
      while (in.read() != -1) {
        // skip the rest of the request
      }
    } catch (SocketTimeoutException e) {
      throw new AssertionError("The client left its socket open", e);
    } catch (SocketException e) {
      // a reset also means that the socket was closed
    }
  }

  private static class RecordingClient extends WebSocketClient {

    final CountDownLatch closed = new CountDownLatch(1);
    final List<Exception> errors = new CopyOnWriteArrayList<>();
    final List<ServerHandshake> opened = new CopyOnWriteArrayList<>();
    final List<Thread> threads = new CopyOnWriteArrayList<>();
    volatile int closeCode;
    volatile String closeReason;

    RecordingClient(String scheme, int port) {
      this(scheme, port, new Draft_6455());
    }

    RecordingClient(String scheme, int port, Draft draft) {
      super(URI.create(scheme + "://" + InetAddress.getLoopbackAddress().getHostAddress() + ":"
          + port), draft);
    }

    @Override
    public void run() {
      threads.add(Thread.currentThread());
      super.run();
    }

    @Override
    public void onOpen(ServerHandshake handshake) {
      opened.add(handshake);
    }

    @Override
    public void onMessage(String message) {
    }

    @Override
    public void onClose(int code, String reason, boolean remote) {
      closeCode = code;
      closeReason = reason;
      closed.countDown();
    }

    @Override
    public void onError(Exception ex) {
      errors.add(ex);
    }

    void assertClosedWithoutOpening(int code, String reason) throws InterruptedException {
      assertTrue(closed.await(5, TimeUnit.SECONDS), "onClose was not called");
      assertEquals(code, closeCode);
      assertEquals(reason, closeReason);
      threads.get(0).join(5000);
      assertFalse(threads.get(0).isAlive(), "The connect thread is still running");
      assertTrue(isClosed());
      assertTrue(opened.isEmpty());
      assertTrue(errors.isEmpty(), "Unexpected errors: " + errors);
    }
  }

  /**
   * Closes the client after the handshake response was parsed, but before it is checked
   */
  private static class ClosingDraft extends Draft_6455 {

    final AtomicReference<WebSocketClient> client;

    ClosingDraft() {
      this(new AtomicReference<WebSocketClient>());
    }

    private ClosingDraft(AtomicReference<WebSocketClient> client) {
      this.client = client;
    }

    @Override
    public Draft copyInstance() {
      return new ClosingDraft(client);
    }

    @Override
    public Handshakedata translateHandshake(ByteBuffer buf) throws InvalidHandshakeException {
      Handshakedata handshake = super.translateHandshake(buf);
      client.get().close();
      return handshake;
    }
  }

  /**
   * A socket whose connect only returns once the socket gets closed
   */
  private static class BlockingSocket extends Socket {

    final CountDownLatch connecting = new CountDownLatch(1);
    private final CountDownLatch closed = new CountDownLatch(1);

    @Override
    public void connect(SocketAddress endpoint, int timeout) throws IOException {
      connecting.countDown();
      awaitLatch(closed);
      throw new SocketException("Socket closed");
    }

    @Override
    public void close() throws IOException {
      super.close();
      closed.countDown();
    }
  }

  private static class SingleSocketFactory extends SocketFactory {

    private final Socket socket;

    SingleSocketFactory(Socket socket) {
      this.socket = socket;
    }

    @Override
    public Socket createSocket() {
      return socket;
    }

    @Override
    public Socket createSocket(String host, int port) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Socket createSocket(String host, int port, InetAddress localHost, int localPort) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Socket createSocket(InetAddress host, int port) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Socket createSocket(InetAddress address, int port, InetAddress localAddress,
        int localPort) {
      throw new UnsupportedOperationException();
    }
  }

  private static class BlockingDnsResolver implements DnsResolver {

    final CountDownLatch resolving = new CountDownLatch(1);
    final CountDownLatch proceed = new CountDownLatch(1);

    @Override
    public InetAddress resolve(URI uri) {
      resolving.countDown();
      awaitLatch(proceed);
      return InetAddress.getLoopbackAddress();
    }
  }

  private static class AcceptingServer extends WebSocketServer {

    final CountDownLatch started = new CountDownLatch(1);

    AcceptingServer() {
      super(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
    }

    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {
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
  }
}
