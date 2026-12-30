package org.dkf.jed2k.kad;

import org.dkf.jed2k.protocol.kad.KadSearchEntry;
import org.dkf.jed2k.protocol.tag.Tag;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Search expression sent with a Kad keyword search (eD2k search tree, as aMule's
 * CreateSearchExpressionTree reads it), used to filter what our index answers.
 * A malformed or too deep expression gives {@link #parse} null: the request is then
 * answered without filtering, as before.
 */
public abstract class KadSearchExpr {
    private static final int MAX_DEPTH = 24;
    /** Words, tests and operators of one expression at most (some 85 words): each one is tried on thousands of entries. */
    static final int MAX_TERMS = 256;

    public abstract boolean matches(final KadSearchEntry e);

    public static KadSearchExpr parse(final byte[] data) {
        if (data == null || data.length == 0) return null;
        try {
            ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            return read(b, 0, new int[]{MAX_TERMS});
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void spend(final int[] left, int terms) {
        left[0] -= terms;
        if (left[0] < 0) throw new IllegalStateException("terms");
    }

    private static KadSearchExpr read(final ByteBuffer b, int depth, final int[] left) {
        if (depth > MAX_DEPTH) throw new IllegalStateException("depth");
        spend(left, 1);
        byte op = b.get();
        switch (op) {
            case 0x00: {
                final byte bool = b.get();
                final KadSearchExpr l = read(b, depth + 1, left);
                final KadSearchExpr r = read(b, depth + 1, left);
                if (bool == 0x00) return new KadSearchExpr() { public boolean matches(KadSearchEntry e) { return l.matches(e) && r.matches(e); } };
                if (bool == 0x01) return new KadSearchExpr() { public boolean matches(KadSearchEntry e) { return l.matches(e) || r.matches(e); } };
                if (bool == 0x02) return new KadSearchExpr() { public boolean matches(KadSearchEntry e) { return l.matches(e) && !r.matches(e); } };
                throw new IllegalStateException("bool");
            }
            case 0x01: {
                final String[] words = string(b).toLowerCase(Locale.ROOT).split("[\\s.,;:!?_\\-()\\[\\]{}'\"/\\\\]+");
                spend(left, words.length);
                return new KadSearchExpr() {
                    public boolean matches(KadSearchEntry e) {
                        String name = e.getFileName().toLowerCase(Locale.ROOT);
                        for (String w : words) if (!w.isEmpty() && !name.contains(w)) return false;
                        return true;
                    }
                };
            }
            case 0x02: {
                final String value = string(b);
                final TagName tn = tagName(b);
                return new KadSearchExpr() {
                    public boolean matches(KadSearchEntry e) {
                        if (tn.id == Tag.TAG_FILEFORMAT) {
                            String name = e.getFileName();
                            int dot = name.lastIndexOf('.');
                            return dot >= 0 && name.substring(dot + 1).equalsIgnoreCase(value);
                        }
                        Tag t = tn.find(e);
                        return t != null && t.isStringTag() && value.equalsIgnoreCase(t.asStringValue());
                    }
                };
            }
            case 0x03:
            case 0x08: {
                final long value = op == 0x03 ? (b.getInt() & 0xFFFFFFFFL) : b.getLong();
                final byte cmp = b.get();
                final TagName tn = tagName(b);
                return new KadSearchExpr() {
                    public boolean matches(KadSearchEntry e) {
                        long v;
                        if (tn.id == Tag.TAG_FILESIZE) {
                            v = e.getFileSize();
                        } else {
                            Tag t = tn.find(e);
                            if (t == null || !t.isNumberTag()) return false;
                            v = t.asLongValue();
                        }
                        switch (cmp) {
                            case 0: return v == value;
                            case 1: return v > value;
                            case 2: return v < value;
                            case 3: return v >= value;
                            case 4: return v <= value;
                            case 5: return v != value;
                            default: return false;
                        }
                    }
                };
            }
            default:
                throw new IllegalStateException("op");
        }
    }

    private static String string(final ByteBuffer b) {
        int len = b.getShort() & 0xFFFF;
        byte[] s = new byte[len];
        b.get(s);
        return new String(s, StandardCharsets.UTF_8);
    }

    private static final class TagName {
        byte id = 0;
        String name = null;

        Tag find(final KadSearchEntry e) {
            for (Tag t : e.getInfo()) {
                if (name == null ? (t.name() == null && t.getId() == id) : name.equals(t.name())) return t;
            }
            return null;
        }
    }

    private static TagName tagName(final ByteBuffer b) {
        int len = b.getShort() & 0xFFFF;
        byte[] s = new byte[len];
        b.get(s);
        TagName tn = new TagName();
        if (len == 1) tn.id = s[0];
        else tn.name = new String(s, StandardCharsets.UTF_8);
        return tn;
    }
}
