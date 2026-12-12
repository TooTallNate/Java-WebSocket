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

package org.java_websocket.handshake;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

public class HandshakedataImpl1Test {

  @Test
  public void testPutRejectsCarriageReturnAndLineFeedInValue() {
    HandshakedataImpl1 data = new HandshakedataImpl1();
    assertThrows(IllegalArgumentException.class,
        () -> data.put("X-Test", "value\r\nInjected: evil"));
    assertThrows(IllegalArgumentException.class,
        () -> data.put("X-Test", "value\rInjected"));
    assertThrows(IllegalArgumentException.class,
        () -> data.put("X-Test", "value\nInjected"));
  }

  @Test
  public void testPutRejectsControlCharsInNameAndNulInValue() {
    HandshakedataImpl1 data = new HandshakedataImpl1();
    assertThrows(IllegalArgumentException.class,
        () -> data.put("Bad\r\nName", "value"));
    assertThrows(IllegalArgumentException.class,
        () -> data.put("X-Test", "value\u0000null"));
  }

  @Test
  public void testPutAcceptsNormalHeader() {
    HandshakedataImpl1 data = new HandshakedataImpl1();
    data.put("Sec-WebSocket-Protocol", "chat, superchat");
    assertEquals("chat, superchat", data.getFieldValue("Sec-WebSocket-Protocol"));
  }
}
