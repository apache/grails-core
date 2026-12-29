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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import de.flapdoodle.embed.mongo.distribution.Version;
import de.flapdoodle.embed.mongo.packageresolver.Command;
import de.flapdoodle.embed.mongo.packageresolver.NumericVersion;
import de.flapdoodle.embed.mongo.packageresolver.PlatformPackageResolver;
import de.flapdoodle.embed.process.config.store.ImmutablePackage;
import de.flapdoodle.embed.process.config.store.Package;
import de.flapdoodle.embed.process.distribution.Distribution;
import de.flapdoodle.embed.process.distribution.PackageResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Finds the download of an exact MongoDB version, including omitted patches and versions newer than
 * the flapdoodle library on the class path.
 *
 * <p>Flapdoodle lists every release it can download, so an omitted patch or a release that came out
 * later has no catalog entry. MongoDB names the downloads of a platform the same way across
 * neighbouring patches, with only the version changing, so the platform-specific template is taken
 * first from the closest cataloged patch in the requested major/minor release line (preserving
 * mid-line platform identifier changes such as RHEL 8's move from {@code rhel80}/{@code rhel82}
 * to {@code rhel8}), then from the requested line's {@link Version.Main} representative, and
 * finally from the closest earlier release line flapdoodle has a download of for this platform.
 * Flapdoodle still recognises the platform, and downloads, caches and runs the server.
 *
 * @since 9.0
 */
final class ExactVersionPackageResolver implements PackageResolver {

    private static final Logger log = LoggerFactory.getLogger(ExactVersionPackageResolver.class);

    private static final String LATEST_DOWNLOAD_PATH = "latest";

    private static final Comparator<Version.Main> EARLIER_LINE_ORDER =
            Comparator.comparingInt((Version.Main line) -> numeric(line).major()).reversed()
                    .thenComparing(Comparator.comparingInt((Version.Main line) -> numeric(line).minor()).reversed())
                    .thenComparing(line -> numeric(line).build().isPresent())
                    .thenComparing(Comparator.comparingInt((Version.Main line) -> numeric(line).patch()).reversed())
                    .thenComparing(Comparator.comparing(
                            (Version.Main line) -> numeric(line).build().orElse("")).reversed());

    private final PackageResolver known;

    ExactVersionPackageResolver(Command command) {
        this.known = new PlatformPackageResolver(command);
    }

    @Override
    public Package packageFor(Distribution distribution) {
        try {
            return this.known.packageFor(distribution);
        }
        catch (IllegalArgumentException notListed) {
            return packageFromTemplate(distribution, notListed);
        }
    }

    private Package packageFromTemplate(Distribution distribution, IllegalArgumentException notListed) {
        String wanted = distribution.version().asInDownloadPath();
        for (de.flapdoodle.embed.process.distribution.Version candidate : templateVersionsFor(wanted)) {
            Package template;
            try {
                template = this.known.packageFor(Distribution.of(candidate, distribution.platform()));
            }
            catch (IllegalArgumentException notForThisPlatform) {
                continue;
            }
            String templateVersion = candidate.asInDownloadPath();
            if (!template.url().contains(templateVersion)) {
                continue;
            }
            String url = template.url().replace(templateVersion, wanted);
            log.info("Flapdoodle does not list MongoDB {}, so it is downloaded from {}, named after {}", wanted, url,
                    templateVersion);
            return ImmutablePackage.copyOf(template).withUrl(url);
        }
        throw new UnresolvedPackageException(distribution, notListed);
    }

    /**
     * Candidate template versions in preference order: nearby cataloged patch releases within the
     * requested major/minor line first (closest patch distance, preferring older patches on ties
     * and matching GA vs. pre-release build kind), then any remaining same-line
     * {@link Version.Main} representative, followed by earlier release lines from newest to oldest.
     */
    private static List<de.flapdoodle.embed.process.distribution.Version> templateVersionsFor(String wanted) {
        NumericVersion version = NumericVersion.of(wanted);
        List<de.flapdoodle.embed.process.distribution.Version> sameLine = sameLineCandidates(version);
        List<Version.Main> earlierLines = Arrays.stream(Version.Main.values())
                .filter(line -> !LATEST_DOWNLOAD_PATH.equals(line.asInDownloadPath()))
                .filter(line -> compareMajorMinor(numeric(line), version) < 0)
                .sorted(EARLIER_LINE_ORDER)
                .toList();
        List<de.flapdoodle.embed.process.distribution.Version> unique =
                new ArrayList<>(sameLine.size() + earlierLines.size());
        Set<String> seen = new HashSet<>();
        seen.add(wanted);
        for (de.flapdoodle.embed.process.distribution.Version candidate : sameLine) {
            if (seen.add(candidate.asInDownloadPath())) {
                unique.add(candidate);
            }
        }
        for (Version.Main line : earlierLines) {
            if (seen.add(line.asInDownloadPath())) {
                unique.add(line);
            }
        }
        return unique;
    }

    private static List<de.flapdoodle.embed.process.distribution.Version> sameLineCandidates(NumericVersion wanted) {
        List<de.flapdoodle.embed.process.distribution.Version> candidates = new ArrayList<>();
        if (wanted.build().isEmpty()) {
            if (wanted.patch() > 0) {
                candidates.add(exactVersion(wanted.major(), wanted.minor(), wanted.patch() - 1));
            }
            if (wanted.patch() < Integer.MAX_VALUE) {
                candidates.add(exactVersion(wanted.major(), wanted.minor(), wanted.patch() + 1));
            }
        }
        for (Version candidate : Version.values()) {
            if (!LATEST_DOWNLOAD_PATH.equals(candidate.asInDownloadPath()) &&
                    compareMajorMinor(numeric(candidate), wanted) == 0) {
                candidates.add(candidate);
            }
        }
        for (Version.Main line : Version.Main.values()) {
            if (!LATEST_DOWNLOAD_PATH.equals(line.asInDownloadPath()) &&
                    compareMajorMinor(numeric(line), wanted) == 0) {
                candidates.add(line);
            }
        }
        candidates.sort(sameLineOrder(wanted));
        return candidates;
    }

    private static de.flapdoodle.embed.process.distribution.Version exactVersion(int major, int minor, int patch) {
        return de.flapdoodle.embed.process.distribution.Version.of(major + "." + minor + "." + patch);
    }

    private static Comparator<de.flapdoodle.embed.process.distribution.Version> sameLineOrder(NumericVersion wanted) {
        boolean wantedHasBuild = wanted.build().isPresent();
        return Comparator
                .comparing((de.flapdoodle.embed.process.distribution.Version candidate) ->
                        numeric(candidate).build().isPresent() != wantedHasBuild)
                .thenComparingLong(candidate -> Math.abs((long) numeric(candidate).patch() - wanted.patch()))
                .thenComparing(candidate -> numeric(candidate).patch() > wanted.patch())
                .thenComparing(Comparator.comparing(
                        (de.flapdoodle.embed.process.distribution.Version candidate) ->
                                numeric(candidate).build().orElse("")).reversed());
    }

    private static int compareMajorMinor(NumericVersion left, NumericVersion right) {
        int major = Integer.compare(left.major(), right.major());
        return major != 0 ? major : Integer.compare(left.minor(), right.minor());
    }

    private static NumericVersion numeric(de.flapdoodle.embed.process.distribution.Version version) {
        return NumericVersion.of(version.asInDownloadPath());
    }

    /**
     * Signals that neither Flapdoodle's catalog nor any same-line or earlier release-line template
     * matched the requested MongoDB version and platform.
     */
    static final class UnresolvedPackageException extends IllegalArgumentException {

        private final Distribution distribution;

        UnresolvedPackageException(Distribution distribution, Throwable cause) {
            super("No MongoDB package could be resolved for " +
                    distribution.version().asInDownloadPath() + " on platform " +
                    distribution.platform(), cause);
            this.distribution = distribution;
        }

        Distribution distribution() {
            return this.distribution;
        }

    }

}
