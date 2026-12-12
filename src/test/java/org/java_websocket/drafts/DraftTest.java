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

package org.java_websocket.drafts;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.java_websocket.enums.Role;
import org.java_websocket.exceptions.InvalidHandshakeException;
import org.junit.jupiter.api.Test;

public class DraftTest {

  private static ByteBuffer request(String headerLine) {
    String http = "GET /chat HTTP/1.1\r\n"
        + "Host: example.com\r\n"
        + headerLine + "\r\n"
        + "\r\n";
    return ByteBuffer.wrap(http.getBytes(StandardCharsets.US_ASCII));
  }

  @Test
  public void testServerHandshakeWithBareLineFeedInHeaderValueRejected() {
    // readLine only breaks on CRLF, so the bare LF stays inside the header value.
    assertThrows(InvalidHandshakeException.class,
        () -> Draft.translateHandshakeHttp(request("X-Evil: good\nInjected: evil"), Role.SERVER));
  }

  @Test
  public void testServerHandshakeWithBareCarriageReturnInHeaderValueRejected() {
    assertThrows(InvalidHandshakeException.class,
        () -> Draft.translateHandshakeHttp(request("X-Evil: good\rInjected"), Role.SERVER));
  }

  @Test
  public void testServerHandshakeWithNulInHeaderValueRejected() {
    assertThrows(InvalidHandshakeException.class,
        () -> Draft.translateHandshakeHttp(request("X-Evil: good\u0000bad"), Role.SERVER));
  }
}
