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
package io.micronaut.camel.graal;

import io.micronaut.core.annotation.Internal;
import org.apache.camel.spi.Resource;
import org.apache.camel.spi.ResourceLoader;
import org.apache.camel.support.PluginHelper;
import org.apache.camel.support.scan.DefaultPackageScanResourceResolver;
import org.apache.camel.util.AntPathMatcher;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemAlreadyExistsException;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Resolves classpath patterns, such as the {@code classpath:camel/*} pattern of the YAML routes, in
 * a native image. Camel's resolver only lists {@code jar:} and {@code file:} URLs, while a native image
 * serves its resources from the {@code resource:} file system.
 *
 * <p>The resource file system is one per process: the resolver uses it if it is open, as when another
 * Camel context or the application opened it, and otherwise opens it for the time of a search and closes
 * it again. Searches are serialized, so the resolvers of several Camel contexts can search at the same time.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
public final class NativePackageScanResourceResolver extends DefaultPackageScanResourceResolver {

    /**
     * The directories of route resources, whose resources reachability-metadata.json includes, and which
     * {@link CamelNativeFeature} lists in the resource index of the image. Declared here, as the feature only exists
     * when the image is built.
     */
    static final List<String> RESOURCE_DIRECTORIES = List.of("camel/", "camel-rest/", "camel-template/", "kamelets/");

    private static final URI IMAGE_RESOURCES = URI.create("resource:/");
    private static final String CLASSPATH = "classpath:";
    // the resource file system is shared by every resolver of the process
    private static final Object FILE_SYSTEM_LOCK = new Object();

    private final URI resources;
    private final AtomicReference<@Nullable List<String>> resourceIndex = new AtomicReference<>();

    /**
     * Creates a resolver of the resources of the native image.
     */
    public NativePackageScanResourceResolver() {
        this(IMAGE_RESOURCES);
    }

    /**
     * @param resources The URI of the file system to search, the resources of the image except in tests
     */
    NativePackageScanResourceResolver(URI resources) {
        this.resources = resources;
    }

    /**
     * @param resources     The URI of the file system to search
     * @param resourceIndex The route resources that the image lists
     */
    NativePackageScanResourceResolver(URI resources, List<String> resourceIndex) {
        this.resources = resources;
        this.resourceIndex.set(List.copyOf(resourceIndex));
    }

    /**
     * @return Whether the code runs in a native image
     */
    public static boolean inNativeImage() {
        return "runtime".equals(System.getProperty("org.graalvm.nativeimage.imagecode"));
    }

    @Override
    public Collection<Resource> findResources(String location) throws Exception {
        Collection<Resource> found = super.findResources(location);
        if (!found.isEmpty() || !location.startsWith(CLASSPATH)) {
            return found;
        }
        // classpath:/camel/* and classpath:camel/* name the same resources
        String pattern = stripLeadingSlashes(location.substring(CLASSPATH.length()));
        String root = AntPathMatcher.INSTANCE.determineRootDir(pattern);
        String subPattern = pattern.substring(root.length());
        Set<String> names = new LinkedHashSet<>();
        for (String name : resourceIndex()) {
            if (name.startsWith(root) && AntPathMatcher.INSTANCE.match(subPattern, name.substring(root.length()))) {
                names.add(name);
            }
        }
        // the index lists the resources of the route directories only: the resources of the other directories, which
        // a pattern such as **/*.yaml also matches, are those of the file system, if the image can list them
        if (names.isEmpty() || !isIndexed(root)) {
            listResources(root, subPattern, names);
        }
        List<Resource> resolved = new ArrayList<>(found);
        ResourceLoader loader = PluginHelper.getResourceLoader(getCamelContext());
        for (String name : names) {
            resolved.add(loader.resolveResource(CLASSPATH + name));
        }
        return resolved;
    }

    private static boolean isIndexed(String root) {
        for (String directory : RESOURCE_DIRECTORIES) {
            if (root.startsWith(directory)) {
                return true;
            }
        }
        return false;
    }

    private void listResources(String root, String subPattern, Collection<String> names) throws IOException {
        synchronized (FILE_SYSTEM_LOCK) {
            FileSystem fileSystem = null;
            boolean opened = false;
            try {
                try {
                    fileSystem = FileSystems.getFileSystem(resources);
                } catch (FileSystemNotFoundException _) {
                    try {
                        fileSystem = FileSystems.newFileSystem(resources, Map.of());
                        opened = true;
                    } catch (FileSystemAlreadyExistsException _) {
                        // opened by the application in the meantime
                        fileSystem = FileSystems.getFileSystem(resources);
                    }
                }
                list(fileSystem.getPath("/" + root), root, subPattern, names);
            } finally {
                if (opened) {
                    fileSystem.close();
                }
            }
        }
    }

    private static void list(Path start, String root, String subPattern, Collection<String> names) throws IOException {
        if (!Files.exists(start)) {
            return;
        }
        Files.walkFileTree(start, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                String relative = start.relativize(file).toString();
                if (AntPathMatcher.INSTANCE.match(subPattern, relative)) {
                    names.add(root + relative);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /**
     * @return The route resources of the image, listed by {@link CamelNativeFeature} when the image was built,
     * as the image cannot always list its resources, for example with runtime class loading
     */
    private List<String> resourceIndex() throws IOException {
        List<String> index = resourceIndex.get();
        if (index == null) {
            try (InputStream in = NativePackageScanResourceResolver.class.getClassLoader().getResourceAsStream(CamelNativeFeature.RESOURCE_INDEX)) {
                index = in == null ? List.of()
                    : new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().filter(line -> !line.isBlank()).toList();
            }
            resourceIndex.set(index);
        }
        return index;
    }

    private static String stripLeadingSlashes(String pattern) {
        int start = 0;
        while (start < pattern.length() && pattern.charAt(start) == '/') {
            start++;
        }
        return pattern.substring(start);
    }
}
