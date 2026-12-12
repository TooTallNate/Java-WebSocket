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
import static org.junit.jupiter.api.Assertions.fail;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.java_websocket.WebSocket;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.drafts.Draft;
import org.java_websocket.exceptions.HandshakeRejectionException;
import org.java_websocket.exceptions.InvalidDataException;
import org.java_websocket.framing.CloseFrame;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.handshake.ServerHandshake;
import org.java_websocket.handshake.ServerHandshakeBuilder;
import org.java_websocket.server.WebSocketServer;
import org.java_websocket.util.SocketUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

public class Issue1423Test {

  private String sendHandshakeAndReadResponse(int port, String resource) throws IOException {
    try (Socket socket = new Socket("localhost", port)) {
      socket.setSoTimeout(3000);
      OutputStream out = socket.getOutputStream();
      String request = "GET " + resource + " HTTP/1.1\r\n"
          + "Host: localhost:" + port + "\r\n"
          + "Upgrade: websocket\r\n"
          + "Connection: Upgrade\r\n"
          + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n"
          + "Sec-WebSocket-Version: 13\r\n"
          + "\r\n";
      out.write(request.getBytes(StandardCharsets.US_ASCII));
      out.flush();

      InputStream in = new BufferedInputStream(socket.getInputStream());
      ByteArrayOutputStream headerBytes = new ByteArrayOutputStream();
      int prev3 = -1;
      int prev2 = -1;
      int prev1 = -1;
      int b;
      while ((b = in.read()) != -1) {
        headerBytes.write(b);
        if (prev3 == '\r' && prev2 == '\n' && prev1 == '\r' && b == '\n') {
          break;
        }
        prev3 = prev2;
        prev2 = prev1;
        prev1 = b;
      }
      String headers = headerBytes.toString(StandardCharsets.US_ASCII.name());
      int contentLength = 0;
      for (String headerLine : headers.split("\r\n")) {
        if (headerLine.regionMatches(true, 0, "Content-Length:", 0, "Content-Length:".length())) {
          contentLength = Integer.parseInt(headerLine.substring("Content-Length:".length()).trim());
        }
      }
      byte[] bodyBytes = new byte[contentLength];
      int offset = 0;
      while (offset < contentLength) {
        int read = in.read(bodyBytes, offset, contentLength - offset);
        if (read == -1) {
          break;
        }
        offset += read;
      }
      return headers + new String(bodyBytes, 0, offset, StandardCharsets.US_ASCII);
    }
  }

  private String extractStatusLine(String httpResponse) {
    int lineEnd = httpResponse.indexOf("\r\n");
    return lineEnd >= 0 ? httpResponse.substring(0, lineEnd) : httpResponse;
  }

  private WebSocketServer startRejectingServer(int port, final CountDownLatch started) {
    WebSocketServer server = new WebSocketServer(new InetSocketAddress(port)) {
      @Override
      public ServerHandshakeBuilder onWebsocketHandshakeReceivedAsServer(WebSocket conn,
          Draft draft, ClientHandshake request) throws InvalidDataException {
        String path = request.getResourceDescriptor();
        if ("/default".equals(path)) {
          throw new InvalidDataException(CloseFrame.PROTOCOL_ERROR, "default rejection");
        } else if ("/401".equals(path)) {
          throw new HandshakeRejectionException(CloseFrame.POLICY_VALIDATION,
              "secret\r\nX-Injected: true\u00e9", 401);
        } else if ("/403".equals(path)) {
          throw new HandshakeRejectionException(CloseFrame.POLICY_VALIDATION, "forbidden", 403);
        } else if ("/418".equals(path)) {
          throw new HandshakeRejectionException(CloseFrame.POLICY_VALIDATION, "teapot", 418);
        } else if ("/invalid-code".equals(path)) {
          throw new HandshakeRejectionException(CloseFrame.PROTOCOL_ERROR, "bad code",
              CloseFrame.PROTOCOL_ERROR);
        } else if ("/runtime".equals(path)) {
          throw new RuntimeException("internal\r\nsecret");
        }
        return super.onWebsocketHandshakeReceivedAsServer(conn, draft, request);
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
    };
    server.start();
    return server;
  }

  @Test
  @Timeout(10)
  public void testHandshakeRejectionHttpStatusCodes() throws Exception {
    int port = SocketUtil.getAvailablePort();
    CountDownLatch started = new CountDownLatch(1);
    WebSocketServer server = startRejectingServer(port, started);
    try {
      assertTrue(started.await(5, TimeUnit.SECONDS), "Server did not start in time");

      String defaultResponse = sendHandshakeAndReadResponse(port, "/default");
      assertEquals("HTTP/1.1 404 WebSocket Upgrade Failure", extractStatusLine(defaultResponse));
      assertFalse(defaultResponse.contains("default rejection"),
          "Exception message must not be leaked in HTTP response");

      String unauthorizedResponse = sendHandshakeAndReadResponse(port, "/401");
      assertEquals("HTTP/1.1 401 Unauthorized", extractStatusLine(unauthorizedResponse));
      assertFalse(unauthorizedResponse.contains("X-Injected"),
          "Exception message must not inject headers into HTTP response");
      assertFalse(unauthorizedResponse.contains("secret"),
          "Exception message must not be leaked in HTTP response");

      String forbiddenResponse = sendHandshakeAndReadResponse(port, "/403");
      assertEquals("HTTP/1.1 403 Forbidden", extractStatusLine(forbiddenResponse));

      String unmapped4xxResponse = sendHandshakeAndReadResponse(port, "/418");
      assertEquals("HTTP/1.1 418 WebSocket Upgrade Failure",
          extractStatusLine(unmapped4xxResponse));

      String invalidCodeResponse = sendHandshakeAndReadResponse(port, "/invalid-code");
      assertEquals("HTTP/1.1 500 Internal Server Error", extractStatusLine(invalidCodeResponse));

      String runtimeResponse = sendHandshakeAndReadResponse(port, "/runtime");
      assertEquals("HTTP/1.1 500 Internal Server Error", extractStatusLine(runtimeResponse));
      assertFalse(runtimeResponse.contains("secret"),
          "RuntimeException message must not be leaked in HTTP response");
    } finally {
      server.stop(1000);
    }
  }

  @Test
  @Timeout(10)
  public void testClientReceivesCustomHttpStatusOnRejection() throws Exception {
    int port = SocketUtil.getAvailablePort();
    CountDownLatch started = new CountDownLatch(1);
    WebSocketServer server = startRejectingServer(port, started);
    try {
      assertTrue(started.await(5, TimeUnit.SECONDS), "Server did not start in time");

      CountDownLatch closed = new CountDownLatch(1);
      AtomicInteger closeCode = new AtomicInteger();
      AtomicReference<String> closeReason = new AtomicReference<>();

      WebSocketClient client = new WebSocketClient(new URI("ws://localhost:" + port + "/401")) {
        @Override
        public void onOpen(ServerHandshake handshakedata) {
          fail("Connection should not open when handshake is rejected with 401");
        }

        @Override
        public void onMessage(String message) {
          fail("No message should be received");
        }

        @Override
        public void onClose(int code, String reason, boolean remote) {
          closeCode.set(code);
          closeReason.set(reason);
          closed.countDown();
        }

        @Override
        public void onError(Exception ex) {
          fail("Unexpected error: " + ex);
        }
      };

      client.connect();
      assertTrue(closed.await(5, TimeUnit.SECONDS), "Client did not close in time");
      assertEquals(CloseFrame.PROTOCOL_ERROR, closeCode.get());
      assertTrue(closeReason.get().contains("401"),
          "Close reason should include HTTP status 401, got: " + closeReason.get());
    } finally {
      server.stop(1000);
    }
  }
}
