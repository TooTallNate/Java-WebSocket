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

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.CancelledKeyException;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.ClosedSelectorException;
import java.nio.channels.SelectableChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.java_websocket.AbstractWebSocket;
import org.java_websocket.SocketChannelIOHelper;
import org.java_websocket.WebSocket;
import org.java_websocket.WebSocketFactory;
import org.java_websocket.WebSocketImpl;
import org.java_websocket.WebSocketServerFactory;
import org.java_websocket.WrappedByteChannel;
import org.java_websocket.drafts.Draft;
import org.java_websocket.exceptions.WebsocketNotConnectedException;
import org.java_websocket.exceptions.WrappedIOException;
import org.java_websocket.framing.CloseFrame;
import org.java_websocket.framing.Framedata;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.handshake.Handshakedata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * <code>WebSocketServer</code> is an abstract class that only takes care of the
 * HTTP handshake portion of WebSockets. It's up to a subclass to add functionality/purpose to the
 * server.
 */
public abstract class WebSocketServer extends AbstractWebSocket implements Runnable {

  private static final int AVAILABLE_PROCESSORS = Runtime.getRuntime().availableProcessors();

  /**
   * Logger instance
   *
   * @since 1.4.0
   */
  private final Logger log = LoggerFactory.getLogger(WebSocketServer.class);

  /**
   * Holds the list of active WebSocket connections. "Active" means WebSocket handshake is complete
   * and socket can be written to, or read from.
   */
  private final Collection<WebSocket> connections;
  /**
   * The port number that this WebSocket server should listen on. Default is
   * WebSocketImpl.DEFAULT_PORT.
   */
  private final InetSocketAddress address;
  /**
   * The socket channel for this WebSocket server.
   */
  private ServerSocketChannel server;
  /**
   * The 'Selector' used to get event keys from the underlying socket.
   */
  private Selector selector;
  /**
   * The Draft of the WebSocket protocol the Server is adhering to.
   */
  private List<Draft> drafts;

  private Thread selectorthread;

  private final AtomicBoolean isclosed = new AtomicBoolean(false);

  /**
   * All close frames are queued, the I/O loops end as soon as there is nothing to do anymore
   */
  private volatile boolean stopping = false;

  /**
   * The {@link System#nanoTime()} of the last I/O while stopping
   */
  private volatile long lastActivity;

  protected List<WebSocketWorker> decoders;

  /**
   * The loops which do the I/O of the connections. The first one runs in the selectorthread and also
   * accepts the connections, the others are started when there are enough connections.
   */
  private final List<IoLoop> ioLoops = new CopyOnWriteArrayList<>();

  /**
   * A further I/O loop is started if all existing ones have at least this number of connections
   */
  private static final int MIN_CONNECTIONS_PER_LOOP = 2;

  /**
   * The time in seconds a client has to complete the handshake
   */
  private volatile int handshakeTimeout = 60;
  private BlockingQueue<ByteBuffer> buffers;
  private final AtomicInteger queueinvokes = new AtomicInteger(0);
  private final AtomicInteger queuesize = new AtomicInteger(0);

  private WebSocketServerFactory wsf = new DefaultWebSocketServerFactory();

  /**
   * Attribute which allows you to configure the socket "backlog" parameter which determines how
   * many client connections can be queued.
   *
   * @since 1.5.0
   */
  private int maxPendingConnections = -1;

  /**
   * Creates a WebSocketServer that will attempt to listen on port <var>WebSocketImpl.DEFAULT_PORT</var>.
   *
   * @see #WebSocketServer(InetSocketAddress, int, List, Collection) more details here
   */
  public WebSocketServer() {
    this(new InetSocketAddress(WebSocketImpl.DEFAULT_PORT), AVAILABLE_PROCESSORS, null);
  }

  /**
   * Creates a WebSocketServer that will attempt to bind/listen on the given <var>address</var>.
   *
   * @param address The address to listen to
   * @see #WebSocketServer(InetSocketAddress, int, List, Collection) more details here
   */
  public WebSocketServer(InetSocketAddress address) {
    this(address, AVAILABLE_PROCESSORS, null);
  }

  /**
   * @param address      The address (host:port) this server should listen on.
   * @param decodercount The number of {@link WebSocketWorker}s that will be used to process the
   *                     incoming network data. By default this will be <code>Runtime.getRuntime().availableProcessors()</code>
   * @see #WebSocketServer(InetSocketAddress, int, List, Collection) more details here
   */
  public WebSocketServer(InetSocketAddress address, int decodercount) {
    this(address, decodercount, null);
  }

  /**
   * @param address The address (host:port) this server should listen on.
   * @param drafts  The versions of the WebSocket protocol that this server instance should comply
   *                to. Clients that use an other protocol version will be rejected.
   * @see #WebSocketServer(InetSocketAddress, int, List, Collection) more details here
   */
  public WebSocketServer(InetSocketAddress address, List<Draft> drafts) {
    this(address, AVAILABLE_PROCESSORS, drafts);
  }

  /**
   * @param address      The address (host:port) this server should listen on.
   * @param decodercount The number of {@link WebSocketWorker}s that will be used to process the
   *                     incoming network data. By default this will be <code>Runtime.getRuntime().availableProcessors()</code>
   * @param drafts       The versions of the WebSocket protocol that this server instance should
   *                     comply to. Clients that use an other protocol version will be rejected.
   * @see #WebSocketServer(InetSocketAddress, int, List, Collection) more details here
   */
  public WebSocketServer(InetSocketAddress address, int decodercount, List<Draft> drafts) {
    this(address, decodercount, drafts, new HashSet<WebSocket>());
  }

  // Small internal helper function to get around limitations of Java constructors.
  private static InetSocketAddress checkAddressOfExistingChannel(ServerSocketChannel existingChannel) {
    assert existingChannel.isOpen();
    SocketAddress addr;
    try {
      addr = existingChannel.getLocalAddress();
    } catch (IOException e) {
      throw new IllegalArgumentException("Could not get address of channel passed to WebSocketServer, make sure it is bound", e);
    }
    if (addr == null) {
      throw new IllegalArgumentException("Could not get address of channel passed to WebSocketServer, make sure it is bound");
    }
    return (InetSocketAddress)addr;
  }

  /**
   * @param existingChannel An already open and bound server socket channel, which this server will use.
   * For example, it can be System.inheritedChannel() to implement socket activation.
   */
  public WebSocketServer(ServerSocketChannel existingChannel) {
    this(checkAddressOfExistingChannel(existingChannel));
    this.server = existingChannel;
  }

  /**
   * Creates a WebSocketServer that will attempt to bind/listen on the given <var>address</var>, and
   * comply with <code>Draft</code> version <var>draft</var>.
   *
   * @param address              The address (host:port) this server should listen on.
   * @param decodercount         The number of {@link WebSocketWorker}s that will be used to process
   *                             the incoming network data. By default this will be
   *                             <code>Runtime.getRuntime().availableProcessors()</code>
   * @param drafts               The versions of the WebSocket protocol that this server instance
   *                             should comply to. Clients that use an other protocol version will
   *                             be rejected.
   * @param connectionscontainer Allows to specify a collection that will be used to store the
   *                             websockets in. <br> If you plan to often iterate through the
   *                             currently connected websockets you may want to use a collection
   *                             that does not require synchronization like a {@link
   *                             CopyOnWriteArraySet}. In that case make sure that you overload
   *                             {@link #removeConnection(WebSocket)} and {@link
   *                             #addConnection(WebSocket)}.<br> By default a {@link HashSet} will
   *                             be used.
   * @see #removeConnection(WebSocket) for more control over syncronized operation
   * @see <a href="https://github.com/TooTallNate/Java-WebSocket/wiki/Drafts" > more about
   * drafts</a>
   */
  public WebSocketServer(InetSocketAddress address, int decodercount, List<Draft> drafts,
      Collection<WebSocket> connectionscontainer) {
    if (address == null || decodercount < 1 || connectionscontainer == null) {
      throw new IllegalArgumentException(
          "address and connectionscontainer must not be null and you need at least 1 decoder");
    }

    if (drafts == null) {
      this.drafts = Collections.emptyList();
    } else {
      this.drafts = drafts;
    }

    this.address = address;
    this.connections = connectionscontainer;
    setTcpNoDelay(false);
    setReuseAddr(false);

    decoders = new ArrayList<>(decodercount);
    buffers = new LinkedBlockingQueue<>();
    for (int i = 0; i < decodercount; i++) {
      WebSocketWorker ex = new WebSocketWorker();
      decoders.add(ex);
    }
  }


  /**
   * Starts the server selectorthread that binds to the currently set port number and listeners for
   * WebSocket connection requests. Creates a fixed thread pool with the size {@link
   * WebSocketServer#AVAILABLE_PROCESSORS}<br> May only be called once.
   * <p>
   * Alternatively you can call {@link WebSocketServer#run()} directly.
   *
   * @throws IllegalStateException Starting an instance again
   */
  public void start() {
    if (selectorthread != null) {
      throw new IllegalStateException(getClass().getName() + " can only be started once.");
    }
    Thread t = new Thread(this);
    t.setDaemon(isDaemon());
    t.start();
  }

  public void stop(int timeout) throws InterruptedException {
    stop(timeout, "");
  }

  /**
   * Closes all connected clients sockets, then closes the underlying ServerSocketChannel,
   * effectively killing the server socket selectorthread, freeing the port the server was bound to
   * and stops all internal workerthreads.
   * <p>
   * If this method is called before the server is started it will never start.
   *
   * @param timeout Specifies how many milliseconds the overall close handshaking may take
   *                altogether before the connections are closed without proper close
   *                handshaking.
   * @param closeMessage Specifies message for remote client<br>
   * @throws InterruptedException Interrupt
   */
  public void stop(int timeout, String closeMessage) throws InterruptedException {
    if (!isclosed.compareAndSet(false,
        true)) { // this also makes sure that no further connections will be added to this.connections
      return;
    }

    List<WebSocket> socketsToClose;

    // copy the connections in a list (prevent callback deadlocks)
    synchronized (connections) {
      socketsToClose = new ArrayList<>(connections);
    }

    try {
      for (WebSocket ws : socketsToClose) {
        ws.close(CloseFrame.GOING_AWAY, closeMessage);
      }

      wsf.close();
    } finally {
      lastActivity = System.nanoTime();
      stopping = true;
    }

    synchronized (this) {
      if (selectorthread != null && selector != null) {
        selector.wakeup();
        for (IoLoop loop : ioLoops) {
          loop.selector.wakeup();
        }
        if (!isIoThread()) { // it can not wait for itself
          selectorthread.join(timeout);
        }
      }
    }
  }

  public void stop() throws InterruptedException {
    stop(0);
  }

  /**
   * Returns  all currently connected clients. This collection does not allow any modification e.g.
   * removing a client.
   *
   * @return A unmodifiable collection of all currently connected clients
   * @since 1.3.8
   */
  public Collection<WebSocket> getConnections() {
    synchronized (connections) {
      return Collections.unmodifiableCollection(new ArrayList<>(connections));
    }
  }

  public InetSocketAddress getAddress() {
    return this.address;
  }

  /**
   * Gets the port number that this server listens on.
   *
   * @return The port number.
   */
  public int getPort() {
    int port = getAddress().getPort();
    if (port == 0 && server != null) {
      port = server.socket().getLocalPort();
    }
    return port;
  }

  @Override
  public void setDaemon(boolean daemon) {
    // pass it to the AbstractWebSocket too, to use it on the connectionLostChecker thread factory
    super.setDaemon(daemon);
    // we need to apply this to the decoders as well since they were created during the constructor
    for (WebSocketWorker w : decoders) {
      if (w.isAlive()) {
        throw new IllegalStateException("Cannot call setDaemon after server is already started!");
      } else {
        w.setDaemon(daemon);
      }
    }
  }

  /**
   * Get the list of active drafts
   *
   * @return the available drafts for this server
   */
  public List<Draft> getDraft() {
    return Collections.unmodifiableList(drafts);
  }

  /**
   * Set the requested maximum number of pending connections on the socket. The exact semantics are
   * implementation specific. The value provided should be greater than 0. If it is less than or
   * equal to 0, then an implementation specific default will be used. This option will be passed as
   * "backlog" parameter to {@link ServerSocket#bind(SocketAddress, int)}
   *
   * @since 1.5.0
   * @param numberOfConnections the new number of allowed pending connections
   */
  public void setMaxPendingConnections(int numberOfConnections) {
    maxPendingConnections = numberOfConnections;
  }

  /**
   * Returns the currently configured maximum number of pending connections.
   *
   * @see #setMaxPendingConnections(int)
   * @since 1.5.0
   * @return the maximum number of pending connections
   */
  public int getMaxPendingConnections() {
    return maxPendingConnections;
  }

  /**
   * Set how long a client may take from connecting until the connection is open, including the TLS
   * handshake. Otherwise the connection is closed without calling {@link #onClose(WebSocket, int,
   * String, boolean)}, since it never was open. Only affects connections accepted afterwards.
   *
   * @param handshakeTimeout the timeout in seconds, a value of 0 or lower disables it. Default is
   *                         60 seconds
   * @since 1.6.2
   */
  public void setHandshakeTimeout(int handshakeTimeout) {
    this.handshakeTimeout = handshakeTimeout;
  }

  /**
   * Returns the time in seconds a client has to complete the handshake.
   *
   * @return the timeout in seconds
   * @see #setHandshakeTimeout(int)
   * @since 1.6.2
   */
  public int getHandshakeTimeout() {
    return handshakeTimeout;
  }

  // Runnable IMPLEMENTATION /////////////////////////////////////////////////
  public void run() {
    if (!doEnsureSingleThread()) {
      return;
    }
    if (!doSetupSelectorAndServerThread()) {
      return;
    }
    try {
      ioLoops.get(0).loop();
    } finally {
      stopIoLoops();
      doServerShutdown();
    }
  }

  private boolean isIoThread() {
    for (IoLoop loop : ioLoops) {
      if (loop.thread == Thread.currentThread()) {
        return true;
      }
    }
    return false;
  }

  /**
   * Wait until the other loops are done as well, or interrupt them if this thread is interrupted
   */
  private void stopIoLoops() {
    boolean interrupted = Thread.interrupted();
    for (IoLoop loop : ioLoops.subList(1, ioLoops.size())) {
      if (!interrupted) {
        try {
          loop.thread.join();
          continue;
        } catch (InterruptedException e) {
          interrupted = true;
        }
      }
      loop.thread.interrupt();
    }
    if (interrupted) {
      for (IoLoop loop : ioLoops.subList(1, ioLoops.size())) {
        try {
          loop.thread.join(1000); // do not wait forever for a callback of the user
        } catch (InterruptedException e) {
          break;
        }
      }
      Thread.currentThread().interrupt();
    }
  }

  /**
   * Execute a accept operation
   *
   * @param key the selectionkey to read off
   * @throws IOException          if an error happened during accept
   */
  private void doAccept(SelectionKey key) throws IOException {
    if (!onConnect(key)) {
      key.cancel();
      return;
    }

    SocketChannel channel = server.accept();
    if (channel == null) {
      return;
    }
    nextIoLoop().add(channel);
  }

  /**
   * Use the loop with the fewest connections, start a further one if all of them are in use
   */
  private IoLoop nextIoLoop() {
    // Half of the processors is left for the workers, which decode the frames and run the callbacks
    int max = Math.max(1, Math.min(decoders.size(), AVAILABLE_PROCESSORS / 2));
    IoLoop idlest = ioLoops.get(0);
    for (IoLoop loop : ioLoops) {
      if (loop.getConnectionCount() < idlest.getConnectionCount()) {
        idlest = loop;
      }
    }
    if (idlest.getConnectionCount() < MIN_CONNECTIONS_PER_LOOP || ioLoops.size() >= max) {
      return idlest;
    }
    IoLoop loop;
    try {
      loop = new IoLoop(Selector.open());
    } catch (IOException e) {
      log.warn("No further selector available, using the existing ones", e);
      return idlest;
    }
    Thread thread = new Thread(loop);
    thread.setName("WebSocketSelector-" + thread.getId());
    thread.setDaemon(isDaemon());
    loop.thread = thread;
    ioLoops.add(loop);
    thread.start();
    return loop;
  }

  /**
   * Setup the selector thread as well as basic server settings
   *
   * @return true, if everything was successful, false if some error happened
   */
  private boolean doSetupSelectorAndServerThread() {
    selectorthread.setName("WebSocketSelector-" + selectorthread.getId());
    try {
      if (server == null) {
        server = ServerSocketChannel.open();
        // If 'server' is not null, that means WebSocketServer was created from existing channel.
      }
      server.configureBlocking(false);
      ServerSocket socket = server.socket();
      int receiveBufferSize = getReceiveBufferSize();
      if (receiveBufferSize > 0) {
        socket.setReceiveBufferSize(receiveBufferSize);
      }
      socket.setReuseAddress(isReuseAddr());
      // Socket may be already bound, if an existing channel was passed to constructor.
      // In this case we cannot modify backlog size from pure Java code, so leave it as is.
      if (!socket.isBound()) {
        socket.bind(address, getMaxPendingConnections());
      }
      selector = Selector.open();
      server.register(selector, server.validOps());
      IoLoop loop = new IoLoop(selector);
      loop.thread = selectorthread;
      ioLoops.add(loop);
      startConnectionLostTimer();
      for (WebSocketWorker ex : decoders) {
        ex.start();
      }
      try {
        onStart();
      } catch (Exception e) {
        log.error("Exception in onStart", e);
        try {
          onError(null, e);
        } catch (Exception ex2) {
          log.error("Exception in onError while handling onStart", ex2);
        }
      }
    } catch (IOException ex) {
      handleFatal(null, ex);
      return false;
    }
    return true;
  }

  /**
   * The websocket server can only be started once
   *
   * @return true, if the server can be started, false if already a thread is running
   */
  private boolean doEnsureSingleThread() {
    synchronized (this) {
      if (selectorthread != null) {
        throw new IllegalStateException(getClass().getName() + " can only be started once.");
      }
      selectorthread = Thread.currentThread();
      if (isclosed.get()) {
        return false;
      }
    }
    return true;
  }

  /**
   * Clean up everything after a shutdown
   */
  private void doServerShutdown() {
    stopConnectionLostTimer();
    if (decoders != null) {
      for (WebSocketWorker w : decoders) {
        w.interrupt();
      }
    }
    if (selector != null) {
      try {
        selector.close();
      } catch (IOException e) {
        log.error("IOException during selector.close", e);
        onError(null, e);
      }
    }
    if (server != null) {
      try {
        server.close();
      } catch (IOException e) {
        log.error("IOException during server.close", e);
        onError(null, e);
      }
    }
  }

  protected void allocateBuffers(WebSocket c) throws InterruptedException {
    if (queuesize.get() >= 2 * decoders.size() + 1) {
      return;
    }
    queuesize.incrementAndGet();
    buffers.put(createBuffer());
  }

  protected void releaseBuffers(WebSocket c) throws InterruptedException {
    // queuesize.decrementAndGet();
    // takeBuffer();
  }

  public ByteBuffer createBuffer() {
    int receiveBufferSize = getReceiveBufferSize();
    return ByteBuffer.allocate(receiveBufferSize > 0 ? receiveBufferSize : DEFAULT_READ_BUFFER_SIZE);
  }

  protected void queue(WebSocketImpl ws) throws InterruptedException {
    if (ws.getWorkerThread() == null) {
      ws.setWorkerThread(decoders
          .get((queueinvokes.getAndIncrement() & Integer.MAX_VALUE) % decoders.size()));
    }
    ws.getWorkerThread().put(ws);
  }

  private ByteBuffer takeBuffer() throws InterruptedException {
    return buffers.take();
  }

  private void pushBuffer(ByteBuffer buf) throws InterruptedException {
    if (buffers.size() > queuesize.intValue()) {
      return;
    }
    buffers.put(buf);
  }

  private void handshakeDone(WebSocket conn) {
    for (IoLoop loop : ioLoops) {
      loop.pendingHandshakes.remove(conn);
    }
  }

  private void wakeup(WebSocket conn) {
    SelectionKey key = ((WebSocketImpl) conn).getSelectionKey();
    (key != null ? key.selector() : selector).wakeup();
  }

  private void handleIOException(SelectionKey key, WebSocket conn, IOException ex) {
    // onWebsocketError( conn, ex );// conn may be null here
    if (key != null) {
      key.cancel();
    }
    if (conn != null) {
      conn.closeConnection(CloseFrame.ABNORMAL_CLOSE, ex.getMessage());
    } else if (key != null) {
      SelectableChannel channel = key.channel();
      if (channel != null && channel
          .isOpen()) { // this could be the case if the IOException ex is a SSLException
        try {
          channel.close();
        } catch (IOException e) {
          // there is nothing that must be done here
        }
        log.trace("Connection closed because of exception", ex);
      }
    }
  }

  private void handleFatal(WebSocket conn, Exception e) {
    log.error("Shutdown due to fatal error", e);
    try {
      onError(conn, e);
    } catch (Exception ex2) {
      log.error("Exception in onError while handling fatal error", ex2);
    }

    String causeMessage = e.getCause() != null ? " caused by " + e.getCause().getClass().getName() : "";
    String errorMessage = "Got error on server side: " + e.getClass().getName() + causeMessage;
    try {
      stop(0, errorMessage);
    } catch (InterruptedException e1) {
      Thread.currentThread().interrupt();
      log.error("Interrupt during stop", e);
      try {
        onError(null, e1);
      } catch (Exception ex2) {
        log.error("Exception in onError while handling interrupt during stop", ex2);
      }
    }

    //Shutting down WebSocketWorkers, see #222
    if (decoders != null) {
      for (WebSocketWorker w : decoders) {
        w.interrupt();
      }
    }
    if (selectorthread != null) {
      selectorthread.interrupt();
    }
  }

  @Override
  public final void onWebsocketMessage(WebSocket conn, String message) {
    onMessage(conn, message);
  }


  @Override
  public final void onWebsocketMessage(WebSocket conn, ByteBuffer blob) {
    onMessage(conn, blob);
  }

  @Override
  public final void onWebsocketOpen(WebSocket conn, Handshakedata handshake) {
    handshakeDone(conn);
    if (addConnection(conn)) {
      try {
        onOpen(conn, (ClientHandshake) handshake);
      } catch (Exception e) {
        log.error("Exception in onOpen", e);
        try {
          onError(conn, e);
        } catch (Exception ex2) {
          log.error("Exception in onError while handling onOpen", ex2);
        }
      }
    }
  }

  @Override
  public final void onWebsocketClose(WebSocket conn, int code, String reason, boolean remote) {
    handshakeDone(conn);
    wakeup(conn);
    try {
      if (removeConnection(conn)) {
        try {
          onClose(conn, code, reason, remote);
        } catch (Exception e) {
          log.error("Exception in onClose", e);
          try {
            onError(conn, e);
          } catch (Exception ex2) {
            log.error("Exception in onError while handling onClose", ex2);
          }
        }
      }
    } finally {
      try {
        releaseBuffers(conn);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }

  }

  /**
   * This method performs remove operations on the connection and therefore also gives control over
   * whether the operation shall be synchronized
   * <p>
   * {@link #WebSocketServer(InetSocketAddress, int, List, Collection)} allows to specify a
   * collection which will be used to store current connections in.<br> Depending on the type on the
   * connection, modifications of that collection may have to be synchronized.
   *
   * @param ws The Websocket connection which should be removed
   * @return Removing connection successful
   */
  protected boolean removeConnection(WebSocket ws) {
    boolean removed = false;
    synchronized (connections) {
      if (this.connections.contains(ws)) {
        removed = this.connections.remove(ws);
      } else {
        //Don't throw an assert error if the ws is not in the list. e.g. when the other endpoint did not send any handshake. see #512
        log.trace(
            "Removing connection which is not in the connections collection! Possible no handshake received! {}",
            ws);
      }
    }
    if (isclosed.get() && connections.isEmpty()) {
      selectorthread.interrupt();
    }
    return removed;
  }

  /**
   * @param ws the Websocket connection which should be added
   * @return Adding connection successful
   * @see #removeConnection(WebSocket)
   */
  protected boolean addConnection(WebSocket ws) {
    if (!isclosed.get()) {
      synchronized (connections) {
        return this.connections.add(ws);
      }
    } else {
      // This case will happen when a new connection gets ready while the server is already stopping.
      ws.close(CloseFrame.GOING_AWAY);
      return true;// for consistency sake we will make sure that both onOpen will be called
    }
  }

  @Override
  public final void onWebsocketError(WebSocket conn, Exception ex) {
    try {
      onError(conn, ex);
    } catch (Exception ex2) {
      log.error("Exception in onError", ex2);
    }
  }

  @Override
  public final void onWriteDemand(WebSocket w) {
    WebSocketImpl conn = (WebSocketImpl) w;
    try {
      if (conn.getSelectionKey().interestOps() == (SelectionKey.OP_READ | SelectionKey.OP_WRITE)) {
        return; // requested already, doWrite checks the queue again after it revoked the request
      }
      conn.getSelectionKey().interestOps(SelectionKey.OP_READ | SelectionKey.OP_WRITE);
    } catch (CancelledKeyException | ClosedSelectorException e) {
      // the thread which cancels key is responsible for possible cleanup
      conn.outQueue.clear();
    }
    wakeup(conn);
  }

  @Override
  public void onWebsocketCloseInitiated(WebSocket conn, int code, String reason) {
    onCloseInitiated(conn, code, reason);
  }

  @Override
  public void onWebsocketClosing(WebSocket conn, int code, String reason, boolean remote) {
    onClosing(conn, code, reason, remote);

  }

  public void onCloseInitiated(WebSocket conn, int code, String reason) {
  }

  public void onClosing(WebSocket conn, int code, String reason, boolean remote) {

  }

  public final void setWebSocketFactory(WebSocketServerFactory wsf) {
    if (this.wsf != null) {
      this.wsf.close();
    }
    this.wsf = wsf;
  }

  public final WebSocketFactory getWebSocketFactory() {
    return wsf;
  }

  /**
   * Returns whether a new connection shall be accepted or not.<br> Therefore method is well suited
   * to implement some kind of connection limitation.<br>
   *
   * @param key the SelectionKey for the new connection
   * @return Can this new connection be accepted
   * @see #onOpen(WebSocket, ClientHandshake)
   * @see #onWebsocketHandshakeReceivedAsServer(WebSocket, Draft, ClientHandshake)
   **/
  protected boolean onConnect(SelectionKey key) {
    return true;
  }

  /**
   * Getter to return the socket used by this specific connection
   *
   * @param conn The specific connection
   * @return The socket used by this connection
   */
  private Socket getSocket(WebSocket conn) {
    WebSocketImpl impl = (WebSocketImpl) conn;
    return ((SocketChannel) impl.getSelectionKey().channel()).socket();
  }

  @Override
  public InetSocketAddress getLocalSocketAddress(WebSocket conn) {
    return (InetSocketAddress) getSocket(conn).getLocalSocketAddress();
  }

  @Override
  public InetSocketAddress getRemoteSocketAddress(WebSocket conn) {
    return (InetSocketAddress) getSocket(conn).getRemoteSocketAddress();
  }

  /**
   * Called after an opening handshake has been performed and the given websocket is ready to be
   * written on.
   *
   * @param conn      The <code>WebSocket</code> instance this event is occurring on.
   * @param handshake The handshake of the websocket instance
   */
  public abstract void onOpen(WebSocket conn, ClientHandshake handshake);

  /**
   * Called after the websocket connection has been closed.
   *
   * @param conn   The <code>WebSocket</code> instance this event is occurring on.
   * @param code   The codes can be looked up here: {@link CloseFrame}
   * @param reason Additional information string
   * @param remote Returns whether or not the closing of the connection was initiated by the remote
   *               host.
   **/
  public abstract void onClose(WebSocket conn, int code, String reason, boolean remote);

  /**
   * Callback for string messages received from the remote host
   *
   * @param conn    The <code>WebSocket</code> instance this event is occurring on.
   * @param message The UTF-8 decoded message that was received.
   * @see #onMessage(WebSocket, ByteBuffer)
   **/
  public abstract void onMessage(WebSocket conn, String message);

  /**
   * Called when errors occurs. If an error causes the websocket connection to fail {@link
   * #onClose(WebSocket, int, String, boolean)} will be called additionally.<br> This method will be
   * called primarily because of IO or protocol errors.<br> If the given exception is an
   * RuntimeException that probably means that you encountered a bug.<br>
   *
   * @param conn Can be null if there error does not belong to one specific websocket. For example
   *             if the servers port could not be bound.
   * @param ex   The exception causing this error
   **/
  public abstract void onError(WebSocket conn, Exception ex);

  /**
   * Called when the server started up successfully.
   * <p>
   * If any error occurred, onError is called instead.
   */
  public abstract void onStart();

  /**
   * Callback for binary messages received from the remote host
   *
   * @param conn    The <code>WebSocket</code> instance this event is occurring on.
   * @param message The binary message that was received.
   * @see #onMessage(WebSocket, ByteBuffer)
   **/
  public void onMessage(WebSocket conn, ByteBuffer message) {
  }

  /**
   * Send a text to all connected endpoints
   *
   * @param text the text to send to the endpoints
   */
  public void broadcast(String text) {
    broadcast(text, connections);
  }

  /**
   * Send a byte array to all connected endpoints
   *
   * @param data the data to send to the endpoints
   */
  public void broadcast(byte[] data) {
    broadcast(data, connections);
  }

  /**
   * Send a ByteBuffer to all connected endpoints
   *
   * @param data the data to send to the endpoints
   */
  public void broadcast(ByteBuffer data) {
    broadcast(data, connections);
  }

  /**
   * Send a byte array to a specific collection of websocket connections
   *
   * @param data    the data to send to the endpoints
   * @param clients a collection of endpoints to whom the text has to be send
   */
  public void broadcast(byte[] data, Collection<WebSocket> clients) {
    if (data == null || clients == null) {
      throw new IllegalArgumentException();
    }
    broadcast(ByteBuffer.wrap(data), clients);
  }

  /**
   * Send a ByteBuffer to a specific collection of websocket connections
   *
   * @param data    the data to send to the endpoints
   * @param clients a collection of endpoints to whom the text has to be send
   */
  public void broadcast(ByteBuffer data, Collection<WebSocket> clients) {
    if (data == null || clients == null) {
      throw new IllegalArgumentException();
    }
    doBroadcast(data, clients);
  }

  /**
   * Send a text to a specific collection of websocket connections
   *
   * @param text    the text to send to the endpoints
   * @param clients a collection of endpoints to whom the text has to be send
   */
  public void broadcast(String text, Collection<WebSocket> clients) {
    if (text == null || clients == null) {
      throw new IllegalArgumentException();
    }
    doBroadcast(text, clients);
  }

  /**
   * Private method to cache all the frames to improve memory footprint and conversion time
   *
   * @param data    the data to broadcast
   * @param clients the clients to send the message to
   */
  private void doBroadcast(Object data, Collection<WebSocket> clients) {
    String strData = null;
    if (data instanceof String) {
      strData = (String) data;
    }
    ByteBuffer byteData = null;
    if (data instanceof ByteBuffer) {
      byteData = (ByteBuffer) data;
    }
    if (strData == null && byteData == null) {
      return;
    }
    Map<Draft, List<Framedata>> draftFrames = new HashMap<>();
    List<WebSocket> clientCopy;
    synchronized (clients) {
      clientCopy = new ArrayList<>(clients);
    }
    for (WebSocket client : clientCopy) {
      if (client != null) {
        Draft draft = client.getDraft();
        fillFrames(draft, draftFrames, strData, byteData);
        try {
          client.sendFrame(draftFrames.get(draft));
        } catch (WebsocketNotConnectedException e) {
          //Ignore this exception in this case
        }
      }
    }
  }

  /**
   * Fills the draftFrames with new data for the broadcast
   *
   * @param draft       The draft to use
   * @param draftFrames The list of frames per draft to fill
   * @param strData       the string data, can be null
   * @param byteData       the byte buffer data, can be null
   */
  private void fillFrames(Draft draft, Map<Draft, List<Framedata>> draftFrames, String strData,
      ByteBuffer byteData) {
    if (!draftFrames.containsKey(draft)) {
      List<Framedata> frames = null;
      if (strData != null) {
        frames = draft.createFrames(strData, false);
      }
      if (byteData != null) {
        frames = draft.createFrames(byteData, false);
      }
      if (frames != null) {
        draftFrames.put(draft, frames);
      }
    }
  }

  /**
   * This class is used to process incoming data
   */
  public class WebSocketWorker extends Thread {

    private BlockingQueue<WebSocketImpl> iqueue;

    public WebSocketWorker() {
      iqueue = new LinkedBlockingQueue<>();
      setName("WebSocketWorker-" + getId());
      setUncaughtExceptionHandler(new UncaughtExceptionHandler() {
        @Override
        public void uncaughtException(Thread t, Throwable e) {
          log.error("Uncaught exception in thread {}: {}", t.getName(), e);
        }
      });
    }

    public void put(WebSocketImpl ws) throws InterruptedException {
      iqueue.put(ws);
    }

    @Override
    public void run() {
      WebSocketImpl ws = null;
      try {
        while (true) {
          ByteBuffer buf;
          ws = iqueue.take();
          buf = ws.inQueue.poll();
          assert (buf != null);
          doDecode(ws, buf);
          ws = null;
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } catch (VirtualMachineError | ThreadDeath | LinkageError e) {
        log.error("Got fatal error in worker thread {}", getName());
        Exception exception = new Exception(e);
        handleFatal(ws, exception);
      } catch (Throwable e) {
        log.error("Uncaught exception in thread {}: {}", getName(), e);
        if (ws != null) {
          Exception exception = new Exception(e);
          onWebsocketError(ws, exception);
          ws.close();
        }
      }
    }

    /**
     * call ws.decode on the byteBuffer
     *
     * @param ws  the Websocket
     * @param buf the buffer to decode to
     * @throws InterruptedException thrown by pushBuffer
     */
    private void doDecode(WebSocketImpl ws, ByteBuffer buf) throws InterruptedException {
      try {
        ws.decode(buf);
      } catch (Exception e) {
        log.error("Error while reading from remote connection", e);
      } finally {
        pushBuffer(buf);
      }
    }
  }

  /**
   * Does the I/O, including the encryption, of some of the connections
   */
  private class IoLoop implements Runnable {

    private final Selector selector;

    private volatile Thread thread;

    /**
     * Accepted by the selectorthread, but not yet registered at the selector
     */
    private final Queue<SocketChannel> accepted = new ConcurrentLinkedQueue<>();

    /**
     * The connections for which the channel has buffered data to read
     */
    private final Queue<WebSocketImpl> iqueue = new ArrayDeque<>();

    /**
     * The accepted connections which are not open yet, with the {@link System#nanoTime()} at which
     * they get closed
     */
    private final Map<WebSocket, Long> pendingHandshakes = new ConcurrentHashMap<>();

    IoLoop(Selector selector) {
      this.selector = selector;
    }

    /**
     * Only an estimation, since other threads change it
     */
    int getConnectionCount() {
      int keys = selector.keys().size() + accepted.size();
      return thread == selectorthread ? keys - 1 : keys; // do not count the server socket
    }

    void add(SocketChannel channel) {
      accepted.add(channel);
      selector.wakeup();
    }

    /**
     * Only used for the additional threads
     */
    @Override
    public void run() {
      try {
        loop();
      } finally {
        closeAccepted();
        try {
          selector.close();
        } catch (IOException e) {
          log.error("IOException during selector.close", e);
        }
      }
    }

    private void closeAccepted() {
      SocketChannel channel;
      while ((channel = accepted.poll()) != null) {
        closeQuietly(channel);
      }
    }

    private void closeQuietly(SocketChannel channel) {
      try {
        channel.close();
      } catch (IOException e) {
        log.trace("Exception during channel.close", e);
      }
    }

    void loop() {
      try {
        while (!thread.isInterrupted() && !isShutdownDone()) {
          SelectionKey key = null;
          try {
            registerAccepted();
            long selectTimeout = closeExpiredHandshakes();
            if (stopping) {
              selectTimeout = 5;
            }
            if (selector.select(selectTimeout) > 0 && stopping) {
              lastActivity = System.nanoTime();
            }
            Iterator<SelectionKey> i = selector.selectedKeys().iterator();

            while (i.hasNext()) {
              key = i.next();
              i.remove();

              if (!key.isValid()) {
                continue;
              }

              if (key.isAcceptable()) {
                doAccept(key);
                continue;
              }

              if (key.isReadable() && !doRead(key)) {
                continue;
              }

              if (key.isWritable()) {
                doWrite(key);
              }
            }
            doAdditionalRead();
          } catch (CancelledKeyException e) {
            // an other thread may cancel the key
          } catch (ClosedByInterruptException e) {
            return; // do the same stuff as when InterruptedException is thrown
          } catch (WrappedIOException ex) {
            handleIOException(key, ex.getConnection(), ex.getIOException());
          } catch (IOException ex) {
            handleIOException(key, null, ex);
          } catch (InterruptedException e) {
            // FIXME controlled shutdown (e.g. take care of buffermanagement)
            Thread.currentThread().interrupt();
          }
        }
      } catch (RuntimeException e) {
        // should hopefully never occur
        handleFatal(null, e);
      } finally {
        closeConnections();
      }
    }

    private boolean isShutdownDone() {
      return stopping && System.nanoTime() - lastActivity > TimeUnit.MILLISECONDS.toNanos(25);
    }

    /**
     * Close the connections which did not complete the close handshake in time
     */
    private void closeConnections() {
      for (SelectionKey key : new ArrayList<>(selector.keys())) {
        if (key.attachment() instanceof WebSocketImpl) {
          ((WebSocketImpl) key.attachment()).eot();
        }
      }
    }

    private void registerAccepted() throws InterruptedException {
      SocketChannel channel;
      while ((channel = accepted.poll()) != null) {
        try {
          register(channel);
        } catch (ClosedByInterruptException e) {
          Thread.currentThread().interrupt();
          return;
        } catch (IOException e) {
          // e.g. the client is gone already, this must not affect the others
          log.trace("Accepted connection could not be used", e);
          closeQuietly(channel);
        }
      }
    }

    private void register(SocketChannel channel) throws IOException, InterruptedException {
      channel.configureBlocking(false);
      Socket socket = channel.socket();
      socket.setTcpNoDelay(isTcpNoDelay());
      socket.setKeepAlive(true);
      WebSocketImpl w = wsf.createWebSocket(WebSocketServer.this, drafts);
      w.setSelectionKey(channel.register(selector, SelectionKey.OP_READ, w));
      try {
        w.setChannel(wsf.wrapChannel(channel, w.getSelectionKey()));
        allocateBuffers(w);
        int timeout = handshakeTimeout;
        if (timeout > 0) {
          pendingHandshakes.put(w, System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout));
        }
      } catch (IOException ex) {
        if (w.getSelectionKey() != null) {
          w.getSelectionKey().cancel();
        }

        handleIOException(w.getSelectionKey(), null, ex);
      }
    }

    /**
     * Close all connections which did not complete the handshake in time
     *
     * @return the milliseconds until the next connection expires, 0 if there is none
     */
    private long closeExpiredHandshakes() {
      // ponytail: scans all pending handshakes per select, use a queue ordered by time if this shows up
      long now = System.nanoTime();
      long next = Long.MAX_VALUE;
      for (Map.Entry<WebSocket, Long> entry : pendingHandshakes.entrySet()) {
        long remaining = entry.getValue() - now;
        if (remaining > 0) {
          next = Math.min(next, remaining);
        } else if (pendingHandshakes.remove(entry.getKey()) != null) {
          log.trace("Handshake timed out: {}", entry.getKey());
          entry.getKey().closeConnection(CloseFrame.NEVER_CONNECTED, "handshake timed out");
        }
      }
      return next == Long.MAX_VALUE ? 0 : TimeUnit.NANOSECONDS.toMillis(next) + 1;
    }

    /**
     * Do an additional read
     *
     * @throws InterruptedException thrown by taking a buffer
     */
    private void doAdditionalRead() throws InterruptedException {
      WebSocketImpl conn;
      while (!iqueue.isEmpty()) {
        conn = iqueue.remove();
        WrappedByteChannel c = ((WrappedByteChannel) conn.getChannel());
        ByteBuffer buf = takeBuffer();
        try {
          if (SocketChannelIOHelper.readMore(buf, conn, c)) {
            iqueue.add(conn);
          }
          if (buf.hasRemaining()) {
            conn.inQueue.put(buf);
            queue(conn);
          } else {
            pushBuffer(buf);
          }
        } catch (IOException e) {
          pushBuffer(buf);
          // only this connection is affected, not the one whose key was selected last
          handleIOException(conn.getSelectionKey(), conn, e);
        }
      }
    }

    /**
     * Execute a read operation
     *
     * @param key the selectionkey to read off
     * @return true, if the read was successful, or false if there was an error
     * @throws InterruptedException thrown by taking a buffer
     * @throws IOException          if an error happened during read
     */
    private boolean doRead(SelectionKey key) throws InterruptedException, WrappedIOException {
      WebSocketImpl conn = (WebSocketImpl) key.attachment();
      ByteBuffer buf = takeBuffer();
      if (conn.getChannel() == null) {
        key.cancel();

        handleIOException(key, conn, new IOException());
        return false;
      }
      try {
        if (SocketChannelIOHelper.read(buf, conn, conn.getChannel())) {
          if (buf.hasRemaining()) {
            conn.inQueue.put(buf);
            queue(conn);
            if (conn.getChannel() instanceof WrappedByteChannel && ((WrappedByteChannel) conn
                .getChannel()).isNeedRead()) {
              iqueue.add(conn);
            }
          } else {
            pushBuffer(buf);
          }
        } else {
          pushBuffer(buf);
        }
      } catch (IOException e) {
        pushBuffer(buf);
        throw new WrappedIOException(conn, e);
      }
      return true;
    }

    /**
     * Execute a write operation
     *
     * @param key the selectionkey to write on
     * @throws IOException if an error happened during batch
     */
    private void doWrite(SelectionKey key) throws WrappedIOException {
      WebSocketImpl conn = (WebSocketImpl) key.attachment();
      try {
        if (SocketChannelIOHelper.batch(conn, conn.getChannel()) && key.isValid()) {
          key.interestOps(SelectionKey.OP_READ);
          // Another thread may have requested a write before the line above revoked it
          if (!conn.outQueue.isEmpty() || (conn.getChannel() instanceof WrappedByteChannel
              && ((WrappedByteChannel) conn.getChannel()).isNeedWrite())) {
            key.interestOps(SelectionKey.OP_READ | SelectionKey.OP_WRITE);
          }
        }
        // The end of a TLS handshake may have been received together with the first data
        if (conn.getChannel() instanceof WrappedByteChannel && ((WrappedByteChannel) conn
            .getChannel()).isNeedRead()) {
          iqueue.add(conn);
        }
      } catch (IOException e) {
        throw new WrappedIOException(conn, e);
      }
    }
  }
}
