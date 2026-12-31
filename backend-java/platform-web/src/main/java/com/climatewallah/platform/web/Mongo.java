package com.climatewallah.platform.web;

import com.mongodb.*;
import com.mongodb.client.*;
import java.util.concurrent.TimeUnit;

/** One set of connection rules for every service. Values in the connection string win over the defaults for waiting. */
public final class Mongo {
    private Mongo() {}

    /** Failures that say nothing about the request itself. The same request can succeed once the database answers again. */
    static boolean unavailable(Throwable failure) {
        return failure instanceof MongoTimeoutException || failure instanceof MongoSocketException
                || failure instanceof MongoNotPrimaryException || failure instanceof MongoNodeIsRecoveringException
                || failure instanceof MongoClientException && failure.getCause() instanceof MongoSocketException;
    }

    public static MongoClient open(String uri) {
        // Requests fail after a few seconds instead of holding every server thread for the driver's default of 30 seconds.
        // A change counts as stored when it is in the journal. The recovery drill kills the database process to check this:
        // a replica set, also with one member, keeps everything, a single server can still lose the last milliseconds.
        return MongoClients.create(MongoClientSettings.builder()
                .applyToClusterSettings(s -> s.serverSelectionTimeout(5,TimeUnit.SECONDS))
                .applyToSocketSettings(s -> s.connectTimeout(3,TimeUnit.SECONDS).readTimeout(20,TimeUnit.SECONDS))
                .applyToConnectionPoolSettings(s -> s.maxWaitTime(5,TimeUnit.SECONDS))
                .applyConnectionString(new ConnectionString(uri))
                .writeConcern(WriteConcern.MAJORITY.withJournal(true)).readPreference(ReadPreference.primary()).build());
    }
}
