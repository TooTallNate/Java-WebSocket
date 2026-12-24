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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.java_websocket.WebSocket;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.handshake.ServerHandshake;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class BroadcastByteBufferTest {

  @Test
  @Timeout(30)
  void sendsRemainingBytesToEveryClient() throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch opened = new CountDownLatch(2);
    WebSocketServer server = new WebSocketServer(new InetSocketAddress("127.0.0.1", 0)) {
      @Override
      public void onOpen(WebSocket conn, ClientHandshake handshake) {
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
      Client first = new Client(uri);
      Client second = new Client(uri);
      assertTrue(first.connectBlocking(10, TimeUnit.SECONDS));
      assertTrue(second.connectBlocking(10, TimeUnit.SECONDS));
      assertTrue(opened.await(10, TimeUnit.SECONDS));

      server.broadcast(ByteBuffer.wrap(new byte[]{1, 2, 3, 4, 5}, 2, 2));

      ByteBuffer expected = ByteBuffer.wrap(new byte[]{3, 4});
      assertEquals(expected, first.messages.poll(10, TimeUnit.SECONDS));
      assertEquals(expected, second.messages.poll(10, TimeUnit.SECONDS));
    } finally {
      server.stop(1000);
    }
  }

  private static class Client extends WebSocketClient {

    private final BlockingQueue<ByteBuffer> messages = new LinkedBlockingQueue<>();

    Client(URI uri) {
      super(uri);
    }

    @Override
    public void onOpen(ServerHandshake handshake) {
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
    }

    @Override
    public void onError(Exception ex) {
    }
  }
}
