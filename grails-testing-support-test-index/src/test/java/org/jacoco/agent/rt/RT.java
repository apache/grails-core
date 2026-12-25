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
package org.jacoco.agent.rt;

import java.nio.charset.StandardCharsets;

/**
 * Stands in for the runtime class of the JaCoCo agent, which the {@code -javaagent} jar puts on the
 * system class path, so that the tests reach it the way the listener reaches the real one.
 *
 * <p>Like the real class, {@link #getAgent()} fails with an {@link IllegalStateException} until the
 * agent has started. Code under test records that it ran with {@link #hit(String)}, and the agent's
 * execution data is the hits since its last reset, one line each.</p>
 */
public final class RT {

    private static final Agent AGENT = new Agent();

    private static volatile boolean started;

    private RT() {
    }

    public static Agent getAgent() {
        if (!started) {
            throw new IllegalStateException("JaCoCo agent not started.");
        }
        return AGENT;
    }

    /** Starts the agent with no hits recorded, as a JVM with {@code -javaagent} begins. */
    public static void start() {
        AGENT.clear();
        started = true;
    }

    /** Stops the agent, as in a JVM without {@code -javaagent}. */
    public static void stop() {
        started = false;
        AGENT.clear();
    }

    /** Records that the code named by the probe ran, and returns the probe. */
    public static String hit(String probe) {
        AGENT.hit(probe);
        return probe;
    }

    /** The number of times the execution data was read since the agent started. */
    public static int drains() {
        return AGENT.drains();
    }

    /** Makes every later read of the execution data fail, as a broken agent would. */
    public static void breakAgent() {
        AGENT.breakDown();
    }

    /** The agent the real runtime class returns; only the methods the listener calls. */
    public static final class Agent {

        private final StringBuilder hits = new StringBuilder();

        private int drains;

        private boolean broken;

        public synchronized byte[] getExecutionData(boolean reset) {
            if (broken) {
                throw new IllegalStateException("broken agent");
            }
            drains++;
            byte[] data = hits.toString().getBytes(StandardCharsets.UTF_8);
            if (reset) {
                hits.setLength(0);
            }
            return data;
        }

        private synchronized void hit(String probe) {
            hits.append(probe).append('\n');
        }

        private synchronized int drains() {
            return drains;
        }

        private synchronized void breakDown() {
            broken = true;
        }

        private synchronized void clear() {
            hits.setLength(0);
            drains = 0;
            broken = false;
        }
    }
}
