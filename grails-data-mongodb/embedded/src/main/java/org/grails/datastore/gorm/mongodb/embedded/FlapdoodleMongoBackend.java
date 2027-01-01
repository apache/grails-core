/*
 *  Licensed to the Apache Software Foundation (ASF) under one
 *  or more contributor license agreements.  See the NOTICE file
 *  distributed with this work for additional information
 *  regarding copyright ownership.  The ASF licenses this file
 *  to you under the Apache License, Version 2.0 (the
 *  "License"); you may not use this file except in compliance
 *  with the License.  You may obtain a copy of the License at
 *
 *    https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */
package org.grails.datastore.gorm.mongodb.embedded;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.flapdoodle.embed.mongo.commands.ImmutableMongodArguments;
import de.flapdoodle.embed.mongo.commands.MongodArguments;
import de.flapdoodle.embed.mongo.commands.ServerAddress;
import de.flapdoodle.embed.mongo.config.Net;
import de.flapdoodle.embed.mongo.config.Storage;
import de.flapdoodle.embed.mongo.distribution.IFeatureAwareVersion;
import de.flapdoodle.embed.mongo.distribution.Version;
import de.flapdoodle.embed.mongo.distribution.Versions;
import de.flapdoodle.embed.mongo.transitions.ImmutableMongod;
import de.flapdoodle.embed.mongo.transitions.Mongod;
import de.flapdoodle.embed.mongo.transitions.PackageOfCommandDistribution;
import de.flapdoodle.embed.mongo.transitions.RunningMongodProcess;
import de.flapdoodle.embed.mongo.types.DatabaseDir;
import de.flapdoodle.reverse.TransitionWalker;
import de.flapdoodle.reverse.transitions.Start;

import org.springframework.util.ClassUtils;

/**
 * Runs a real mongod as a child process using Flapdoodle Embedded MongoDB, which
 * downloads a genuine MongoDB binary on first use and caches it under
 * {@code ~/.embedmongo}. Because it is actual MongoDB, transactions, change streams and
 * {@code $text} all behave as they do in production, and the data can be kept between
 * runs.
 *
 * <p>Flapdoodle is not a dependency of this module: it pulls in jgrapht, which is offered
 * under LGPL-2.1 or EPL-2.0, and an Apache release should not require it. An application
 * that wants a real mongod adds {@code de.flapdoodle.embed:de.flapdoodle.embed.mongo}
 * itself, the same way an application picks its own SQL database driver. Every reference
 * to flapdoodle is therefore confined to methods that {@link #isAvailable()} guards.
 *
 * @since 8.0
 */
public class FlapdoodleMongoBackend implements EmbeddedMongoBackend {

    public static final String NAME = "flapdoodle";

    /**
     * Package-private, and a compile-time constant, so that {@link EmbeddedMongoInitializer} can ask
     * whether flapdoodle is present without naming this class in a way that would load it.
     */
    static final String MONGOD_CLASS = "de.flapdoodle.embed.mongo.transitions.Mongod";

    private static final String DEFAULT_VERSION = "V8_0";

    /** The number of one final release, such as {@code 9.0.9}. */
    private static final Pattern EXACT_VERSION = Pattern.compile("\\d+\\.\\d+\\.\\d+");

    private static final String UNRESOLVED_CATALOG_PREFIX = "could not resolve package for ";

    private static final Pattern HTTP_URL = Pattern.compile("(?i)https?://\\S+");

    private static final Pattern FALLBACK_URL_USERINFO = Pattern.compile("(?i)(https?://)[^/\\s]+@");

    private static final Pattern FALLBACK_URL_QUERY_OR_FRAGMENT = Pattern.compile("(?i)(https?://[^\\s?#]+)[?#]\\S*");

    /** What runs {@code replSetInitiate}, which only a driver can send. */
    private static final String MONGO_CLIENTS_CLASS = "com.mongodb.client.MongoClients";

    /** Small, because a replica set of one keeps an oplog it never ships anywhere. */
    private static final int OPLOG_SIZE_MB = 64;

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public boolean isAvailable() {
        return ClassUtils.isPresent(MONGOD_CLASS, getClass().getClassLoader());
    }

    @Override
    public RunningEmbeddedMongo start(EmbeddedMongoSettings settings) {
        String versionName = settings.getVersion() != null ? settings.getVersion() : DEFAULT_VERSION;

        IFeatureAwareVersion version = versionNamed(versionName);

        ImmutableMongod mongod = Mongod.instance()
                .withNet(Start.to(Net.class).initializedWith(Net.of("localhost", settings.getPort(), false)));
        if (!(version instanceof Version.Main)) {
            mongod = mongod.withPackageOfDistribution(PackageOfCommandDistribution.builder()
                    .commandPackageResolver(ExactVersionPackageResolver::new)
                    .build());
        }

        ImmutableMongodArguments arguments = MongodArguments.defaults();
        if (settings.isPersistent()) {
            mongod = keepDataIn(mongod, settings.getDatabaseDir());
            // Flapdoodle's defaults turn syncing to disc off, which anything meant to outlive the
            // process needs back on.
            arguments = arguments.withUseDefaultSyncDelay(true);
        }
        if (settings.isReplicaSet()) {
            requireDriver(settings.getReplicaSet());
            arguments = arguments.withReplication(Storage.of(settings.getReplicaSet(), OPLOG_SIZE_MB));
        }
        mongod = mongod.withMongodArguments(Start.to(MongodArguments.class).initializedWith(arguments));

        try {
            return new RunningMongod(this, mongod, version, settings.getReplicaSet());
        }
        catch (RuntimeException ex) {
            throw translateStartFailure(ex, versionName);
        }
    }

    /**
     * Distinguishes package-resolution exhaustion and failed HTTP downloads from genuine startup
     * failures (such as a port already in use), translating the former two into
     * {@link IllegalStateException}s that {@link EmbeddedMongoInitializer} propagates unchanged.
     */
    private static RuntimeException translateStartFailure(RuntimeException failure, String versionName) {
        boolean redactCause = containsSensitiveUrl(failure);
        ExactVersionPackageResolver.UnresolvedPackageException unresolved = unresolvedPackage(failure);
        if (unresolved != null) {
            String resolvedVersion = unresolved.distribution().version().asInDownloadPath();
            String versionLabel = versionName.equals(resolvedVersion) ?
                    versionName :
                    versionName + " (" + resolvedVersion + ")";
            String message = EmbeddedMongoInitializer.VERSION + "=" + versionLabel +
                    ": no MongoDB package could be resolved for platform " +
                    unresolved.distribution().platform() + ".";
            return redactCause ?
                    new IllegalStateException(message) :
                    new IllegalStateException(message, failure);
        }
        String unresolvedCatalog = unresolvedCatalogPackage(failure);
        if (unresolvedCatalog != null) {
            String message = EmbeddedMongoInitializer.VERSION + "=" + versionName +
                    ": no MongoDB package could be resolved for " + sanitizeUrls(unresolvedCatalog) + ".";
            return redactCause ?
                    new IllegalStateException(message) :
                    new IllegalStateException(message, failure);
        }
        String failedDownload = failedDownload(failure);
        if (failedDownload != null) {
            String message = EmbeddedMongoInitializer.VERSION + "=" + versionName +
                    " could not be downloaded. Either MongoDB does not offer it for this platform or its " +
                    "download server cannot be reached: " + failedDownload;
            return redactCause ?
                    new IllegalStateException(message) :
                    new IllegalStateException(message, failure);
        }
        if (redactCause) {
            String detail = failure.getMessage() != null ?
                    sanitizeUrls(failure.getMessage()) :
                    failure.getClass().getSimpleName();
            return new RuntimeException(detail);
        }
        return failure;
    }

    private static ExactVersionPackageResolver.UnresolvedPackageException unresolvedPackage(Throwable failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (cause instanceof ExactVersionPackageResolver.UnresolvedPackageException unresolved) {
                return unresolved;
            }
        }
        return null;
    }

    private static String unresolvedCatalogPackage(Throwable failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (cause instanceof IllegalArgumentException && cause.getMessage() != null &&
                    cause.getMessage().startsWith(UNRESOLVED_CATALOG_PREFIX)) {
                String firstLine = cause.getMessage().lines().findFirst().orElse("");
                int platformIndex = firstLine.indexOf("Platform{");
                if (platformIndex >= 0) {
                    return "platform " + firstLine.substring(platformIndex);
                }
                return firstLine.substring(UNRESOLVED_CATALOG_PREFIX.length());
            }
        }
        return null;
    }

    /**
     * What flapdoodle says of a download that failed, or null when something else went wrong. It has
     * no exception of its own for this. Left to the caller, the failure would be reported as a port
     * that is already in use, which is the usual reason a server does not start.
     */
    private static String failedDownload(RuntimeException failure) {
        if (hasFileSystemException(failure)) {
            return null;
        }
        String archiveTransitionFallback = null;
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            String message = cause.getMessage();
            if (message == null) {
                continue;
            }
            if (message.startsWith("could not download ")) {
                String sanitized = sanitizeUrls(message);
                if (!sanitized.equals(message)) {
                    int hintIndex = sanitized.indexOf(" (");
                    if (hintIndex > 0) {
                        return sanitized.substring(0, hintIndex);
                    }
                }
                return sanitized;
            }
            if (archiveTransitionFallback == null &&
                    message.startsWith("rollback after error on transition to State(Archive)")) {
                Matcher urlMatcher = HTTP_URL.matcher(message);
                if (urlMatcher.find()) {
                    archiveTransitionFallback = "could not download " +
                            stripTrailingWrapperPunctuation(sanitizeUrlToken(urlMatcher.group()));
                }
            }
        }
        return archiveTransitionFallback;
    }

    private static boolean hasFileSystemException(Throwable failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (cause instanceof FileSystemException) {
                return true;
            }
        }
        return false;
    }

    private static String stripTrailingWrapperPunctuation(String token) {
        int end = token.length();
        while (end > 0) {
            char last = token.charAt(end - 1);
            if (last == '}' || last == ')' || last == ',') {
                end--;
            }
            else {
                break;
            }
        }
        return token.substring(0, end);
    }

    private static boolean containsSensitiveUrl(Throwable failure) {
        return containsSensitiveUrl(failure, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static boolean containsSensitiveUrl(Throwable failure, Set<Throwable> seen) {
        if (failure == null || !seen.add(failure)) {
            return false;
        }
        String message = failure.getMessage();
        if (message != null && !message.equals(sanitizeUrls(message))) {
            return true;
        }
        if (containsSensitiveUrl(failure.getCause(), seen)) {
            return true;
        }
        for (Throwable suppressed : failure.getSuppressed()) {
            if (containsSensitiveUrl(suppressed, seen)) {
                return true;
            }
        }
        return false;
    }

    private static String sanitizeUrls(String message) {
        Matcher matcher = HTTP_URL.matcher(message);
        if (!matcher.find()) {
            return message;
        }
        StringBuilder sanitized = new StringBuilder(message.length());
        matcher.reset();
        while (matcher.find()) {
            matcher.appendReplacement(sanitized, Matcher.quoteReplacement(sanitizeUrlToken(matcher.group())));
        }
        matcher.appendTail(sanitized);
        return sanitized.toString();
    }

    private static String sanitizeUrlToken(String token) {
        try {
            URI uri = URI.create(token);
            if (uri.getScheme() != null && uri.getHost() != null) {
                if (uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null) {
                    return token;
                }
                StringBuilder rebuilt = new StringBuilder();
                rebuilt.append(uri.getScheme()).append("://").append(uri.getHost());
                if (uri.getPort() != -1) {
                    rebuilt.append(':').append(uri.getPort());
                }
                if (uri.getRawPath() != null) {
                    rebuilt.append(uri.getRawPath());
                }
                return rebuilt.toString();
            }
        }
        catch (IllegalArgumentException ignored) {
            // Fall through to regex-based stripping for non-RFC URLs (e.g. unencoded '@' in passwords).
        }
        String withoutUserInfo = FALLBACK_URL_USERINFO.matcher(token).replaceAll("$1");
        return FALLBACK_URL_QUERY_OR_FRAGMENT.matcher(withoutUserInfo).replaceAll("$1");
    }

    /**
     * A version is either a {@link Version.Main} release-line name, which selects the release
     * assigned to that name by the flapdoodle library on the classpath, or an exact final release
     * number, which the library need not list.
     */
    private static IFeatureAwareVersion versionNamed(String versionName) {
        try {
            if (EXACT_VERSION.matcher(versionName).matches()) {
                return Versions.withFeatures(de.flapdoodle.embed.process.distribution.Version.of(versionName));
            }
            return Version.Main.valueOf(versionName);
        }
        catch (IllegalArgumentException ex) {
            throw new IllegalStateException(EmbeddedMongoInitializer.VERSION + "=" + versionName +
                    " is neither a Version.Main constant nor an exact version. Use a name such as V8_0 or V7_0, " +
                    "or a full version number such as 9.0.9.", ex);
        }
    }

    /**
     * Sends the command that turns a mongod started with a replica set name into one that answers.
     *
     * <p>Not private, so that the specification can stand in a failure here and see that the server
     * this started does not outlive it.
     */
    void initiateReplicaSet(String host, int port, String replicaSet) {
        ReplicaSetInitiator.initiate(host, port, replicaSet);
    }

    /**
     * A replica set is initiated by a driver rather than by a command-line argument, and this module
     * does not carry one: an application that talks to MongoDB brought its own.
     */
    private void requireDriver(String replicaSet) {
        if (!ClassUtils.isPresent(MONGO_CLIENTS_CLASS, getClass().getClassLoader())) {
            throw new IllegalStateException(EmbeddedMongoInitializer.REPLICA_SET + "=" + replicaSet +
                    " needs the MongoDB driver on the class path to initiate the replica set. Add " +
                    "org.mongodb:mongodb-driver-sync, or leave the server standalone.");
        }
    }

    /**
     * Flapdoodle otherwise stores the database under a temp path it deletes on shutdown, so this
     * has to change before anything written here outlives the process.
     */
    private ImmutableMongod keepDataIn(ImmutableMongod mongod, String databaseDir) {
        Path path;
        try {
            path = Files.createDirectories(Paths.get(databaseDir).toAbsolutePath());
        }
        catch (IOException ex) {
            throw new IllegalStateException("Could not create the embedded MongoDB directory " + databaseDir, ex);
        }
        return mongod.withDatabaseDir(Start.to(DatabaseDir.class).initializedWith(DatabaseDir.of(path)));
    }

    private static final class RunningMongod implements RunningEmbeddedMongo {

        /** Held so {@link #restart()} can start the same mongod again after a CRaC restore. */
        private final ImmutableMongod mongod;

        private final FlapdoodleMongoBackend backend;

        private final IFeatureAwareVersion version;

        private final String replicaSet;

        private volatile TransitionWalker.ReachedState<RunningMongodProcess> running;

        private final ServerAddress address;

        private RunningMongod(FlapdoodleMongoBackend backend, ImmutableMongod mongod,
                IFeatureAwareVersion version, String replicaSet) {
            this.backend = backend;
            this.mongod = mongod;
            this.version = version;
            this.replicaSet = replicaSet;
            this.running = mongod.start(version);
            this.address = this.running.current().getServerAddress();
            try {
                initiateReplicaSet();
            }
            catch (RuntimeException | Error setDidNotForm) {
                // The process is running and this object is about to be thrown away, so nothing
                // would ever stop it: mongod is a child process that outlives the JVM that started
                // it, and it holds both the port and the database directory. The next start would
                // find them taken by a server no one can name.
                try {
                    stop();
                }
                catch (RuntimeException | Error alsoFailedToStop) {
                    // The reason the caller asked is the set that never formed; how the cleanup
                    // then went is worth carrying, but not worth reporting in its place.
                    setDidNotForm.addSuppressed(alsoFailedToStop);
                }
                throw setDidNotForm;
            }
        }

        /**
         * A mongod started with a replica set name refuses every write until the set is initiated,
         * and answers reads and writes only once it has elected itself, so the server is not handed
         * back before it has. A set that is already initiated - which is what a persistent database
         * directory carries across a restart - says so, and that is an answer rather than a failure.
         */
        private void initiateReplicaSet() {
            if (this.replicaSet == null || this.replicaSet.isEmpty()) {
                return;
            }
            this.backend.initiateReplicaSet(getHost(), getPort(), this.replicaSet);
        }

        @Override
        public String getHost() {
            return this.address.getHost();
        }

        @Override
        public int getPort() {
            return this.address.getPort();
        }

        /**
         * Stopping twice is what an ordinary shutdown does: the lifecycle bean stops the server
         * when the application context closes, and the JVM shutdown hook - which is there for a
         * context that never closes - runs after it. Flapdoodle deletes the process directory as
         * it tears the server down, so a second teardown fails on the files the first one removed.
         */
        @Override
        public synchronized void stop() {
            TransitionWalker.ReachedState<RunningMongodProcess> current = this.running;
            if (current == null) {
                return;
            }
            try {
                current.close();
            }
            finally {
                // Cleared only once the server is actually down. Clearing first meant a close that
                // threw left a running mongod that this object reported as stopped, which is a
                // process nothing would stop and a port a restart would try to bind again.
                this.running = null;
            }
        }

        @Override
        public boolean isRunning() {
            return this.running != null;
        }

        /**
         * The replacement binds the same port because {@code Net} was fixed when the server
         * was first configured. Only a persistent {@code database-dir} carries data across;
         * mongod is a separate process, so a checkpoint image does not contain it.
         *
         * <p>A server that is somehow still up is torn down first rather than left: the
         * replacement binds the port the old process is holding, so starting one beside the
         * other only fails on the port. Ordinarily there is nothing to tear down, because the
         * lifecycle bean stops the server before the checkpoint that this restores from.
         */
        @Override
        public synchronized void restart() {
            stop();
            this.running = this.mongod.start(this.version);
            try {
                initiateReplicaSet();
            }
            catch (RuntimeException | Error setDidNotForm) {
                // As in the constructor: a process that is running and cannot be used is worse than
                // no process, and this one would hold the port against every later attempt.
                try {
                    stop();
                }
                catch (RuntimeException | Error alsoFailedToStop) {
                    setDidNotForm.addSuppressed(alsoFailedToStop);
                }
                throw setDidNotForm;
            }
        }
    }
}
