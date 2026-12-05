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
package org.grails.orm.hibernate;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.util.HashSet;
import java.util.Set;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import org.springframework.core.io.Resource;

import org.grails.orm.hibernate.cfg.HibernateMappingContextConfiguration;
import org.grails.orm.hibernate.connections.HibernateConnectionSourceSettings;

/**
 * Reads the names of the classes that the Hibernate XML mapping resources of the settings map. The connection factory
 * loads those resources into the session factory of every connection source, so such a class is mapped on each of them,
 * whatever its GORM mapping says.
 */
final class HibernateXmlMappings {

    private static final String[] CLASS_ELEMENTS = {"class", "subclass", "joined-subclass", "union-subclass"};

    /** The namespaces of a Hibernate mapping that Hibernate 5 reads, besides a mapping that names the DTD and has none. */
    private static final Set<String> HBM_NAMESPACES = Set.of("http://www.hibernate.org/xsd/orm/hbm", "http://www.hibernate.org/xsd/hibernate-mapping");

    /** The namespaces of a JPA {@code orm.xml}, whose {@code entity} elements name a class in their {@code class} attribute. */
    private static final Set<String> JPA_ORM_NAMESPACES = Set.of("http://xmlns.jcp.org/xml/ns/persistence/orm", "http://java.sun.com/xml/ns/persistence/orm",
            "https://jakarta.ee/xml/ns/persistence/orm");

    private HibernateXmlMappings() {
    }

    /**
     * @param settings The Hibernate settings of the default connection source
     * @return The names of the classes that the resources of {@code mappingLocations} and {@code cacheableMappingLocations}
     * map, an empty set when none is configured, and {@code null} when a caller cannot tell which classes are mapped: a
     * configuration file, a jar or a directory of mappings, or a configuration class of the application, which this class does
     * not read, and a resource that cannot be read here with certainty, such as a stream that can be read only once. A caller
     * that cannot tell must not refuse anything on the strength of the answer, as it is not for this class to be stricter than
     * the load of the resources it describes.
     */
    static Set<String> mappedClassNames(HibernateConnectionSourceSettings.HibernateSettings settings) {
        if (hasConfigurationClass(settings) || isConfigured(settings.getConfigLocations()) ||
                isConfigured(settings.getMappingJarLocations()) || isConfigured(settings.getMappingDirectoryLocations())) {
            return null;
        }
        Set<String> names = new HashSet<>();
        if (!readAll(settings.getMappingLocations(), names) || !readAll(settings.getCacheableMappingLocations(), names)) {
            return null;
        }
        return names;
    }

    /** A configuration class of the application may register mappings in its constructor, on every connection. */
    private static boolean hasConfigurationClass(HibernateConnectionSourceSettings.HibernateSettings settings) {
        Class<?> type = settings.getConfigClass();
        return type != null && type != HibernateMappingContextConfiguration.class;
    }

    private static boolean isConfigured(Resource[] resources) {
        return resources != null && resources.length > 0;
    }

    /**
     * @return false when a resource cannot be read here with certainty: a resource that is open, which is read once, or one that
     * cannot be opened or parsed. Hibernate has read it already, or fails at its own load, so that is not an error of this check.
     */
    private static boolean readAll(Resource[] resources, Set<String> names) {
        if (resources == null) {
            return true;
        }
        for (Resource resource : resources) {
            if (resource.isOpen()) {
                return false;
            }
            try (InputStream input = resource.getInputStream()) {
                readClassNames(new InputSource(input), names);
            }
            catch (IOException | IllegalStateException | ParserConfigurationException | SAXException e) {
                return false;
            }
        }
        return true;
    }

    private static void readClassNames(InputSource source, Set<String> names) throws IOException, ParserConfigurationException, SAXException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        // Hibernate reads the local names of the elements of its namespaces, so a prefixed element is a mapping element too
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        DocumentBuilder builder = factory.newDocumentBuilder();
        // the DOCTYPE of a mapping names a DTD that is not read
        builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
        Document document = builder.parse(source);
        Element root = document.getDocumentElement();
        String packageName = root.getAttribute("package");
        for (String element : CLASS_ELEMENTS) {
            NodeList found = root.getElementsByTagNameNS("*", element);
            for (int i = 0; i < found.getLength(); i++) {
                Element mapped = (Element) found.item(i);
                String namespace = mapped.getNamespaceURI();
                if (namespace != null && !HBM_NAMESPACES.contains(namespace)) {
                    continue;
                }
                String name = mapped.getAttribute("name");
                if (!name.isEmpty()) {
                    names.add(name.indexOf('.') < 0 && !packageName.isEmpty() ? packageName + '.' + name : name);
                }
            }
        }
        readJpaEntities(root, names);
    }

    /**
     * The entities of a JPA {@code orm.xml}: an {@code entity} element names its class in the {@code class} attribute, in full
     * or relative to the {@code package} element of the {@code entity-mappings} root.
     */
    private static boolean isJpaOrmNamespace(String namespace) {
        // an entity-mappings element that has no namespace is read by Hibernate as it reads one of the namespaces of an orm.xml
        return namespace == null || JPA_ORM_NAMESPACES.contains(namespace);
    }

    private static void readJpaEntities(Element root, Set<String> names) {
        String packageName = "";
        NodeList packages = root.getElementsByTagNameNS("*", "package");
        for (int i = 0; i < packages.getLength(); i++) {
            Element element = (Element) packages.item(i);
            if (element.getParentNode() == root && isJpaOrmNamespace(element.getNamespaceURI())) {
                packageName = element.getTextContent().trim();
            }
        }
        NodeList found = root.getElementsByTagNameNS("*", "entity");
        for (int i = 0; i < found.getLength(); i++) {
            Element mapped = (Element) found.item(i);
            if (!isJpaOrmNamespace(mapped.getNamespaceURI())) {
                continue;
            }
            String name = mapped.getAttribute("class").trim();
            if (!name.isEmpty()) {
                names.add(name.indexOf('.') < 0 && !packageName.isEmpty() ? packageName + '.' + name : name);
            }
        }
    }
}
