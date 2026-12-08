package org.dkf.jed2k.protocol.server;

import org.dkf.jed2k.protocol.Hash;
import org.dkf.jed2k.protocol.SearchEntry;
import org.dkf.jed2k.protocol.tag.Tag;

public class SharedFileEntry extends UsualPacket implements SearchEntry {

    @Override
    public Hash getHash() {
        return hash;
    }

    @Override
    public int getSource() {
        return SearchEntry.SOURCE_SERVER;
    }

    @Override
    public final String getFileName() {
        Tag t = Tag.getTagById(Tag.FT_FILENAME, properties);
        return (t != null)?t.asStringValue():"";
    }

    @Override
    public final long getFileSize() {
        long res = 0;
        Tag t = Tag.getTagById(Tag.FT_FILESIZE, properties);
        if (t != null) res = t.asLongValue();
        // fichiers > 4 Gio : partie haute séparée
        Tag th = Tag.getTagById(Tag.FT_FILESIZE_HI, properties);
        if (th != null) res += th.asLongValue() << 32;
        return res;
    }

    @Override
    public final int getSources() {
        Tag t = Tag.getTagById(Tag.FT_SOURCES, properties);
        return (t != null)?t.asIntValue():0;
    }

    @Override
    public final int getCompleteSources() {
        Tag t = Tag.getTagById(Tag.FT_COMPLETE_SOURCES, properties);
        return (t != null)?t.asIntValue():0;
    }

    @Override
    public int getMediaBitrate() {
        Tag t = Tag.getTagById(Tag.FT_MEDIA_BITRATE, properties);
        return (t != null)?t.asIntValue():0;
    }

    @Override
    public int getMediaLength() {
        Tag t = Tag.getTagById(Tag.FT_MEDIA_LENGTH, properties);
        return (t != null)?t.asIntValue():0;
    }

    @Override
    public String getMediaCodec() {
        Tag t = Tag.getTagById(Tag.FT_MEDIA_CODEC, properties);
        return (t != null)?t.asStringValue():"";
    }

    @Override
    public String getMediaAlbum() {
        return "";
    }

    @Override
    public boolean equals(Object o) {
        if (o == null || (SearchEntry)o == null) return false;
        return ((SearchEntry)o).getHash().equals(getHash());
    }

    @Override
    public int getFileRating() {
        org.dkf.jed2k.protocol.tag.Tag t = org.dkf.jed2k.protocol.tag.Tag.getTagById(org.dkf.jed2k.protocol.tag.Tag.FT_FILERATING, properties);
        if (t == null) return 0;
        try {
            // eMule sends the average on 0-5, some servers on 0-255 scaled by 51
            int v = t.asIntValue();
            return v > 5 ? Math.min(5, Math.round(v / 51f)) : Math.max(0, v);
        } catch (RuntimeException e) { return 0; }
    }

    @Override
    public String getAichHash() {
        org.dkf.jed2k.protocol.tag.Tag t = org.dkf.jed2k.protocol.tag.Tag.getTagById(org.dkf.jed2k.protocol.tag.Tag.FT_AICH_HASH, properties);
        if (t == null) return null;
        try { String v = t.asStringValue(); return v == null || v.isEmpty() ? null : v; } catch (RuntimeException e) { return null; }
    }
}
