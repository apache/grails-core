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
package startupprogress

import java.util.concurrent.TimeUnit

import groovy.json.JsonSlurper

import spock.lang.Specification

import org.springframework.context.ConfigurableApplicationContext

import grails.boot.GrailsApp

/**
 * Starts the application the way {@code bootRun} does, with the startup report turned on and its details shown to
 * whoever signs in with the address the application logs, and reads the report as data once the application is
 * ready, as a script watching how the application starts would.
 */
class StartupReportSpec extends Specification {

    private static final String REPORT_PATH = '/__grails/startup'

    ConfigurableApplicationContext context

    PrintStream standardOut

    ByteArrayOutputStream log = new ByteArrayOutputStream()

    void setup() {
        standardOut = System.out
        System.setOut(new PrintStream(new Tee(standardOut, log), true, 'UTF-8'))
    }

    void cleanup() {
        context?.close()
        System.setOut(standardOut)
    }

    void 'the report has, as data, the work other threads did while the application started and the start waiting for it'() {
        when: 'the application starts with a price cache that takes longer to warm than the rest of the start takes to reach BootStrap'
        Map report = startAndReadReport('--startup.demo.delay.priceCache=8s')
        Map parallel = report.parallel as Map
        List<Map> work = parallel.tasks as List<Map>

        then: 'the application started, and the report names the thread that started it'
        report.phase == 'READY'
        parallel.startingThread == 'startup-progress-app'

        and: 'the domain classes were mapped on a thread of their own, and the session factory built on another, while the start went on'
        Map mapping = work.find { it.description == 'Mapping the domain classes' }
        mapping.thread == 'hibernate-bootstrap-mapping-context'
        mapping.status == 'DONE'
        Map sessionFactory = work.find { it.description == 'Building the session factory of data source [default]' }
        sessionFactory.status == 'DONE'
        sessionFactory.thread != parallel.startingThread

        and: 'a bean Spring initialises in the background was created on the bootstrap executor'
        Map reportCache = work.find { it.kind == 'BEAN' && it.description == 'reportCache' }
        reportCache.thread.startsWith('bootstrap-')
        reportCache.status == 'DONE'

        and: 'the price cache was warmed on its thread, a price list at a time'
        Map warming = work.find { it.description == 'Warming the price cache' }
        warming.thread == 'price-cache-warmer'
        warming.status == 'DONE'
        warming.completed == 3
        warming.total == 3

        and: 'every piece of work ran within the start, and the report times it all from the same moment Spring Boot does'
        work.every { Map each ->
            each.startMillis >= 0 && each.endMillis >= each.startMillis && each.endMillis <= report.elapsedMillis && each.millis >= 0
        }

        and: 'what the start waited for is named, and was waited for until it was done'
        List<Map> waits = parallel.waits as List<Map>
        waits.every { Map wait ->
            wait.thread == parallel.startingThread &&
                    (wait.tasks as List).every { id -> work.find { it.id == id }?.endMillis <= wait.endMillis }
        }
        // each wait is rounded down to the millisecond on its own, and the total once
        Math.abs((parallel.waitedMillis as long) - (waits.sum(0) { it.millis } as long)) <= waits.size()

        and: 'BootStrap waited for the price cache, unless it was warm before BootStrap began'
        Map initializing = (report.phases as List<Map>).find { it.name == 'INITIALIZING' }
        warming.endMillis <= initializing.startMillis || waits.any { it.tasks == [warming.id] }

        and: 'a wait names the bean the start was creating when it began, and BootStrap, which creates none, names none'
        waits.findAll { it.description == 'Mapping the domain classes' }.every { it.bean == 'hibernateDatastore' }
        waits.findAll { it.tasks == [warming.id] }.every { !it.containsKey('bean') }

        and: 'the tasks of the starting thread are listed as they always were'
        Map seeding = (report.tasks as List<Map>).find { it.description == 'Seeding the catalog' }
        seeding.completed == 3
        seeding.total == 3
        seeding.running == false
        seeding.thread == parallel.startingThread
    }

    void 'without grails.gorm.hibernate.asyncBootstrap the report has the mapping and the build of the session factory as tasks of the starting thread'() {
        when: 'the application starts with the setting turned off'
        Map report = startAndReadReport('--grails.gorm.hibernate.asyncBootstrap=false')
        Map parallel = report.parallel as Map
        List<Map> tasks = report.tasks as List<Map>
        Map mapping = tasks.find { it.description == 'Mapping the domain classes' }
        Map sessionFactory = tasks.find { it.description == 'Building the session factory of data source [default]' }

        then: 'the domain classes were mapped, then the session factory built, on the thread that started the application'
        report.phase == 'READY'
        [mapping, sessionFactory].every { Map task ->
            task.thread == parallel.startingThread && task.status == 'DONE' && task.total == -1 && task.completed == 0
        }
        sessionFactory.startMillis >= mapping.endMillis

        and: 'neither is work of another thread, and the start waited for neither'
        !(parallel.tasks as List<Map>).any { it.id in [mapping.id, sessionFactory.id] }
        !(parallel.waits as List<Map>).any { it.description in [mapping.description, sessionFactory.description] }

        and: 'the work the application hands to other threads of its own still runs on them'
        (parallel.tasks as List<Map>).find { it.description == 'Warming the price cache' }.thread == 'price-cache-warmer'
    }

    /**
     * Starts the application on a thread of its own, with the report and its details and the given arguments, and
     * reads the report as data once it is ready, as a client signed in with the address in the log.
     */
    private Map startAndReadReport(String... arguments) {
        int port = freePort()
        Throwable failure = null
        Thread runner = Thread.start('startup-progress-app') {
            try {
                context = GrailsApp.run(Application, ([
                        "--server.port=${port}".toString(),
                        '--grails.startup.progress.endpoint.enabled=true',
                        '--grails.startup.progress.showDetails=true'] + (arguments as List<String>)) as String[])
            }
            catch (Throwable ex) {
                failure = ex
            }
        }
        runner.join(TimeUnit.MINUTES.toMillis(2))
        assert failure == null
        String address = (log.toString('UTF-8') =~ /Startup report is at (\S+)/)[0][1] as String
        URI signIn = URI.create(address)
        Map signedIn = request(port, "${signIn.rawPath}?${signIn.rawQuery}", 'text/html', null)
        assert signedIn.status == 302
        String cookie = (signedIn.setCookie as String).split(';')[0]
        new JsonSlurper().parseText(request(port, REPORT_PATH, 'application/json', cookie).body as String) as Map
    }

    private static Map request(int port, String path, String accept, String cookie) {
        HttpURLConnection connection = (HttpURLConnection) URI.create("http://localhost:${port}${path}").toURL().openConnection()
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 30_000
        connection.readTimeout = 30_000
        connection.setRequestProperty('Accept', accept)
        if (cookie) {
            connection.setRequestProperty('Cookie', cookie)
        }
        try {
            int status = connection.responseCode
            InputStream body = status >= 400 ? connection.errorStream : connection.inputStream
            return [status: status, setCookie: connection.getHeaderField('Set-Cookie'), body: body?.getText('UTF-8') ?: '']
        }
        finally {
            connection.disconnect()
        }
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.localPort
        }
    }

    /** Writes to two streams, so what the application logs still reaches standard output. */
    static class Tee extends OutputStream {

        private final OutputStream first

        private final OutputStream second

        Tee(OutputStream first, OutputStream second) {
            this.first = first
            this.second = second
        }

        @Override
        void write(int b) {
            first.write(b)
            second.write(b)
        }

        @Override
        void write(byte[] bytes, int offset, int length) {
            first.write(bytes, offset, length)
            second.write(bytes, offset, length)
        }

        @Override
        void flush() {
            first.flush()
            second.flush()
        }
    }
}
