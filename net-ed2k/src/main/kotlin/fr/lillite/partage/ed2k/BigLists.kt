package fr.lillite.partage.ed2k

/**
 * The big lists read in full (the IP filter, about 250 000 ranges, and the country base, about
 * 700 000) are read one at a time (ticket #192). Each one needs tens of MB while it is read;
 * at the start on Wi-Fi both were read together and, with the rest of the app, filled the
 * 192 MB Java heap of the phone. Lookups never take this lock: only the reading of a list.
 */
internal object BigLists {
    val lock = Any()
}
