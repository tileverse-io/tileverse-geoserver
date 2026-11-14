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
package io.tileverse.geoserver.cog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.io.IOException;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

import org.geoserver.catalog.CatalogFactory;
import org.geoserver.catalog.CoverageReaderInputObjectConverter;
import org.geoserver.catalog.CoverageStoreInfo;
import org.geoserver.catalog.NamespaceInfo;
import org.geoserver.catalog.WorkspaceInfo;
import org.geoserver.catalog.impl.CatalogImpl;
import org.geoserver.catalog.impl.CoverageStoreInfoImpl;
import org.geoserver.platform.ExtensionPriority;
import org.geoserver.platform.GeoServerExtensionsHelper;
import org.geoserver.security.FileAccessManager;
import org.geoserver.security.impl.FileSandboxEnforcer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.tileverse.geotools.cog.CogSource;

/**
 * Pins which stores {@link CogCoverageReaderInputObjectConverter} turns into a {@link CogSource}, with which connection
 * parameters, and its priority over GeoServer's built-in file converter.
 *
 * <p>Also pins how GeoServer's file sandbox checks the URL of a COG store: an absolute path is checked as written, and
 * a {@code file:} URL is read as a file name relative to the working directory.
 */
class CogCoverageReaderInputObjectConverterTest {

    private static final String WORKSPACE = "cog";

    private final CogCoverageReaderInputObjectConverter converter = new CogCoverageReaderInputObjectConverter();

    @AfterEach
    void clearTheExtensions() {
        GeoServerExtensionsHelper.clear();
        GeoServerExtensionsHelper.setIsSpringContext(true);
    }

    @Test
    void threeArgConvertNeverResolvesASource() {
        Optional<CogSource> result = converter.convert("s3://bucket/key.tif", null, null);

        assertThat(result).isEmpty();
    }

    @Test
    void declaresHighestExtensionPriority() {
        // ResourcePool takes the first converter that answers, in ExtensionPriority order. The built-in
        // CoverageReaderFileConverter answers for any file: location and defaults to LOWEST; at equal priority, a
        // COG store over a local file would lose whenever that converter's bean came first.
        assertThat(converter.getPriority()).isEqualTo(ExtensionPriority.HIGHEST);
    }

    @Test
    void fourArgConvertBuildsACogSourceForACogStore() {
        Map<String, String> connectionParameters = Map.of(
                "storage.s3.region", "us-west-2",
                "storage.provider", "s3",
                "namespace", "http://example.com",
                "not-a-storage-key", "ignored");
        CoverageStoreInfo storeInfo = storeOfType("COG", connectionParameters);

        Optional<CogSource> result = converter.convert("s3://bucket/key.tif", null, storeInfo, null);

        assertThat(result).isPresent();
        CogSource source = result.orElseThrow();
        assertThat(source.uri()).isEqualTo("s3://bucket/key.tif");
        assertThat(source.storageParams())
                .containsEntry("storage.s3.region", "us-west-2")
                .containsEntry("storage.provider", "s3")
                .doesNotContainKey("namespace")
                .doesNotContainKey("not-a-storage-key");
    }

    @Test
    void fourArgConvertStringifiesTypedStorageValues() {
        CoverageStoreInfo storeInfo = new CoverageStoreInfoImpl(null);
        storeInfo.setType("COG");
        storeInfo.getConnectionParameters().put("storage.s3.region", "us-west-2");
        storeInfo.getConnectionParameters().put("storage.s3.requester-pays", Boolean.TRUE);
        storeInfo.getConnectionParameters().put("storage.http.timeout-millis", 5000);
        storeInfo.getConnectionParameters().put("storage.http.username", null);

        Optional<CogSource> result = converter.convert("s3://bucket/key.tif", null, storeInfo, null);

        assertThat(result).isPresent();
        assertThat(result.orElseThrow().storageParams())
                .containsEntry("storage.s3.region", "us-west-2")
                .containsEntry("storage.s3.requester-pays", "true")
                .containsEntry("storage.http.timeout-millis", "5000")
                .doesNotContainKey("storage.http.username");
    }

    @Test
    void fourArgConvertReadsTheListingLimitOfTheStore() {
        CoverageStoreInfo storeInfo = storeOfType("COG", Map.of("cog.listing.limit", "20000"));

        Optional<CogSource> source = converter.convert("s3://bucket/rasters/", null, storeInfo, null);

        assertThat(source).isPresent();
        assertThat(source.get().listingLimit()).isEqualTo(OptionalInt.of(20_000));
        // the limit is no storage parameter; the caching default is the source's own
        assertThat(source.get().storageParams()).containsOnlyKeys("storage.caching.enabled");
    }

    @Test
    void fourArgConvertLeavesTheLimitUnsetForABlankParameter() {
        CoverageStoreInfo storeInfo = storeOfType("COG", Map.of("cog.listing.limit", " "));

        Optional<CogSource> source = converter.convert("s3://bucket/rasters/", null, storeInfo, null);

        assertThat(source.get().listingLimit()).isEmpty();
    }

    @Test
    void fourArgConvertRejectsABadListingLimitNamingTheParameter() {
        CoverageStoreInfo storeInfo = storeOfType("COG", Map.of("cog.listing.limit", "many"));

        assertThatThrownBy(() -> converter.convert("s3://bucket/rasters/", null, storeInfo, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cog.listing.limit must be a whole number above zero, not \"many\"");
    }

    @Test
    void fourArgConvertIgnoresNonCogStores() {
        CoverageStoreInfo storeInfo = storeOfType("GeoTIFF", Map.of("storage.s3.region", "us-west-2"));

        Optional<CogSource> result = converter.convert("s3://bucket/key.tif", null, storeInfo, null);

        assertThat(result).isEmpty();
    }

    @Test
    void fourArgConvertIgnoresAMissingStore() {
        Optional<CogSource> result = converter.convert("s3://bucket/key.tif", null, null, null);

        assertThat(result).isEmpty();
    }

    // the COG panel writes local choices as absolute paths: such a path passes GeoServer's sandbox check
    @Test
    void theSandboxAcceptsAPath(@TempDir Path sandbox) throws IOException {
        Path folder = Files.createDirectories(sandbox.resolve("my dir#1%"));
        Path file = folder.resolve("scene.tif");
        CatalogImpl catalog = sandboxedCatalog(sandbox);
        CoverageStoreInfo store = cogStore(catalog, "path", file.toString());

        catalog.add(store);

        assertThat(catalog.getCoverageStoreByName("path")).isNotNull();
    }

    @Test
    void theSandboxRefusesAFileUrl(@TempDir Path sandbox) throws IOException {
        Path folder = Files.createDirectories(sandbox.resolve("cogs"));
        Path file = folder.resolve("scene.tif");
        CatalogImpl catalog = sandboxedCatalog(sandbox);
        String fileUrl = file.toUri().toString();
        CoverageStoreInfo store = cogStore(catalog, "url", fileUrl);

        assertThatThrownBy(() -> catalog.add(store))
                .isInstanceOfSatisfying(FileSandboxEnforcer.SandboxException.class, refused -> {
                    File checked = refused.getFile();
                    assertThat(checked).isRelative();
                    assertThat(checked.getPath()).startsWith("file:");
                });
    }

    private static CoverageStoreInfo storeOfType(String type, Map<String, String> connectionParameters) {
        CoverageStoreInfo storeInfo = new CoverageStoreInfoImpl(null);
        storeInfo.setType(type);
        Map<String, Serializable> params = new HashMap<>(connectionParameters);
        storeInfo.getConnectionParameters().putAll(params);
        return storeInfo;
    }

    /**
     * A catalog that checks the files of its stores with GeoServer's file sandbox. The user may only reach the files
     * under {@code sandbox}.
     */
    private CatalogImpl sandboxedCatalog(Path sandbox) {
        FileAccessManager confined = accessConfinedTo(sandbox);
        registerExtensions(confined);
        CatalogImpl catalog = new CatalogImpl();
        enforceSandbox(catalog);
        addWorkspaceWithNamespace(catalog);
        return catalog;
    }

    /**
     * Allows the files under {@code sandbox}. A relative name is resolved against the working directory, as GeoServer's
     * own manager does.
     */
    private static FileAccessManager accessConfinedTo(Path sandbox) {
        Path root = sandbox.toAbsolutePath().normalize();
        return new FileAccessManager() {
            @Override
            public List<File> getAvailableRoots() {
                return List.of(root.toFile());
            }

            @Override
            public File getSandbox() {
                return root.toFile();
            }

            @Override
            public boolean checkAccess(File file) {
                return file.toPath().toAbsolutePath().normalize().startsWith(root);
            }
        };
    }

    /** Fills the static registry where GeoServer looks its extensions up. A server fills it from its Spring context. */
    private void registerExtensions(FileAccessManager confined) {
        GeoServerExtensionsHelper.init(null);
        GeoServerExtensionsHelper.singleton("fileAccessManager", confined, FileAccessManager.class);
        // A server has this converter too. It changes neither outcome here.
        GeoServerExtensionsHelper.singleton("cogConverter", converter, CoverageReaderInputObjectConverter.class);
    }

    /** The constructor of the enforcer registers it as a listener of the catalog. */
    private static void enforceSandbox(CatalogImpl catalog) {
        new FileSandboxEnforcer(catalog);
    }

    private static void addWorkspaceWithNamespace(CatalogImpl catalog) {
        CatalogFactory factory = catalog.getFactory();
        WorkspaceInfo workspace = factory.createWorkspace();
        workspace.setName(WORKSPACE);
        catalog.add(workspace);
        NamespaceInfo namespace = factory.createNamespace();
        namespace.setPrefix(WORKSPACE);
        namespace.setURI("http://" + WORKSPACE);
        catalog.add(namespace);
    }

    private static CoverageStoreInfo cogStore(CatalogImpl catalog, String name, String url) {
        CoverageStoreInfo store = catalog.getFactory().createCoverageStore();
        WorkspaceInfo workspace = catalog.getWorkspaceByName(WORKSPACE);
        store.setName(name);
        store.setWorkspace(workspace);
        store.setType("COG");
        store.setURL(url);
        store.setEnabled(true);
        return store;
    }
}
