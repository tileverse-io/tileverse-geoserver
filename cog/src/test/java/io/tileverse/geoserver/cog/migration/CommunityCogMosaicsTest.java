/*
 * (c) Copyright 2026 Multiversio LLC. All rights reserved.
 *
 * This program is free software; you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation; either version 2 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 */
package io.tileverse.geoserver.cog.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import javax.xml.stream.XMLStreamException;

import org.geoserver.catalog.CoverageStoreInfo;
import org.geoserver.catalog.StoreInfo;
import org.geoserver.catalog.impl.CatalogImpl;
import org.geoserver.catalog.impl.CoverageStoreInfoImpl;
import org.geoserver.catalog.impl.WorkspaceInfoImpl;
import org.geoserver.platform.GeoServerResourceLoader;
import org.geoserver.platform.resource.Resource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.tileverse.geoserver.web.storage.migration.CheckResult;
import io.tileverse.geoserver.web.storage.migration.MigrationNote;
import io.tileverse.geoserver.web.storage.migration.MigrationPlan;

class CommunityCogMosaicsTest {

    private static final MigrationNote NOT_YET = MigrationNote.blocker("CogMosaicMigration.notYet");

    private static final String MOSAIC_TYPE = "ImageMosaic";

    private static final String INDEXER_WITH_COG =
            "<Indexer><parameters><parameter name=\"Cog\" value=\"true\"/></parameters></Indexer>";

    private static final String INDEXER_WITHOUT_COG =
            "<Indexer><parameters><parameter name=\"Name\" value=\"mosaic\"/></parameters></Indexer>";

    /** The data directory of the resource loader. */
    @TempDir
    private Path dataDirectory;

    private final CatalogImpl catalog = new CatalogImpl();
    private final WorkspaceInfoImpl workspace = new WorkspaceInfoImpl();
    private GeoServerResourceLoader resourceLoader;
    private CommunityCogMosaics mosaics;

    @BeforeEach
    void addWorkspace() {
        workspace.setName("mosaics");
        catalog.add(workspace);
        resourceLoader = new GeoServerResourceLoader(dataDirectory.toFile());
        mosaics = new CommunityCogMosaics(resourceLoader);
    }

    @ParameterizedTest
    @MethodSource("mosaicFolders")
    void recognizesCogMosaics(String fileName, String content, boolean recognized) throws IOException {
        Path folder = mosaicFolder("mosaic");
        if (fileName != null) {
            Files.writeString(folder.resolve(fileName), content);
        }
        addStore("mosaic", MOSAIC_TYPE, folder.toUri().toString());

        List<String> expected = recognized ? List.of("mosaic") : List.of();
        assertThat(recognizedNames()).isEqualTo(expected);
    }

    static Stream<Arguments> mosaicFolders() {
        return Stream.of(
                Arguments.of("indexer.properties", "Cog=true", true),
                Arguments.of("indexer.properties", "Cog=TRUE", true),
                Arguments.of("indexer.properties", "Cog=false", false),
                Arguments.of("mosaic.properties", "Cog=true", true),
                Arguments.of("indexer.xml", INDEXER_WITH_COG, true),
                Arguments.of("indexer.xml", INDEXER_WITHOUT_COG, false),
                Arguments.of("granules.txt", "Cog=true", false),
                Arguments.of(null, null, false));
    }

    @Test
    void relativeUrlUsesTheDataDirectory() throws IOException {
        Path folder = mosaicFolder("data/mosaic");
        Files.writeString(folder.resolve("indexer.properties"), "Cog=true");
        addStore("mosaic", MOSAIC_TYPE, "file:data/mosaic");

        assertThat(recognizedNames()).containsExactly("mosaic");
    }

    @Test
    void propertiesUrlNamesItsFolder() throws IOException {
        Path folder = mosaicFolder("mosaic");
        Files.writeString(folder.resolve("indexer.properties"), "Cog=true");
        Files.writeString(folder.resolve("mosaic.properties"), "Name=mosaic");
        addStore(
                "mosaic",
                MOSAIC_TYPE,
                folder.resolve("mosaic.properties").toUri().toString());

        assertThat(recognizedNames()).containsExactly("mosaic");
    }

    @Test
    void remoteMosaicIsNotRecognized() {
        addStore("mosaic", MOSAIC_TYPE, "http://host/mosaic");

        assertThat(recognizedNames()).isEmpty();
    }

    @Test
    void missingFolderIsNotRecognized() {
        addStore("mosaic", MOSAIC_TYPE, "file:data/missing");

        assertThat(recognizedNames()).isEmpty();
    }

    // A parser reading the external DTD would give the parameter its default value "true"
    @Test
    void externalDtdIsNotRead() throws IOException {
        Path folder = mosaicFolder("mosaic");
        Path dtd = dataDirectory.resolve("indexer.dtd");
        Files.writeString(dtd, "<!ATTLIST parameter value CDATA \"true\">");
        String doctype = "<!DOCTYPE Indexer SYSTEM \"" + dtd.toUri() + "\">";
        String indexer = doctype + "<Indexer><parameters><parameter name=\"Cog\"/></parameters></Indexer>";
        Files.writeString(folder.resolve("indexer.xml"), indexer);
        addStore("mosaic", MOSAIC_TYPE, folder.toUri().toString());

        assertThat(recognizedNames()).isEmpty();
    }

    @Test
    void otherStoreTypesAreIgnored() throws IOException {
        Path folder = mosaicFolder("mosaic");
        Files.writeString(folder.resolve("indexer.properties"), "Cog=true");
        addStore("mosaic", "GeoTIFF", folder.toUri().toString());

        assertThat(recognizedNames()).isEmpty();
    }

    // The page lists the stores every two seconds while jobs run
    @Test
    void answerIsRemembered() throws IOException {
        Path folder = mosaicFolder("mosaic");
        Files.writeString(folder.resolve("indexer.properties"), "Cog=true");
        addStore("mosaic", MOSAIC_TYPE, folder.toUri().toString());
        mosaics.recognize(catalog);

        deleteRecursively(folder);

        assertThat(recognizedNames()).containsExactly("mosaic");
    }

    @Test
    void changedUrlReadsTheFolder() throws IOException {
        Path plainFolder = mosaicFolder("plain");
        Path cogFolder = mosaicFolder("cogs");
        Files.writeString(cogFolder.resolve("indexer.properties"), "Cog=true");
        CoverageStoreInfo store =
                addStore("mosaic", MOSAIC_TYPE, plainFolder.toUri().toString());
        mosaics.recognize(catalog);

        store.setURL(cogFolder.toUri().toString());
        catalog.save(store);

        assertThat(recognizedNames()).containsExactly("mosaic");
    }

    @Test
    void answerExpiresAfterFiveMinutes() throws IOException {
        AtomicLong nanos = new AtomicLong();
        mosaics = new CommunityCogMosaics(resourceLoader, nanos::get);
        Path folder = mosaicFolder("mosaic");
        Files.writeString(folder.resolve("indexer.properties"), "Cog=true");
        addStore("mosaic", MOSAIC_TYPE, folder.toUri().toString());
        mosaics.recognize(catalog);
        deleteRecursively(folder);

        nanos.addAndGet(Duration.ofMinutes(4).toNanos());
        List<String> beforeExpiry = recognizedNames();
        nanos.addAndGet(Duration.ofMinutes(2).toNanos());

        assertThat(beforeExpiry).containsExactly("mosaic");
        assertThat(recognizedNames()).isEmpty();
    }

    // A local mosaic may hold tens of thousands of granules: asking each one for its type costs a file system call
    @Test
    void granuleTypesAreNotRead() throws IOException, XMLStreamException {
        Path folder = mosaicFolder("mosaic");
        for (int granule = 0; granule < 200; granule++) {
            Files.writeString(folder.resolve("granule_" + granule + ".tif"), "");
        }
        TypeCalls typeCalls = new TypeCalls();
        Resource counted = typeCalls.countingChildrenOf(resourceLoader.get("mosaic"));

        boolean declared = CommunityCogMosaics.declaresCog(counted);

        assertThat(declared).isFalse();
        assertThat(typeCalls.count()).isZero();
    }

    @Test
    void reportsAsNotMigratable() {
        CoverageStoreInfo store = addStore("mosaic", MOSAIC_TYPE, "file:data/mosaic");

        MigrationPlan plan = mosaics.translate(store, List.of());
        CheckResult check = mosaics.verify(store, List.of(), plan, catalog);

        assertThat(mosaics.notMigratable(store)).contains(NOT_YET);
        assertThat(plan.isBlocked()).isTrue();
        assertThat(plan.targetType()).isEqualTo(MOSAIC_TYPE);
        assertThat(plan.notes()).containsExactly(NOT_YET);
        assertThat(check.plan()).isSameAs(plan);
        assertThat(check.layers()).isEmpty();
    }

    @Test
    void locationIsTheStoreUrl() {
        CoverageStoreInfo store = addStore("mosaic", MOSAIC_TYPE, "file:data/mosaic");

        assertThat(mosaics.location(store)).contains("file:data/mosaic");
    }

    private Path mosaicFolder(String relativePath) throws IOException {
        Path folder = dataDirectory.resolve(relativePath);
        return Files.createDirectories(folder);
    }

    private CoverageStoreInfo addStore(String name, String type, String url) {
        CoverageStoreInfoImpl store = new CoverageStoreInfoImpl(catalog);
        store.setName(name);
        store.setType(type);
        store.setEnabled(true);
        store.setWorkspace(workspace);
        store.setURL(url);
        catalog.add(store);
        return catalog.getCoverageStoreByName(workspace, name);
    }

    private List<String> recognizedNames() {
        List<StoreInfo> stores = mosaics.recognize(catalog);
        return stores.stream().map(StoreInfo::getName).toList();
    }

    /** Counts the calls of getType on the files of a folder, and leaves the answers unchanged. */
    private static final class TypeCalls {

        /** The number of calls of getType on the files of the folder. */
        private final AtomicInteger calls = new AtomicInteger();

        int count() {
            return calls.get();
        }

        /** The folder, with its listed files counting their calls of getType. */
        Resource countingChildrenOf(Resource folder) {
            InvocationHandler handler = (proxy, method, arguments) -> {
                if ("list".equals(method.getName())) {
                    List<Resource> children = folder.list();
                    return children.stream().map(this::counting).toList();
                }
                return invoke(folder, method, arguments);
            };
            return proxyOf(handler);
        }

        private Resource counting(Resource file) {
            InvocationHandler handler = (proxy, method, arguments) -> {
                if ("getType".equals(method.getName())) {
                    calls.incrementAndGet();
                }
                return invoke(file, method, arguments);
            };
            return proxyOf(handler);
        }

        private static Resource proxyOf(InvocationHandler handler) {
            ClassLoader loader = Resource.class.getClassLoader();
            Class<?>[] interfaces = {Resource.class};
            return (Resource) Proxy.newProxyInstance(loader, interfaces, handler);
        }

        private static Object invoke(Resource target, Method method, Object[] arguments) throws Throwable {
            try {
                return method.invoke(target, arguments);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }

    private static void deleteRecursively(Path folder) throws IOException {
        try (Stream<Path> paths = Files.walk(folder)) {
            List<Path> deepestFirst = paths.sorted(Comparator.reverseOrder()).toList();
            for (Path path : deepestFirst) {
                Files.delete(path);
            }
        }
    }
}
