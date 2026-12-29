/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.camel.test;

import io.micronaut.core.annotation.Internal;
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.TypeConversionException;
import org.apache.camel.api.management.ManagedCamelContext;
import org.apache.camel.api.management.mbean.ManagedCamelContextMBean;
import org.apache.camel.spi.CamelEvent;
import org.apache.camel.spi.CamelEvent.CamelContextStoppingEvent;
import org.apache.camel.spi.TypeConverterRegistry;
import org.apache.camel.support.EventNotifierSupport;
import org.apache.camel.support.TypeConverterSupport;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;

import javax.xml.XMLConstants;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerConfigurationException;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Writes the route coverage of a test class, from Camel's managed Camel context, when the Camel context
 * stops, in the format of Camel's {@code RouteCoverageDumper}.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class RouteCoverageDumper extends EventNotifierSupport {

    /**
     * The maximum length of the name of a coverage file: most file systems allow 255 bytes, and the names are ASCII.
     */
    static final int MAX_FILE_NAME_LENGTH = 200;

    private static final Logger LOG = LoggerFactory.getLogger(RouteCoverageDumper.class);

    private final String testClass;
    private final Path directory;
    private volatile @Nullable String testMethod;

    /**
     * @param testClass The name of the test class
     * @param directory The directory of the files
     */
    RouteCoverageDumper(String testClass, Path directory) {
        this.testClass = testClass;
        this.directory = directory;
        setIgnoreCamelContextEvents(false);
    }

    /**
     * Lets Camel write the coverage of the processors, which it reads as a DOM document: without
     * camel-xml-jaxp, Camel has no converter from a DOM document to a string.
     *
     * @param camelContext The Camel context
     */
    static void registerDomConverter(CamelContext camelContext) {
        TypeConverterRegistry registry = camelContext.getTypeConverterRegistry();
        if (registry.lookup(String.class, Document.class) == null) {
            registry.addTypeConverter(String.class, Document.class, new TypeConverterSupport() {
                @Override
                public <T> @Nullable T convertTo(Class<T> type, @Nullable Exchange exchange, @Nullable Object value) {
                    if (!(value instanceof Document document)) {
                        return null;
                    }
                    try {
                        Transformer transformer = newTransformer();
                        transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
                        StringWriter writer = new StringWriter();
                        transformer.transform(new DOMSource(document), new StreamResult(writer));
                        return type.cast(writer.toString());
                    } catch (TransformerException e) {
                        throw new TypeConversionException(value, type, e);
                    }
                }
            });
        }
    }

    /**
     * @param testMethod The name of the test method that ran last
     */
    void setTestMethod(String testMethod) {
        this.testMethod = testMethod;
    }

    @Override
    public boolean isEnabled(CamelEvent event) {
        return event instanceof CamelContextStoppingEvent;
    }

    @Override
    public void notify(CamelEvent event) throws Exception {
        dump(((CamelContextStoppingEvent) event).getContext());
    }

    /**
     * A transformer of the shared, hardened transformer factory.
     *
     * @return A new transformer
     * @throws TransformerException if the factory cannot create a transformer
     */
    static Transformer newTransformer() throws TransformerException {
        TransformerFactory factory = Transformers.FACTORY;
        // a TransformerFactory is not guaranteed to be thread-safe
        synchronized (factory) {
            return factory.newTransformer();
        }
    }

    /**
     * The name of the coverage file of a test: the characters other than letters, digits, {@code .}, {@code _},
     * {@code -} and the {@code $} of nested class names become {@code _}, as the names of Spock features and the
     * display names of parameterized tests may have any character, such as {@code /} or {@code :}. A name longer
     * than {@link #MAX_FILE_NAME_LENGTH} is cut, and ends with a hash of the whole name so that the names of
     * different tests stay different.
     *
     * @param testClass  The name of the test class
     * @param testMethod The name of the test method that ran last, if any
     * @return The file name
     */
    static String fileName(String testClass, @Nullable String testMethod) {
        String name = testMethod != null ? testClass + "-" + testMethod : testClass;
        StringBuilder fileName = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean safe = c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9'
                || c == '.' || c == '_' || c == '-' || c == '$';
            fileName.append(safe ? c : '_');
        }
        String extension = ".xml";
        if (fileName.length() + extension.length() > MAX_FILE_NAME_LENGTH) {
            String hash = "-" + hash(name);
            fileName.setLength(MAX_FILE_NAME_LENGTH - extension.length() - hash.length());
            fileName.append(hash);
        }
        return fileName.append(extension).toString();
    }

    /**
     * Escapes text for the content of an XML 1.0 element: the characters that XML 1.0 does not allow, such as
     * the control characters other than tab, line feed and carriage return, or unpaired surrogates, are left
     * out.
     *
     * @param text The text
     * @return The escaped text
     */
    static String escapeXml(String text) {
        StringBuilder escaped = new StringBuilder(text.length());
        text.codePoints().forEach(c -> {
            switch (c) {
                case '&' -> escaped.append("&amp;");
                case '<' -> escaped.append("&lt;");
                case '>' -> escaped.append("&gt;");
                default -> {
                    if (isXmlChar(c)) {
                        escaped.appendCodePoint(c);
                    }
                }
            }
        });
        return escaped.toString();
    }

    // the Char production of XML 1.0
    private static boolean isXmlChar(int c) {
        return c == 0x9 || c == 0xA || c == 0xD
            || c >= 0x20 && c <= 0xD7FF
            || c >= 0xE000 && c <= 0xFFFD
            || c >= 0x10000 && c <= 0x10FFFF;
    }

    private static String hash(String name) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(name.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(name.hashCode());
        }
    }

    /**
     * Writes the route coverage of the Camel context.
     *
     * @param camelContext The Camel context
     * @return The file written, or {@code null} when JMX is not enabled
     * @throws Exception if the coverage cannot be read or written
     */
    @Nullable Path dump(CamelContext camelContext) throws Exception {
        ManagedCamelContext managed = camelContext.getCamelContextExtension().getContextPlugin(ManagedCamelContext.class);
        ManagedCamelContextMBean mbean = managed != null ? managed.getManagedCamelContext() : null;
        if (mbean == null) {
            LOG.warn("Cannot dump the route coverage of {}: Camel's JMX management is not enabled. Add the camel-management "
                + "dependency, and do not set camel.main.jmx-enabled to false", testClass);
            return null;
        }
        String method = testMethod;
        StringBuilder xml = new StringBuilder("<camelRouteCoverage>\n<test>\n  <class>").append(escapeXml(testClass)).append("</class>\n");
        if (method != null) {
            xml.append("  <method>").append(escapeXml(method)).append("</method>\n");
        }
        xml.append("</test>\n").append(mbean.dumpRoutesCoverageAsXml()).append("\n</camelRouteCoverage>\n");
        String fileName = fileName(testClass, method);
        Path file;
        try {
            file = directory.resolve(fileName);
            Files.createDirectories(directory);
            Files.writeString(file, xml, StandardCharsets.UTF_8);
        } catch (IOException | InvalidPathException e) {
            LOG.warn("Cannot dump the route coverage of {} to {} in {}: {}", testClass, fileName, directory, e.getMessage(), e);
            return null;
        }
        LOG.info("Dumped the route coverage of {} to {}", testClass, file);
        return file;
    }

    /**
     * The transformer factory of the DOM converter, created once: hardened against the external entities,
     * DTDs and stylesheets that a document could refer to, although the documents it writes are Camel's.
     */
    static final class Transformers {

        static final TransformerFactory FACTORY = hardened(TransformerFactory.newInstance());

        private Transformers() {
        }

        private static TransformerFactory hardened(TransformerFactory factory) {
            try {
                factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            } catch (TransformerConfigurationException e) {
                LOG.debug("The transformer factory {} does not support secure processing: {}", factory.getClass().getName(), e.getMessage());
            }
            setAttribute(factory, XMLConstants.ACCESS_EXTERNAL_DTD);
            setAttribute(factory, XMLConstants.ACCESS_EXTERNAL_STYLESHEET);
            return factory;
        }

        private static void setAttribute(TransformerFactory factory, String attribute) {
            try {
                // no protocol allowed
                factory.setAttribute(attribute, "");
            } catch (IllegalArgumentException e) {
                LOG.debug("The transformer factory {} does not support {}: {}", factory.getClass().getName(), attribute, e.getMessage());
            }
        }
    }
}
