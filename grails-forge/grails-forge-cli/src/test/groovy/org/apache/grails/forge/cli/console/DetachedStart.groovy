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
package org.apache.grails.forge.cli.console

import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.concurrent.TimeUnit
import groovy.json.JsonSlurper
import groovy.transform.CompileStatic

/**
 * The start of the application of a fixture by {@code run-app --detach}, held to what a feature expects of it, and
 * shown as it was where it went otherwise.
 *
 * <p>The application of the fixtures of {@link LifecycleCommandsSpec}, the program {@code SERVER} and the build
 * {@code BUILD}, opens its port, writes {@value #PID_FILE} and only then takes a connection. {@code run-app} returns 0
 * when an answer has come from the port, so a command that saw the application answer has returned after the file was
 * written, and nothing is waited for. A start that failed is then reported when the command has returned, with what
 * there is to see of it: the exit code and everything the command printed, the output of the build it left running
 * ({@code .grails/run/app.log}), the record ({@code .grails/run/app.json}) and the processes it names, the pid file,
 * what answers on the port and which processes have it.</p>
 */
@CompileStatic
final class DetachedStart {

    /** What the application of a fixture writes its process number to, in the directory of its project, before it takes a connection. */
    static final String PID_FILE = 'server.pid'

    private static final String RUN = RunDirectory.LOCATION
    private static final int LOG_LINES = 200
    private static final int MAX_SHOWN = 64 * 1024
    private static final int MAX_ANSWER = 2048
    private static final int PROGRAM_SECONDS = 30
    private static final int CONNECT_MILLIS = 1000
    private static final int ANSWER_MILLIS = 5000
    private static final List<String> LOOPBACK = ['127.0.0.1', '::1']

    private DetachedStart() {
    }

    /**
     * Holds that {@code run-app --detach} started the application of the fixture: it returned 0 and said no error, the
     * application wrote {@value #PID_FILE}, runs, and takes connections on the port. The process the record names and
     * the one the file names are added to those the feature ends in its cleanup as soon as they are known, so that a
     * start that fails here leaves nothing running.
     *
     * @param exit what the command returned
     * @param project the directory of the project the application was started for
     * @param port the port the application was started for
     * @param printed everything the command printed
     * @param started the processes the feature ends in its cleanup
     * @return the number of the process of the application, which the pid file names
     */
    static long started(int exit, File project, int port, String printed, Collection<Long> started) {
        Long recorded = recorded(project)
        if (recorded != null) {
            started.add(recorded)
        }
        answered(exit, project, port, printed)
        File marker = new File(project, PID_FILE)
        String named = marker.isFile() ? marker.text : ''
        assert named ==~ /[0-9]+\n/: evidence("run-app returned 0, and the application of the fixture has not written ${PID_FILE}, which it writes before it takes a connection: " +
                "what answered on port ${port} was not that application", project, port, printed)
        long pid = named.trim() as long
        started.add(pid)
        assert ProcessHandle.of(pid).map { ProcessHandle handle -> handle.alive }.orElse(false) && ApplicationPort.isOpen(port):
                evidence("run-app returned 0, and the application of the fixture, process ${pid}, has ended or takes no connection on port ${port}", project, port, printed)
        return pid
    }

    /**
     * Holds that {@code run-app --detach} returned 0 and said no error.
     *
     * @param exit what the command returned
     * @param project the directory of the project the application was started for
     * @param port the port the application was started for
     * @param printed everything the command printed
     */
    static void answered(int exit, File project, int port, String printed) {
        List<String> errors = printed.readLines().findAll { String line -> line.contains('| Error') }
        assert exit == 0 && errors.isEmpty(): evidence("run-app returned ${exit} and said ${errors.size()} errors", project, port, printed)
    }

    /**
     * @param what what went otherwise than the feature expects
     * @param project the directory of the project the application was started for
     * @param port the port the application was started for
     * @param printed everything the command printed
     * @return what there is to see of the start, after the line that says what went otherwise
     */
    static String evidence(String what, File project, int port, String printed) {
        StringBuilder said = new StringBuilder(what).append('.')
        part(said, 'What the command printed', printed)
        part(said, "${RUN}/${RunningApplication.LOG}, what the build that was started wrote, its last ${LOG_LINES} lines", tail(new File(project, "${RUN}/${RunningApplication.LOG}")))
        File record = new File(project, "${RUN}/${RunningApplication.RECORD}")
        part(said, "${RUN}/${RunningApplication.RECORD}, the record", record.isFile() ? record.text : '(none)')
        Long recorded = recorded(project)
        if (recorded != null) {
            part(said, "Process ${recorded}, which the record names, and the processes below it", processes(recorded))
        } else if (record.isFile()) {
            part(said, 'The process the record names', '(it has ended, or it is not the process that began when the record says)')
        }
        File marker = new File(project, PID_FILE)
        part(said, PID_FILE, marker.isFile() ? marker.text : '(none)')
        part(said, "What answers on port ${port}", LOOPBACK.collect { String address -> answerAt(address, port) }.join('\n'))
        part(said, "Which processes have port ${port}", holders(port))
        File run = new File(project, RUN)
        part(said, "What is in ${RUN}", run.isDirectory() ? (run.list() as List<String>).sort().join('\n') : '(it is not there)')
        return said.toString()
    }

    // the process the record names, where it is there and began when the record says: a number alone is that of any process later
    private static Long recorded(File project) {
        File record = new File(project, "${RUN}/${RunningApplication.RECORD}")
        try {
            Map said = record.isFile() ? new JsonSlurper().parse(record) as Map : [:]
            if (!(said.pid instanceof Number) || !(said.started instanceof Number)) {
                return null
            }
            long pid = (said.pid as Number).longValue()
            long began = (said.started as Number).longValue()
            boolean same = ProcessHandle.of(pid).flatMap { ProcessHandle handle -> handle.info().startInstant() }
                    .map { Instant instant -> instant.toEpochMilli() == began }.orElse(false)
            return same ? Long.valueOf(pid) : null
        } catch (RuntimeException ignored) {
            return null
        }
    }

    private static String processes(long pid) {
        Optional<ProcessHandle> found = ProcessHandle.of(pid)
        if (!found.isPresent()) {
            return '(it has ended)'
        }
        List<ProcessHandle> all = [found.get()]
        all.addAll(found.get().descendants().toList())
        return all.collect { ProcessHandle each ->
            "${each.pid()} ${each.alive ? 'runs' : 'has ended'}: ${each.info().commandLine().orElse('(the system does not show its command line)')}".toString()
        }.join('\n')
    }

    // the first lines of what answers a request at an address of the loopback, or why there is none
    private static String answerAt(String address, int port) {
        Socket socket = new Socket()
        try {
            socket.connect(new InetSocketAddress(InetAddress.getByName(address), port), CONNECT_MILLIS)
        } catch (IOException e) {
            close(socket)
            return "${address}: no connection is taken (${e.getClass().simpleName}: ${e.message})"
        }
        ByteArrayOutputStream answer = new ByteArrayOutputStream()
        String ended = 'the connection was closed'
        try {
            socket.setSoTimeout(ANSWER_MILLIS)
            socket.outputStream.write("HEAD / HTTP/1.0\r\nHost: localhost:${port}\r\n\r\n".toString().getBytes(StandardCharsets.ISO_8859_1))
            socket.outputStream.flush()
            InputStream input = socket.inputStream
            int next
            while (answer.size() < MAX_ANSWER && (next = input.read()) != -1) {
                answer.write(next)
            }
        } catch (IOException e) {
            ended = "${e.getClass().simpleName}: ${e.message}".toString()
        } finally {
            close(socket)
        }
        String text = new String(answer.toByteArray(), StandardCharsets.ISO_8859_1).replaceAll(/[\p{Cntrl}&&[^\n]]/, '').trim()
        return "${address}: a connection is taken, and the answer is ${text ? text.readLines().join(' / ') : 'nothing'} (${ended})".toString()
    }

    // the processes that listen on the port or have a connection of it, as lsof or ss show them
    private static String holders(int port) {
        List<List<String>> programs = [['lsof', '-nP', "-iTCP:${port}".toString()], ['ss', '-Htanp', 'sport', '=', ":${port}".toString()]]
        for (List<String> program : programs) {
            String shown = run(program)
            if (shown != null) {
                return shown
            }
        }
        return '(neither lsof nor ss could be run)'
    }

    // what a program wrote, or null where it could not be started
    private static String run(List<String> command) {
        File output = File.createTempFile('detached-start', '.txt')
        try {
            Process process
            try {
                process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output).start()
            } catch (IOException ignored) {
                return null
            }
            if (!process.waitFor(PROGRAM_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return "(${command[0]} did not end within ${PROGRAM_SECONDS} seconds)".toString()
            }
            String text = shown(output.getText('UTF-8'))
            return text.trim() ? "${command.join(' ')}:\n${text}".toString() : "(${command.join(' ')} shows nothing, exit code ${process.exitValue()})".toString()
        } finally {
            output.delete()
        }
    }

    private static String tail(File file) {
        if (!file.isFile()) {
            return '(none)'
        }
        List<String> lines = file.getText('UTF-8').readLines()
        return shown(lines.drop(Math.max(0, lines.size() - LOG_LINES)).join('\n'))
    }

    private static String shown(String text) {
        return text.length() > MAX_SHOWN ? '...' + text.substring(text.length() - MAX_SHOWN) : text
    }

    private static void part(StringBuilder said, String title, String text) {
        said.append('\n\n').append(title).append(':\n').append(text?.trim() ? text.stripTrailing() : '(nothing)')
    }

    private static void close(Socket socket) {
        try {
            socket.close()
        } catch (IOException ignored) {
            // nothing depends on it
        }
    }
}
