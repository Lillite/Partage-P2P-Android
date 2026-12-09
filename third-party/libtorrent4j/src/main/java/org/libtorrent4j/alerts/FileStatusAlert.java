/*
 * Copyright (c) 2026, Partage P2P. Based on libtorrent4j by Alden Torres.
 *
 * Licensed under the terms of the MIT license.
 * Copy of the license at https://opensource.org/licenses/MIT
 */

package org.libtorrent4j.alerts;

import org.libtorrent4j.swig.file_status_alert;

/** Posted when torrent_handle::post_file_status() is called (libtorrent 2.1). The open-file details are not exposed. */
public final class FileStatusAlert extends TorrentAlert<file_status_alert> {

    FileStatusAlert(file_status_alert alert) {
        super(alert);
    }
}
