package org.dkf.jed2k.kad;

import org.dkf.jed2k.Time;
import org.dkf.jed2k.kad.traversal.TimedLinkedHashMap;
import org.dkf.jed2k.protocol.kad.KadId;
import org.dkf.jed2k.protocol.kad.KadSearchEntry;
import org.slf4j.Logger;

import java.util.Collection;
import java.util.HashMap;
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
            if (remove) dec.decrease();
            return remove;
        }
    }

    public static class Published implements Timed {
        private final KadSearchEntry entry;
        private long lastActiveTime;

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

    private Map<KadId, Map<KadId, Published>> keywords = new HashMap<>();
    private Map<KadId, Map<KadId, Published>> sources = new HashMap<>();
    private Map<KadId, Map<KadId, Published>> notes = new HashMap<>();

    /**
     * Notes (rating and comment) for a file, keyed by the publisher's Kad ID so a new note
     * replaces the old one; at most {@link #KADEMLIAMAXNOTESPERFILE} per file, as in eMule.
     */
    @Override
    public int addNote(KadId resourceId, final KadSearchEntry entry, long lastActivityTime) {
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

        assert entry != null;
        return totalKeywordFiles*100/KAD_MAX_KEYWORD_FILES; // zero?
    }

    @Override
    public int addSource(KadId resourceId, final KadSearchEntry entry, long lastActivityTime) {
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
