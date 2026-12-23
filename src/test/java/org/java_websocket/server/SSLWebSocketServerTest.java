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

package org.java_websocket.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.ByteChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.util.Arrays;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import org.java_websocket.SSLEngineChannel;
import org.java_websocket.WebSocket;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.handshake.ServerHandshake;
import org.java_websocket.util.SSLContextUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Runs a wss server against clients whose TLS records arrive split up or glued together, which is
 * what browsers and real networks do.
 */
@Timeout(60)
public class SSLWebSocketServerTest {

  private SSLContext context;
  private EchoServer server;

  @BeforeEach
  public void setUp() throws Exception {
    context = SSLContextUtil.getContext();
  }

  @AfterEach
  public void tearDown() throws Exception {
    if (server != null) {
      server.stop(1000);
    }
  }

  /**
   * chunk: how many bytes are forwarded to the server at once, delay: how long the bytes of the
   * client are collected before they are forwarded
   */
  @ParameterizedTest
  @CsvSource({
      "TLSv1.2, false, 65536, 0", "TLSv1.3, false, 65536, 0",
      "TLSv1.2, true,  65536, 0", "TLSv1.3, true,  65536, 0", // #1500
      "TLSv1.2, false, 65536, 30", "TLSv1.3, false, 65536, 30", // #665, #940, #1418
      "TLSv1.2, true,  65536, 30", "TLSv1.3, true,  65536, 30",
      "TLSv1.2, false, 7, 0", "TLSv1.3, false, 7, 0",
      "TLSv1.2, true,  7, 0", "TLSv1.3, true,  7, 0"
  })
  public void testEcho(String protocol, boolean clientAuth, int chunk, int delay)
      throws Exception {
    startServer(protocol, clientAuth, delay);
    byte[] big = new byte[chunk < 100 ? 20_000 : 1_000_000];
    new Random(42).nextBytes(big);
    try (Proxy proxy = new Proxy(server.getPort(), chunk, delay)) {
      for (int i = 0; i < 5; i++) { // reconnects, see #385, #986 and #1086
        TestClient client = connect(proxy.getPort());
        client.send(new byte[]{1, 2, 3});
        client.send(big);
        assertEquals(ByteBuffer.wrap(new byte[]{1, 2, 3}), client.next());
        assertEquals(ByteBuffer.wrap(big), client.next());
        client.closeBlocking();
        assertEquals(1000, client.closeCode);
      }
    }
  }

  /**
   * #896: a client which never starts the handshake must not keep the selector spinning
   */
  @Test
  public void testSilentClientDoesNotBurnCpu() throws Exception {
    startServer("TLSv1.2", false, 0);
    try (Socket ignored = new Socket(InetAddress.getLoopbackAddress(), server.getPort())) {
      Thread.sleep(200);
      ThreadMXBean threads = ManagementFactory.getThreadMXBean();
      long before = threads.getThreadCpuTime(server.selectorThread.getId());
      Thread.sleep(1000);
      long used = threads.getThreadCpuTime(server.selectorThread.getId()) - before;
      assertTrue(used < TimeUnit.MILLISECONDS.toNanos(300), "selector used " + used + "ns");
    }
  }

  @Test
  public void testBrokenClientsDoNotAffectOthers() throws Exception {
    startServer("TLSv1.2", false, 0);
    TestClient client = connect(server.getPort());
    for (int i = 0; i < 20; i++) {
      try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.getPort())) {
        socket.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".getBytes("US-ASCII"));
        socket.setSoTimeout(5000);
        InputStream in = socket.getInputStream();
        try {
          while (in.read() != -1) {
            // wait until the server drops us
          }
        } catch (SocketTimeoutException e) {
          throw e;
        } catch (IOException e) {
          // a reset is fine as well
        }
      }
    }
    client.send(new byte[]{1});
    assertEquals(ByteBuffer.wrap(new byte[]{1}), client.next());
    client.closeBlocking();
  }

  /**
   * The socket buffers run full, everything including the close frame still has to arrive
   */
  @Test
  public void testSlowReaderGetsEverything() throws Exception {
    startServer("TLSv1.3", false, 0);
    final CountDownLatch resume = new CountDownLatch(1);
    TestClient client = new TestClient(server.getPort()) {
      @Override
      public void onMessage(ByteBuffer bytes) {
        try {
          resume.await();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
        super.onMessage(bytes);
      }
    };
    assertTrue(client.connectBlocking(10, TimeUnit.SECONDS));
    WebSocket conn = server.opened.poll(10, TimeUnit.SECONDS);
    int count = 40;
    for (int i = 0; i < count; i++) {
      byte[] data = new byte[500_000];
      Arrays.fill(data, (byte) i);
      conn.send(data);
    }
    conn.close(4000, "done");
    Thread.sleep(500);
    resume.countDown();
    for (int i = 0; i < count; i++) {
      ByteBuffer data = client.next();
      assertEquals(500_000, data.remaining());
      assertEquals((byte) i, data.get(499_999));
    }
    assertTrue(client.closed.await(10, TimeUnit.SECONDS));
    assertEquals(4000, client.closeCode);
  }

  /**
   * The connections are spread over several threads. All of them have to get their own data in the
   * right order, and all of them have to be closed when the server stops.
   */
  @ParameterizedTest
  @ValueSource(strings = {"ws", "wss"})
  public void testManyClients(String scheme) throws Exception {
    Set<Thread> before = Thread.getAllStackTraces().keySet();
    server = new EchoServer();
    if (scheme.equals("wss")) {
      server.setWebSocketFactory(new DefaultSSLWebSocketServerFactory(context));
    }
    server.start();
    assertTrue(server.started.await(10, TimeUnit.SECONDS));
    TestClient[] clients = new TestClient[40];
    for (int i = 0; i < clients.length; i++) {
      clients[i] = new TestClient(scheme, server.getPort());
      clients[i].connect();
    }
    for (TestClient client : clients) {
      assertTrue(client.opened.await(20, TimeUnit.SECONDS), "connection hangs");
    }
    int count = 200;
    for (int n = 0; n < count; n++) {
      for (int i = 0; i < clients.length; i++) {
        clients[i].send(message(i, n));
      }
    }
    for (int i = 0; i < clients.length; i++) {
      for (int n = 0; n < count; n++) {
        assertEquals(ByteBuffer.wrap(message(i, n)), clients[i].next());
      }
    }
    server.stop(10_000);
    assertFalse(server.selectorThread.isAlive());
    for (TestClient client : clients) {
      assertTrue(client.closed.await(10, TimeUnit.SECONDS));
      assertEquals(1001, client.closeCode);
    }
    for (Thread thread : Thread.getAllStackTraces().keySet()) {
      assertFalse(thread.getName().startsWith("WebSocketSelector-") && !before.contains(thread),
          "still running: " + thread);
    }
  }

  private static byte[] message(int client, int number) {
    byte[] message = new byte[number % 50 == 0 ? 40_000 : 20 + number];
    Arrays.fill(message, (byte) number);
    message[0] = (byte) client;
    return message;
  }

  /**
   * A client has to complete the handshake in time, no matter if it is silent, sends its data byte
   * by byte or stops after the TLS handshake. An open connection is not affected.
   */
  @ParameterizedTest
  @ValueSource(strings = {"ws silent", "ws slow", "wss silent", "wss after tls"})
  public void testHandshakeTimeout(String mode) throws Exception {
    server = new EchoServer();
    server.setHandshakeTimeout(1);
    if (mode.startsWith("wss")) {
      server.setWebSocketFactory(new DefaultSSLWebSocketServerFactory(context));
    }
    server.start();
    assertTrue(server.started.await(10, TimeUnit.SECONDS));
    TestClient open = null;
    if (mode.startsWith("wss")) {
      open = connect(server.getPort());
    }
    InetAddress localhost = InetAddress.getLoopbackAddress();
    long start = System.nanoTime();
    try (Socket socket = mode.equals("wss after tls")
        ? context.getSocketFactory().createSocket(localhost, server.getPort())
        : new Socket(localhost, server.getPort())) {
      if (socket instanceof SSLSocket) {
        ((SSLSocket) socket).startHandshake();
      }
      socket.setSoTimeout(100);
      boolean closed = false;
      while (!closed && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10)) {
        try {
          if (mode.equals("ws slow")) {
            socket.getOutputStream().write('G');
          }
          closed = socket.getInputStream().read() == -1;
        } catch (SocketTimeoutException e) {
          // still open
        } catch (IOException e) {
          closed = true;
        }
      }
      long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
      assertTrue(closed, "connection was not closed");
      assertTrue(millis >= 900 && millis < 5000, "closed after " + millis + "ms");
    }
    if (open != null) {
      open.send(new byte[]{1});
      assertEquals(ByteBuffer.wrap(new byte[]{1}), open.next());
      open.closeBlocking();
    }
  }

  /**
   * #424: the engine of Android 5 reports OK instead of BUFFER_UNDERFLOW
   */
  @Test
  public void testEngineWhichNeverReportsUnderflow() throws Exception {
    server = new EchoServer();
    server.setWebSocketFactory(new DefaultSSLWebSocketServerFactory(context) {
      @Override
      public ByteChannel wrapChannel(SocketChannel channel, SelectionKey key) throws IOException {
        SSLEngine engine = sslcontext.createSSLEngine();
        engine.setUseClientMode(false);
        return new SSLEngineChannel(channel, new NoUnderflowEngine(engine), exec, key);
      }
    });
    server.start();
    assertTrue(server.started.await(10, TimeUnit.SECONDS));
    try (Proxy proxy = new Proxy(server.getPort(), 7, 0)) {
      TestClient client = connect(proxy.getPort());
      client.send(new byte[1000]);
      assertEquals(ByteBuffer.wrap(new byte[1000]), client.next());
      client.closeBlocking();
    }
  }

  private void startServer(String protocol, boolean clientAuth, final int taskDelay)
      throws Exception {
    SSLParameters parameters = new SSLParameters();
    parameters.setProtocols(new String[]{protocol});
    parameters.setNeedClientAuth(clientAuth);
    server = new EchoServer();
    server.setWebSocketFactory(new SSLParametersWebSocketServerFactory(context,
        new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<Runnable>()) {
          @Override
          protected void beforeExecute(Thread t, Runnable r) {
            try {
              Thread.sleep(taskDelay); // the remaining handshake data arrives in the meantime
            } catch (InterruptedException e) {
              t.interrupt();
            }
          }
        }, parameters));
    server.start();
    assertTrue(server.started.await(10, TimeUnit.SECONDS));
  }

  private TestClient connect(int port) throws Exception {
    TestClient client = new TestClient(port);
    assertTrue(client.connectBlocking(10, TimeUnit.SECONDS), "connection hangs");
    return client;
  }

  private class TestClient extends WebSocketClient {

    final BlockingQueue<ByteBuffer> messages = new LinkedBlockingQueue<>();
    final CountDownLatch opened = new CountDownLatch(1);
    final CountDownLatch closed = new CountDownLatch(1);
    volatile int closeCode;

    TestClient(int port) {
      this("wss", port);
    }

    TestClient(String scheme, int port) {
      super(URI.create(scheme + "://localhost:" + port));
      if (scheme.equals("wss")) {
        setSocketFactory(context.getSocketFactory());
      }
    }

    ByteBuffer next() throws InterruptedException {
      ByteBuffer message = messages.poll(15, TimeUnit.SECONDS);
      assertNotNull(message, "no message received");
      return message;
    }

    @Override
    public void onOpen(ServerHandshake handshake) {
      opened.countDown();
    }

    @Override
    public void onMessage(String message) {
    }

    @Override
    public void onMessage(ByteBuffer bytes) {
      messages.add(bytes);
    }

    @Override
    public void onClose(int code, String reason, boolean remote) {
      closeCode = code;
      closed.countDown();
    }

    @Override
    public void onError(Exception ex) {
    }
  }

  private static class EchoServer extends WebSocketServer {

    final CountDownLatch started = new CountDownLatch(1);
    final BlockingQueue<WebSocket> opened = new LinkedBlockingQueue<>();
    volatile Thread selectorThread;

    EchoServer() {
      super(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
    }

    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {
      opened.add(conn);
    }

    @Override
    public void onClose(WebSocket conn, int code, String reason, boolean remote) {
    }

    @Override
    public void onMessage(WebSocket conn, String message) {
    }

    @Override
    public void onMessage(WebSocket conn, ByteBuffer message) {
      conn.send(message);
    }

    @Override
    public void onError(WebSocket conn, Exception ex) {
    }

    @Override
    public void onStart() {
      selectorThread = Thread.currentThread();
      started.countDown();
    }
  }

  private static class NoUnderflowEngine extends SSLEngine {

    private final SSLEngine engine;

    NoUnderflowEngine(SSLEngine engine) {
      this.engine = engine;
    }

    @Override
    public SSLEngineResult wrap(ByteBuffer[] srcs, int offset, int length, ByteBuffer dst)
        throws SSLException {
      return engine.wrap(srcs, offset, length, dst);
    }

    @Override
    public SSLEngineResult unwrap(ByteBuffer src, ByteBuffer[] dsts, int offset, int length)
        throws SSLException {
      SSLEngineResult result = engine.unwrap(src, dsts, offset, length);
      return result.getStatus() != SSLEngineResult.Status.BUFFER_UNDERFLOW ? result
          : new SSLEngineResult(SSLEngineResult.Status.OK, result.getHandshakeStatus(), 0, 0);
    }

    @Override
    public Runnable getDelegatedTask() {
      return engine.getDelegatedTask();
    }

    @Override
    public void closeInbound() throws SSLException {
      engine.closeInbound();
    }

    @Override
    public boolean isInboundDone() {
      return engine.isInboundDone();
    }

    @Override
    public void closeOutbound() {
      engine.closeOutbound();
    }

    @Override
    public boolean isOutboundDone() {
      return engine.isOutboundDone();
    }

    @Override
    public String[] getSupportedCipherSuites() {
      return engine.getSupportedCipherSuites();
    }

    @Override
    public String[] getEnabledCipherSuites() {
      return engine.getEnabledCipherSuites();
    }

    @Override
    public void setEnabledCipherSuites(String[] a0) {
      engine.setEnabledCipherSuites(a0);
    }

    @Override
    public String[] getSupportedProtocols() {
      return engine.getSupportedProtocols();
    }

    @Override
    public String[] getEnabledProtocols() {
      return engine.getEnabledProtocols();
    }

    @Override
    public void setEnabledProtocols(String[] a0) {
      engine.setEnabledProtocols(a0);
    }

    @Override
    public SSLSession getSession() {
      return engine.getSession();
    }

    @Override
    public void beginHandshake() throws SSLException {
      engine.beginHandshake();
    }

    @Override
    public SSLEngineResult.HandshakeStatus getHandshakeStatus() {
      return engine.getHandshakeStatus();
    }

    @Override
    public void setUseClientMode(boolean a0) {
      engine.setUseClientMode(a0);
    }

    @Override
    public boolean getUseClientMode() {
      return engine.getUseClientMode();
    }

    @Override
    public void setNeedClientAuth(boolean a0) {
      engine.setNeedClientAuth(a0);
    }

    @Override
    public boolean getNeedClientAuth() {
      return engine.getNeedClientAuth();
    }

    @Override
    public void setWantClientAuth(boolean a0) {
      engine.setWantClientAuth(a0);
    }

    @Override
    public boolean getWantClientAuth() {
      return engine.getWantClientAuth();
    }

    @Override
    public void setEnableSessionCreation(boolean a0) {
      engine.setEnableSessionCreation(a0);
    }

    @Override
    public boolean getEnableSessionCreation() {
      return engine.getEnableSessionCreation();
    }
  }

  /**
   * Forwards everything to the server, but regroups what the client sends
   */
  private static class Proxy implements AutoCloseable {

    private final ServerSocket listener;
    private final int target;
    private final int chunk;
    private final int delay;

    Proxy(int target, int chunk, int delay) throws IOException {
      this.listener = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
      this.target = target;
      this.chunk = chunk;
      this.delay = delay;
      daemon(this::accept);
    }

    int getPort() {
      return listener.getLocalPort();
    }

    private static void daemon(Runnable runnable) {
      Thread thread = new Thread(runnable);
      thread.setDaemon(true);
      thread.start();
    }

    private void accept() {
      try {
        while (true) {
          Socket client = listener.accept();
          Socket upstream = new Socket(InetAddress.getLoopbackAddress(), target);
          upstream.setTcpNoDelay(true);
          daemon(() -> pump(client, upstream, chunk, delay));
          daemon(() -> pump(upstream, client, 65536, 0));
        }
      } catch (IOException e) {
        // closed
      }
    }

    private static void pump(Socket from, Socket to, int chunk, int delay) {
      byte[] buffer = new byte[65536];
      try (Socket source = from; Socket sink = to) {
        InputStream in = source.getInputStream();
        OutputStream out = sink.getOutputStream();
        int read;
        while ((read = in.read(buffer)) != -1) {
          if (delay > 0) {
            Thread.sleep(delay);
            while (in.available() > 0 && read < buffer.length) {
              read += in.read(buffer, read, buffer.length - read);
            }
          }
          for (int i = 0; i < read; i += chunk) {
            out.write(buffer, i, Math.min(chunk, read - i));
          }
        }
      } catch (IOException | InterruptedException e) {
        // connection is gone
      }
    }

    @Override
    public void close() throws IOException {
      listener.close();
    }
  }
}
