package org.dkf.jed2k.protocol;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.client.*;
import org.dkf.jed2k.protocol.server.*;
import org.dkf.jed2k.protocol.server.search.SearchResult;

public interface Dispatcher {
    // client - server messages
    public void onServerIdChange(IdChange value) throws JED2KException;
    public void onServerInfo(ServerInfo value) throws JED2KException;
    public void onServerList(ServerList value) throws JED2KException;
    public void onServerMessage(Message value) throws JED2KException;
    public void onServerStatus(Status value) throws JED2KException;
    public void onSearchResult(SearchResult value) throws JED2KException;
    public void onFoundFileSources(FoundFileSources value) throws JED2KException;
    public void onCallbackRequestFailed(CallbackRequestFailed value) throws JED2KException;
    public void onCallbackRequestIncoming(CallbackRequestIncoming value) throws JED2KException;

    // client to client packets
    public void onClientHello(Hello value) throws JED2KException;
    public void onClientHelloAnswer(HelloAnswer value)  throws JED2KException;
    public void onClientExtHello(ExtHello value)  throws JED2KException;
    public void onClientExtHelloAnswer(ExtHelloAnswer value) throws JED2KException;

    // client to client messages
    public void onClientFileRequest(FileRequest value) throws JED2KException;
    public void onClientFileAnswer(FileAnswer value) throws JED2KException;
    public void onClientFileStatusRequest(FileStatusRequest value) throws JED2KException;
    public void onClientFileStatusAnswer(FileStatusAnswer value) throws JED2KException;
    public void onClientNoFileStatus(NoFileStatus value) throws JED2KException;
    public void onClientHashSetRequest(HashSetRequest value) throws JED2KException;
    public void onClientHashSetAnswer(HashSetAnswer value) throws JED2KException;
    public void onClientOutOfParts(OutOfParts value) throws JED2KException;
    public void onAcceptUpload(AcceptUpload value) throws JED2KException;
    public void onQueueRanking(QueueRanking value) throws JED2KException;
    public void onClientSendingPart32(SendingPart32 value) throws JED2KException;
    public void onClientSendingPart64(SendingPart64 value) throws JED2KException;
    public void onClientCompressedPart32(CompressedPart32 value) throws JED2KException;
    public void onClientCompressedPart64(CompressedPart64 value) throws JED2KException;

    // upload side (a remote client downloads from us); ignored by default
    default void onStartUpload(StartUpload value) throws JED2KException {}
    default void onRequestParts32(RequestParts32 value) throws JED2KException {}
    default void onRequestParts64(RequestParts64 value) throws JED2KException {}
    default void onCancelTransfer(CancelTransfer value) throws JED2KException {}
    default void onEndDownload(EndDownload value) throws JED2KException {}
    /** OP_FOUNDSOURCES_OBFU: sources with their obfuscation options and user hashes. */
    default void onFoundFileSourcesObfu(org.dkf.jed2k.protocol.server.FoundFileSourcesObfu value) throws JED2KException {}

    // eMule 0.50 file identifiers; ignored by default (only client connections handle them)
    default void onClientMultiPacketExt2(MultiPacketExt2 value) throws JED2KException {}
    default void onClientMultiPacketAnswerExt2(MultiPacketAnswerExt2 value) throws JED2KException {}
    default void onClientHashSetRequest2(HashSetRequest2 value) throws JED2KException {}
    default void onClientHashSetAnswer2(HashSetAnswer2 value) throws JED2KException {}

    /** A packet jed2k does not parse itself. */
    default void onUnknownPacket(UnknownPacket value) throws JED2KException {}
}
