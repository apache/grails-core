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
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.flapdoodle.embed.mongo.distribution.Version;
import de.flapdoodle.embed.mongo.packageresolver.Command;
import de.flapdoodle.embed.mongo.packageresolver.NumericVersion;
import de.flapdoodle.embed.mongo.packageresolver.PackageFinder;
import de.flapdoodle.embed.mongo.packageresolver.PlatformPackageResolver;
import de.flapdoodle.embed.mongo.packageresolver.linux.DebianPackageFinder;
import de.flapdoodle.embed.mongo.packageresolver.linux.RedhatPackageFinder;
import de.flapdoodle.embed.mongo.packageresolver.linux.UbuntuPackageFinder;
import de.flapdoodle.embed.process.config.store.ImmutablePackage;
import de.flapdoodle.embed.process.config.store.Package;
import de.flapdoodle.embed.process.distribution.Distribution;
import de.flapdoodle.embed.process.distribution.PackageResolver;
import de.flapdoodle.os.CPUType;
import de.flapdoodle.os.CommonArchitecture;
import de.flapdoodle.os.CommonOS;
import de.flapdoodle.os.ImmutablePlatform;
import de.flapdoodle.os.Platform;
import de.flapdoodle.os.linux.AmazonVersion;
import de.flapdoodle.os.linux.DebianVersion;
import de.flapdoodle.os.linux.RedhatVersion;
import de.flapdoodle.os.linux.UbuntuVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Finds the download of an exact MongoDB version, including omitted patches, release lines absent
 * from {@link Version.Main}, published platform archives missing from Flapdoodle's catalog, and
 * versions newer than the flapdoodle library on the class path.
 *
 * <p>Flapdoodle lists every release it can download, so an omitted patch, an unlisted release line,
 * or a release that came out later has no catalog entry. MongoDB names the downloads of a platform
 * consistently across neighbouring patches, with only the version changing, so the resolver first
 * looks for the closest cataloged patch in the requested major/minor release line (preserving
 * mid-line platform identifier changes such as RHEL 8's move from {@code rhel80}/{@code rhel82}
 * to {@code rhel8}), then handles published platform-specific ranges missing from Flapdoodle's
 * catalog (such as Amazon Linux 2023 on MongoDB {@code 6.0.15+}), and finally falls back across
 * all earlier release lines present in Flapdoodle's platform catalog while disambiguating mid-line
 * archive identifier renames against later cataloged lines. Flapdoodle still recognises the
 * platform, and downloads, caches and runs the server.
 *
 * @since 9.0
 */
final class ExactVersionPackageResolver implements PackageResolver {

    private static final Logger log = LoggerFactory.getLogger(ExactVersionPackageResolver.class);

    private static final String LATEST_DOWNLOAD_PATH = "latest";

    private static final Pattern CATALOG_VERSION = Pattern.compile("\\b(\\d+\\.\\d+\\.\\d+(?:-rc\\d+)?)\\b");

    private static final int AMAZON_LINUX_2023_MIN_6_0_PATCH = 15;

    private static final int DEBIAN_12_MIN_7_0_PATCH = 3;

    private static final int RHEL9_X86_64_MIN_6_0_PATCH = 3;

    private static final int RHEL9_ARM64_MIN_6_0_PATCH = 4;

    private static final int RHEL8_RENAME_MIN_7_3_PATCH = 4;

    private static final Comparator<NumericVersion> ASCENDING_PATCH =
            Comparator.comparingInt(NumericVersion::patch);

    private static final Map<Command, NavigableMap<MajorMinor, List<NumericVersion>>> CATALOG_INDEX_CACHE =
            new ConcurrentHashMap<>();

    private final Command command;

    private final PlatformPackageResolver catalog;

    private final PackageFinder debianDirect;

    private final PackageFinder ubuntuDirect;

    private final PackageFinder redhatDirect;

    ExactVersionPackageResolver(Command command) {
        this.command = command;
        this.catalog = new PlatformPackageResolver(command);
        this.debianDirect = new DebianPackageFinder(command);
        this.ubuntuDirect = new UbuntuPackageFinder(command);
        this.redhatDirect = new RedhatPackageFinder(command);
    }

    @Override
    public Package packageFor(Distribution distribution) {
        Package direct;
        try {
            direct = this.catalog.packageFor(distribution);
        }
        catch (IllegalArgumentException notListed) {
            return packageFromTemplate(distribution, notListed);
        }
        Package upgraded = upgradeDirectCompatibilityFallback(distribution, direct);
        return upgraded != null ? upgraded : direct;
    }

    /**
     * Upgrades direct Flapdoodle catalog hits that downgraded a platform to an older incompatible
     * distribution when MongoDB actually published a native archive for the requested release.
     *
     * <p>For example, Flapdoodle catalogs Debian 12 starting at {@code 7.0.5} even though MongoDB
     * published native {@code debian12} archives starting at {@code 7.0.3}, causing {@code 7.0.3}
     * and {@code 7.0.4} to fall back to {@code debian11} (linked against {@code libssl.so.1.1},
     * absent on Debian 12+). Likewise, Flapdoodle's RHEL 9 rules omit published {@code rhel90}
     * builds for {@code 6.0.3} (x86_64), {@code 6.0.4}–{@code 6.0.6} (ARM64), and
     * {@code 6.3.1}–{@code 6.3.2} (ARM64), falling back to {@code rhel80}/{@code rhel82}.
     * Versions where MongoDB only published the older-distribution build (such as Debian 12
     * {@code 7.0.0}–{@code 7.0.2} or {@code 7.1.x}) are left untouched.
     */
    private Package upgradeDirectCompatibilityFallback(Distribution distribution, Package direct) {
        Platform platform = distribution.platform();
        if (platform.operatingSystem() != CommonOS.Linux || platform.version().isEmpty()) {
            return null;
        }
        String wantedPath = distribution.version().asInDownloadPath();
        NumericVersion wanted;
        try {
            wanted = NumericVersion.of(wantedPath);
        }
        catch (IllegalArgumentException ignored) {
            return null;
        }
        if (isPublishedDebian12V70(wanted) && isDebian12OrNewerX86_64(platform)) {
            int directDistance = downgradeDistance(wantedPath, platform);
            if (directDistance > 0) {
                String templateVersion = Version.V7_0_9.asInDownloadPath();
                Package template = tryResolveUsable(templateVersion, platform, wanted);
                if (template != null && downgradeDistance(templateVersion, platform) < directDistance) {
                    return substituteVersion(template, templateVersion, wantedPath);
                }
            }
        }
        if (isPublishedRhel9MissingFromCatalog(wanted, platform) && isLegacyRhel8Template(direct)) {
            String templateVersion = Version.V7_0_0.asInDownloadPath();
            Package template = tryResolveUsable(templateVersion, platform, wanted);
            if (template != null && template.url().contains("-rhel90-")) {
                return substituteVersion(template, templateVersion, wantedPath);
            }
        }
        return null;
    }

    private NavigableMap<MajorMinor, List<NumericVersion>> catalogByLine() {
        return CATALOG_INDEX_CACHE.computeIfAbsent(this.command, ignored -> indexCatalogVersions(this.catalog));
    }

    private Package packageFromTemplate(Distribution distribution, IllegalArgumentException notListed) {
        String wantedPath = distribution.version().asInDownloadPath();
        NumericVersion wanted = NumericVersion.of(wantedPath);
        Platform platform = distribution.platform();

        if (isUnavailableAmazonLinux2023V60(platform, wanted)) {
            throw new UnresolvedPackageException(distribution, notListed);
        }

        Package resolved = resolveFromSameLine(wanted, wantedPath, platform);
        if (resolved != null) {
            return resolved;
        }
        resolved = resolvePublishedMissingRange(wanted, wantedPath, platform);
        if (resolved != null) {
            return resolved;
        }
        resolved = resolveFromEarlierLines(wanted, wantedPath, platform);
        if (resolved != null) {
            return resolved;
        }
        throw new UnresolvedPackageException(distribution, notListed);
    }

    /**
     * Resolves a template from GA catalog entries in the requested major/minor line, ordered by
     * closest patch distance (older patch first on ties). Only GA candidates are probed because
     * Flapdoodle's {@code VersionRange.match} omits the lower-bound check for pre-release builds
     * and can match them against unrelated platform rules.
     */
    private Package resolveFromSameLine(NumericVersion wanted, String wantedPath, Platform platform) {
        List<NumericVersion> candidates = new ArrayList<>();
        if (wanted.patch() > 0) {
            candidates.add(NumericVersion.of(wanted.major(), wanted.minor(), wanted.patch() - 1));
        }
        if (wanted.patch() < Integer.MAX_VALUE) {
            candidates.add(NumericVersion.of(wanted.major(), wanted.minor(), wanted.patch() + 1));
        }
        candidates.addAll(catalogByLine().getOrDefault(MajorMinor.of(wanted), List.of()));
        candidates.sort(sameLineOrder(wanted));
        Set<String> seen = new HashSet<>();
        seen.add(wantedPath);
        for (NumericVersion candidate : candidates) {
            String candidatePath = candidate.asString();
            if (!seen.add(candidatePath)) {
                continue;
            }
            Package template = tryResolveUsable(candidatePath, platform, wanted);
            if (template != null) {
                if (isRhel8PostTransitionV73(wanted) && isLegacyRhel8Template(template)) {
                    ResolvedTemplate postTransition =
                            closestLaterLineTemplate(MajorMinor.of(wanted), platform, wanted);
                    if (postTransition != null && postTransition.pkg().url().contains("-rhel8-")) {
                        return substituteVersion(postTransition.pkg(), postTransition.version(), wantedPath);
                    }
                    String normalizedUrl = normalizeLegacyRhel8Url(template.url())
                            .replace(candidatePath, wantedPath);
                    log.info("Flapdoodle does not list MongoDB {}, so it is downloaded from {}, named after {}",
                            wantedPath, normalizedUrl, candidatePath);
                    return ImmutablePackage.copyOf(template).withUrl(normalizedUrl);
                }
                return substituteVersion(template, candidatePath, wantedPath);
            }
        }
        return null;
    }

    /**
     * Resolves published platform-specific archive ranges that MongoDB distributes but Flapdoodle's
     * catalog omits, before falling back to earlier lines or exhausting resolution.
     *
     * <p>MongoDB began publishing Amazon Linux 2023 archives on the {@code 6.0} line at
     * {@code 6.0.15} (x86_64 and ARM64), whereas Flapdoodle's catalog only lists Amazon Linux 2023
     * starting at {@code 7.0.0}. Earlier {@code 6.0} patches such as {@code 6.0.0}–{@code 6.0.14}
     * were never published for Amazon Linux 2023 and remain unresolved.
     */
    private Package resolvePublishedMissingRange(NumericVersion wanted, String wantedPath, Platform platform) {
        if (isAmazonLinux2023(platform) && isPublishedAmazonLinux2023V60(wanted)) {
            String templateVersion = Version.V7_0_0.asInDownloadPath();
            Package template = tryResolveUsable(templateVersion, platform, wanted);
            if (template != null) {
                return substituteVersion(template, templateVersion, wantedPath);
            }
        }
        return null;
    }

    /**
     * Resolves a template from earlier cataloged release lines, preferring a native platform
     * template (zero OS-version downgrade distance) over an older-distribution compatibility
     * fallback (such as Debian 12 falling back to {@code debian11} on {@code 7.1} when
     * {@code 7.0} and {@code 7.3} provide native {@code debian12} builds), while preserving
     * historical mid-line archive identifier disambiguation when a line renamed identifiers at
     * the same platform tier.
     */
    private Package resolveFromEarlierLines(NumericVersion wanted, String wantedPath, Platform platform) {
        MajorMinor wantedLine = MajorMinor.of(wanted);
        NavigableMap<MajorMinor, List<NumericVersion>> lines = catalogByLine();
        ResolvedTemplate best = null;
        List<NumericVersion> bestLineVersions = null;
        for (MajorMinor earlierLine : lines.headMap(wantedLine, false).descendingKeySet()) {
            List<NumericVersion> lineVersions = lines.getOrDefault(earlierLine, List.of());
            if (lineVersions.isEmpty()) {
                continue;
            }
            ResolvedTemplate latest = resolveLastUsable(lineVersions, platform, wanted);
            if (latest == null) {
                continue;
            }
            if (best == null || latest.downgradeDistance() < best.downgradeDistance()) {
                best = latest;
                bestLineVersions = lineVersions;
                if (best.downgradeDistance() == 0) {
                    break;
                }
            }
        }
        if (best == null) {
            return null;
        }
        ResolvedTemplate earliest = resolveFirstUsable(bestLineVersions, platform, wanted);
        if (earliest != null &&
                earliest.downgradeDistance() == best.downgradeDistance() &&
                !best.pattern().equals(earliest.pattern())) {
            ResolvedTemplate later = closestLaterLineTemplate(wantedLine, platform, wanted);
            if (later != null &&
                    later.downgradeDistance() <= best.downgradeDistance() &&
                    !later.pattern().equals(best.pattern())) {
                ResolvedTemplate historical = resolveLastMatchingPattern(bestLineVersions, platform, wanted,
                        later.pattern());
                if (historical != null) {
                    return substituteVersion(historical.pkg(), historical.version(), wantedPath);
                }
            }
        }
        return substituteVersion(best.pkg(), best.version(), wantedPath);
    }

    private ResolvedTemplate closestLaterLineTemplate(MajorMinor wantedLine, Platform platform,
            NumericVersion wanted) {
        NavigableMap<MajorMinor, List<NumericVersion>> lines = catalogByLine();
        for (MajorMinor laterLine : lines.tailMap(wantedLine, false).keySet()) {
            List<NumericVersion> lineVersions = lines.getOrDefault(laterLine, List.of());
            ResolvedTemplate earliest = resolveFirstUsable(lineVersions, platform, wanted);
            if (earliest != null) {
                return earliest;
            }
        }
        return null;
    }

    private ResolvedTemplate resolveFirstUsable(List<NumericVersion> ascending, Platform platform,
            NumericVersion wanted) {
        for (NumericVersion candidate : ascending) {
            String version = candidate.asString();
            Package template = tryResolveUsable(version, platform, wanted);
            if (template != null) {
                return new ResolvedTemplate(template, version, templatePattern(template, version),
                        downgradeDistance(version, platform));
            }
        }
        return null;
    }

    private ResolvedTemplate resolveLastUsable(List<NumericVersion> ascending, Platform platform,
            NumericVersion wanted) {
        for (int i = ascending.size() - 1; i >= 0; i--) {
            String version = ascending.get(i).asString();
            Package template = tryResolveUsable(version, platform, wanted);
            if (template != null) {
                return new ResolvedTemplate(template, version, templatePattern(template, version),
                        downgradeDistance(version, platform));
            }
        }
        return null;
    }

    private ResolvedTemplate resolveLastMatchingPattern(List<NumericVersion> ascending, Platform platform,
            NumericVersion wanted, String expectedPattern) {
        for (int i = ascending.size() - 1; i >= 0; i--) {
            String version = ascending.get(i).asString();
            Package template = tryResolveUsable(version, platform, wanted);
            if (template != null && expectedPattern.equals(templatePattern(template, version))) {
                return new ResolvedTemplate(template, version, expectedPattern,
                        downgradeDistance(version, platform));
            }
        }
        return null;
    }

    /**
     * Measures how many OS version steps Flapdoodle had to downgrade {@code platform} to find a
     * package for {@code candidateVersion}: {@code 0} for a native match on the platform's own OS
     * version, and positive values for compatibility fallbacks to older releases of the same
     * Linux distribution.
     */
    private int downgradeDistance(String candidateVersion, Platform platform) {
        if (platform.operatingSystem() != CommonOS.Linux || platform.version().isEmpty()) {
            return 0;
        }
        de.flapdoodle.os.Version osVersion = platform.version().get();
        if (osVersion instanceof DebianVersion debianVersion) {
            if (platform.architecture().cpuType() == CPUType.ARM) {
                return 0;
            }
            return enumDowngradeDistance(this.debianDirect, candidateVersion, platform, debianVersion,
                    DebianVersion.values());
        }
        if (osVersion instanceof UbuntuVersion ubuntuVersion) {
            return enumDowngradeDistance(this.ubuntuDirect, candidateVersion, platform, ubuntuVersion,
                    UbuntuVersion.values());
        }
        if (osVersion instanceof RedhatVersion redhatVersion) {
            return enumDowngradeDistance(this.redhatDirect, candidateVersion, platform, redhatVersion,
                    RedhatVersion.values());
        }
        return 0;
    }

    private static <V extends Enum<V> & de.flapdoodle.os.Version> int enumDowngradeDistance(
            PackageFinder directFinder, String candidateVersion, Platform platform, V requested, V[] allVersions) {
        de.flapdoodle.embed.process.distribution.Version version =
                de.flapdoodle.embed.process.distribution.Version.of(candidateVersion);
        int requestedOrdinal = requested.ordinal();
        for (int i = requestedOrdinal; i >= 0; i--) {
            Platform probe = i == requestedOrdinal ?
                    platform :
                    ImmutablePlatform.copyOf(platform).withVersion(allVersions[i]);
            if (directFinder.packageFor(Distribution.of(version, probe)).isPresent()) {
                return requestedOrdinal - i;
            }
        }
        return requestedOrdinal + 1;
    }

    private Package tryResolveUsable(String candidateVersion, Platform platform, NumericVersion wanted) {
        Package template;
        try {
            template = this.catalog.packageFor(Distribution.of(
                    de.flapdoodle.embed.process.distribution.Version.of(candidateVersion), platform));
        }
        catch (IllegalArgumentException notForThisPlatform) {
            return null;
        }
        if (!template.url().contains(candidateVersion)) {
            return null;
        }
        if (requiresPlatformSpecificLinuxArchive(wanted) &&
                isLegacyGenericLinuxTemplate(template, candidateVersion)) {
            return null;
        }
        return template;
    }

    private static Package substituteVersion(Package template, String templateVersion, String wantedPath) {
        String url = template.url().replace(templateVersion, wantedPath);
        log.info("Flapdoodle does not list MongoDB {} for this platform, so it is downloaded from {}, named after {}",
                wantedPath, url, templateVersion);
        return ImmutablePackage.copyOf(template).withUrl(url);
    }

    private static String templatePattern(Package template, String templateVersion) {
        return template.url().replace(templateVersion, "{version}");
    }

    /**
     * MongoDB stopped publishing generic distro-less Linux archives after 4.0; 4.2 and later
     * always require a distribution-specific build.
     */
    private static boolean requiresPlatformSpecificLinuxArchive(NumericVersion wanted) {
        return wanted.major() > 4 || (wanted.major() == 4 && wanted.minor() >= 2);
    }

    private static boolean isLegacyGenericLinuxTemplate(Package template, String templateVersion) {
        String url = template.url();
        return url.equals("/linux/mongodb-linux-x86_64-" + templateVersion + ".tgz") ||
                url.equals("/linux/mongodb-linux-i686-" + templateVersion + ".tgz");
    }

    private static boolean isAmazonLinux2023(Platform platform) {
        return platform.operatingSystem() == CommonOS.Linux &&
                platform.version().map(AmazonVersion.AmazonLinux2023::equals).orElse(false);
    }

    private static boolean isUnavailableAmazonLinux2023V60(Platform platform, NumericVersion wanted) {
        return isAmazonLinux2023(platform) && wanted.major() == 6 && wanted.minor() == 0 &&
                wanted.patch() < AMAZON_LINUX_2023_MIN_6_0_PATCH;
    }

    private static boolean isPublishedAmazonLinux2023V60(NumericVersion wanted) {
        return wanted.major() == 6 && wanted.minor() == 0 &&
                (wanted.patch() > AMAZON_LINUX_2023_MIN_6_0_PATCH ||
                        (wanted.patch() == AMAZON_LINUX_2023_MIN_6_0_PATCH && wanted.build().isEmpty()));
    }

    private static boolean isDebian12OrNewerX86_64(Platform platform) {
        return platform.operatingSystem() == CommonOS.Linux &&
                platform.architecture() == CommonArchitecture.X86_64 &&
                platform.version()
                        .filter(DebianVersion.class::isInstance)
                        .map(DebianVersion.class::cast)
                        .map(version -> version.ordinal() >= DebianVersion.DEBIAN_12.ordinal())
                        .orElse(false);
    }

    private static boolean isPublishedDebian12V70(NumericVersion wanted) {
        return wanted.major() == 7 && wanted.minor() == 0 &&
                wanted.patch() >= DEBIAN_12_MIN_7_0_PATCH && wanted.build().isEmpty();
    }

    private static boolean isPublishedRhel9MissingFromCatalog(NumericVersion wanted, Platform platform) {
        if (wanted.build().isPresent() || wanted.major() != 6) {
            return false;
        }
        if (wanted.minor() == 0) {
            if (platform.architecture() == CommonArchitecture.X86_64) {
                return wanted.patch() >= RHEL9_X86_64_MIN_6_0_PATCH;
            }
            if (platform.architecture() == CommonArchitecture.ARM_64) {
                return wanted.patch() >= RHEL9_ARM64_MIN_6_0_PATCH;
            }
        }
        return wanted.minor() == 3 && wanted.patch() >= 1 &&
                platform.architecture() == CommonArchitecture.ARM_64;
    }

    /**
     * MongoDB renamed RHEL 8 community archives from {@code rhel80} (x86_64) and {@code rhel82}
     * (ARM64) to {@code rhel8} across active lines in August 2024; on the {@code 7.3} line that
     * cutover occurred at {@code 7.3.4}, after Flapdoodle's final cataloged {@code 7.3.3} entry.
     */
    private static boolean isRhel8PostTransitionV73(NumericVersion wanted) {
        return wanted.major() == 7 && wanted.minor() == 3 && wanted.patch() >= RHEL8_RENAME_MIN_7_3_PATCH;
    }

    private static boolean isLegacyRhel8Template(Package template) {
        String url = template.url();
        return url.contains("-rhel80-") || url.contains("-rhel82-");
    }

    private static String normalizeLegacyRhel8Url(String url) {
        return url.replace("-rhel80-", "-rhel8-").replace("-rhel82-", "-rhel8-");
    }

    private static Comparator<NumericVersion> sameLineOrder(NumericVersion wanted) {
        return Comparator
                .comparingLong((NumericVersion candidate) -> Math.abs((long) candidate.patch() - wanted.patch()))
                .thenComparing(candidate -> candidate.patch() > wanted.patch());
    }

    private static NavigableMap<MajorMinor, List<NumericVersion>> indexCatalogVersions(
            PlatformPackageResolver catalog) {
        Set<String> rawVersions = new HashSet<>();
        String explanation = catalog.explain();
        if (explanation != null) {
            Matcher matcher = CATALOG_VERSION.matcher(explanation);
            while (matcher.find()) {
                rawVersions.add(matcher.group(1));
            }
        }
        for (Version version : Version.values()) {
            if (!LATEST_DOWNLOAD_PATH.equals(version.asInDownloadPath())) {
                rawVersions.add(version.asInDownloadPath());
            }
        }
        for (Version.Main line : Version.Main.values()) {
            if (!LATEST_DOWNLOAD_PATH.equals(line.asInDownloadPath())) {
                rawVersions.add(line.asInDownloadPath());
            }
        }
        NavigableMap<MajorMinor, List<NumericVersion>> byLine = new TreeMap<>();
        for (String raw : rawVersions) {
            try {
                NumericVersion parsed = NumericVersion.of(raw);
                if (parsed.build().isEmpty()) {
                    byLine.computeIfAbsent(MajorMinor.of(parsed), key -> new ArrayList<>()).add(parsed);
                }
            }
            catch (IllegalArgumentException ignored) {
                // Skip non-numeric diagnostic tokens if Flapdoodle's explanation text changes.
            }
        }
        for (Map.Entry<MajorMinor, List<NumericVersion>> entry : byLine.entrySet()) {
            entry.getValue().sort(ASCENDING_PATCH);
            entry.setValue(List.copyOf(entry.getValue()));
        }
        return Collections.unmodifiableNavigableMap(byLine);
    }

    private record MajorMinor(int major, int minor) implements Comparable<MajorMinor> {

        private static MajorMinor of(NumericVersion version) {
            return new MajorMinor(version.major(), version.minor());
        }

        @Override
        public int compareTo(MajorMinor other) {
            int byMajor = Integer.compare(this.major, other.major);
            return byMajor != 0 ? byMajor : Integer.compare(this.minor, other.minor);
        }

    }

    private record ResolvedTemplate(Package pkg, String version, String pattern, int downgradeDistance) {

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
