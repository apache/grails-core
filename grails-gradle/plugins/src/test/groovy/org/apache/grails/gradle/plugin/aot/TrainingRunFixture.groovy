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

import java.util.concurrent.CountDownLatch

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer

/**
 * Stands in for the application a training run starts, so the run can be exercised for real.
 *
 * <p>It does the three things {@link TrainAotCacheTask} depends on and nothing else: it says it
 * started the way Spring Boot says it, it answers on the paths it is asked for and writes down
 * which, and it writes its cache while shutting down rather than when told to stop -- which is what
 * makes a killed run leave nothing behind.</p>
 *
 * <p>Run by the script the spec writes, not by {@code java -jar}: a real JVM would have to
 * understand {@code -XX:AOTCacheOutput}, which ties the test to the JDK the build happens to run
 * on.</p>
 */
class TrainingRunFixture {

    static void main(String[] args) {
        if (args.length > 0 && args[0] == '--refresh-fixture') {
            runRefreshFixture(args)
            return
        }

        File cache = new File(args[0])
        int port = Integer.parseInt(args[1])
        File requested = new File(args[2])

        HttpServer server = HttpServer.create(new InetSocketAddress('localhost', port), 0)
        String behaviour = args.length > 4 ? args[4] : 'ok'
        long openAt = behaviour == 'gated' ? System.currentTimeMillis() + 1500 : 0
        server.createContext('/') { HttpExchange exchange ->
            // Held as the Spring Security plugin holds a request until the application has started: a 503 that says
            // to come back. A home page that is down answers 503 for reasons of its own, which says nothing of the kind.
            boolean homePage = exchange.requestURI.path == '/'
            boolean homePageDown = behaviour == 'homePageDown' && homePage
            if (System.currentTimeMillis() < openAt || (behaviour == 'homePageRetrying' && homePage) || homePageDown) {
                if (!homePageDown) {
                    exchange.responseHeaders.add('Retry-After', '1')
                }
                exchange.sendResponseHeaders(503, -1)
                exchange.close()
                return
            }
            if (exchange.requestMethod != 'HEAD') {
                requested << "${exchange.requestURI.path}\n"
            }
            byte[] body = 'served'.bytes
            int status = exchange.requestURI.path == '/missing' ? 404 : 200
            exchange.sendResponseHeaders(status, body.length)
            exchange.responseBody.withCloseable { it.write(body) }
        }
        server.start()

        Runtime.runtime.addShutdownHook(new Thread({
            cache.text = 'a cache is what a run leaves behind as it goes'
        }))

        if (args.length < 4 || args[3] != 'quiet') {
            println 'Started Application in 0.05 seconds'
            System.out.flush()
        }

        new CountDownLatch(1).await()
    }

    /**
     * Simulates a refresh-only training run ({@code -Dspring.context.exit=onRefresh}) on any OS
     * (including Windows), recording the arguments, working directory, and environment it received.
     *
     * <p>Expected leading arguments:
     * {@code --refresh-fixture <behaviour> <argsFile> <dirFile> <envFile> [forwarded jvm/app args...]}</p>
     */
    private static void runRefreshFixture(String[] args) {
        String behaviour = args[1]
        File argsFile = new File(args[2])
        File dirFile = new File(args[3])
        File envFile = new File(args[4])
        List<String> forwarded = args.length > 5 ? Arrays.asList(args).subList(5, args.length) : []

        argsFile.text = forwarded.join('\n')
        dirFile.text = new File('.').canonicalPath
        envFile.text = System.getenv().collect { String k, String v -> "${k}=${v}" }.join('\n')

        if (behaviour == 'failSpringBoot') {
            println '***************************'
            println 'APPLICATION FAILED TO START'
            println '***************************'
            println ''
            println 'Description:'
            println ''
            println 'Invalid value for configuration property grails.mongodb.url, originating from System Environment Property GRAILS_MONGODB_URL'
            System.exit(1)
        }
        if (behaviour == 'exit1') {
            System.exit(1)
        }
        if (behaviour == 'hang') {
            Thread.sleep(60_000L)
            return
        }

        int jarIndex = forwarded.indexOf('-jar')
        List<String> jvmArgs = jarIndex >= 0 ? forwarded.subList(0, jarIndex) : []
        String cacheArg = jvmArgs.find { String arg -> arg.startsWith('-XX:AOTCacheOutput=') }
        if (behaviour == 'ok' && cacheArg && jvmArgs.contains('-Dspring.context.exit=onRefresh')) {
            File cache = new File(cacheArg.substring('-XX:AOTCacheOutput='.length()))
            cache.text = 'a cache written on context refresh exit'
        }
    }
}
