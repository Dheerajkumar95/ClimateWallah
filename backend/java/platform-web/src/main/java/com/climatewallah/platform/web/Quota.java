package com.climatewallah.platform.web;

import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Limits how often one address may write without a session. Counts live in memory, each instance has its own. */
public final class Quota {
    private static final int KEYS=20_000;
    private record Window(long ends,int used) {}
    private final int most;
    private final long length;
    private final Clock clock;
    /** The oldest entry leaves first when many addresses arrive, so the map cannot grow without a limit. */
    private final Map<String,Window> windows=new LinkedHashMap<>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String,Window> eldest) { return size()>KEYS; }
    };

    public Quota(int most,Duration window) { this(most,window,Clock.systemUTC()); }

    Quota(int most,Duration window,Clock clock) {
        if (most<1) throw new IllegalArgumentException("Invalid quota");
        this.most=most;
        this.length=window.toMillis();
        this.clock=clock;
    }

    public synchronized void take(String key) {
        long now=clock.millis();
        var current=windows.get(key);
        if (current==null || current.ends()<=now) {
            windows.remove(key);
            current=new Window(now+length,0);
        }
        if (current.used()>=most) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        windows.put(key,new Window(current.ends(),current.used()+1));
    }
}
