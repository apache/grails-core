/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package grails.init;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.Collectors;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;

import org.xml.sax.SAXException;

import org.apache.grails.version.GrailsReleaseType;
import org.apache.grails.version.GrailsVersion;

import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/**
 * Handles updating the grails-cli shadowJar under `~/.grails/wrapper`
 */
public class GrailsUpdater {

    private static final int MAX_REDIRECTS = 5;

    private final GrailsWrapperHome grailsWrapperHome;
    private final GrailsVersion preferredVersion;
    private GrailsVersion updatedVersion;

    /**
     * Opens the connection a wrapper jar is downloaded over.
     */
    HttpURLConnectionFactory wrapperJarConnectionFactory = url -> (HttpURLConnection) url.openConnection();

    /**
     * @param allowedTypes     the release types that are allowed to be updated to
     * @param preferredVersion the preferred version to update to
     * @throws IOException if canonicalizing the grails home fails
     */
    public GrailsUpdater(LinkedHashSet<GrailsReleaseType> allowedTypes, GrailsVersion preferredVersion) throws IOException {
        this(allowedTypes, preferredVersion, null);
    }

    /**
     * @param allowedTypes       the release types that are allowed to be updated to
     * @param preferredVersion   the preferred version to update to
     * @param possibleGrailsHome a possible directory for the grails home
     * @throws IOException if canonicalizing the grails home fails
     */
    public GrailsUpdater(LinkedHashSet<GrailsReleaseType> allowedTypes, GrailsVersion preferredVersion, String possibleGrailsHome) throws IOException {
        grailsWrapperHome = new GrailsWrapperHome(allowedTypes, possibleGrailsHome);
        this.preferredVersion = preferredVersion;
    }

    /**
     * @return the `grails-cli` version that was selected by this updater
     */
    public GrailsVersion getSelectedVersion() {
        if (preferredVersion != null) {
            return preferredVersion;
        }

        if (updatedVersion != null) {
            return updatedVersion;
        }

        return grailsWrapperHome.latestVersion;
    }

    /**
     * @return the jar file for the `grails-cli` verison that was selected by this updater`
     */
    public File getExecutedJarFile() {
        GrailsVersion selectedVersion = getSelectedVersion();
        return grailsWrapperHome.getWrapperImplementation(selectedVersion, grailsWrapperHome.getVersionDirectory(selectedVersion));
    }

    /**
     * @return true if the updater should update the `grails-cli` shadowJar
     */
    public boolean needsUpdating() {
        File jarFile = grailsWrapperHome.getLatestWrapperImplementation();
        if (jarFile == null) {
            return true;
        }

        if (preferredVersion != null) {
            if (!grailsWrapperHome.versions.contains(preferredVersion)) {
                return true;
            }

            // Force snapshots to update always
            return preferredVersion.isSnapshot();
        }

        return false;
    }

    /**
     * Fetches the selectedVersion and if it already exists, replaces the jar file.
     *
     * @return true if an update was performed, false otherwise
     */
    public boolean update() {
        boolean validRepoFound = false;
        List<GrailsWrapperRepo> repos = GrailsWrapperRepo.getSelectedRepos();
        for (GrailsWrapperRepo repo : repos) {
            GrailsVersion selectedVersion = null;
            if (preferredVersion != null) {
                selectedVersion = preferredVersion;
            } else {
                try {
                    selectedVersion = getRootVersion(repo);
                } catch (GrailsReleaseNotFoundException e) {
                    continue;
                } catch (Exception e) {
                    System.err.println("Unable to fetch latest Grails CLI from [" + repo.getUrl() + "].");
                    e.printStackTrace();
                    System.exit(1);
                }
            }

            String detailedVersion = null;
            if (selectedVersion.isSnapshot()) {
                try {
                    detailedVersion = fetchSnapshotForVersion(repo, selectedVersion);
                } catch (GrailsReleaseNotFoundException e) {
                    continue;
                } catch (Exception e) {
                    System.err.println("Could not parse snapshot version from maven metadata.");
                    e.printStackTrace();
                    System.exit(1);
                }
            }

            validRepoFound = true;

            boolean theResult = updateJar(repo, selectedVersion, detailedVersion);
            if (theResult) {
                updatedVersion = selectedVersion;
                return theResult;
            }
        }

        if (validRepoFound) {
            return false;
        }

        String repoUrls = repos.stream()
            .map(GrailsWrapperRepo::getUrl)
            .collect(Collectors.joining(","));
        throw new IllegalStateException("Could not find the Grails Repo in any repository: " + repoUrls);
    }

    private boolean updateJar(GrailsWrapperRepo repo, GrailsVersion version, String snapshotVersion) {
        boolean success = false;

        final String localJarFilename = GrailsWrapperHome.CLI_COMBINED_PROJECT_NAME + "-" + version + "-all";
        // shadowjars will always have the 'all' classifier
        final String remoteJarFilename = snapshotVersion != null ? GrailsWrapperHome.CLI_COMBINED_PROJECT_NAME + "-" + snapshotVersion + "-all" : GrailsWrapperHome.CLI_COMBINED_PROJECT_NAME + "-" + version + "-all";
        final String jarFileExtension = ".jar";

        File downloadedJar = null;
        try {
            downloadedJar = File.createTempFile(localJarFilename, jarFileExtension);
            String wrapperUrl = repo.getFileUrl(version, remoteJarFilename + jarFileExtension);
            if (snapshotVersion != null) {
                System.out.println("... Using Snapshot URL: " + wrapperUrl);
            }

            if (repo.isFile) {
                File jarFile = new File(wrapperUrl);
                if (!jarFile.exists()) {
                    throw new IllegalStateException("Could not determine local metadata file from local maven repository: " + jarFile.getAbsolutePath() + " does not exist");
                }
                // the size of a local jar only drives the progress: the jar is copied as it is read, as a jar that is
                // still being written or replaced in the repository can change size after it is measured
                success = downloadWrapperJar(version, downloadedJar, Files.newInputStream(jarFile.toPath()), jarFile.length(), true);
            } else {
                HttpURLConnection conn = createHttpURLConnection(wrapperUrl, wrapperJarConnectionFactory);
                long contentLength;
                InputStream inputStream;
                try {
                    contentLength = conn.getContentLengthLong();
                    inputStream = conn.getInputStream();
                } catch (IOException | RuntimeException e) {
                    // createHttpURLConnection transfers ownership; do not leak the
                    // connection when the response turns out to be an error (e.g. 404)
                    closeQuietly(conn);
                    throw e;
                }
                success = downloadWrapperJar(version, downloadedJar, inputStream, contentLength, false);
            }
        } catch (Exception e) {
            System.err.println("There was an error downloading the wrapper jar from [" + repo.getUrl() + "]");
            e.printStackTrace();
            deleteIncompleteDownload(downloadedJar);
        }
        return success;
    }

    private static void deleteIncompleteDownload(File downloadedJar) {
        if (downloadedJar == null) {
            return;
        }
        try {
            Files.deleteIfExists(downloadedJar.toPath());
        } catch (Exception e) {
            // a download that cannot be deleted does not keep the next repository from being tried
            System.err.println("Unable to delete the incomplete download [" + downloadedJar.getAbsolutePath() + "]");
            e.printStackTrace();
        }
    }

    private void transfer(File downloadJarLocation, InputStream inputStream, long expectedSize, boolean verifySize) throws IOException {
        try (inputStream; FileOutputStream fos = new FileOutputStream(downloadJarLocation)) {
            byte[] buffer = new byte[8192];
            int bytesRead;
            long totalBytesRead = 0;
            int lastProgressPercent = 0;
            long lastMillis = System.currentTimeMillis();
            long lastBytes = 0;

            while ((bytesRead = inputStream.read(buffer)) != -1) {
                fos.write(buffer, 0, bytesRead);
                totalBytesRead += bytesRead;

                if (expectedSize > 0) {
                    // can determine the max size, so show a progress bar with % and speed
                    long currentMillis = System.currentTimeMillis();
                    if (currentMillis - lastMillis >= 500) {
                        long elapsedMillis = currentMillis - lastMillis;
                        long bytesThisRound = totalBytesRead - lastBytes;
                        double bytesPerSecond = bytesThisRound / (elapsedMillis / 1000.0);

                        int progressPercent = (int) (totalBytesRead * 100 / expectedSize);
                        if (progressPercent != lastProgressPercent) {
                            String transferSpeed = readableSize((long) bytesPerSecond, true);
                            System.out.printf("\r... %3d%% (%s)", progressPercent, transferSpeed);
                            lastProgressPercent = progressPercent;
                        }

                        lastMillis = currentMillis;
                        lastBytes = totalBytesRead;
                    }
                } else {
                    // cannot determine the size
                    System.out.printf("\r... %s", readableSize(totalBytesRead, false));
                }
            }
            System.out.print("\n");

            // a remote download that ends early ends like a complete one, so its size is compared with the announced one
            if (verifySize && expectedSize >= 0 && totalBytesRead != expectedSize) {
                throw new IOException("Download size mismatch for the Grails wrapper jar: received " + totalBytesRead + " of " + expectedSize + " bytes");
            }
        }
    }

    public static String readableSize(long bytes, boolean addSeconds) {
        List<String> units = List.of("KiB", "MiB", "GiB", "TiB");
        List<Long> thresholds = List.of(1024L, 1_048_576L, 1_073_741_824L, 1_099_511_627_776L);

        if (bytes > 1_099_511_627_776L) {
            return "---";
        }

        for (int i = thresholds.size() - 1; i >= 0; i--) {
            if (bytes >= thresholds.get(i)) {
                double thresholdValue = (double) bytes / thresholds.get(i);
                return String.format(addSeconds ? "%.2f %s/s" : "%.2f %s", thresholdValue, units.get(i));
            }
        }

        return addSeconds ? "B/s" : "B";
    }

    private boolean downloadWrapperJar(GrailsVersion version, File downloadJarLocation, InputStream inputStream, long expectedSize, boolean isLocal) throws IOException {
        transfer(downloadJarLocation, inputStream, expectedSize, !isLocal);

        try {
            grailsWrapperHome.cleanupOtherVersions(version);
        } catch (Exception e) {
            System.err.println("Unable to cleanup old versions of the wrapper");
            e.printStackTrace();
        }

        File directory = grailsWrapperHome.getVersionDirectory(version);
        if (!directory.exists()) {
            directory.mkdirs();
        }
        Path jarFile = new File(directory, GrailsWrapperHome.CLI_COMBINED_PROJECT_NAME + "-" + version + "-all.jar").toPath();
        System.out.println("...Moving " + (isLocal ? "local" : "remotely") + " downloaded jar to: " + jarFile.toAbsolutePath());
        Files.move(downloadJarLocation.getAbsoluteFile().toPath(), jarFile, REPLACE_EXISTING);

        return true;
    }

    private static InputStream retrieveMavenMetadata(GrailsWrapperRepo repo, String metadataUrl) throws IOException, GrailsReleaseNotFoundException {
        if (repo.isFile) {
            File metadataFile = new File(metadataUrl);
            if (!metadataFile.exists()) {
                throw new GrailsReleaseNotFoundException("Could not determine local metadata file from local maven repository: " + metadataFile.getAbsolutePath() + " does not exist");
            }
            return Files.newInputStream(metadataFile.toPath());
        } else {
            try {
                // Open the connection inside the try so a connection/HTTP failure (including
                // the eager response-code check and redirect resolution) is reported as a
                // missing release for this repository, letting update() fall back to the next
                // repository instead of aborting the whole wrapper run.
                HttpURLConnection connection = createHttpURLConnection(metadataUrl);
                try {
                    return connection.getInputStream();
                } catch (IOException | RuntimeException e) {
                    // createHttpURLConnection transfers ownership; do not leak the
                    // connection when the response turns out to be an error (e.g. 404)
                    closeQuietly(connection);
                    throw e;
                }
            } catch (Exception e) {
                throw new GrailsReleaseNotFoundException("There was an error downloading the metadata file", e);
            }
        }
    }

    private GrailsVersion getRootVersion(GrailsWrapperRepo repo) throws IOException, SAXException, ParserConfigurationException, GrailsReleaseNotFoundException {
        RootMetadataHandler findLastReleaseHandler = new RootMetadataHandler(grailsWrapperHome.allowedReleaseTypes);

        try (InputStream stream = retrieveMavenMetadata(repo, repo.getRootMetadataUrl())) {
            createSAXParser().parse(stream, findLastReleaseHandler);
            List<GrailsVersion> foundVersions = findLastReleaseHandler.getVersions();
            if (foundVersions.isEmpty()) {
                throw new GrailsReleaseNotFoundException("No Grails Releases were found for the allowed types: " + grailsWrapperHome.allowedReleaseTypes.stream().map(Enum::name).collect(Collectors.joining(", ")));
            }

            foundVersions.sort(GrailsVersionPreferences.NEWEST_FIRST);

            return foundVersions.get(0);
        }
    }

    private String fetchSnapshotForVersion(GrailsWrapperRepo repo, GrailsVersion baseVersion) throws IOException, SAXException, ParserConfigurationException, GrailsReleaseNotFoundException {
        System.out.println("...A Grails snapshot version has been detected. Downloading latest snapshot.");

        FindLastSnapshotHandler findVersionHandler = new FindLastSnapshotHandler();

        try (InputStream stream = retrieveMavenMetadata(repo, repo.getMetadataUrl(baseVersion))) {
            createSAXParser().parse(stream, findVersionHandler);
            return findVersionHandler.getVersion();
        }
    }

    static HttpURLConnection createHttpURLConnection(String mavenMetadataFileUrl) throws IOException {
        return createHttpURLConnection(mavenMetadataFileUrl, url -> (HttpURLConnection) url.openConnection());
    }

    @FunctionalInterface
    interface HttpURLConnectionFactory {
        HttpURLConnection open(URL url) throws IOException;
    }

    static HttpURLConnection createHttpURLConnection(String mavenMetadataFileUrl, HttpURLConnectionFactory openConnection) throws IOException {
        URI uri = createSecureRemoteUri(mavenMetadataFileUrl);
        for (int redirectCount = 0; ; redirectCount++) {
            URL url = uri.toURL();
            HttpURLConnection conn = openConnection.open(url);
            String location;
            try {
                conn.setRequestProperty("User-Agent", "Apache-Maven/3.9.6");
                conn.setInstanceFollowRedirects(false);

                int responseCode = conn.getResponseCode();
                if (!isRedirect(responseCode)) {
                    // Ownership of the open connection transfers to the caller.
                    return conn;
                }

                if (redirectCount >= MAX_REDIRECTS) {
                    throw new IOException("Too many redirects while downloading Grails wrapper remote resource: " + mavenMetadataFileUrl);
                }

                location = conn.getHeaderField("Location");
            }
            catch (IOException | RuntimeException e) {
                // Never leak a connection when request setup, the response code, or the
                // redirect cap fails partway through an iteration.
                closeQuietly(conn);
                throw e;
            }
            closeQuietly(conn);
            uri = resolveSecureRedirectUrl(uri, location);
        }
    }

    private static void closeQuietly(HttpURLConnection conn) {
        try {
            InputStream errorStream = conn.getErrorStream();
            if (errorStream != null) {
                errorStream.close();
            }
        } catch (IOException ignored) {
            // ignore cleanup failure
        } finally {
            conn.disconnect();
        }
    }

    static URL createSecureRemoteUrl(String mavenMetadataFileUrl) throws IOException {
        return createSecureRemoteUri(mavenMetadataFileUrl).toURL();
    }

    private static URI createSecureRemoteUri(String mavenMetadataFileUrl) throws IOException {
        try {
            URI uri = new URI(mavenMetadataFileUrl);
            validateHttpsUri(uri);
            return uri;
        } catch (URISyntaxException | IllegalArgumentException e) {
            throw new IOException("Invalid Maven metadata URL: " + mavenMetadataFileUrl, e);
        }
    }

    static URI resolveSecureRedirectUrl(URI currentUri, String location) throws IOException {
        if (location == null || location.isBlank()) {
            throw new IOException("Redirect response is missing a Location header for Grails wrapper remote resource: " + currentUri);
        }
        try {
            URI redirectUri = currentUri.resolve(location);
            validateHttpsUri(redirectUri);
            return redirectUri;
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid redirect Location header for Grails wrapper remote resource: " + location, e);
        }
    }

    private static boolean isRedirect(int responseCode) {
        return responseCode == HttpURLConnection.HTTP_MOVED_PERM ||
            responseCode == HttpURLConnection.HTTP_MOVED_TEMP ||
            responseCode == HttpURLConnection.HTTP_SEE_OTHER ||
            responseCode == 307 ||
            responseCode == 308;
    }

    private static void validateHttpsUri(URI uri) throws IOException {
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw new IOException("Grails wrapper remote repository URLs must use HTTPS: " + uri);
        }
    }

    private static SAXParser createSAXParser() throws ParserConfigurationException, SAXException {
        SAXParserFactory factory = SAXParserFactory.newInstance();
        factory.setFeature("http://javax.xml.XMLConstants/feature/secure-processing", true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setXIncludeAware(false);
        factory.setNamespaceAware(true);
        return factory.newSAXParser();
    }
}
