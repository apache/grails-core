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
package grails.boot

import java.nio.file.Files
import java.nio.file.Path

import org.springframework.boot.ApplicationContextFactory
import org.springframework.boot.WebApplicationType
import org.springframework.boot.web.server.WebServer
import org.springframework.boot.web.server.context.WebServerApplicationContext
import org.springframework.boot.web.server.context.WebServerInitializedEvent
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Configuration
import spock.lang.IgnoreIf
import spock.lang.Specification
import spock.lang.TempDir

import grails.util.Environment
import grails.util.Holders

/**
 * Verifies the report {@link GrailsApp} gives the {@code run-app} command that started it: the port
 * its own web server bound, written into the file the command created for the launch and named in
 * the {@code GRAILS_CLI_PORT_FILE} environment variable. The command accepts an HTTP answer on the
 * port only with that report, so the report must come from the server of this application, on the
 * port the command waits on ({@code GRAILS_CLI_PORT}), and must never create or follow a file the
 * command did not create.
 */
class GrailsAppCliPortReportSpec extends Specification {

    @TempDir
    Path directory

    ConfigurableApplicationContext context

    void setup() {
        System.setProperty(Environment.KEY, Environment.TEST.getName())
    }

    void cleanup() {
        context?.close()
        Holders.clear()
        Environment.setInitializing(false)
        System.clearProperty(Environment.KEY)
    }

    /**
     * Runs an application whose context is one with a web server, as the command line starts it.
     *
     * @param variables the environment variables the command line hands to the application
     */
    private ConfigurableApplicationContext run(Map<String, String> variables) {
        GrailsApp app = new GrailsApp(CliPortReportTestConfiguration) {

            @Override
            protected String cliEnvironment(String name) {
                variables[name]
            }
        }
        app.webApplicationType = WebApplicationType.NONE
        app.applicationContextFactory = ApplicationContextFactory.of { new ServerContext() }
        context = app.run()
        return context
    }

    private Path launchFile(String content = '') {
        Path file = directory.resolve('app.port')
        Files.writeString(file, content)
        return file
    }

    private static void serverStarted(ConfigurableApplicationContext publisher, int port, ConfigurableApplicationContext of = publisher) {
        publisher.publishEvent(new ServerStarted(new BoundServer(port: port), (WebServerApplicationContext) of))
    }

    void 'the port of the web server is written into the empty file the command line created'() {
        given:
        Path file = launchFile()
        run(GRAILS_CLI_PORT_FILE: file.toString())

        when:
        serverStarted(context, 8080)

        then:
        Files.readString(file) == '8080\n'
    }

    void 'a file that has a report is left as it is, as on a restart'() {
        given:
        Path file = launchFile('8080\n')
        run(GRAILS_CLI_PORT_FILE: file.toString())

        when:
        serverStarted(context, 9090)

        then:
        Files.readString(file) == '8080\n'
    }

    void 'a file that is not there is not created'() {
        given:
        Path file = directory.resolve('app.port')
        run(GRAILS_CLI_PORT_FILE: file.toString())

        when:
        serverStarted(context, 8080)

        then:
        Files.notExists(file)
    }

    @IgnoreIf({ os.windows })
    void 'a symbolic link is not followed'() {
        given:
        Path target = Files.createFile(directory.resolve('elsewhere'))
        Path link = Files.createSymbolicLink(directory.resolve('app.port'), target)
        run(GRAILS_CLI_PORT_FILE: link.toString())

        when:
        serverStarted(context, 8080)

        then:
        Files.size(target) == 0
        Files.isSymbolicLink(link)
    }

    void 'the web server of a child context, as a management server is, reports nothing'() {
        given:
        Path file = launchFile()
        run(GRAILS_CLI_PORT_FILE: file.toString())
        ServerContext child = new ServerContext()
        child.parent = context
        child.refresh()

        when: 'the event of the child reaches the listeners of its parent'
        serverStarted(child, 8081)

        then:
        Files.size(file) == 0

        cleanup:
        child?.close()
    }

    void 'of two web servers, the one on the port the command line waits on reports, whichever starts first'() {
        given:
        Path file = launchFile()
        run(GRAILS_CLI_PORT_FILE: file.toString(), GRAILS_CLI_PORT: '8080')

        when: 'a server on another port starts first'
        serverStarted(context, 9090)

        then:
        Files.size(file) == 0

        when:
        serverStarted(context, 8080)

        then:
        Files.readString(file) == '8080\n'
    }

    void 'a port the command line gives that is no number leaves the first server to report'() {
        given:
        Path file = launchFile()
        run(GRAILS_CLI_PORT_FILE: file.toString(), GRAILS_CLI_PORT: 'none')

        when:
        serverStarted(context, 9090)

        then:
        Files.readString(file) == '9090\n'
    }

    void 'a location that is no path does not keep the application from starting'() {
        given:
        run(GRAILS_CLI_PORT_FILE: 'app\u0000.port')

        when:
        serverStarted(context, 8080)

        then:
        noExceptionThrown()
        context.active
    }

    void 'an application that the command line did not start gets no listener'() {
        when:
        int without = run([:]).applicationListeners.size()
        context.close()
        int withBlank = run(GRAILS_CLI_PORT_FILE: '').applicationListeners.size()
        context.close()
        int with = run(GRAILS_CLI_PORT_FILE: launchFile().toString()).applicationListeners.size()

        then:
        withBlank == without
        with == without + 1
    }

    void 'an application without a web server gets no listener'() {
        given:
        GrailsApp plain = new GrailsApp(CliPortReportTestConfiguration) {

            @Override
            protected String cliEnvironment(String name) {
                name == 'GRAILS_CLI_PORT_FILE' ? launchFile().toString() : null
            }
        }
        plain.webApplicationType = WebApplicationType.NONE

        when:
        int withoutServer = (context = plain.run()).applicationListeners.size()
        context.close()
        int withServer = run(GRAILS_CLI_PORT_FILE: launchFile().toString()).applicationListeners.size()

        then:
        withServer == withoutServer + 1
    }
}

@Configuration
class CliPortReportTestConfiguration {
}

class ServerContext extends AnnotationConfigApplicationContext implements WebServerApplicationContext {

    @Override
    WebServer getWebServer() {
        null
    }

    @Override
    String getServerNamespace() {
        null
    }
}

class BoundServer implements WebServer {

    int port

    @Override
    void start() {
    }

    @Override
    void stop() {
    }
}

class ServerStarted extends WebServerInitializedEvent {

    private final WebServerApplicationContext context

    ServerStarted(WebServer server, WebServerApplicationContext context) {
        super(server)
        this.context = context
    }

    @Override
    WebServerApplicationContext getApplicationContext() {
        context
    }
}
