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

package org.java_websocket;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.CancelledKeyException;
import java.nio.channels.ClosedSelectorException;
import java.nio.channels.GatheringByteChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.SSLEngineResult.HandshakeStatus;
import javax.net.ssl.SSLException;
import org.java_websocket.interfaces.ISSLChannel;
import org.java_websocket.util.ByteBufferUtils;

/**
 * A TLS connection on top of a {@link SocketChannel}, driven by a {@link SSLEngine}.
 * <p>
 * With a non-blocking socket no method waits for the network or for a delegated task. Whenever the
 * channel can continue without new data from the peer (the socket accepts data again, a delegated
 * task is done), it requests {@link SelectionKey#OP_WRITE} and {@link #isNeedWrite()} returns true
 * until {@link #writeMore()} was called. It does not request OP_WRITE while it waits for the peer.
 * <p>
 * All buffers are kept ready for reading, they are only compacted right before they are filled. They
 * belong to the thread and not to the connection: an idle connection only keeps the data which could
 * not be processed yet.
 *
 * @since 1.6.2
 */
public class SSLEngineChannel implements WrappedByteChannel, GatheringByteChannel, ISSLChannel {

  /**
   * TLS records are far smaller, only a misbehaving SSLEngine can ask for more
   */
  private static final int MAX_BUFFER_SIZE = 1 << 20;

  private static final ByteBuffer EMPTY = ByteBufferUtils.getEmptyByteBuffer();
  private static final ByteBuffer[] NOTHING = {EMPTY};

  private static final ThreadLocal<Buffers> BUFFERS = new ThreadLocal<Buffers>() {
    @Override
    protected Buffers initialValue() {
      return new Buffers();
    }
  };

  final SocketChannel socketChannel;
  final SSLEngine engine;
  private final ExecutorService executor;
  private final SelectionKey key;

  /**
   * encrypted data from the peer
   */
  private ByteBuffer netIn = EMPTY;
  /**
   * decrypted data from the peer
   */
  private ByteBuffer appIn = EMPTY;
  /**
   * encrypted data for the peer
   */
  private ByteBuffer netOut = EMPTY;
  /**
   * The size a buffer needs to hold any encrypted or decrypted record
   */
  private final int packetSize;

  /**
   * A delegated task is running. The engine must not be touched, since it may block until the task
   * is done.
   */
  private boolean taskRunning;
  /**
   * The exception thrown by a delegated task
   */
  private RuntimeException taskFailure;
  /**
   * The handshake can continue without new data from the peer
   */
  private boolean resume;
  /**
   * The engine may be able to decrypt more without new data from the peer
   */
  private boolean moreInput;
  /**
   * The peer will not send anything anymore
   */
  private boolean inputClosed;
  /**
   * The end of the input was returned to the caller
   */
  private boolean endReported;
  /**
   * The exception which occurred after some data was read, thrown by the next read
   */
  private IOException readFailure;
  private boolean closed;

  /**
   * @param socketChannel the connected socket
   * @param engine        the engine, client or server mode has to be set already
   * @param executor      runs the delegated tasks of the engine
   * @param key           the key of the socket, may be null if the caller polls {@link
   *                      #isNeedWrite()}
   * @throws IOException if the handshake can not be started
   */
  public SSLEngineChannel(SocketChannel socketChannel, SSLEngine engine, ExecutorService executor,
      SelectionKey key) throws IOException {
    if (socketChannel == null || engine == null || executor == null) {
      throw new IllegalArgumentException("parameter must not be null");
    }
    this.socketChannel = socketChannel;
    this.engine = engine;
    this.executor = executor;
    this.key = key;
    this.packetSize = Math.max(engine.getSession().getPacketBufferSize(),
        engine.getSession().getApplicationBufferSize());
    engine.beginHandshake();
    if (engine.getUseClientMode()) {
      resume = true;
      setWriteInterest(true);
    }
  }

  /**
   * Reads as much as dst can take, but uses the socket only once.
   */
  @Override
  public synchronized int read(ByteBuffer dst) throws IOException {
    return read(dst, true);
  }

  @Override
  public synchronized int readMore(ByteBuffer dst) throws IOException {
    return read(dst, false);
  }

  private int read(ByteBuffer dst, boolean useSocket) throws IOException {
    if (!dst.hasRemaining()) {
      return 0;
    }
    int start = dst.position();
    if (readFailure == null) {
      Buffers buffers = attachBuffers();
      try {
        decrypt(dst, useSocket);
      } catch (IOException e) {
        readFailure = e;
      } finally {
        detachBuffers(buffers);
      }
    }
    if (dst.position() > start) {
      return dst.position() - start;
    }
    if (readFailure != null) {
      IOException failure = readFailure;
      readFailure = null;
      inputClosed = true;
      endReported = true;
      throw failure;
    }
    if (closed || inputClosed) {
      endReported = true;
      return -1;
    }
    return 0;
  }

  private void decrypt(ByteBuffer dst, boolean useSocket) throws IOException {
    int start = dst.position();
    while (dst.hasRemaining()) {
      if (appIn.hasRemaining()) {
        ByteBufferUtils.transferByteBuffer(appIn, dst);
        continue;
      }
      if (closed || inputClosed) {
        return;
      }
      boolean first = dst.position() == start;
      if (!isHandshakeDone()) {
        if (!handshake(useSocket && first) && !appIn.hasRemaining()) {
          return;
        }
      } else if (dst.remaining() >= packetSize) {
        if (!unwrap(useSocket && first, dst)) {
          return;
        }
      } else if (!first || !unwrap(useSocket, null)) {
        return; // the next record may not fit, it is left for the next call
      }
    }
  }

  @Override
  public int write(ByteBuffer src) throws IOException {
    return (int) write(new ByteBuffer[]{src}, 0, 1);
  }

  @Override
  public long write(ByteBuffer[] srcs) throws IOException {
    return write(srcs, 0, srcs.length);
  }

  /**
   * Encrypts and sends as much as the socket accepts. Small buffers share a TLS record.
   *
   * @return the number of bytes taken from srcs. The last of them may still be buffered, see {@link
   * #isNeedWrite()}
   */
  @Override
  public synchronized long write(ByteBuffer[] srcs, int offset, int length) throws IOException {
    Buffers buffers = attachBuffers();
    try {
      return encrypt(srcs, offset, length);
    } finally {
      detachBuffers(buffers);
    }
  }

  private long encrypt(ByteBuffer[] srcs, int offset, int length) throws IOException {
    long written = 0;
    int end = offset + length;
    boolean accepted = flush();
    while (true) {
      while (offset < end && !srcs[offset].hasRemaining()) {
        offset++;
      }
      if (offset == end || !accepted) {
        break;
      }
      if (closed) {
        throw new EOFException("Connection is closed");
      }
      if (!isHandshakeDone() && !handshake(isBlocking())) {
        if (inputClosed) {
          throw new EOFException("Connection is closed");
        }
        if (!isNeedWrite()) {
          // Only the peer or a task can get us any further, do not keep the selector spinning
          setWriteInterest(false);
        }
        break;
      }
      if (!makeRoom()) {
        break;
      }
      SSLEngineResult result = wrap(srcs, offset, end - offset);
      written += result.bytesConsumed();
      if (result.getStatus() == SSLEngineResult.Status.CLOSED) {
        flush();
        throw new EOFException("Connection is closed");
      }
      if (result.bytesConsumed() == 0 && result.bytesProduced() == 0 && isHandshakeDone()) {
        throw new SSLException("SSLEngine does not accept any data");
      }
    }
    flush();
    return written;
  }

  @Override
  public synchronized boolean isNeedWrite() {
    return !closed && (resume || netOut.hasRemaining());
  }

  @Override
  public synchronized void writeMore() throws IOException {
    if (closed) {
      return;
    }
    Buffers buffers = attachBuffers();
    try {
      if (!isHandshakeDone()) {
        handshake(isBlocking());
      }
      flush();
    } finally {
      detachBuffers(buffers);
    }
  }

  @Override
  public synchronized boolean isNeedRead() {
    if (closed || endReported) {
      return false;
    }
    return appIn.hasRemaining() || inputClosed || readFailure != null
        || (moreInput && isHandshakeDone());
  }

  /**
   * Tells the peer that the connection is closed, as far as this is possible without waiting, and
   * closes the socket.
   */
  @Override
  public synchronized void close() throws IOException {
    if (closed) {
      return;
    }
    closed = true;
    try {
      if (!taskRunning) {
        engine.closeOutbound();
        // Any thread may close the connection, so do not create the large buffers here
        if (flush()) {
          netOut = ByteBuffer.allocate(packetSize);
          netOut.limit(0);
          sendClosingRecords();
        }
      }
    } catch (IOException e) {
      // the peer is gone already
    } finally {
      netIn = EMPTY;
      appIn = EMPTY;
      netOut = EMPTY;
      socketChannel.close();
    }
  }

  @Override
  public boolean isOpen() {
    return socketChannel.isOpen();
  }

  @Override
  public boolean isBlocking() {
    return socketChannel.isBlocking();
  }

  @Override
  public SSLEngine getSSLEngine() {
    return engine;
  }

  private boolean isHandshakeDone() {
    if (taskRunning || taskFailure != null) {
      return false;
    }
    HandshakeStatus status = engine.getHandshakeStatus();
    return status == HandshakeStatus.NOT_HANDSHAKING || status == HandshakeStatus.FINISHED;
  }

  /**
   * Continues the handshake as far as possible.
   *
   * @param useSocket false if only data which was already received should be used
   * @return true if the handshake is done, false if it has to wait for the peer, the socket or a
   * delegated task
   */
  private boolean handshake(boolean useSocket) throws IOException {
    resume = false;
    while (!taskRunning) {
      if (taskFailure != null) {
        throw new SSLException(taskFailure);
      }
      switch (engine.getHandshakeStatus()) {
        case NOT_HANDSHAKING:
        case FINISHED:
          // The peer may have sent data together with the end of its handshake, and the writing of
          // data was suspended. Take care of both.
          moreInput = true;
          setWriteInterest(true);
          flush();
          return true;
        case NEED_TASK:
          flush(); // the peer can work in the meantime
          runDelegatedTasks();
          break;
        case NEED_WRAP:
          if (!makeRoom()) {
            return false;
          }
          SSLEngineResult result = wrap(NOTHING, 0, 1);
          if (result.getStatus() == SSLEngineResult.Status.CLOSED) {
            flush();
            inputClosed = true;
            return false;
          }
          if (result.bytesProduced() == 0
              && engine.getHandshakeStatus() == HandshakeStatus.NEED_WRAP) {
            throw new SSLException("SSLEngine does not continue the handshake");
          }
          break;
        default: // NEED_UNWRAP
          if (appIn.hasRemaining()) {
            // Data received during a renegotiation has to be read first, continue afterwards
            resume = true;
            setWriteInterest(true);
            return false;
          }
          flush();
          if (!unwrap(useSocket, null)) {
            return false;
          }
      }
    }
    return false;
  }

  private void runDelegatedTasks() throws SSLException {
    final List<Runnable> tasks = new ArrayList<>();
    Runnable next;
    while ((next = engine.getDelegatedTask()) != null) {
      tasks.add(next);
    }
    if (tasks.isEmpty()) {
      throw new SSLException("SSLEngine needs a task but does not provide one");
    }
    taskRunning = true;
    Runnable job = new Runnable() {
      @Override
      public void run() {
        RuntimeException failure = null;
        try {
          for (Runnable task : tasks) {
            task.run();
          }
        } catch (RuntimeException e) {
          failure = e;
        }
        onTasksDone(failure);
      }
    };
    if (isBlocking()) {
      job.run();
      return;
    }
    try {
      executor.execute(job);
    } catch (RejectedExecutionException e) {
      job.run(); // the executor was shut down, e.g. because the server is stopping
    }
  }

  private void onTasksDone(RuntimeException failure) {
    synchronized (this) {
      taskRunning = false;
      taskFailure = failure;
      if (closed) {
        return;
      }
      resume = true;
      setWriteInterest(true);
    }
    if (key != null) {
      key.selector().wakeup();
    }
  }

  /**
   * Decrypts one record.
   *
   * @param useSocket false if only data which was already received should be used
   * @param dst       the target, null or not large enough to use {@link #appIn}
   * @return false if there is not enough data or if the peer closed the connection
   */
  private boolean unwrap(boolean useSocket, ByteBuffer dst) throws IOException {
    moreInput = false;
    while (true) {
      SSLEngineResult result;
      try {
        result = engineUnwrap(dst);
      } catch (SSLException e) {
        sendClosingRecords(); // tell the peer why the connection failed
        throw e;
      }
      switch (result.getStatus()) {
        case CLOSED:
          inputClosed = true;
          return false;
        case BUFFER_OVERFLOW:
          if (dst != null) {
            dst = null; // take the detour, appIn can grow
          } else {
            appIn = enlarge(appIn, engine.getSession().getApplicationBufferSize());
          }
          continue;
        case OK:
          // Android 5 reports OK and NEED_UNWRAP forever instead of BUFFER_UNDERFLOW (#293, #424),
          // so only believe it if something has happened.
          if (result.bytesConsumed() > 0 || result.bytesProduced() > 0
              || !isWaitingForInput(engine.getHandshakeStatus())) {
            moreInput = true;
            return true;
          }
          break;
        default: // BUFFER_UNDERFLOW
          break;
      }
      if (!useSocket) {
        return false;
      }
      if (netIn.remaining() == netIn.capacity()) {
        netIn = enlarge(netIn, engine.getSession().getPacketBufferSize());
      }
      netIn.compact();
      int read;
      try {
        read = socketChannel.read(netIn);
      } finally {
        netIn.flip();
      }
      if (read <= 0) {
        inputClosed = read < 0;
        return false;
      }
    }
  }

  private static boolean isWaitingForInput(HandshakeStatus status) {
    return status != HandshakeStatus.NEED_WRAP && status != HandshakeStatus.NEED_TASK;
  }

  /**
   * Encrypts one record and appends it to {@link #netOut}, see {@link #makeRoom()}.
   */
  private SSLEngineResult wrap(ByteBuffer[] srcs, int offset, int length) throws SSLException {
    while (true) {
      SSLEngineResult result;
      try {
        result = engineWrap(srcs, offset, length);
      } catch (SSLException e) {
        sendClosingRecords(); // tell the peer why the connection failed
        throw e;
      }
      if (result.getStatus() != SSLEngineResult.Status.BUFFER_OVERFLOW) {
        return result;
      }
      netOut = enlarge(netOut, engine.getSession().getPacketBufferSize());
    }
  }

  /**
   * Ensures that {@link #netOut} can take another record.
   *
   * @return false if the socket has to accept data first
   */
  private boolean makeRoom() throws IOException {
    return netOut.capacity() - netOut.limit() >= packetSize || flush();
  }

  /**
   * Sends the buffered encrypted data.
   *
   * @return false if the socket did not accept everything
   */
  private boolean flush() throws IOException {
    while (netOut.hasRemaining()) {
      if (socketChannel.write(netOut) == 0) {
        setWriteInterest(true);
        return false;
      }
    }
    netOut.position(0);
    netOut.limit(0);
    return true;
  }

  private SSLEngineResult engineUnwrap(ByteBuffer dst) throws SSLException {
    if (dst != null) {
      try {
        return engine.unwrap(netIn, dst);
      } catch (RuntimeException e) {
        throw new SSLException(e);
      }
    }
    appIn.compact();
    try {
      return engine.unwrap(netIn, appIn);
    } catch (RuntimeException e) {
      // not every engine sticks to SSLException, and the server would stop on a RuntimeException
      throw new SSLException(e);
    } finally {
      appIn.flip();
    }
  }

  private SSLEngineResult engineWrap(ByteBuffer[] srcs, int offset, int length)
      throws SSLException {
    int start = netOut.position();
    int end = netOut.limit();
    netOut.limit(netOut.capacity());
    netOut.position(end);
    try {
      SSLEngineResult result = engine.wrap(srcs, offset, length, netOut);
      end = netOut.position();
      return result;
    } catch (RuntimeException e) {
      throw new SSLException(e);
    } finally {
      netOut.limit(end);
      netOut.position(start);
    }
  }

  /**
   * Sends the pending alerts of the engine. The connection is lost anyway, so errors are ignored.
   */
  private void sendClosingRecords() {
    try {
      while (flush() && !engine.isOutboundDone()) {
        engineWrap(NOTHING, 0, 1);
        if (!netOut.hasRemaining()) {
          return;
        }
      }
    } catch (IOException | RuntimeException e) {
      // nothing left to do
    }
  }

  private void setWriteInterest(boolean write) {
    if (key == null) {
      return;
    }
    try {
      key.interestOps(write ? SelectionKey.OP_READ | SelectionKey.OP_WRITE : SelectionKey.OP_READ);
    } catch (CancelledKeyException | ClosedSelectorException e) {
      // the connection is closed already
    }
  }

  /**
   * Moves the data of this connection to the large buffers of the current thread.
   *
   * @return has to be passed to {@link #detachBuffers(Buffers)}
   */
  private Buffers attachBuffers() {
    Buffers buffers = BUFFERS.get();
    if (buffers.used) {
      buffers = new Buffers(); // called by a delegated task of another connection
    }
    buffers.used = true;
    netIn = move(netIn, buffers.netIn);
    appIn = move(appIn, buffers.appIn);
    netOut = move(netOut, buffers.netOut);
    return buffers;
  }

  private void detachBuffers(Buffers buffers) {
    netIn = keep(netIn);
    appIn = keep(appIn);
    netOut = keep(netOut);
    buffers.used = false;
  }

  private static ByteBuffer move(ByteBuffer from, ByteBuffer to) {
    if (from.remaining() > to.capacity()) {
      return from;
    }
    to.clear();
    to.put(from);
    to.flip();
    return to;
  }

  private static ByteBuffer keep(ByteBuffer buffer) {
    if (!buffer.hasRemaining()) {
      return EMPTY;
    }
    ByteBuffer copy = ByteBuffer.allocate(buffer.remaining());
    copy.put(buffer);
    copy.flip();
    return copy;
  }

  private static ByteBuffer enlarge(ByteBuffer buffer, int proposed) throws SSLException {
    int capacity = Math.max(proposed, buffer.capacity() * 2);
    if (capacity > MAX_BUFFER_SIZE) {
      throw new SSLException("SSLEngine needs an unreasonable large buffer");
    }
    ByteBuffer larger = ByteBuffer.allocate(capacity);
    larger.put(buffer);
    larger.flip();
    return larger;
  }

  /**
   * Large enough for several records, so that a single call of the socket can transfer all of them
   */
  private static class Buffers {

    private static final int SIZE = 68 * 1024;

    final ByteBuffer netIn = ByteBuffer.allocateDirect(SIZE);
    final ByteBuffer appIn = ByteBuffer.allocate(SIZE);
    final ByteBuffer netOut = ByteBuffer.allocateDirect(SIZE);
    boolean used;
  }
}
