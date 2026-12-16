package org.dkf.jed2k;

import org.dkf.jed2k.exception.BaseErrorCode;
import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketOption;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.NotYetConnectedException;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.util.Iterator;
import java.util.LinkedList;

public abstract class Connection implements Dispatcher {
    private final Logger log = LoggerFactory.getLogger(Connection.class);

    /**
     * NIO infrastructure
     */
    SocketChannel socket;
    SelectionKey key = null;

    /**
     * buffer for incoming packet's body
     */
    private ByteBuffer bufferIncoming;

    /**
     * buffer for outgoing packets, can contain more than one packet at the same time
     */
    private ByteBuffer bufferOutgoing;

    /**
     * order for packets to send to remote peer
     */
    private LinkedList<Serializable> outgoingOrder = new LinkedList<Serializable>();

    /**
     * outgoing order has pending packets or prewious write operation still in progress
     */
    private boolean writeInProgress = false;

    /**
     * packets parser object
     */
    private final PacketCombiner packetCombainer;

    /**
     * origin
     */
    final Session session;

    /**
     * last received packet's header
     */
    protected PacketHeader header = new PacketHeader();

    /**
     * small buffer for processing packet's headers only
     */
    private ByteBuffer headerBuffer = ByteBuffer.allocate(PacketHeader.SIZE);

    // ---- eMule protocol obfuscation (RC4), see crypt/Obfuscation ----
    /** Handshake in progress (outgoing, or incoming once the first byte showed it). */
    protected org.dkf.jed2k.crypt.Obfuscation obfuscation = null;
    /** Incoming connection: the first byte decides between plain and obfuscated. */
    private boolean firstByteUndecided = false;
    private org.dkf.jed2k.crypt.Rc4 txCipher = null;
    private org.dkf.jed2k.crypt.Rc4 rxCipher = null;
    /** Handshake bytes still to write (already in their final, possibly encrypted, form). */
    private ByteBuffer rawOut = null;

    /** True once the stream is obfuscated in both directions. */
    public boolean isObfuscated() { return txCipher != null && rxCipher != null; }

    /** Time since bytes last came from the other side, in ms (a large list still arriving, VF-5). */
    public long millisSinceReceive() { return Time.currentTime() - lastReceive; }
    private Statistics stat = new Statistics();
    long lastReceive = Time.currentTime();
    private boolean disconnecting = false;

    /** CX-41: the socket buffers chosen in the settings (0 = left to the system). */
    private void tune(SocketChannel s, Settings st) {
        try {
            if (st.socketSendBuffer > 0) s.setOption(StandardSocketOptions.SO_SNDBUF, st.socketSendBuffer);
            if (st.socketReceiveBuffer > 0) s.setOption(StandardSocketOptions.SO_RCVBUF, st.socketReceiveBuffer);
        } catch (IOException | UnsupportedOperationException e) {
            log.debug("socket buffers not set: {}", e.getMessage());
        }
    }

    /** A socket option of this link, null when it cannot be read (diagnostic and tests). */
    public <T> T socketOption(SocketOption<T> option) {
        try {
            return socket != null ? socket.getOption(option) : null;
        } catch (IOException | UnsupportedOperationException e) {
            return null;
        }
    }

    protected Connection(ByteBuffer bufferIncoming,
            ByteBuffer bufferOutgoing,
            PacketCombiner packetCombiner,
            Session session) throws IOException {
        this.bufferIncoming = bufferIncoming;
        this.bufferOutgoing = bufferOutgoing;
        this.incomingCapacity = bufferIncoming.capacity();
        this.outgoingCapacity = bufferOutgoing.capacity();
        this.bufferIncoming.order(ByteOrder.LITTLE_ENDIAN);
        this.bufferOutgoing.order(ByteOrder.LITTLE_ENDIAN);
        this.headerBuffer.order(ByteOrder.LITTLE_ENDIAN);
        this.packetCombainer = packetCombiner;
        this.session = session;
        socket = SocketChannel.open();
        java.net.InetAddress bind = session.bindAddress;
        if (bind != null) socket.bind(new java.net.InetSocketAddress(bind, 0));
        tune(socket, session.settings);
        socket.configureBlocking(false);
        key = socket.register(session.selector, SelectionKey.OP_CONNECT, this);
    }

    protected Connection(ByteBuffer bufferIncoming,
            ByteBuffer bufferOutgoing,
            PacketCombiner packetCombiner,
            Session session, SocketChannel socket) throws IOException {
        this.bufferIncoming = bufferIncoming;
        this.bufferOutgoing = bufferOutgoing;
        this.incomingCapacity = bufferIncoming.capacity();
        this.outgoingCapacity = bufferOutgoing.capacity();
        this.bufferIncoming.order(ByteOrder.LITTLE_ENDIAN);
        this.bufferOutgoing.order(ByteOrder.LITTLE_ENDIAN);
        this.headerBuffer.order(ByteOrder.LITTLE_ENDIAN);
        this.packetCombainer = packetCombiner;
        this.session = session;
        if (socket != null) {
            this.socket = socket;
            tune(socket, session.settings);
            this.socket.configureBlocking(false);
            key = socket.register(session.selector, SelectionKey.OP_READ, this);
            firstByteUndecided = session.obfuscationMode > 0;
        }
    }

    public void onConnectable() {
        try {
            socket.finishConnect();
            if (proxyTarget != null) {
                // Talk to the SOCKS5 proxy first; the eD2k side starts once it says "connected".
                proxyStage = 1;
                key.interestOps(SelectionKey.OP_READ);
                rawOut = ByteBuffer.wrap(Socks5.greeting(session.proxyUser != null));
                flushRaw();
                lastReceive = Time.currentTime();
                return;
            }
            connectedToTarget();
        } catch(IOException e) {
            log.error("[connection on connectable] {} i/o error {}", getEndpoint(), e);
            close(ErrorCode.IO_EXCEPTION);
        } catch(JED2KException e) {
            log.error("[connection on connectable] {} jed2k error {}", getEndpoint(), e);
            close(e.getErrorCode());
        } catch(RuntimeException e) {
            log.error("[connection on connectable] {} runtime error {}", getEndpoint(), e.toString());
            close(ErrorCode.INTERNAL_ERROR);
        } catch(Exception e) {
            log.error("[connection on connectable] {} error {}", getEndpoint(), e);
            close(ErrorCode.NOT_CONNECTED);
        }
    }

    /** Where we really connect when a SOCKS5 proxy is used (null: direct). */
    protected volatile InetSocketAddress proxyTarget = null;
    /** 0 none or done; 1 method answer; 2 login answer; 3 connect answer. */
    private int proxyStage = 0;
    private ByteBuffer proxyIn = null;

    /** Reads the proxy's answers; true while the tunnel is not open yet. */
    private boolean proxyNegotiate() throws JED2KException, IOException {
        if (proxyIn == null) proxyIn = ByteBuffer.allocate(proxyStage == 3 ? 4 : 2);
        int n = socket.read(proxyIn);
        if (n == -1) throw new JED2KException(ErrorCode.END_OF_STREAM);
        if (proxyIn.hasRemaining()) return true;
        byte[] got = proxyIn.array();
        if (proxyStage == 1) {
            int method = Socks5.method(got);
            proxyIn = null;
            if (method == 2) {
                proxyStage = 2;
                rawOut = ByteBuffer.wrap(Socks5.login(session.proxyUser, session.proxyPass));
            } else {
                proxyStage = 3;
                rawOut = ByteBuffer.wrap(Socks5.connect(proxyTarget));
            }
            flushRaw();
            return true;
        }
        if (proxyStage == 2) {
            if (got[1] != 0) throw new JED2KException(ErrorCode.NOT_CONNECTED);
            proxyIn = null;
            proxyStage = 3;
            rawOut = ByteBuffer.wrap(Socks5.connect(proxyTarget));
            flushRaw();
            return true;
        }
        // stage 3: VER REP RSV ATYP, then the bound address we skip
        if (got.length == 4) {
            if (got[1] != 0) throw new JED2KException(ErrorCode.NOT_CONNECTED);
            int rest = Socks5.addressLength(got[3]);
            if (rest < 0) throw new JED2KException(ErrorCode.NOT_CONNECTED);
            proxyIn = ByteBuffer.allocate(rest);
            return true;
        }
        proxyIn = null;
        proxyStage = 0;
        try {
            connectedToTarget();
        } catch (IOException e) {
            throw new JED2KException(ErrorCode.IO_EXCEPTION);
        }
        return false;
    }

    /** The stream reaches the other client (directly or through the proxy): start eD2k. */
    private void connectedToTarget() throws JED2KException, IOException {
        if (obfuscation != null) {
            // Drop OP_CONNECT: packets are held until the handshake ends, so nothing else would.
            key.interestOps(SelectionKey.OP_READ);
            rawOut = ByteBuffer.wrap(obfuscation.request());
            flushRaw();
        }
        onConnect();
        lastReceive = Time.currentTime();
    }

    protected void processHeader() throws JED2KException {
        assert(!header.isDefined());
        assert(headerBuffer.remaining() != 0);

        int bytes;
        try {
            bytes = readDecrypt(headerBuffer);
        }
        catch(NotYetConnectedException e) {
            throw new JED2KException(ErrorCode.NOT_CONNECTED);
        }
        catch(IOException e) {
            throw new JED2KException(ErrorCode.IO_EXCEPTION);
        }

        if (bytes == -1) throw new JED2KException(ErrorCode.END_OF_STREAM);

        if (headerBuffer.remaining() == 0) {
            headerBuffer.flip();
            assert(headerBuffer.remaining() == PacketHeader.SIZE);
            header.get(headerBuffer);
            headerBuffer.clear();
            int serviceSize = packetCombainer.serviceSize(header);
            validatePacketSize(header, serviceSize);

            // re-create buffer temp code
            if (bufferIncoming.capacity() < serviceSize) {
                log.debug("re-create incoming buffer to {}", serviceSize);
                bufferIncoming = ByteBuffer.allocate(serviceSize);
                bufferIncoming.order(ByteOrder.LITTLE_ENDIAN);
            }

            bufferIncoming.limit(packetCombainer.serviceSize(header));
            log.trace("processHeader: {} await bytes: {}", header.toString(), packetCombainer.serviceSize(header));
            stat.receiveBytes(PacketHeader.SIZE, 0);
        }
    }

    /**
     * override this method if you need special behaviour in peer or server connection
     * @throws JED2KException
     */
    void validatePacketSize(int packetSize) throws JED2KException {
        if (packetSize < 0) throw new JED2KException(ErrorCode.PACKET_SIZE_INCORRECT);
        if (packetSize > Constants.BLOCK_SIZE_INT) throw new JED2KException(ErrorCode.PACKET_SIZE_OVERFLOW);
    }

    /** Same check, with the limit [maxPacketSize] gives for this packet (VF-1). */
    void validatePacketSize(PacketHeader h, int packetSize) throws JED2KException {
        if (packetSize < 0) throw new JED2KException(ErrorCode.PACKET_SIZE_INCORRECT);
        if (packetSize > Math.max(Constants.BLOCK_SIZE_INT, maxPacketSize(h))) throw new JED2KException(ErrorCode.PACKET_SIZE_OVERFLOW);
    }

    /**
     * Largest body accepted for the packet [h] announces: one block of file data by default.
     * A peer connection accepts more for the lists of shared files (VF-1), as eMule and aMule do.
     */
    protected int maxPacketSize(PacketHeader h) { return Constants.BLOCK_SIZE_INT; }

    /** Buffer sizes given at creation: a buffer grown for one large packet goes back to them (VF-2). */
    private final int incomingCapacity;
    private final int outgoingCapacity;

    protected void processBody() throws JED2KException {
        if(bufferIncoming.remaining() != 0) {
            int bytes;

            try {
                bytes = readDecrypt(bufferIncoming);
            }
            catch(NotYetConnectedException e) {
                throw new JED2KException(ErrorCode.NOT_CONNECTED);
            }
            catch(IOException e) {
                throw new JED2KException(ErrorCode.IO_EXCEPTION);
            }

            if (bytes == -1) throw new JED2KException(ErrorCode.END_OF_STREAM);
        }

        if (bufferIncoming.remaining() == 0) {
            bufferIncoming.flip();
            stat.receiveBytes(bufferIncoming.remaining(), 0);
            Serializable packet = packetCombainer.unpack(header, bufferIncoming);
            bufferIncoming.clear();
            // a large list grew the buffer: give the memory back once it is read (VF-2)
            if (bufferIncoming.capacity() > Math.max(incomingCapacity, Constants.BLOCK_SIZE_INT) * 2) {
                bufferIncoming = ByteBuffer.allocate(incomingCapacity);
                bufferIncoming.order(ByteOrder.LITTLE_ENDIAN);
            }
            if (packet != null && (packet instanceof Dispatchable)) {
                if (log.isTraceEnabled()) log.trace("{} << {}", this, packet.getClass().getSimpleName());
                ((Dispatchable)packet).dispatch(this);
            } else {
                log.warn("last packet null or is not Dispatchable!");
            }
            header.reset();
        }
    }

    protected final int readDecrypt(ByteBuffer b) throws IOException {
        int from = b.position();
        int n = socket.read(b);
        if (n > 0 && rxCipher != null) rxCipher.crypt(b, from, from + n);
        if (n > 0) onBytesRead(n);
        return n;
    }

    /** Reads the first byte or the handshake; true while the stream is not ready for packets. */
    private boolean negotiate() throws JED2KException, IOException {
        if (firstByteUndecided) {
            ByteBuffer one = ByteBuffer.allocate(1);
            int n = socket.read(one);
            if (n == -1) throw new JED2KException(ErrorCode.END_OF_STREAM);
            if (n == 0) return true;
            firstByteUndecided = false;
            byte b = one.get(0);
            if (b == PacketHeader.OP_EDONKEYPROT || b == PacketHeader.OP_EMULEPROT || b == PacketHeader.OP_PACKEDPROT) {
                if (session.obfuscationMode >= 3) throw new JED2KException(ErrorCode.OBFUSCATION_REQUIRED);
                headerBuffer.put(b); // a plain packet: this was its first byte
                return false;
            }
            obfuscation = org.dkf.jed2k.crypt.Obfuscation.incoming(session.getUserAgent().getValue(), session.obfuscationPadding);
        }
        if (obfuscation == null) return false;
        int want = obfuscation.wanted();
        if (want <= 0) return obfuscation.done() ? finishObfuscation() : true;
        ByteBuffer chunk = ByteBuffer.allocate(want);
        int n = socket.read(chunk);
        if (n == -1) throw new JED2KException(ErrorCode.END_OF_STREAM);
        if (n == 0) return true;
        byte[] reply = obfuscation.feed(chunk.array(), 0, n);
        if (obfuscation.failed()) throw new JED2KException(ErrorCode.OBFUSCATION_FAILED);
        if (reply != null) { rawOut = ByteBuffer.wrap(reply); flushRaw(); }
        return obfuscation.done() ? finishObfuscation() : true;
    }

    /** Handshake over: from now on everything goes through RC4. Packets held back go out. */
    private boolean finishObfuscation() {
        txCipher = obfuscation.send;
        rxCipher = obfuscation.receive;
        obfuscation = null;
        log.debug("{} obfuscated stream ready", getEndpoint());
        if (!outgoingOrder.isEmpty() && !writeInProgress && rawOut == null) {
            key.interestOps(SelectionKey.OP_WRITE | SelectionKey.OP_READ);
            onWriteable();
        }
        return false;
    }

    /** Writes pending handshake bytes; asks for OP_WRITE if the socket is full. */
    private void flushRaw() throws IOException {
        if (rawOut == null) return;
        socket.write(rawOut);
        if (rawOut.hasRemaining()) {
            key.interestOps(SelectionKey.OP_WRITE | SelectionKey.OP_READ);
        } else {
            rawOut = null;
        }
    }

    void onReadable() {
        try {
            if (proxyStage > 0) {
                boolean busy = proxyNegotiate();
                lastReceive = Time.currentTime();
                if (busy) return;
            }
            if (firstByteUndecided || obfuscation != null) {
                boolean busy = negotiate();
                lastReceive = Time.currentTime();
                if (busy) return;
            }
            if (!header.isDefined()) {
                processHeader();
                // if body dataSize for packet is zero - start process body explicitly now
                if (bufferIncoming.remaining() == 0) {
                    processBody();
                }
            } else {
                processBody();
            }

            lastReceive = Time.currentTime();
        } catch(JED2KException e) {
            log.error(e.toString());
            close(e.getErrorCode());
        } catch(IOException e) {
            close(ErrorCode.IO_EXCEPTION);
        } catch(RuntimeException e) {
            // paquet malformé : on ferme la connexion plutôt que le thread Session
            log.error("[connection on readable] {} runtime error {}", getEndpoint(), e.toString());
            close(ErrorCode.INTERNAL_ERROR);
        }
    }

    void onWriteable() {
        try {
            if (rawOut != null) {
                flushRaw();
                if (rawOut != null) return;
            }
            if (obfuscation != null || firstByteUndecided || proxyStage > 0) {
                // packets wait for the end of the handshake
                key.interestOps(SelectionKey.OP_READ);
                return;
            }
            // A previous write may have been partial: finish it before packing anything else,
            // otherwise the rest of a packet would be lost and the stream corrupted.
            if (bufferOutgoing.position() != 0 || bufferOutgoing.limit() != bufferOutgoing.capacity()) {
                if (bufferOutgoing.hasRemaining()) {
                    int n = socket.write(bufferOutgoing);
                    stat.sendBytes(n, 0);
                    if (bufferOutgoing.hasRemaining()) return; // still busy: wait for writeable again
                }
            }
            bufferOutgoing.clear();
            // a large packet (our list of shared files) grew the buffer: back to its size once sent (VF-2)
            if (bufferOutgoing.capacity() > Math.max(outgoingCapacity, Constants.BLOCK_SIZE_INT) * 2) {
                bufferOutgoing = ByteBuffer.allocate(outgoingCapacity);
                bufferOutgoing.order(ByteOrder.LITTLE_ENDIAN);
            }
            /**
             * previous buffer was completely sent to socket
             * obtain new write in progress status
             */
            writeInProgress = !outgoingOrder.isEmpty();
            Iterator<Serializable> itr = outgoingOrder.iterator();
            while(itr.hasNext()) {
            	// try to serialize packet into buffer
                Serializable s = itr.next();
                if (!packetCombainer.pack(s, bufferOutgoing)) {
                    if (bufferOutgoing.position() != 0) break;
                    // the packet is larger than the whole buffer (long file name, file data):
                    // grow the buffer once to fit it, instead of waiting forever
                    bufferOutgoing = ByteBuffer.allocate(PacketHeader.SIZE + s.bytesCount() + 16);
                    bufferOutgoing.order(ByteOrder.LITTLE_ENDIAN);
                    if (!packetCombainer.pack(s, bufferOutgoing)) throw new JED2KException(ErrorCode.PACKET_SIZE_OVERFLOW);
                }
                log.trace("{} >> {}", s.toString(), getEndpoint());
                itr.remove();
            }

            // if write in progress we have to have at least one packet in outgoing buffer
            // check write not in progress or outgoing buffer position not in begin of buffer
            assert(!writeInProgress || bufferOutgoing.position() != 0);

            /**
             * if write in progress send current all data in buffer to remote peer and wait writeable again
             */
            if (writeInProgress) {
                bufferOutgoing.flip();
                if (txCipher != null) txCipher.crypt(bufferOutgoing, 0, bufferOutgoing.limit());
                int n = socket.write(bufferOutgoing);
                stat.sendBytes(n, 0);
            } else {
                // write not in progress - wait for data from remote peer
                key.interestOps(SelectionKey.OP_READ);
                onOutgoingDrained();
            }
        }
        catch(JED2KException e) {
            log.error("[on writeable] jed2k exception {}", e);
            close(e.getErrorCode());
        }
        catch(NotYetConnectedException e) {
            log.error("[on writeable] not yet connected error {}", e);
            close(ErrorCode.NOT_CONNECTED);
        }
        catch (IOException e) {
            log.error("[on writeable] i/o error {}", e);
            close(ErrorCode.IO_EXCEPTION);
        }
        catch (RuntimeException e) {
            log.error("[on writeable] {} runtime error {}", getEndpoint(), e.toString());
            close(ErrorCode.INTERNAL_ERROR);
        }
    }

    /**
     * Back to reading after a chunk of file data. Keeps OP_WRITE while a packet waits (a block
     * request queued meanwhile would otherwise never leave and the link would stall), and keeps
     * reading off while the download limit holds it.
     */
    void doRead() {
        if (key == null || !key.isValid()) return;
        int ops = readingPaused ? 0 : SelectionKey.OP_READ;
        if (rawOut != null || writeInProgress || (!outgoingOrder.isEmpty() && obfuscation == null && !firstByteUndecided)) ops |= SelectionKey.OP_WRITE;
        key.interestOps(ops);
    }

    /** Bytes received (after decryption); peers count them against the download limit. */
    protected void onBytesRead(int n) { }

    /** Stops OP_READ events while the download limit is reached (writes go on). */
    protected final void pauseReading() {
        readingPaused = true;
        if (key != null && key.isValid()) key.interestOps(key.interestOps() & ~SelectionKey.OP_READ);
    }

    /** Reading stopped by the download limit (see [doRead]). */
    private boolean readingPaused = false;

    /** Called by the session when the bucket has bytes again. */
    void resumeReading() {
        readingPaused = false;
        if (key != null && key.isValid()) key.interestOps(key.interestOps() | SelectionKey.OP_READ);
    }

    protected abstract void onConnect() throws JED2KException;
    protected abstract void onDisconnect(BaseErrorCode ec);

    void connect(final InetSocketAddress address) throws JED2KException {
        try {
            InetSocketAddress proxy = session.proxy;
            java.net.InetAddress a = address.getAddress();
            // Local network and our own bridges stay direct (a proxy could not reach them).
            if (proxy != null && a != null && (session.proxyLocalToo || (!a.isLoopbackAddress() && !a.isSiteLocalAddress() && !a.isLinkLocalAddress()))) {
                proxyTarget = address;
                socket.connect(proxy);
                return;
            }
            socket.connect(address);
        } catch(IOException e) {
           log.error("[connection connect] {} connect I/O error {}", getEndpoint(), e);
           close(ErrorCode.IO_EXCEPTION);
        } catch(Exception e) {
            log.error("[connection connect] {} connect error {}", getEndpoint(), e);
            close(ErrorCode.INTERNAL_ERROR);
        }
    }

    void close(BaseErrorCode ec) {
        log.debug("{} close connection {} (unsent {} bytes, {} packets, interest {})", getEndpoint(), ec, pendingOutgoingBytes(), outgoingOrder.size(), key != null && key.isValid() ? key.interestOps() : -1);
        try {
            socket.close();
        }
        catch(IOException e) {
            log.error("[connection close ] {} socket i/o exception {}, ", getEndpoint(), e);
        }
        catch(Exception e) {
            log.error("[connection close ] {} socket exception {}", getEndpoint(), e);
        }
        finally {
            key.cancel();
            disconnecting = true;
            onDisconnect(ec);
        }
    }

    /** Called when every queued packet reached the socket (an uploader can queue more). */
    protected void onOutgoingDrained() {}

    protected void write(Serializable packet) {
        if (disconnecting) return;
        if (log.isTraceEnabled()) log.trace("{} >> {}", this, packet instanceof org.dkf.jed2k.protocol.RawPacket ? packet : packet.getClass().getSimpleName());
        outgoingOrder.add(packet);
        if (obfuscation != null || firstByteUndecided || rawOut != null || proxyStage > 0 || (proxyTarget != null && !socket.isConnected())) return; // sent after the handshake
        if (!writeInProgress) {
            // keep reading while writing: an uploading client sends its next requests meanwhile
            key.interestOps(SelectionKey.OP_WRITE | SelectionKey.OP_READ);
            onWriteable();
        }
    }

    /** Sending state, for the log when an upload stalls. */
    public String ioState() {
        int ops = key != null && key.isValid() ? key.interestOps() : -1;
        return "attente " + pendingOutgoingBytes() + " o, " + outgoingOrder.size() + " paquets, intérêt " + ops
            + (writeInProgress ? ", écriture en cours" : "") + (rawOut != null ? ", poignée de main" : "")
            + (readingPaused ? ", lecture suspendue" : "") + (obfuscation != null || firstByteUndecided ? ", chiffrement non décidé" : "")
            + (disconnecting ? ", fermée" : "");
    }

    /** Bytes waiting to be sent: packets not yet packed, plus the unsent part of the buffer. */
    int pendingOutgoingBytes() {
        int n = bufferOutgoing.position() == 0 && bufferOutgoing.limit() == bufferOutgoing.capacity() ? 0 : bufferOutgoing.remaining();
        for (final Serializable s: outgoingOrder) n += s.bytesCount() + PacketHeader.SIZE;
        return n;
    }

    void secondTick(long currentSessionTime) {
        stat.secondTick(currentSessionTime);
    }

    public Statistics statistics() {
        return stat;
    }

    /** Outgoing TCP connection still opening (counts in the half-open limit). */
    final boolean isConnecting() {
        return socket != null && socket.isConnectionPending();
    }

    final boolean isDisconnecting() {
        return disconnecting;
    }

    long getMillisecondSinceLastReceive() {
        return Time.currentTime() - lastReceive;
    }

    abstract Endpoint getEndpoint();
}
