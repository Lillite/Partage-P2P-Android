package org.dkf.jed2k.alert;

import org.dkf.jed2k.protocol.SearchEntry;

import java.util.List;

/**
 * Created by inkpot on 24.07.2016.
 */
public class SearchResultAlert extends Alert {
    private List<SearchEntry> results;
    private boolean hasMoreResults;
    /** RS-1: the server connection that answered (its identifier), null for Kad answers. */
    private final String server;

    public SearchResultAlert(final List<SearchEntry> results, boolean hasMoreResults) {
        this(results, hasMoreResults, null);
    }

    public SearchResultAlert(final List<SearchEntry> results, boolean hasMoreResults, final String server) {
        this.results = results;
        this.hasMoreResults = hasMoreResults;
        this.server = server;
    }

    public String getServer() {
        return server;
    }

    @Override
    public Severity severity() {
        return Severity.Info;
    }

    @Override
    public int category() {
        return Category.ServerNotification.value;
    }

    public List<SearchEntry> getResults() {
        return this.results;
    }

    public boolean isHasMoreResults() {
        return this.hasMoreResults;
    }

    public String toString() {
        return "SearchResultAlert(results=" + this.getResults() + ", hasMoreResults=" + this.isHasMoreResults() + ")";
    }
}
