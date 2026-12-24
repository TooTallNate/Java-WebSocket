package org.java_websocket.issues;

/*
 * Copyright (c) 2010-2026 Nathan Rajlich
 *
 * Permission is hereby granted, free of charge, to any person
 * obtaining a copy of this software and associated documentation
 * files (the "Software"), to deal in the Software without
 * restriction, including without limitation the rights to use,
 * copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the
 * Software is furnished to do so, subject to the following
 * conditions:
 *
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
 * EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES
 * OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT
 * HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
 * FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR
 * OTHER DEALINGS IN THE SOFTWARE.
 *
 */


import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;
import org.java_websocket.util.SocketUtil;
import org.junit.jupiter.api.Test;

public class Issue1332Test {

  private static final String UPGRADE_REQUEST = "GET / HTTP/1.1\r\nHost: localhost\r\n"
      + "Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\n"
      + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n";
  private static final String INVALID_REQUEST = "GET / HTTP/1.1\r\nHost: localhost\r\n\r\n";

  @Test
  public void serverHeaderIsSentByDefault() throws Exception {
    assertServerHeader(true, "Server: TooTallNate Java-WebSocket");
  }

  @Test
  public void serverHeaderCanBeDisabled() throws Exception {
    assertServerHeader(false, null);
  }

  private void assertServerHeader(boolean send, String expected) throws Exception {
    int port = SocketUtil.getAvailablePort();
    final CountDownLatch started = new CountDownLatch(1);
    WebSocketServer server = new WebSocketServer(new InetSocketAddress(port)) {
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
    };
    if (!send) {
      server.setSendServerHeader(false);
    }
    server.start();
    try {
      started.await();
      assertEquals(expected, readServerHeader(port, UPGRADE_REQUEST, "101"));
      assertEquals(expected, readServerHeader(port, INVALID_REQUEST, "404"));
    } finally {
      server.stop();
    }
  }

  private String readServerHeader(int port, String request, String status) throws IOException {
    try (Socket socket = new Socket("localhost", port)) {
      socket.setSoTimeout(5000);
      socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
      BufferedReader reader = new BufferedReader(
          new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
      assertEquals(status, reader.readLine().split(" ")[1]);
      String serverHeader = null;
      String line;
      while ((line = reader.readLine()) != null && !line.isEmpty()) {
        if (line.startsWith("Server:")) {
          serverHeader = line;
        }
      }
      return serverHeader;
    }
  }
}
