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

/**
 * Exception thrown during a server opening handshake to reject the connection with a specific HTTP
 * error status code.
 *
 * @since 1.6.1
 */
public class HandshakeRejectionException extends InvalidDataException {

  /**
   * Serializable
   */
  private static final long serialVersionUID = 5820941276432981047L;

  /**
   * Attribute which HTTP error status code will be returned in the rejection response
   */
  private final int httpErrorCode;

  /**
   * Constructor for a HandshakeRejectionException.
   *
   * @param closecode     the closecode which will be returned
   * @param httpErrorCode the HTTP error status code which will be returned
   */
  public HandshakeRejectionException(int closecode, int httpErrorCode) {
    super(closecode);
    this.httpErrorCode = httpErrorCode;
  }

  /**
   * Constructor for a HandshakeRejectionException.
   *
   * @param closecode     the closecode which will be returned.
   * @param s             the detail message.
   * @param httpErrorCode the HTTP error status code which will be returned.
   */
  public HandshakeRejectionException(int closecode, String s, int httpErrorCode) {
    super(closecode, s);
    this.httpErrorCode = httpErrorCode;
  }

  /**
   * Constructor for a HandshakeRejectionException.
   *
   * @param closecode     the closecode which will be returned.
   * @param t             the throwable causing this exception.
   * @param httpErrorCode the HTTP error status code which will be returned.
   */
  public HandshakeRejectionException(int closecode, Throwable t, int httpErrorCode) {
    super(closecode, t);
    this.httpErrorCode = httpErrorCode;
  }

  /**
   * Constructor for a HandshakeRejectionException.
   *
   * @param closecode     the closecode which will be returned.
   * @param s             the detail message.
   * @param t             the throwable causing this exception.
   * @param httpErrorCode the HTTP error status code which will be returned.
   */
  public HandshakeRejectionException(int closecode, String s, Throwable t, int httpErrorCode) {
    super(closecode, s, t);
    this.httpErrorCode = httpErrorCode;
  }

  /**
   * Getter httpErrorCode
   *
   * @return the HTTP error status code
   */
  public int getHttpErrorCode() {
    return httpErrorCode;
  }
}
