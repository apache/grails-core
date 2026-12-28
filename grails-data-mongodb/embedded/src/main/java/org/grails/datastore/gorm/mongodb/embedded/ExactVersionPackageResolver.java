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
 * later has no catalog entry. MongoDB names the downloads of a platform the same way across patches
 * and releases, with only the version changing, so the platform-specific template is taken from the
 * requested major/minor release line when available, and otherwise from the closest earlier release
 * line flapdoodle has a download of for this platform. Flapdoodle still recognises the platform,
 * and downloads, caches and runs the server.
 *
 * @since 9.0
 */
final class ExactVersionPackageResolver implements PackageResolver {

    private static final Logger log = LoggerFactory.getLogger(ExactVersionPackageResolver.class);

    private static final Comparator<Version.Main> CANDIDATE_ORDER =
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
        for (Version.Main line : templateLinesFor(wanted)) {
            Package template;
            try {
                template = this.known.packageFor(Distribution.of(line, distribution.platform()));
            }
            catch (IllegalArgumentException notForThisPlatform) {
                continue;
            }
            String templateVersion = line.asInDownloadPath();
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
     * Candidate release lines in preference order: the requested major/minor line first (even when
     * its representative patch is newer than the requested patch), followed by earlier release
     * lines from newest to oldest.
     */
    private static List<Version.Main> templateLinesFor(String wanted) {
        NumericVersion version = NumericVersion.of(wanted);
        List<Version.Main> matching = Arrays.stream(Version.Main.values())
                .filter(line -> compareMajorMinor(numeric(line), version) <= 0)
                .sorted(CANDIDATE_ORDER)
                .toList();
        List<Version.Main> unique = new ArrayList<>(matching.size());
        Set<String> seen = new HashSet<>();
        seen.add(wanted);
        for (Version.Main line : matching) {
            if (seen.add(line.asInDownloadPath())) {
                unique.add(line);
            }
        }
        return unique;
    }

    private static int compareMajorMinor(NumericVersion left, NumericVersion right) {
        int major = Integer.compare(left.major(), right.major());
        return major != 0 ? major : Integer.compare(left.minor(), right.minor());
    }

    private static NumericVersion numeric(Version.Main line) {
        return NumericVersion.of(line.asInDownloadPath());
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
