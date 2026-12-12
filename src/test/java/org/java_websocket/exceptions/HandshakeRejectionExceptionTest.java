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

package org.java_websocket.exceptions;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * JUnit Test for the HandshakeRejectionException class
 */
public class HandshakeRejectionExceptionTest {

  @Test
  public void testConstructor() {
    HandshakeRejectionException exception = new HandshakeRejectionException(42, 401);
    assertEquals(42, exception.getCloseCode(), "The close code has to be the argument");
    assertEquals(401, exception.getHttpErrorCode(), "The HTTP error code has to be the argument");

    exception = new HandshakeRejectionException(42, "Message", 403);
    assertEquals(42, exception.getCloseCode(), "The close code has to be the argument");
    assertEquals("Message", exception.getMessage(), "The message has to be the argument");
    assertEquals(403, exception.getHttpErrorCode(), "The HTTP error code has to be the argument");

    Exception cause = new Exception();
    exception = new HandshakeRejectionException(42, cause, 429);
    assertEquals(42, exception.getCloseCode(), "The close code has to be the argument");
    assertEquals(cause, exception.getCause(), "The throwable has to be the argument");
    assertEquals(429, exception.getHttpErrorCode(), "The HTTP error code has to be the argument");

    exception = new HandshakeRejectionException(42, "Message", cause, 503);
    assertEquals(42, exception.getCloseCode(), "The close code has to be the argument");
    assertEquals("Message", exception.getMessage(), "The message has to be the argument");
    assertEquals(cause, exception.getCause(), "The throwable has to be the argument");
    assertEquals(503, exception.getHttpErrorCode(), "The HTTP error code has to be the argument");
  }
}
