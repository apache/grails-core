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
package org.apache.grails.testing.testindex;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;

import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * Records, for each test class, the JaCoCo execution data of the code that ran while the class ran,
 * so that a test index can map each production class to the test classes that execute it.
 *
 * <p>The JaCoCo agent accumulates probe hits for the whole JVM. When a test class starts and again
 * when it finishes, this listener drains the agent (reads its execution data and resets it) and
 * appends what it read to {@code <dir>/<test class name>.exec}, where {@code <dir>} is the
 * {@value #DIRECTORY_PROPERTY} system property. A class therefore gets what ran while it ran, and
 * also what ran between the previous class finishing and it starting: that is where a Spock
 * specification creates its shared instance and runs its {@code @Shared} field initializers, which
 * the JUnit Platform reports before the class starts.</p>
 *
 * <p>The first class in a JVM gets everything that ran before it, such as the discovery of the test
 * classes, and the first class that starts an application, such as a Grails integration test, gets
 * the application's startup, which every later class of the JVM depends on without running it. So
 * the listener also writes an empty {@code <dir>/<test class name>.startup} marker for the first
 * outermost test class it sees start, and the test index records that class as a startup test: a
 * class that only startup tests execute is selected with every test of their tasks. The marker is
 * created if it does not exist yet, so several JVMs writing to the same directory, and the same
 * class being first in more than one of them, leave one marker.</p>
 *
 * <p>The file is appended to, never replaced: a JaCoCo reader accepts consecutive execution-data
 * streams, and a test class can run more than once in a JVM or in several JVMs of the same task.
 * The listener writes no file for a class nested in another test class, such as a JUnit Jupiter
 * {@code @Nested} class: what it runs is part of its outermost enclosing test class, whose file
 * is named after the class the test engine reports. What runs after the last test class of a JVM
 * finishes stays in the agent, which writes it to its own file when the JVM exits; code that runs
 * in other shutdown hooks, such as an application context closing, races that write.</p>
 *
 * <p>Draining resets the agent, so its own execution-data file then holds only that remainder, and a
 * coverage report built from it alone misses everything the tests ran. When the
 * {@value #PASSTHROUGH_PROPERTY} system property names a file, every drained chunk is also appended
 * to it, once, so that a coverage report built from that file and the agent's own file sees
 * everything the JVM ran. It can name the agent's own file: the agent and this listener both lock
 * the file while they write to it.</p>
 *
 * <p>The attribution relies on the test classes of a JVM running one after another. When they run
 * in parallel in the same JVM, as JUnit Jupiter's parallel execution or Spock's parallel execution
 * can arrange, what one class runs cannot be told apart from what another runs: this listener then
 * credits each chunk to every test class that was running while it was collected, which makes a
 * selection run more tests but never fewer, and writes a single warning to the standard error
 * stream. Run the test classes of each JVM sequentially, and in parallel JVMs instead, for an exact
 * index.</p>
 *
 * <p>The JUnit Platform launcher registers this listener through {@code META-INF/services}. It does
 * nothing unless the {@value #DIRECTORY_PROPERTY} system property is set and the JaCoCo runtime agent
 * is loaded in the JVM ({@code -javaagent}); it reaches the agent through reflection, so it needs
 * no dependency on it.</p>
 */
public final class TestIndexExecutionListener implements TestExecutionListener {

    /** The system property naming the directory to write one execution-data file per test class to. */
    public static final String DIRECTORY_PROPERTY = "grails.test.index.dir";

    /** The system property naming a file to append everything drained from the agent to, optional. */
    public static final String PASSTHROUGH_PROPERTY = "grails.test.index.passthrough";

    private static final String AGENT_RUNTIME = "org.jacoco.agent.rt.RT";

    private static final String EXTENSION = ".exec";

    private static final String STARTUP_EXTENSION = ".startup";

    private static final String PREFIX = TestIndexExecutionListener.class.getSimpleName() + ": ";

    /** The outermost test classes running now, by the unique id of their test descriptor. */
    private final Map<String, String> runningClasses = new LinkedHashMap<>();

    private Path directory;

    private Path passthrough;

    private Object agent;

    private Method getExecutionData;

    private TestPlan testPlan;

    private boolean overlapReported;

    private boolean firstClassMarked;

    /**
     * Creates the listener from the {@value #DIRECTORY_PROPERTY} and {@value #PASSTHROUGH_PROPERTY}
     * system properties; it stays inactive unless the first is set and the JaCoCo agent is loaded.
     */
    public TestIndexExecutionListener() {
        String directoryPath = System.getProperty(DIRECTORY_PROPERTY, "");
        if (directoryPath.isBlank()) {
            return;
        }
        try {
            // The agent's runtime class is in the -javaagent jar, which the JVM appends to the system class path
            Method getAgent = Class.forName(AGENT_RUNTIME).getMethod("getAgent");
            Object loadedAgent = getAgent.invoke(null);
            Method drain = getAgent.getReturnType().getMethod("getExecutionData", boolean.class);
            Path outputDirectory = Files.createDirectories(Path.of(directoryPath));
            Path passthroughFile = passthroughFile();
            agent = loadedAgent;
            getExecutionData = drain;
            directory = outputDirectory;
            passthrough = passthroughFile;
        }
        catch (ReflectiveOperationException | RuntimeException | IOException e) {
            warn(DIRECTORY_PROPERTY + " is set but the JaCoCo agent is not loaded or the files cannot be written (" + cause(e) + "); not recording");
        }
    }

    @Override
    public synchronized void testPlanExecutionStarted(TestPlan testPlan) {
        this.testPlan = testPlan;
    }

    @Override
    public synchronized void testPlanExecutionFinished(TestPlan testPlan) {
        this.testPlan = null;
    }

    @Override
    public synchronized void executionStarted(TestIdentifier testIdentifier) {
        if (isRecording() && isOutermostTestClass(testIdentifier)) {
            if (!runningClasses.isEmpty() && !overlapReported) {
                overlapReported = true;
                warn("test classes " + runningClasses.values().iterator().next() + " and " + className(testIdentifier) +
                        " run at the same time in this JVM, so each is credited with what the other runs; run the test classes" +
                        " of a JVM one after another for an exact test index");
            }
            String className = className(testIdentifier);
            runningClasses.put(testIdentifier.getUniqueId(), className);
            if (!firstClassMarked) {
                firstClassMarked = true;
                markStartup(directory.resolve(className + STARTUP_EXTENSION));
            }
            record();
        }
    }

    @Override
    public synchronized void executionFinished(TestIdentifier testIdentifier, TestExecutionResult testExecutionResult) {
        if (isRecording() && runningClasses.containsKey(testIdentifier.getUniqueId())) {
            record();
            runningClasses.remove(testIdentifier.getUniqueId());
        }
    }

    private boolean isRecording() {
        return agent != null;
    }

    private boolean isOutermostTestClass(TestIdentifier testIdentifier) {
        if (!isTestClass(testIdentifier)) {
            return false;
        }
        if (testPlan == null) {
            return true;
        }
        Optional<TestIdentifier> parent = testPlan.getParent(testIdentifier);
        while (parent.isPresent()) {
            if (isTestClass(parent.get())) {
                return false;
            }
            parent = testPlan.getParent(parent.get());
        }
        return true;
    }

    /** Drains the agent and credits what it collected to every test class running now. */
    private void record() {
        byte[] data;
        try {
            data = (byte[]) getExecutionData.invoke(agent, true);
        }
        catch (ReflectiveOperationException | RuntimeException e) {
            agent = null;
            warn("cannot read the JaCoCo agent (" + cause(e) + "); not recording");
            return;
        }
        for (String className : new LinkedHashSet<>(runningClasses.values())) {
            append(directory.resolve(className + EXTENSION), data);
        }
        if (passthrough != null) {
            append(passthrough, data);
        }
    }

    private static boolean isTestClass(TestIdentifier testIdentifier) {
        return testIdentifier.isContainer() && testIdentifier.getSource().filter(ClassSource.class::isInstance).isPresent();
    }

    private static String className(TestIdentifier testIdentifier) {
        return testIdentifier.getSource().map(ClassSource.class::cast).map(ClassSource::getClassName).orElseThrow();
    }

    private static Path passthroughFile() throws IOException {
        String path = System.getProperty(PASSTHROUGH_PROPERTY, "");
        if (path.isBlank()) {
            return null;
        }
        Path file = Path.of(path).toAbsolutePath();
        Files.createDirectories(file.getParent());
        return file;
    }

    /** Creates the empty marker unless it exists: another JVM of the task may have created it already. */
    private static void markStartup(Path marker) {
        try {
            Files.createFile(marker);
        }
        catch (FileAlreadyExistsException e) {
            // the same class was first in another JVM of the task
        }
        catch (IOException e) {
            warn("cannot write " + marker + " (" + e + ")");
        }
    }

    private static void append(Path file, byte[] data) {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
            // held until the channel closes, as the JaCoCo agent does when it writes its own file
            channel.lock();
            ByteBuffer buffer = ByteBuffer.wrap(data);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
        }
        catch (IOException e) {
            warn("cannot write " + file + " (" + e + ")");
        }
    }

    private static Throwable cause(Exception e) {
        return e instanceof InvocationTargetException && e.getCause() != null ? e.getCause() : e;
    }

    private static void warn(String message) {
        System.err.println(PREFIX + message);
    }
}
