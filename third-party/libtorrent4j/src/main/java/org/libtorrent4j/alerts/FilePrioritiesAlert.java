/*
 * Copyright (c) 2026, Partage P2P. Based on libtorrent4j by Alden Torres.
 *
 * Licensed under the terms of the MIT license.
 * Copy of the license at https://opensource.org/licenses/MIT
 */

package org.libtorrent4j.alerts;

import org.libtorrent4j.swig.byte_vector;
import org.libtorrent4j.swig.file_priorities_alert;

/** Posted when torrent_handle::post_file_priorities() is called (libtorrent 2.1). */
public final class FilePrioritiesAlert extends TorrentAlert<file_priorities_alert> {

    FilePrioritiesAlert(file_priorities_alert alert) {
        super(alert);
    }

    /** The download priority of each file in the torrent, 0 (skip) to 7 (top). */
    public byte[] priorities() {
        byte_vector v = alert.get_priorities();
        int n = (int) v.size();
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) out[i] = v.get(i);
        return out;
    }
}
