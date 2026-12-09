package org.dkf.jed2k.protocol.client;

import org.dkf.jed2k.protocol.WithoutDataPacket;

public class CancelTransfer extends WithoutDataPacket implements org.dkf.jed2k.protocol.Dispatchable {
    @Override
    public void dispatch(org.dkf.jed2k.protocol.Dispatcher dispatcher) throws org.dkf.jed2k.exception.JED2KException {
        dispatcher.onCancelTransfer(this);
    }
}
