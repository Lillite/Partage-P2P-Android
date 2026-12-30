package org.dkf.jed2k.kad;

import org.dkf.jed2k.Time;
import org.dkf.jed2k.kad.traversal.TimedLinkedHashMap;
import org.dkf.jed2k.protocol.kad.KadId;
import org.dkf.jed2k.protocol.kad.KadSearchEntry;
import org.slf4j.Logger;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Created by inkpot on 21.01.2017.
 */
public class IndexedImpl implements Indexed {
    /**
     * just ported constants from aMule for KAD
     */
    public static final long KADEMLIAASKTIME = Time.seconds(1);
    public static final int  KADEMLIATOTALFILE = 5;		//Total files to search sources for.
    public static final long KADEMLIAREASKTIME = Time.hours(1);	//1 hour
    public static final long KADEMLIAPUBLISHTIME = Time.seconds(2);		//2 second
    public static final int  KADEMLIATOTALSTORENOTES	= 1;		//Total hashes to store.
    public static final int  KADEMLIATOTALSTORESRC = 3;	//Total hashes to store.
    public static final int  KADEMLIATOTALSTOREKEY =	2;	//Total hashes to store.
    public static final long KADEMLIAREPUBLISHTIMES = Time.hours(5);		//5 hours
    public static final long KADEMLIAREPUBLISHTIMEN	= Time.hours(24);   //24 hours
    public static final long KADEMLIAREPUBLISHTIMEK	= Time.hours(24);   //24 hours
    public static final long KADEMLIADISCONNECTDELAY = Time.minutes(20); //20 mins
    public static final int  KADEMLIAMAXINDEX = 50000;	//Total keyword indexes.
    public static final int  KADEMLIAHOTINDEX = KADEMLIAMAXINDEX - 5000;
    public static final int  KADEMLIAMAXENTRIES = 60000;	//Total keyword entries.
    public static final int  KADEMLIAMAXSOURCEPERFILE = 1000;    //Max number of sources per file in index.
    public static final int  KADEMLIAMAXNOTESPERFILE = 150;	//Max number of notes per entry in index.
    public static final int  KADEMLIAFIREWALLCHECKS = 4;	//Firewallcheck Request at a time

    /**
     * small storage size for mobile devices
     */
    public static final int KAD_MAX_KEYWORD_FILES = 5000;
    public static final int KAD_MAX_SOURCES = 10000;
    public static final int KAD_MAX_NOTES = 5000;
    private static final Logger log = org.slf4j.LoggerFactory.getLogger(IndexedImpl.class);

    private int totalKeywordFiles = 0;
    private int totalSources = 0;
    private int totalNotes = 0;

    private abstract class Decreaser {
        protected final int limit;
        public Decreaser(int limit) {
            this.limit = limit;
        }

        public abstract void decrease();
        public abstract boolean overfilled();
    }

    private class DecKeywords extends Decreaser {

        public DecKeywords() {
            super(KAD_MAX_KEYWORD_FILES);
        }

        @Override
        public boolean overfilled() { return totalKeywordFiles >= limit;  }

        @Override
        public void decrease() { totalKeywordFiles--;  }
    }

    private class DecSources extends Decreaser {

        public DecSources() {
            super(KAD_MAX_SOURCES);
        }

        @Override
        public boolean overfilled() { return totalSources >= limit; }

        @Override
        public void decrease() { totalSources--; }
    }

    private class DecNotes extends Decreaser {

        public DecNotes() {
            super(KAD_MAX_NOTES);
        }

        @Override
        public boolean overfilled() { return totalNotes >= limit; }

        @Override
        public void decrease() { totalNotes--; }
    }

    /**
     * RS-44: eMule's CKeyEntry::s_mapGlobalPublishIPs, publisher records per /24 block over the
     * whole keyword index (the trust value's divisor), with a cap on the records tracked in all.
     */
    public static final class PublishTracking {
        /** Publisher records the whole index tracks at most (each entry holds up to 100). */
        public static final int MAX_TRACKED_PUBLISHERS = 20_000;
        private final HashMap<Integer, Integer> perSubnet = new HashMap<>();
        private int total = 0;

        /** /24 block of an IP in Endpoint order (first octet in the low byte). */
        static int subnet(long ip) { return (int) ip & 0x00FFFFFF; }

        /** One record of [ip] more (false, nothing changed: the cap is reached) or less. */
        boolean adjust(long ip, boolean increase) {
            final int key = subnet(ip);
            if (increase) {
                if (total >= MAX_TRACKED_PUBLISHERS) return false;
                perSubnet.merge(key, 1, Integer::sum);
                total++;
                return true;
            }
            final Integer n = perSubnet.get(key);
            if (n == null) return false;
            if (n <= 1) perSubnet.remove(key); else perSubnet.put(key, n - 1);
            total--;
            return true;
        }

        /** Records of [ip]'s /24 block. */
        int count(long ip) {
            final Integer n = perSubnet.get(subnet(ip));
            return n == null ? 0 : n;
        }

        /** Publisher records tracked in all. */
        public int total() { return total; }
    }

    private final PublishTracking tracking = new PublishTracking();

    public PublishTracking getPublishTracking() { return tracking; }

    /** [p] as a keyword search answers it (TAG_PUBLISHINFO, TAG_KADAICHHASHRESULT). */
    public KadSearchEntry resultEntry(final Published p) { return p.resultEntry(tracking); }

    private class IndexTimedLinkedHashMap<K, V extends Timed> extends TimedLinkedHashMap<K, V> {
        private final Decreaser dec;

        public IndexTimedLinkedHashMap(final Decreaser dec) {
            super(100, 10, KADEMLIAREPUBLISHTIMEN, 0);
            this.dec = dec;
            assert dec != null;
        }

        @Override
        protected boolean removeEldestEntry(Map.Entry<K,V> eldest) {
            boolean remove =  !isEmpty() && (super.removeEldestEntry(eldest) || dec.overfilled());
            if (remove) {
                dec.decrease();
                if (eldest.getValue() instanceof Published) ((Published) eldest.getValue()).releaseAll(tracking);
            }
            return remove;
        }
    }

    public static class Published implements Timed {
        private final KadSearchEntry entry;
        private long lastActiveTime;
        /**
         * RS-44 (Kad 9): the publishers (by IP) of this file, as eMule's CKeyEntry tracks them
         * (m_pliPublishingIPs): oldest publish first, at most {@link #MAX_PUBLISHERS}, each with the
         * index of the AICH hash it reported in {@link #aichSlots} (-1: none) and its last publish. The distinct hashes
         * and their popularity (publishers that report each) are kept up to date on every insert,
         * replacement and expiry (eMule's AddRemoveAICHHash), so a result never rescans publishers.
         */
        private java.util.LinkedHashMap<Long, long[]> publishers = null;
        private byte[][] aichSlots = null;
        private int[] aichPopularity = null;
        private int aichSlotCount = 0;
        /** eMule tracks at most 100 publishers per entry (Entry.cpp, "max 100 IPs"). */
        public static final int MAX_PUBLISHERS = 100;
        /**
         * Distinct AICH hashes kept per entry: one more than a result can carry; a new hash past it
         * only takes the place of one no publisher reports any more (normal files have exactly one).
         */
        public static final int MAX_AICH_SLOTS = 12;
        /** eMule's TAG_KADAICHHASHRESULT holds at most 11 hashes (a Kad bsob tag stays under 250 bytes). */
        public static final int MAX_AICH_RESULTS = 11;
        /** eMule's PUBLISHPOINTSSPERSUBNET: the trust points of one /24 block. */
        static final float PUBLISH_POINTS_PER_SUBNET = 10f;

        public Published(final KadSearchEntry entry, long lastActiveTime) {
            this.entry = entry;
            this.lastActiveTime = lastActiveTime;
        }

        public KadSearchEntry getEntry() {
            return this.entry;
        }

        public long getLastActiveTime() {
            return this.lastActiveTime;
        }

        /** Publishers tracked for this file now. */
        public int publisherCount() {
            return publishers == null ? 0 : publishers.size();
        }

        private int aichSlot(final byte[] aich) {
            for (int i = 0; i < aichSlotCount; i++) if (java.util.Arrays.equals(aichSlots[i], aich)) return i;
            return -1;
        }

        /** eMule's AddRemoveAICHHash(hash, true): the slot of [aich], one more publisher; -1 when no room. */
        private int addAich(final byte[] aich) {
            if (aichSlots == null) {
                aichSlots = new byte[MAX_AICH_SLOTS][];
                aichPopularity = new int[MAX_AICH_SLOTS];
            }
            int i = aichSlot(aich);
            if (i < 0) {
                if (aichSlotCount < MAX_AICH_SLOTS) {
                    i = aichSlotCount++;
                } else {
                    for (int j = 0; j < aichSlotCount && i < 0; j++) if (aichPopularity[j] == 0) i = j;
                    if (i < 0) return -1;
                }
                aichSlots[i] = aich.clone();
                aichPopularity[i] = 0;
            }
            aichPopularity[i]++;
            return i;
        }

        private void removeAich(int slot) {
            if (slot >= 0 && aichPopularity[slot] > 0) aichPopularity[slot]--;
        }

        private void forget(final Long publisher, final PublishTracking tracking) {
            final long[] rec = publishers.remove(publisher);
            if (rec == null) return;
            removeAich((int) rec[0]);
            tracking.adjust(publisher, false);
        }

        /**
         * [publisher] (IP, Endpoint order) published this file at [now] with [aich] (20 bytes) or
         * without (null), as eMule's CKeyEntry::MergeIPsAndFilenames: a known publisher moves to the
         * end with its new hash; a new one is added (the oldest goes past {@link #MAX_PUBLISHERS},
         * or when [tracking] is full no new one is tracked). Publishers silent for
         * {@link #KADEMLIAREPUBLISHTIMEK} go first (eMule's CleanUpTrackedPublishers).
         */
        void published(long publisher, final byte[] aich, long now, final PublishTracking tracking) {
            if (publishers == null) {
                publishers = new java.util.LinkedHashMap<>(4, 0.75f, false);
            }
            cleanUp(now, tracking);
            final Long key = publisher;
            final long[] rec = publishers.remove(key);
            if (rec != null) {
                final int slot = (int) rec[0];
                final byte[] old = slot >= 0 ? aichSlots[slot] : null;
                if (aich == null) {
                    removeAich(slot);
                    rec[0] = -1;
                } else if (old == null || !java.util.Arrays.equals(old, aich)) {
                    removeAich(slot);
                    rec[0] = addAich(aich);
                }
                rec[1] = now;
                publishers.put(key, rec);
                return;
            }
            if (!tracking.adjust(key, true)) return;
            publishers.put(key, new long[]{aich == null ? -1 : addAich(aich), now});
            if (publishers.size() > MAX_PUBLISHERS) forget(publishers.keySet().iterator().next(), tracking);
        }

        /** Drops the publishers whose last publish is older than {@link #KADEMLIAREPUBLISHTIMEK} (oldest first). */
        void cleanUp(long now, final PublishTracking tracking) {
            if (publishers == null) return;
            while (!publishers.isEmpty()) {
                final Map.Entry<Long, long[]> head = publishers.entrySet().iterator().next();
                if (now < head.getValue()[1] + KADEMLIAREPUBLISHTIMEK) break;
                forget(head.getKey(), tracking);
            }
        }

        /** This entry leaves the index: its publishers leave the global tracking. */
        void releaseAll(final PublishTracking tracking) {
            if (publishers == null) return;
            for (final Long p : publishers.keySet()) tracking.adjust(p, false);
            publishers.clear();
            aichSlots = null;
            aichPopularity = null;
            aichSlotCount = 0;
        }

        /**
         * The AICH hashes reported for this file with their popularity (publishers that report
         * each, more than 0), in slot order; at most {@link #MAX_AICH_RESULTS}.
         */
        public List<Map.Entry<byte[], Integer>> aichHashes() {
            List<Map.Entry<byte[], Integer>> out = new java.util.ArrayList<>();
            for (int i = 0; i < aichSlotCount && out.size() < MAX_AICH_RESULTS; i++) {
                if (aichPopularity[i] > 0) out.add(new java.util.AbstractMap.SimpleEntry<>(aichSlots[i].clone(), aichPopularity[i]));
            }
            return out;
        }

        /**
         * eMule's CKeyEntry::RecalcualteTrustValue: each tracked publisher adds
         * {@link #PUBLISH_POINTS_PER_SUBNET} divided by the publisher records its /24 block holds in
         * the whole index (so one block that publishes many entries gives each little trust).
         */
        public float trustValue(final PublishTracking tracking) {
            float trust = 0;
            if (publishers == null) return trust;
            for (final Long p : publishers.keySet()) {
                int n = tracking.count(p);
                if (n > 0) trust += PUBLISH_POINTS_PER_SUBNET / n;
            }
            return trust;
        }

        /**
         * eMule's TAG_PUBLISHINFO value {@code <names 8><publishers 8><trust*100 16>}. We keep one
         * name per entry (the first publish's tag list), so names is 1; trust*100 is clamped to
         * 0xFFFF where eMule's cast to uint16 would wrap.
         */
        public long publishInfo(final PublishTracking tracking) {
            final long names = 1;
            final long pubs = Math.min(publisherCount(), 255);
            final long trust = Math.min(0xFFFF, (long) (100 * trustValue(tracking)));
            return (names << 24) | (pubs << 16) | trust;
        }

        /**
         * The entry as a keyword search answers it (eMule's WriteTagListWithPublishInfo): the
         * stored tags, then TAG_PUBLISHINFO, then TAG_KADAICHHASHRESULT
         * {@code <count><{<popularity><hash 20>}>} once any publisher reported an AICH hash (written
         * even with count 0, as eMule). The stored entry alone when no publisher is tracked.
         */
        public KadSearchEntry resultEntry(final PublishTracking tracking) {
            if (publisherCount() == 0) return entry;
            KadSearchEntry r = new KadSearchEntry(entry.getKid());
            for (org.dkf.jed2k.protocol.tag.Tag t : entry.getInfo()) r.getInfo().add(t);
            r.getInfo().add(org.dkf.jed2k.protocol.tag.Tag.varInt(org.dkf.jed2k.protocol.tag.Tag.TAG_PUBLISHINFO, publishInfo(tracking)).kadForm());
            if (aichSlotCount > 0) {
                List<Map.Entry<byte[], Integer>> hashes = aichHashes();
                byte[] v = new byte[1 + hashes.size() * 21];
                v[0] = (byte) hashes.size();
                int at = 1;
                for (Map.Entry<byte[], Integer> e : hashes) {
                    v[at] = (byte) Math.min(255, e.getValue());
                    System.arraycopy(e.getKey(), 0, v, at + 1, 20);
                    at += 21;
                }
                r.getInfo().add(org.dkf.jed2k.protocol.tag.Tag.bsob(org.dkf.jed2k.protocol.tag.Tag.TAG_KADAICHHASHRESULT, v));
            }
            return r;
        }

        public void setLastActiveTime(long lastActiveTime) {
            this.lastActiveTime = lastActiveTime;
        }

        public boolean equals(final Object o) {
            if (o == this) return true;
            if (!(o instanceof Published)) return false;
            final Published other = (Published) o;
            if (!other.canEqual((Object) this)) return false;
            final Object this$entry = this.getEntry();
            final Object other$entry = other.getEntry();
            if (this$entry == null ? other$entry != null : !this$entry.equals(other$entry)) return false;
            if (this.getLastActiveTime() != other.getLastActiveTime()) return false;
            return true;
        }

        protected boolean canEqual(final Object other) {
            return other instanceof Published;
        }

        public int hashCode() {
            final int PRIME = 59;
            int result = 1;
            final Object $entry = this.getEntry();
            result = result * PRIME + ($entry == null ? 43 : $entry.hashCode());
            final long $lastActiveTime = this.getLastActiveTime();
            result = result * PRIME + (int) ($lastActiveTime >>> 32 ^ $lastActiveTime);
            return result;
        }

        public String toString() {
            return "IndexedImpl.Published(entry=" + this.getEntry() + ", lastActiveTime=" + this.getLastActiveTime() + ")";
        }
    }

    /** The TAG_SOURCEIP the node added to an entry it received, or null. */
    private static Long sourceIp(final KadSearchEntry e) {
        org.dkf.jed2k.protocol.tag.Tag t = org.dkf.jed2k.protocol.tag.Tag.getTagById(org.dkf.jed2k.protocol.tag.Tag.TAG_SOURCEIP, e.getInfo());
        return t == null ? null : t.asLongValue();
    }

    /**
     * One entry per address for a file (eMule keeps one source per client and limits what one
     * IP may store): an entry from the same IP under another ID replaces the old one.
     * @return true when an entry was removed
     */
    private static boolean dropSameIp(final Map<KadId, Published> bucket, final KadSearchEntry entry) {
        Long ip = sourceIp(entry);
        if (ip == null) return false;
        java.util.Iterator<Map.Entry<KadId, Published>> it = bucket.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<KadId, Published> m = it.next();
            if (!m.getKey().equals(entry.getKid()) && ip.equals(sourceIp(m.getValue().getEntry()))) {
                it.remove();
                return true;
            }
        }
        return false;
    }

    /** Largest entries kept (a file name of 255 characters and its tags fit): thousands of them stay in memory. */
    static final int MAX_ENTRY_BYTES = 1600;
    static final int MAX_SOURCE_BYTES = 512;
    static final int MAX_ENTRY_TAGS = 32;

    private static boolean tooBig(final KadSearchEntry entry, int bytes) {
        return entry.getInfo().size() > MAX_ENTRY_TAGS || entry.bytesCount() > bytes;
    }

    /**
     * Forgets what has expired (eMule's CIndexed::Clean): without it the entries nobody publishes
     * again hold their place, and a full index refuses every new keyword or file for good.
     * Returns how many entries went.
     */
    public int clean(long now) {
        final int k = expire(keywords, now - KADEMLIAREPUBLISHTIMEK);
        final int s = expire(sources, now - KADEMLIAREPUBLISHTIMES);
        final int n = expire(notes, now - KADEMLIAREPUBLISHTIMEN);
        totalKeywordFiles -= k;
        totalSources -= s;
        totalNotes -= n;
        return k + s + n;
    }

    private int expire(final Map<KadId, Map<KadId, Published>> index, long before) {
        int gone = 0;
        for (final java.util.Iterator<Map<KadId, Published>> buckets = index.values().iterator(); buckets.hasNext(); ) {
            final Map<KadId, Published> bucket = buckets.next();
            for (final java.util.Iterator<Published> it = bucket.values().iterator(); it.hasNext(); ) {
                final Published p = it.next();
                if (p.getLastActiveTime() >= before) continue;
                p.releaseAll(tracking);
                it.remove();
                gone++;
            }
            if (bucket.isEmpty()) buckets.remove();
        }
        return gone;
    }

    private Map<KadId, Map<KadId, Published>> keywords = new HashMap<>();
    private Map<KadId, Map<KadId, Published>> sources = new HashMap<>();
    private Map<KadId, Map<KadId, Published>> notes = new HashMap<>();

    /**
     * Notes (rating and comment) for a file, keyed by the publisher's Kad ID so a new note
     * replaces the old one; at most {@link #KADEMLIAMAXNOTESPERFILE} per file, as in eMule.
     */
    @Override
    public int addNote(KadId resourceId, final KadSearchEntry entry, long lastActivityTime) {
        if (tooBig(entry, MAX_ENTRY_BYTES)) return 100;
        Map<KadId, Published> bucket = notes.get(resourceId);
        if (bucket == null) {
            if (totalNotes >= KAD_MAX_NOTES) return 100;
            bucket = new IndexTimedLinkedHashMap<>(new DecNotes());
            notes.put(resourceId, bucket);
        }

        if (dropSameIp(bucket, entry)) totalNotes--;
        Published old = bucket.remove(entry.getKid());
        if (old != null) {
            totalNotes--;
        } else if (bucket.size() >= KADEMLIAMAXNOTESPERFILE) {
            return 100;
        }

        bucket.put(entry.getKid(), new Published(entry, lastActivityTime));
        totalNotes++;
        return totalNotes * 100 / KAD_MAX_NOTES;
    }

    public Collection<Published> getNotesByHash(final KadId id) {
        Map<KadId, Published> res = notes.get(id);
        if (res != null) return res.values();
        return null;
    }

    public int getTotalNotes() {
        return totalNotes;
    }

    @Override
    public int addKeyword(KadId resourceId, final KadSearchEntry entry, long lastActivityTime) {
        return addKeyword(resourceId, entry, lastActivityTime, null, null);
    }

    /**
     * [addKeyword] from [publisher] (its IP, null: unknown), which reported [aich] for the file
     * (TAG_KADAICHHASHPUB, null: none).
     */
    public int addKeyword(KadId resourceId, final KadSearchEntry entry, long lastActivityTime, final Long publisher, final byte[] aich) {

        if (tooBig(entry, MAX_ENTRY_BYTES)) return 100;
        Map<KadId, Published> bucket = keywords.get(resourceId);

        if (bucket == null) {
            // we can't create new root
            if (totalKeywordFiles >= KAD_MAX_KEYWORD_FILES) {
                return 100;
            }

            bucket = new IndexTimedLinkedHashMap<>(new DecKeywords());
            keywords.put(resourceId, bucket);
        }

        assert bucket != null;

        Published fe = bucket.get(entry.getKid());

        if (fe != null) {
            fe.setLastActiveTime(lastActivityTime);
        }
        else {
            fe = new Published(entry, lastActivityTime);
            bucket.put(entry.getKid(), fe);
            totalKeywordFiles++;
        }
        // tracked only while in the index (an entry evicted at once by its own insert has nobody to release it)
        if (publisher != null && bucket.containsKey(entry.getKid())) fe.published(publisher, aich, lastActivityTime, tracking);

        assert entry != null;
        return totalKeywordFiles*100/KAD_MAX_KEYWORD_FILES; // zero?
    }

    @Override
    public int addSource(KadId resourceId, final KadSearchEntry entry, long lastActivityTime) {
        if (tooBig(entry, MAX_SOURCE_BYTES)) return 100;
        Map<KadId, Published> resource = sources.get(resourceId);

        if (resource == null) {
            // can't create new root
            if (totalSources >= KAD_MAX_SOURCES) {
                return 100;
            }

            resource = new IndexTimedLinkedHashMap<>(new DecSources());
            sources.put(resourceId, resource);
        }

        assert resource != null;

        if (dropSameIp(resource, entry)) totalSources--;
        Published src = resource.get(entry.getKid());

        // a republished source may have changed (port, buddy, crypt options): keep the new one
        resource.put(entry.getKid(), new Published(entry, lastActivityTime));
        if (src == null) totalSources++;

        return totalSources/KAD_MAX_SOURCES;
    }

    public int getKeywordsCount() {
        return keywords.size();
    }

    public int getSourcesCount() {
        return sources.size();
    }

    public int getTotalFiles() {
        return totalKeywordFiles;
    }

    public int getTotalSources() {
        return totalSources;
    }

    public Collection<Published> getFileByHash(final KadId id) {
        Map<KadId, Published> res = keywords.get(id);
        if (res != null) return res.values();
        return null;
    }

    public Collection<Published> getSourceByHash(final KadId id) {
        Map<KadId, Published> res = sources.get(id);
        if (res != null) return res.values();
        return null;
    }
}
