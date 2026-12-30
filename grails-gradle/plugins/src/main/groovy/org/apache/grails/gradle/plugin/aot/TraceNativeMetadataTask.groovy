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
package org.apache.grails.gradle.plugin.aot

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.IsoFields
import java.util.concurrent.TimeUnit
import java.util.jar.JarFile
import java.util.regex.Matcher
import java.util.regex.Pattern

import groovy.transform.CompileStatic
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Runs the application under GraalVM's tracing agent and writes down the reflection it did.
 *
 * <p>{@code GenerateNativeMetadataTask} records an application's own artefacts by reading the build
 * output, which needs no run and misses nothing of the application's. What it cannot know is the
 * framework's own reflection along a request path -- a controller method reached through Groovy's
 * dispatch, a conversion asked for while binding a form -- because none of that is in the
 * application's classes. An image built without it starts, serves its home page, and fails on the
 * request that first takes such a path.</p>
 *
 * <p>The agent records exactly that, and records only what ran. So the paths are declared rather
 * than discovered, and what is not listed is not covered:</p>
 *
 * <pre>
 * grails {
 *     nativeMetadata {
 *         paths = ['/', '/login', '/book', '/book/create']
 *         forms = ['/book/create']
 *     }
 * }
 * </pre>
 *
 * <p>A form is asked for, read, and submitted with the fields it declares, because posting fewer
 * than it declares records less than the application does. A checkbox is a string on the wire and a
 * boolean on the domain class, so a form submitted without one never asks the conversion service
 * anything -- and an image built from that trace fails the first time someone ticks a box.</p>
 *
 * <p>Forms are submitted before paths are asked for, and the session one establishes is carried
 * through the rest of the trace. A page behind a login is reached by listing the login form, which
 * makes the pages named after it reachable:</p>
 *
 * <pre>
 * grails {
 *     nativeMetadata {
 *         forms = ['/login?username=admin&amp;password=secret', '/book/create']
 *         paths = ['/', '/book']
 *     }
 * }
 * </pre>
 *
 * <p>Where a page carries more than one form -- a layout's search or sign-out beside the page's own
 * -- the one declaring the most fields is submitted, and which it was is reported. A page whose
 * wanted form is not the fullest names it: {@code '/book/create#bookForm'}.</p>
 *
 * <p>A request neither of those can make, with another method or with a body that is not a form, is
 * declared whole. An action restricted to QUERY answers nothing else, and what writes a JSON response
 * runs only for a client that asks for one:</p>
 *
 * <pre>
 * grails {
 *     nativeMetadata {
 *         requests = [[method: 'QUERY', path: '/book/search', contentType: 'application/json',
 *                      body: '{"title": "Grails"}', accept: 'application/json']]
 *     }
 * }
 * </pre>
 *
 * <p>Such a request may also name further {@code headers}, for what answers only a client that sends them, and the
 * {@code status} it is expected to be answered with, for an error the application answers on purpose. Without a
 * status, one that is answered with an error fails the trace.</p>
 *
 * <pre>
 * grails {
 *     nativeMetadata {
 *         requests = [[method: 'GET', path: '/api/books', headers: [Authorization: 'Bearer a-token']],
 *                     [method: 'GET', path: '/api/books/0', accept: 'application/json', status: 404]]
 *     }
 * }
 * </pre>
 *
 * <p>Written to the application's sources rather than to the build directory: what an image was
 * built from should be reviewable, and a trace is only as good as the paths someone thought of.</p>
 *
 * @since 8.0
 */
@CompileStatic
@DisableCachingByDefault(because = 'Records what a run of the application did, which is not an output of its inputs')
abstract class TraceNativeMetadataTask extends DefaultTask {

    /** What a request in {@link #getRequests()} may name, so that a misspelt one is not silently left out. */
    private static final Set<String> REQUEST_KEYS = ['method', 'path', 'contentType', 'body', 'accept', 'headers', 'status'] as Set

    /** The statuses that name another address to ask, and how many of them in a row are followed. */
    private static final Set<Integer> REDIRECTS = [301, 302, 303, 307, 308] as Set
    private static final int MAX_REDIRECTS = 5

    /** The keys that name a header of their own, which {@code headers} may not name as well. */
    private static final Map<String, String> HEADER_KEYS = [accept: 'Accept', contentType: 'Content-Type']

    /** How the agent is asked for, and the only way its output can be merged with what is there. */
    private static final String AGENT = 'native-image-agent'

    /** Where an executable jar and an executable war have the classes of the application. */
    private static final List<String> CLASSES_LOCATIONS = ['BOOT-INF/classes/', 'WEB-INF/classes/']

    /** The names the agent library goes by, one of which is beside a GraalVM's java. */
    private static final List<String> AGENT_LIBRARIES = [
            'libnative-image-agent.dylib', 'libnative-image-agent.so', 'native-image-agent.dll'
    ]

    private static final Pattern FORM = Pattern.compile(/(?is)<form\b[^>]*>.*?<\/form>/)
    private static final Pattern ACTION = Pattern.compile(/(?i)\baction\s*=\s*"([^"]*)"/)
    private static final Pattern ID = Pattern.compile(/(?i)\bid\s*=\s*"([^"]+)"/)
    private static final Pattern FIELD = Pattern.compile(/(?is)<(input|select|textarea)\b[^>]*>/)
    private static final Pattern SELECT_END = Pattern.compile(/(?i)<\/select\s*>/)
    private static final Pattern OPTION = Pattern.compile(/(?is)<option\b([^>]*)>([^<]*)/)
    private static final Pattern SELECTED = Pattern.compile(/(?i)(?<![\w-])selected(?![\w-])/)
    private static final Pattern DISABLED = Pattern.compile(/(?i)(?<![\w-])disabled(?![\w-])/)
    private static final Pattern NAME = Pattern.compile(/(?i)\bname\s*=\s*"([^"]+)"/)
    private static final Pattern VALUE = Pattern.compile(/(?i)\bvalue\s*=\s*"([^"]*)"/)
    private static final Pattern TYPE = Pattern.compile(/(?i)\btype\s*=\s*"([^"]+)"/)
    private static final Pattern MAXLENGTH = Pattern.compile(/(?i)\bmaxlength\s*=\s*"\s*(\d{1,9})\s*"/)
    private static final Pattern MIN = Pattern.compile(/(?i)\bmin\s*=\s*"([^"]*)"/)
    private static final Pattern MAX = Pattern.compile(/(?i)\bmax\s*=\s*"([^"]*)"/)

    private static final String EMAIL_DOMAIN = '@example.com'
    private static final String URL_BASE = 'https://example.com/'
    private static final List<String> SHORT_URLS = ['https://example.com/', 'https://example.com',
            'http://example.com', 'ftp://example.com']

    /**
     * Carries the session from one request to the next, which is what makes a form that
     * authenticates worth submitting: the pages that follow it are only reachable once it has been.
     *
     * <p>Its own cookie store rather than the JVM's, so two traces at once cannot share a session
     * and none of it is global to the daemon. Redirects are followed by {@link #follow} rather than
     * by the client itself, so headers named by the build are dropped when a redirect leaves the
     * origin, the destination after up to {@link #MAX_REDIRECTS} redirects is inspected, and a
     * redirect past the limit fails the trace.</p>
     *
     * <p>Built for the run and closed when it ends. The client owns a selector thread and an
     * executor, which do not stop being owned when the build does -- so it is closed rather than
     * left for the daemon to carry until it exits.</p>
     */
    private HttpClient client

    /** The archive to run, which has to be the one the image will be built from. */
    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    abstract RegularFileProperty getArchiveFile()

    /**
     * A java from a GraalVM. The agent ships with GraalVM rather than with a JDK, and an application
     * built for an image is compiled for GraalVM's Java -- so the JDK that runs the build is usually
     * neither, and running the trace on it fails at load or refuses the class file.
     */
    @Input
    abstract Property<String> getJavaExecutable()

    /**
     * Arguments for the JVM that runs the archive. Given after {@code -Dspring.aot.enabled=true}, which an archive that
     * holds the output of AOT processing is run with, so one that sets the same property is the one that counts.
     */
    @Input
    abstract ListProperty<String> getJvmArguments()

    /** Paths to ask for. */
    @Input
    abstract ListProperty<String> getPaths()

    /** Pages whose form is to be filled in and submitted. */
    @Input
    abstract ListProperty<String> getForms()

    /**
     * Requests to make as they are declared.
     *
     * @since 9.0
     */
    @Input
    abstract ListProperty<Map<String, ?>> getRequests()

    @Input
    abstract Property<Integer> getPort()

    @Input
    abstract Property<Integer> getStartTimeoutSeconds()

    /**
     * Where the agent merges what it recorded. Not declared as an output: it is in the application's
     * sources, and a directory Gradle believes it owns is a directory Gradle will delete.
     */
    @Internal
    abstract DirectoryProperty getOutputDirectory()

    @TaskAction
    void trace() {
        refuseRequestsThatCannotBeMade()
        File java = new File(javaExecutable.get())
        File metadata = outputDirectory.get().asFile
        metadata.mkdirs()
        refuseWithoutAgent(java)
        RunPort.refuseWhereTaken(port.get(), 'Tracing what an image needs', 'grails.nativeMetadata.port')

        List<String> command = []
        command << java.absolutePath
        command << "-agentlib:${AGENT}=config-merge-dir=${metadata.absolutePath}".toString()
        // An image always starts from the generated bean definitions, so what starts it any other way would record
        // what an image never does, and miss what it does instead. Before the arguments the build gives, because
        // the last of two values for a property is the one the JVM keeps.
        if (holdsGeneratedDefinitions(archiveFile.get().asFile)) {
            command << '-Dspring.aot.enabled=true'
        }
        command.addAll(jvmArguments.get())
        command << '-jar' << archiveFile.get().asFile.absolutePath
        command << "--server.port=${port.get()}".toString()
        command.addAll(TracedActions.ARGUMENTS)

        File output = new File(temporaryDir, 'trace.log')
        Process process = new ProcessBuilder(command)
                .directory(archiveFile.get().asFile.parentFile)
                .redirectErrorStream(true)
                .redirectOutput(output)
                .start()

        client = HttpClient.newBuilder()
                .cookieHandler(new CookieManager())
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(10))
                .build()

        List<Answer> answered = []
        try {
            awaitStarted(process, output)
            // Forms first, then paths. A form that authenticates is what makes the pages after it
            // reachable at all: asked for beforehand, a protected page answers with a redirect to
            // the login form, and what the agent records is the login page under the name of the
            // page that was wanted. The session the form establishes is carried by this client.
            forms.get().each { String path -> answered << submit(path) }
            requests.get().each { Map<String, ?> request -> answered << send(request) }
            paths.get().each { String path -> answered << ask(path) }
        }
        finally {
            try {
                stop(process)
            }
            finally {
                client.close()
                client = null
            }
        }

        answered.each { Answer answer -> logger.lifecycle('  {}', answer.line) }
        answered.findAll { Answer answer -> answer.elsewhere }.each { Answer answer ->
            logger.warn('{} was answered somewhere other than where it was asked for, so what was ' +
                    'recorded is that page and not this one. A page behind a login is reached by ' +
                    'listing its form in nativeMetadata.forms.', answer.line)
        }

        List<Answer> failed = answered.findAll { Answer answer -> !answer.recorded }
        if (failed) {
            throw new GradleException('The application did not answer with the page while being ' +
                    'traced, so what was recorded is not what was asked for:\n  ' +
                    "${failed*.line.join('\n  ')}\nWhat it printed is in ${output}")
        }
        logger.lifecycle('Traced {} forms, {} requests and {} paths into {}',
                forms.get().size(), requests.get().size(), paths.get().size(), metadata)
        reportMissedActions(new TracedActions(output))
    }

    /**
     * Says which of the application's actions nothing in the trace ran. A warning rather than a failure, because an
     * application can have actions it does not want traced, such as one that calls another service.
     */
    private void reportMissedActions(TracedActions actions) {
        if (!actions.total) {
            logger.lifecycle('The application did not print the actions of any controller of its own, so if it has ' +
                    'some, those the trace did not run are not known')
            return
        }
        if (!actions.invocationsPrinted) {
            logger.lifecycle('The application did not print that it ran any controller action. Either the trace reached ' +
                    'none of its {}, or its logging keeps that from the console, so those it did not run are not known',
                    actions.total)
            return
        }
        Map<String, Set<String>> missed = actions.missed
        if (!missed) {
            logger.lifecycle('The trace ran every one of the {} controller actions of the application', actions.total)
            return
        }
        int left = (int) missed.values().sum(0) { Set<String> names -> names.size() }
        logger.warn('The trace did not run {} of the {} controller actions of the application. An image can fail on ' +
                'those that no earlier trace ran either. List requests that reach them in grails.nativeMetadata:\n{}',
                left, actions.total,
                missed.collect { String controller, Set<String> names -> "  ${controller}: ${names.join(', ')}" }.join('\n'))
    }

    /** What one request recorded, and whether it recorded the thing it was asked for. */
    private static class Answer {

        final String line

        /** Whether the page asked for is the page the agent saw. */
        final boolean recorded

        /** Whether the answer came from somewhere other than the path asked for. */
        final boolean elsewhere

        Answer(String line, boolean recorded, boolean elsewhere = false) {
            this.line = line
            this.recorded = recorded
            this.elsewhere = elsewhere
        }
    }

    /**
     * Refuses a request that does not name its method and path, or names what a request cannot have, before
     * anything is started. Found as the request was made, it failed the build only after the application had been
     * started and the rest traced, which for a misspelt key is the whole wait for an answer known before it began.
     */
    private void refuseRequestsThatCannotBeMade() {
        List<String> refused = []
        requests.get().each { Map<String, ?> request ->
            String reason = reasonToRefuse(request)
            if (reason) {
                refused << "REQUEST ${withoutHeaderValues(request)} -> ${reason}".toString()
            }
        }
        if (refused) {
            throw new GradleException('grails.nativeMetadata.requests names a request that cannot be made, so the ' +
                    "application was not started:\n  ${refused.join('\n  ')}")
        }
    }

    /** Why a request cannot be made as it is declared, or null where it can be. */
    private static String reasonToRefuse(Map<String, ?> request) {
        if ((request.keySet() - REQUEST_KEYS) || !request.method || !request.path) {
            return "a request names its method and path, and may name ${REQUEST_KEYS - ['method', 'path']}"
        }
        if (request.status != null && !(request.status.toString() ==~ /[2-5]\d\d/)) {
            return "its status is ${request.status}, which is not one a request is answered with"
        }
        if (request.headers == null) {
            return null
        }
        if (!(request.headers instanceof Map)) {
            return 'its headers are not a map of a name to a value'
        }
        Set<String> named = new TreeSet<>(String.CASE_INSENSITIVE_ORDER)
        ((Map<?, ?>) request.headers).findResult { name, value ->
            if (!name) {
                return 'one of its headers has no name'
            }
            named.add(name.toString()) ? reasonToRefuseHeader(request, name.toString(), value) :
                    "it names its header ${name} more than once"
        }
    }

    /**
     * Why a header cannot be sent, asked of the client that would send it: it sets some, such as {@code Host} and
     * {@code Content-Length}, itself and refuses them from anyone else. The value is not repeated, because the one
     * that authenticates a request is a secret and what fails a build is printed.
     */
    private static String reasonToRefuseHeader(Map<String, ?> request, String name, Object value) {
        String key = HEADER_KEYS.find { String key, String header -> request[key] && header.equalsIgnoreCase(name) }?.key
        if (key) {
            return "it names ${name} both as ${key} and in its headers"
        }
        if (value == null) {
            return "its header ${name} has no value"
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder()
        try {
            builder.setHeader(name, '')
        }
        catch (IllegalArgumentException ignored) {
            return "its header ${name} is not one a request can be given: it is either not a header name, or one the " +
                    'HTTP client sets itself'
        }
        try {
            builder.setHeader(name, value.toString())
        }
        catch (IllegalArgumentException ignored) {
            return "the value of its header ${name} is not one a header can have"
        }
        null
    }

    /**
     * The request as it is reported: with the names of its headers, but not what they are sent with. A key a request
     * cannot have is treated the same way, since it may be a misspelt {@code headers}.
     */
    private static Map<String, Object> withoutHeaderValues(Map<String, ?> request) {
        Map<String, Object> reported = [:]
        request.each { String key, Object value ->
            boolean printed = key in REQUEST_KEYS && key != 'headers'
            reported[key] = printed ? value : value instanceof Map ? ((Map<?, ?>) value).keySet() : '...'
        }
        reported
    }

    /**
     * Refuses before starting rather than after. Without the agent the JVM stops at load with a
     * message about a library path, which reads as a broken machine rather than as the wrong JDK.
     */
    private static void refuseWithoutAgent(File java) {
        File home = java.parentFile?.parentFile
        boolean present = home != null && AGENT_LIBRARIES.any { String library ->
            new File(home, "lib/${library}").isFile()
        }
        if (!present) {
            throw new GradleException("${java} has no ${AGENT}, which ships with GraalVM rather than " +
                    'with a JDK. Point the project toolchain at a GraalVM, or set ' +
                    'grails.nativeMetadata.javaExecutable at one.')
        }
    }

    /**
     * Asks for a path, reading the body so that rendering it is part of what was recorded.
     *
     * <p>Where the answer came from is reported as well as what it was. A redirect is followed, so
     * an application that sends {@code /} to its real home page records that page -- but a page
     * that answers from somewhere else because the request was not allowed to reach it records the
     * wrong thing under the right name, and only saying where it landed tells the two apart.</p>
     */
    private Answer ask(String path) {
        HttpResponse<String> response = follow(requestTo(path).GET().build())
        String asked = uriOf(path).path
        String landed = response.uri().path
        boolean elsewhere = landed != asked
        String where = elsewhere ? "  (landed on ${landed})" : ''
        if (redirectTarget(response.uri(), response) != null) {
            return new Answer("GET  ${path} -> ${response.statusCode()}, redirected more than ${MAX_REDIRECTS} times${where}".toString(),
                    false)
        }
        new Answer("GET  ${path} -> ${response.statusCode()}${where}".toString(),
                response.statusCode() < 400, elsewhere)
    }

    /**
     * Makes a request as it is declared, with the Accept header {@link #requestTo} gives one that names none, and
     * reports where it was answered from as {@link #ask} does: a request that needs a login and has not got one is
     * sent on to the login page, which records that page under the name of this one.
     */
    private Answer send(Map<String, ?> request) {
        String method = request.method.toString().toUpperCase(Locale.ROOT)
        String path = request.path.toString()
        HttpRequest.Builder builder = requestTo(path)
        if (request.accept) {
            builder.setHeader('Accept', request.accept.toString())
        }
        if (request.contentType) {
            builder.header('Content-Type', request.contentType.toString())
        }
        Map<?, ?> headers = (Map<?, ?>) request.headers
        headers?.each { name, value -> builder.setHeader(name.toString(), value.toString()) }
        builder.method(method, request.body == null ? HttpRequest.BodyPublishers.noBody() :
                HttpRequest.BodyPublishers.ofString(request.body.toString()))
        Collection<String> headerNames = headers ? headers.keySet()*.toString() : Collections.<String>emptyList()
        HttpResponse<String> response = follow(builder.build(), headerNames)
        String landed = response.uri().path
        boolean elsewhere = landed != uriOf(path).path
        String where = elsewhere ? "  (landed on ${landed})" : ''
        int status = response.statusCode()
        if (redirectTarget(response.uri(), response) != null) {
            return new Answer("${method} ${path} -> ${status}, redirected more than ${MAX_REDIRECTS} times${where}".toString(),
                    false)
        }
        Integer expected = request.status == null ? null : Integer.valueOf(request.status.toString())
        boolean recorded = expected == null ? status < 400 : status == expected
        String instead = expected == null || recorded ? '' : ", where ${expected} was expected"
        new Answer("${method} ${path} -> ${status}${instead}${where}".toString(), recorded, elsewhere)
    }

    /**
     * Sends a request and follows up to {@link #MAX_REDIRECTS} redirects, dropping the headers the build named (and
     * {@code Authorization}) once a redirect leaves the origin.
     *
     * <p>The final request after {@link #MAX_REDIRECTS} hops is sent so its response is inspected rather than returning
     * the last redirect. When that response is still a redirect, callers detect it with {@link #redirectTarget} and
     * fail the trace rather than counting the redirect as success.</p>
     */
    private HttpResponse<String> follow(HttpRequest first, Collection<String> headers = Collections.emptyList()) {
        HttpRequest request = first
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString())
        for (int hop = 0; hop < MAX_REDIRECTS; hop++) {
            URI target = redirectTarget(request.uri(), response)
            if (target == null) {
                return response
            }
            request = redirected(request, response.statusCode(), target, headers)
            response = client.send(request, HttpResponse.BodyHandlers.ofString())
        }
        response
    }

    private static HttpRequest redirected(HttpRequest request, int status, URI target, Collection<String> headers) {
        boolean within = sameOrigin(request.uri(), target)
        HttpRequest.Builder next = HttpRequest.newBuilder(request) { String name, String value ->
            within || (!name.equalsIgnoreCase('Authorization') &&
                    !headers.any { String header -> header.equalsIgnoreCase(name) })
        }.uri(target)
        boolean posted = request.method() == 'POST' && status in [301, 302]
        if (posted || status == 303) {
            next.method('GET', HttpRequest.BodyPublishers.noBody())
        }
        next.build()
    }

    private static URI redirectTarget(URI from, HttpResponse<String> response) {
        if (!(response.statusCode() in REDIRECTS)) {
            return null
        }
        String location = response.headers().firstValue('Location').orElse(null)?.trim()
        if (!location) {
            return null
        }
        URI target = from.resolve(location)
        canRedirect(from, target) ? target : null
    }

    private static boolean canRedirect(URI from, URI to) {
        String scheme = to.scheme
        to.host != null && scheme != null && (scheme.equalsIgnoreCase('https') ||
                (scheme.equalsIgnoreCase('http') && from.scheme?.equalsIgnoreCase('http')))
    }

    private static boolean sameOrigin(URI from, URI to) {
        from.scheme?.equalsIgnoreCase(to.scheme) &&
                from.host != null && from.host.equalsIgnoreCase(to.host) &&
                effectivePort(from) == effectivePort(to) &&
                from.rawUserInfo == to.rawUserInfo
    }

    private static int effectivePort(URI uri) {
        if (uri.port != -1) {
            return uri.port
        }
        'https'.equalsIgnoreCase(uri.scheme) ? 443 : 'http'.equalsIgnoreCase(uri.scheme) ? 80 : -1
    }

    /**
     * Fills in the form on a page and submits it to wherever the form says.
     *
     * <p>The fields come from the page rather than from a list here, because a list here is a list
     * to keep up to date, and the one thing a trace must not do is submit less than the form does.</p>
     */
    private Answer submit(String declared) {
        // A form may say what to put in it, and which of them it is:
        //   /login?username=admin&password=...#loginForm
        // Most need neither. A generated value beats one to keep up to date -- but a form that
        // authenticates is only worth submitting with credentials that work, and what it does on
        // success is the half worth recording.
        int fragment = declared.indexOf('#')
        String named = fragment < 0 ? null : declared.substring(fragment + 1)
        String withoutId = fragment < 0 ? declared : declared.substring(0, fragment)
        int query = withoutId.indexOf('?')
        String path = query < 0 ? withoutId : withoutId.substring(0, query)
        Map<String, String> given = [:]
        if (query >= 0) {
            for (String pair : withoutId.substring(query + 1).split('&')) {
                if (!pair) {
                    continue
                }
                int equals = pair.indexOf('=')
                String name = URLDecoder.decode(equals < 0 ? pair : pair.substring(0, equals), 'UTF-8')
                given[name] = equals < 0 ? '' : URLDecoder.decode(pair.substring(equals + 1), 'UTF-8')
            }
        }

        HttpResponse<String> page = follow(requestTo(path).GET().build())
        if (redirectTarget(page.uri(), page) != null) {
            return new Answer("FORM ${path} -> ${page.statusCode()}, redirected more than ${MAX_REDIRECTS} times asking for the page".toString(), false)
        }
        if (page.statusCode() >= 400) {
            return new Answer("FORM ${path} -> ${page.statusCode()} asking for the page".toString(), false)
        }
        // Where the page came from, not only that one did. A form page reached without whatever
        // makes it reachable answers from the login form instead, and every check after this one
        // passes: that page has a form, its fields are filled in, it posts, and it answers below
        // 400. What would be reported is the login form submitted a second time under the name of
        // the page that was wanted, while the binding this was listed for went unexercised.
        //
        // Failed rather than warned, which is where this differs from asking for a path. A path
        // that redirects still traced a page, and an application is free to send one page to
        // another; a form that redirects traced a different form, and there is no reading of that
        // which is what was asked for.
        String landed = page.uri().path
        if (landed != uriOf(path).path) {
            return new Answer("FORM ${path} -> answered from ${landed}, so the form there is not " +
                    'this one. A page behind a login is reached by listing its form first.', false)
        }
        List<String> markups = formsIn(page.body())
        if (!markups) {
            return new Answer("FORM ${path} -> no form on the page".toString(), false)
        }
        String markup = chooseForm(markups, named)
        if (markup == null) {
            return new Answer("FORM ${path} -> no form with id '${named}' on the page".toString(), false)
        }
        Matcher action = ACTION.matcher(markup)
        String target = action.find() && action.group(1) ? action.group(1) : path

        Map<String, String> fields = fieldsOf(markup)
        if (!fields) {
            return new Answer("FORM ${path} -> the form declares no fields".toString(), false)
        }
        // What was asked for wins, but only for a field the form has: a value for a field that is
        // not there was meant for a form that has changed, and silently posting it says nothing.
        given.each { String name, String value ->
            if (fields.containsKey(name)) {
                fields[name] = value
            }
            else {
                logger.warn('{} has no field named {}, so that value was not sent', path, name)
            }
        }
        // Not submitted with a field too short for any address or link on example.com. Whatever fits it is either
        // text it rejects, so the page answers with the form again and a 200 that reads as a save, or a value on
        // someone else's domain. The form is given a value for it, or it is not traced.
        List<String> tooShort = tooShortFields(markup) - given.keySet()
        if (tooShort) {
            String first = tooShort.first()
            return new Answer("FORM ${path} -> not submitted: ${tooShort.join(', ')} too short for an address or " +
                    "link on example.com. Give each a value in nativeMetadata.forms, as in ${path}?${first}=...".toString(),
                    false)
        }

        String encoded = fields.collect { String name, String value ->
            "${URLEncoder.encode(name, 'UTF-8')}=${URLEncoder.encode(value, 'UTF-8')}"
        }.join('&')

        HttpResponse<String> posted = follow(
                requestTo(target)
                        .header('Content-Type', 'application/x-www-form-urlencoded')
                        .POST(HttpRequest.BodyPublishers.ofString(encoded))
                        .build())
        // Which form was submitted is said out loud. A page can carry more than one -- a layout's
        // search or sign-out beside the one that was meant -- and submitting the wrong one records
        // nothing of the binding it was listed for while reporting that it did.
        String which = describeChoice(markups, markup, named)
        if (redirectTarget(posted.uri(), posted) != null) {
            return new Answer("POST ${target} -> ${posted.statusCode()}, redirected more than ${MAX_REDIRECTS} times  " +
                    "(${fields.size()} fields, from ${path}${which})".toString(), false)
        }
        new Answer("POST ${target} -> ${posted.statusCode()}  " +
                "(${fields.size()} fields, from ${path}${which})".toString(),
                posted.statusCode() < 400)
    }

    /** Every form on the page, in the order they appear. */
    private static List<String> formsIn(String html) {
        List<String> markups = []
        Matcher form = FORM.matcher(html ?: '')
        while (form.find()) {
            markups << form.group()
        }
        markups
    }

    /**
     * The form to submit: the one named, or the one declaring the most fields.
     *
     * <p>Named where a page carries more than one and the wanted one is not the fullest. Otherwise
     * the fullest is the better guess than the first: a layout's search box or sign-out button
     * comes before the page's own form and declares almost nothing, and taking the first meant a
     * trace that reported a submission having recorded none of the binding it was listed for.</p>
     */
    private static String chooseForm(List<String> markups, String named) {
        if (named) {
            return markups.find { String markup ->
                Matcher id = ID.matcher(markup)
                id.find() && id.group(1) == named
            }
        }
        markups.max { String markup -> fieldsOf(markup).size() }
    }

    /** How the chosen form is reported, said only where there was a choice to make. */
    private static String describeChoice(List<String> markups, String chosen, String named) {
        if (markups.size() == 1) {
            return ''
        }
        String position = " form ${markups.indexOf(chosen) + 1} of ${markups.size()}"
        named ? "${position} named '${named}'" : "${position}, the one with the most fields"
    }

    /**
     * What the form would send. A field that carries a value sends it, which is how the token a
     * security filter demands is carried, and a hidden field is the page's own, so it is sent as it
     * is even when that is nothing. Any other field without a value is filled in, as the fields
     * plugin renders every field of a new instance: sent blank it fails validation, the page answers
     * with the form again, and what a save does when it succeeds is never recorded. A select sends
     * one of its options.
     */
    private static Map<String, String> fieldsOf(String markup) {
        Map<String, String> fields = [:]
        Matcher field = FIELD.matcher(markup)
        while (field.find()) {
            String tag = field.group()
            Matcher name = NAME.matcher(tag)
            if (!name.find()) {
                continue
            }
            if (field.group(1).equalsIgnoreCase('select')) {
                Matcher end = SELECT_END.matcher(markup)
                fields[name.group(1)] = optionOf(end.find(field.end())
                        ? markup.substring(field.end(), end.start())
                        : markup.substring(field.end()))
                continue
            }
            Matcher value = VALUE.matcher(tag)
            Matcher type = TYPE.matcher(tag)
            // The first word only: before Grails 9 the fields plugin rendered a decimal property as type="number decimal".
            String kind = type.find() ? type.group(1).trim().toLowerCase(Locale.ROOT).split(/\s+/)[0] : 'text'
            if (kind in ['submit', 'button', 'reset', 'image', 'file']) {
                continue
            }
            String carried = value.find() ? value.group(1) : null
            fields[name.group(1)] = carried || kind == 'hidden' ? (carried ?: '') : fill(kind, tag)
        }
        fields
    }

    /**
     * The email and URL fields rendered empty with a {@code maxlength} too short for any address or link on
     * {@code example.com}, which are filled with text they reject.
     */
    private static List<String> tooShortFields(String markup) {
        List<String> names = []
        Matcher field = FIELD.matcher(markup)
        while (field.find()) {
            String tag = field.group()
            Matcher name = NAME.matcher(tag)
            Matcher type = TYPE.matcher(tag)
            Matcher value = VALUE.matcher(tag)
            if (field.group(1).equalsIgnoreCase('select') || !name.find() || !type.find() || (value.find() && value.group(1))) {
                continue
            }
            String kind = type.group(1).trim().toLowerCase(Locale.ROOT).split(/\s+/)[0]
            String declaredLength = attribute(MAXLENGTH, tag)
            if (declaredLength && fitsNothing(kind, Integer.valueOf(declaredLength))) {
                names << name.group(1)
            }
        }
        names
    }

    /** Whether no address or link on {@code example.com} fits a field of this type and length. */
    private static boolean fitsNothing(String kind, int maxLength) {
        (kind == 'email' && maxLength <= EMAIL_DOMAIN.length()) || (kind == 'url' && maxLength < SHORT_URLS.last().length())
    }

    /**
     * What a browser sends for a select: the option selected, or the first that can be chosen where
     * none is, and an option without a value sends its text.
     *
     * <p>The select's options rather than made-up text, because only one of them binds. An enum, an
     * association and each part of a date picker are rendered as a select, and text sent for any of
     * them fails to convert -- so the page answers with the form again, and a 200, and the save the
     * form was listed for is never recorded.</p>
     */
    private static String optionOf(String options) {
        String first = null
        Matcher option = OPTION.matcher(options)
        while (option.find()) {
            String attributes = option.group(1)
            // Without what the attributes say, so that an option whose value is "selected" is not taken for one that is.
            String flags = attributes.replaceAll(/"[^"]*"/, '""')
            if (DISABLED.matcher(flags).find()) {
                continue
            }
            Matcher value = VALUE.matcher(attributes)
            String sent = value.find() ? value.group(1) : option.group(2).trim()
            if (SELECTED.matcher(flags).find()) {
                return sent
            }
            if (first == null) {
                first = sent
            }
        }
        first != null ? first : ''
    }

    /**
     * Something a field of this type accepts, so that what fails is never the value the trace made up.
     *
     * <p>A number field sent text, or an email field sent something that is not an address, fails to
     * bind or fails its constraint, and the page answers with the form again -- with a 200, which is
     * what a save that succeeded answers with too. So the trace would report the form as covered
     * while what a save does went unrecorded, which is the gap filling the field in was meant to
     * close. A checkbox sends what a ticked one sends, and text sends something recognisable, so a
     * row in a database says where it came from.</p>
     *
     * <p>What the field says about itself is kept to: a number lies within its {@code min} and
     * {@code max}, as a date does, and nothing is longer than its {@code maxlength}, which is how the
     * fields plugin renders the constraints of the property behind it.</p>
     */
    private static String fill(String kind, String tag) {
        String declaredLength = attribute(MAXLENGTH, tag)
        Integer maxLength = declaredLength ? Integer.valueOf(declaredLength) : null
        LocalDateTime now = LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES)
        switch (kind) {
            case 'checkbox':
            case 'radio':
                return 'on'
            case 'number':
            case 'range':
                return numberWithin(tag)
            case 'date':
                return within(now.toLocalDate().toString(), tag)
            case 'datetime-local':
                return within(now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm", Locale.ROOT)), tag)
            case 'time':
                return within(now.format(DateTimeFormatter.ofPattern('HH:mm', Locale.ROOT)), tag)
            case 'month':
                return within(now.format(DateTimeFormatter.ofPattern('yyyy-MM', Locale.ROOT)), tag)
            case 'week':
                return within(String.format(Locale.ROOT, '%d-W%02d',
                        now.get(IsoFields.WEEK_BASED_YEAR), now.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)), tag)
            case 'email':
                return address(maxLength)
            case 'url':
                return link(maxLength)
            case 'tel':
                return cut('5550100', maxLength)
            case 'color':
                return '#000000'
            case 'password':
                return cut('traced-secret', maxLength)
            default:
                return traced(maxLength)
        }
    }

    /** One, or the nearest number to it the field's {@code min} and {@code max} allow. */
    private static String numberWithin(String tag) {
        BigDecimal number = BigDecimal.ONE
        BigDecimal min = decimal(attribute(MIN, tag))
        BigDecimal max = decimal(attribute(MAX, tag))
        if (min != null && number < min) {
            number = min
        }
        if (max != null && number > max) {
            number = max
        }
        number.toPlainString()
    }

    /**
     * The value, or the nearest end of the field's {@code min} and {@code max}. A date, a time, a month and a week
     * are each written so that the earlier of two sorts first, which is what lets them be compared as they are.
     */
    private static String within(String value, String tag) {
        String min = attribute(MIN, tag)
        String max = attribute(MAX, tag)
        if (min && value < min) {
            return min
        }
        if (max && value > max) {
            return max
        }
        value
    }

    /**
     * Something recognisable, and different from one trace to the next, so that a field the application keeps
     * unique is given a value it has not seen. Where it does not fit, the name is given up before the digits that
     * change are.
     */
    private static String traced(Integer maxLength) {
        String unique = String.valueOf(System.nanoTime() & Long.MAX_VALUE)
        String value = "traced-${unique}".toString()
        if (maxLength == null || value.length() <= maxLength) {
            return value
        }
        int room = maxLength - 'traced-'.length()
        room > 0 ? "traced-${unique.substring(unique.length() - room)}".toString()
                : unique.substring(Math.max(unique.length() - maxLength, 0))
    }

    /**
     * An address on {@code example.com}, which is kept for examples and accepts no mail, within the field's
     * {@code maxlength}. Where not even one character and the domain fit, the traced name is sent alone: it is not
     * an address, so the field fails as it would for anyone, and no shorter domain is used, because each that fits
     * is someone's, and a save that sends mail would send it there.
     */
    private static String address(Integer maxLength) {
        if (maxLength == null || maxLength > EMAIL_DOMAIN.length()) {
            return traced(maxLength == null ? null : maxLength - EMAIL_DOMAIN.length()) + EMAIL_DOMAIN
        }
        traced(maxLength)
    }

    /**
     * A link to {@code example.com} within the field's {@code maxlength}: a path under it where there is room for
     * one, and otherwise the longest of the shorter links to it that fits. Where none does, the traced name is
     * sent alone, for the reason an address is: a link cut to the length can name another host.
     */
    private static String link(Integer maxLength) {
        if (maxLength == null || maxLength > URL_BASE.length()) {
            return URL_BASE + traced(maxLength == null ? null : maxLength - URL_BASE.length())
        }
        SHORT_URLS.find { String url -> url.length() <= maxLength } ?: traced(maxLength)
    }

    private static String cut(String value, Integer maxLength) {
        maxLength == null || value.length() <= maxLength ? value : value.substring(0, maxLength)
    }

    private static String attribute(Pattern pattern, String tag) {
        Matcher matcher = pattern.matcher(tag)
        matcher.find() ? matcher.group(1).trim() : null
    }

    private static BigDecimal decimal(String text) {
        try {
            text ? new BigDecimal(text) : null
        }
        catch (NumberFormatException ignored) {
            null
        }
    }

    private HttpRequest.Builder requestTo(String path) {
        HttpRequest.newBuilder(uriOf(path))
                .timeout(Duration.ofSeconds(60))
                .header('Accept', 'text/html,*/*')
    }

    private URI uriOf(String path) {
        URI.create("http://localhost:${port.get()}${path.startsWith('/') ? path : '/' + path}")
    }

    /**
     * Whether the archive can start from generated bean definitions. That needs the class Spring Boot looks up by the
     * name of the class it starts, and fails to start without: one generated for another main class does not do.
     */
    private static boolean holdsGeneratedDefinitions(File archive) {
        new JarFile(archive).withCloseable { JarFile jar ->
            String startClass = jar.manifest?.mainAttributes?.getValue('Start-Class')
            startClass && CLASSES_LOCATIONS.any { String location ->
                jar.getEntry("${location}${startClass.replace('.', '/')}__ApplicationContextInitializer.class")
            }
        }
    }

    /**
     * Waits for the application to serve and, where it answers 503 with {@code Retry-After} as the Spring Security
     * plugin does until the application has started, for that answer to change, up to the timeout. A 503 without
     * {@code Retry-After} is the application's own answer, and is not waited for.
     */
    private void awaitStarted(Process process, File output) {
        long deadline = System.currentTimeMillis() + Duration.ofSeconds(startTimeoutSeconds.get()).toMillis()
        StartupLog log = new StartupLog(output)
        boolean started = false
        while (System.currentTimeMillis() < deadline) {
            if (!process.isAlive()) {
                throw new GradleException('The application ended before it started serving. ' +
                        "What it printed is in ${output}")
            }
            started = log.saysItStarted() || serving()
            if (started && !RunPort.answersNotReady(port.get())) {
                return
            }
            Thread.sleep(250L)
        }
        if (started) {
            // Its home page still says to come back after the whole of the timeout, which is longer than a start
            // takes to finish, so the requests are its to answer.
            return
        }
        throw new GradleException("The application did not start within ${startTimeoutSeconds.get()}s. " +
                "What it printed is in ${output}")
    }

    private boolean serving() {
        try {
            new Socket().withCloseable { Socket socket ->
                socket.connect(new InetSocketAddress('localhost', port.get()), 500)
                true
            }
        }
        catch (IOException ignored) {
            false
        }
    }

    /**
     * Asks the run to stop and waits for it. The agent writes what it recorded as the JVM exits, so
     * a run that is killed leaves the metadata as it found it.
     */
    private static void stop(Process process) {
        if (!process.isAlive()) {
            return
        }
        process.destroy()
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            throw new GradleException('The application did not stop, so the agent wrote nothing')
        }
    }
}
