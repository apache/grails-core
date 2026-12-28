%{--
Licensed to the Apache Software Foundation (ASF) under one
or more contributor license agreements.  See the NOTICE file
distributed with this work for additional information
regarding copyright ownership.  The ASF licenses this file
to you under the Apache License, Version 2.0 (the
"License"); you may not use this file except in compliance
with the License.  You may obtain a copy of the License at

https://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing,
software distributed under the License is distributed on an
"AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
KIND, either express or implied.  See the License for the
specific language governing permissions and limitations
under the License.
--}%
<%@ page trimLogicLines="true" expressionCodec="none" %>
<%@ page import="org.grails.forge.application.Project" %>
<%@ page import="org.grails.forge.feature.grails.GrailsNativeImage" %>
<%@ model="Project project" %>
## Building a native executable

This requires GraalVM 25.2 or later, such as `25.2.4-graalce` of SDKMAN. Earlier releases, those for Java 25 included,
do not compile Groovy. Both tasks need it, so Gradle has to run with it as well. Run them one after the other, not in one
command, because the image is built with what the first one has recorded:

```bash
export GRAALVM_HOME=/path/to/graalvm
export JAVA_HOME=$GRAALVM_HOME
./gradlew traceNativeMetadata
./gradlew nativeCompile
build/native/nativeCompile/${GrailsNativeImage.imageName(project)}
```

`traceNativeMetadata` runs the application, asks it for what `grails.nativeMetadata` in `build.gradle` lists, and records
what that needs in `src/native/resources`, which belongs under version control. What is not listed may fail in the
executable, so extend the list with the application, and run the task again when it changes.

Where the build configures a Java toolchain that is not a GraalVM, set `grails.nativeMetadata.javaExecutable` to the `java`
of one, because the trace runs with the toolchain otherwise.

The trace and the executable run with the production configuration, so they need the MongoDB it names: the one at
`MONGO_HOST` and `MONGO_PORT`, or else at `localhost:27017`.

