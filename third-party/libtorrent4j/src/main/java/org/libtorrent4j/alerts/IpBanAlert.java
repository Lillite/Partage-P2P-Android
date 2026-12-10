/*
 * Copyright (c) 2026, Partage P2P. Based on libtorrent4j by Alden Torres.
 *
 * Licensed under the terms of the MIT license.
 * Copy of the license at https://opensource.org/licenses/MIT
 */

package org.libtorrent4j.alerts;

import org.libtorrent4j.swig.ip_ban_alert;

/** Posted when libtorrent bans an IP address on its own, for instance for sending corrupt data (libtorrent 2.1.1). */
public final class IpBanAlert extends AbstractAlert<ip_ban_alert> {

    IpBanAlert(ip_ban_alert alert) {
        super(alert);
    }

    /** The banned address, as text. */
    public String bannedAddress() {
        return alert.get_banned_address().to_string();
    }
}
