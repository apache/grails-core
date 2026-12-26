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

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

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
 * Finds the download of an exact MongoDB version, also when the flapdoodle on the class path is
 * older than that version.
 *
 * <p>Flapdoodle lists every release it can download, so one that came out later has no entry. MongoDB
 * names the downloads of a platform the same way from release to release, with only the version
 * changing, so the name is taken from the closest earlier release line flapdoodle has a download of
 * for this platform. Flapdoodle still recognises the platform, and downloads, caches and runs the
 * server.
 *
 * @since 9.0
 */
final class ExactVersionPackageResolver implements PackageResolver {

    private static final Logger log = LoggerFactory.getLogger(ExactVersionPackageResolver.class);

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
            return packageNamedLikeAnEarlierLine(distribution, notListed);
        }
    }

    private Package packageNamedLikeAnEarlierLine(Distribution distribution, IllegalArgumentException notListed) {
        String wanted = distribution.version().asInDownloadPath();
        for (Version.Main line : linesBefore(wanted)) {
            Package earlier;
            try {
                earlier = this.known.packageFor(Distribution.of(line, distribution.platform()));
            }
            catch (IllegalArgumentException notForThisPlatform) {
                continue;
            }
            String url = earlier.url().replace(line.asInDownloadPath(), wanted);
            log.info("Flapdoodle does not list MongoDB {}, so it is downloaded from {}, named after {}", wanted, url,
                    line.asInDownloadPath());
            return ImmutablePackage.copyOf(earlier).withUrl(url);
        }
        throw notListed;
    }

    /** The release lines flapdoodle has that are older than the version, the closest one first. */
    private static List<Version.Main> linesBefore(String wanted) {
        NumericVersion version = NumericVersion.of(wanted);
        return Arrays.stream(Version.Main.values())
                .filter(line -> numeric(line).isOlder(version))
                .sorted(Comparator.comparing(ExactVersionPackageResolver::numeric).reversed())
                .toList();
    }

    private static NumericVersion numeric(Version.Main line) {
        return NumericVersion.of(line.asInDownloadPath());
    }

}
