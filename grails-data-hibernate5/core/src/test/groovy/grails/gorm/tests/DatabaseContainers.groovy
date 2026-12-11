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
package grails.gorm.tests

import java.time.Duration

import groovy.transform.CompileStatic
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.JdbcDatabaseContainer
import org.testcontainers.db2.Db2Container
import org.testcontainers.mariadb.MariaDBContainer
import org.testcontainers.mssqlserver.MSSQLServerContainer
import org.testcontainers.mysql.MySQLContainer
import org.testcontainers.oracle.OracleContainer
import org.testcontainers.postgresql.PostgreSQLContainer

/**
 * The container of one database for one row of a spec that runs a feature against each database. The row that needs it
 * creates it, starts it, and stops it when the row ends, after its datastore is closed, so a container lives no longer than
 * the row that uses it and nothing relies on Testcontainers removing it when the JVM exits.
 */
@CompileStatic
final class DatabaseContainers {

    /**
     * A new container, not started, for the database of the given name.
     */
    static JdbcDatabaseContainer<?> create(String db) {
        switch (db) {
            case 'Postgres':
                return new PostgreSQLContainer('postgres:16')
            case 'MySQL':
                return new MySQLContainer('mysql:8.0')
            case 'MariaDB':
                return new MariaDBContainer('mariadb:10.11')
            case 'Oracle':
                // slim-faststart ships native arm64 and x86_64 images and usually reports ready in about 15 seconds, but the
                // default 60 second Testcontainers timeout has been too tight on loaded or emulated CI runners
                // (testcontainers/testcontainers-java#9057)
                return new OracleContainer('gvenzl/oracle-free:slim-faststart').withStartupTimeout(Duration.ofMinutes(3))
            case 'DB2':
                // Db2 for Linux, UNIX and Windows: IBM publishes the image for amd64 only, so the Db2 rows run on the amd64 CI
                // runners and are skipped on arm64 machines. It starts in one to three minutes.
                return new Db2Container('icr.io/db2_community/db2:11.5.9.0').acceptLicense().withStartupTimeout(Duration.ofMinutes(10))
            case 'SQL Server':
                // Microsoft publishes the image for amd64 only, so on an arm64 machine Docker runs it under emulation, which is slow
                // to start, and fails to start it at all where emulation is not set up: the startup timeout allows for the first,
                // and cannotRun skips the row on arm64 unless the grails.test.amd64.emulation property says that it works
                return new MSSQLServerContainer('mcr.microsoft.com/mssql/server:2022-latest').acceptLicense().withStartupTimeout(Duration.ofMinutes(10))
            default:
                throw new IllegalArgumentException('No container for ' + db)
        }
    }

    /** Set to {@code true} to run the SQL Server and Db2 rows on an arm64 machine where Docker runs amd64 images. */
    static final String AMD64_EMULATION_PROPERTY = 'grails.test.amd64.emulation'

    /**
     * Whether the row of a database cannot run: it starts a container and no Docker daemon answers the client that starts it,
     * or its image is published for amd64 only and this machine is arm64 without the opt-in. The H2 row always runs.
     */
    static boolean cannotRun(String db) {
        if (db == 'H2') {
            return false
        }
        boolean arm64 = System.getProperty('os.arch') in ['aarch64', 'arm64']
        boolean amd64Only = db in ['DB2', 'SQL Server']
        return !isDockerAvailable() || (amd64Only && arm64 && System.getProperty(AMD64_EMULATION_PROPERTY) != 'true')
    }

    /**
     * Whether a Docker daemon is reachable by the client that starts the containers. The gate and the startup use the same
     * Testcontainers client and endpoint, so a daemon that the client cannot talk to, or a configured {@code DOCKER_HOST}
     * that does not answer, skips the container rows instead of failing them when they start.
     */
    static boolean isDockerAvailable() {
        try {
            return DockerClientFactory.instance().isDockerAvailable()
        } catch (Throwable ignored) {
            return false
        }
    }

    private DatabaseContainers() {
    }
}
