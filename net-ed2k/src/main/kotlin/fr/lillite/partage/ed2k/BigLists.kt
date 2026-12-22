package fr.lillite.partage.ed2k

/**
 * The big lists read in full (the IP filter, about 250 000 ranges, and the country base, about
 * 700 000) are read one at a time (ticket #192). Each one needs tens of MB while it is read;
 * at the start on Wi-Fi both were read together and, with the rest of the app, filled the
 * 192 MB Java heap of the phone. Lookups never take this lock: only the reading of a list.
 * The start of eMule reads the IP filter from its binary cache without the lock; only when the
 * cache does not match does it read the list, and then waits for a country base being read
 * (a few seconds, once a month at most): memory first.
 */
internal object BigLists {
    val lock = Any()
}
