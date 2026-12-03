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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import org.geoserver.catalog.Catalog;
import org.geoserver.catalog.CatalogFactory;
import org.geoserver.catalog.CoverageDimensionInfo;
import org.geoserver.catalog.CoverageInfo;
import org.geoserver.catalog.CoverageStoreInfo;
import org.geoserver.catalog.LayerInfo;
import org.geoserver.catalog.NamespaceInfo;
import org.geoserver.catalog.ResourceInfo;
import org.geoserver.catalog.StoreInfo;
import org.geoserver.catalog.StyleInfo;
import org.geoserver.catalog.WorkspaceInfo;
import org.geoserver.data.test.SystemTestData;
import org.geoserver.gwc.GWC;
import org.geoserver.gwc.config.GWCConfig;
import org.geoserver.platform.GeoServerExtensions;
import org.geoserver.test.GeoServerSystemTestSupport;
import org.geoserver.web.GeoServerApplication;
import org.geotools.api.referencing.crs.CoordinateReferenceSystem;
import org.geotools.coverage.grid.io.GridCoverage2DReader;
import org.geotools.geometry.GeneralBounds;
import org.geotools.geometry.jts.ReferencedEnvelope;
import org.geotools.referencing.CRS;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import io.tileverse.cog.Fixtures;

import io.tileverse.geotools.cog.CogGridCoverage2DReader;
import io.tileverse.geotools.cog.CogSource;

import io.tileverse.geoserver.web.storage.migration.BackupCipher;
import io.tileverse.geoserver.web.storage.migration.CheckOutcome;
import io.tileverse.geoserver.web.storage.migration.CheckResult;
import io.tileverse.geoserver.web.storage.migration.LayerComparison;
import io.tileverse.geoserver.web.storage.migration.MigrationDetails;
import io.tileverse.geoserver.web.storage.migration.MigrationNote;
import io.tileverse.geoserver.web.storage.migration.MigrationPlan;
import io.tileverse.geoserver.web.storage.migration.MigrationRow;
import io.tileverse.geoserver.web.storage.migration.RowState;
import io.tileverse.geoserver.web.storage.migration.StoreMigrations;
import io.tileverse.geoserver.web.storage.migration.StoreMigrator;

/**
 * Checks, migrates and reverts a community store over a file served by a local HTTP server. The community module is not
 * on the test classpath, but a stand-in of its settings class is: the store and its coverage are built by hand, as the
 * module saves them. A revert without the community module is covered by the unit tests.
 */
public class CommunityCogMigrationIT extends GeoServerSystemTestSupport {

    private static final String STORE = "community";

    private static final String COVERAGE = "sample";

    private static final String SAMPLE_FILE = "sample.tif";

    private static final String STRIPPED_FILE = "stripped.tif";

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-16T12:00:00Z"), ZoneOffset.UTC);

    private static final Duration JOB_TIMEOUT = Duration.ofSeconds(60);

    private static final Duration POLL_INTERVAL = Duration.ofMillis(50);

    /** How long the server must stay idle once a check ends. */
    private static final Duration QUIET_PERIOD = Duration.ofMillis(500);

    /** Serves the fixtures over HTTP, as a web server serves the files of a community store. */
    private static FixtureServer server;

    /** The CRS, bounds and band count of the sample fixture. */
    private static FixtureFacts sample;

    /** The migration under test, without settings from the environment of the build. */
    private final CommunityCogMigration migration = new CommunityCogMigration(
            new ImageioEnvironment(name -> null, name -> null),
            StorePasswords.ofGeoServer(),
            CommunityCogMigrationIT.class.getClassLoader());

    @BeforeClass
    public static void startServer() throws IOException {
        Path samplePath = Fixtures.path(Fixtures.COG_DEFLATE);
        Path strippedPath = Fixtures.path(Fixtures.REJECT_STRIPPED);
        server = FixtureServer.serving(Map.of(SAMPLE_FILE, samplePath, STRIPPED_FILE, strippedPath));
        sample = FixtureFacts.of(samplePath);
    }

    @AfterClass
    public static void stopServer() {
        if (server != null) {
            server.stop();
        }
    }

    /**
     * Keeps GeoWebCache out of the tests: it adds no tile layer for their layers, and the requests counted by the
     * fixture server come from the migration alone.
     */
    @Override
    protected void onSetUp(SystemTestData testData) throws Exception {
        super.onSetUp(testData);
        GWC gwc = GWC.get();
        GWCConfig config = gwc.getConfig();
        config.setCacheLayersByDefault(false);
        gwc.saveConfig(config);
    }

    @After
    public void removeTheStore() {
        WorkspaceInfo workspace = getCatalog().getDefaultWorkspace();
        removeStore(workspace.getName(), STORE);
    }

    @Test
    public void recognizesTheCommunityStore() {
        CoverageStoreInfo store = addCommunityStore(SAMPLE_FILE);

        List<StoreInfo> recognized = migration.recognize(getCatalog());

        List<String> ids = recognized.stream().map(StoreInfo::getId).toList();
        assertEquals(List.of(store.getId()), ids);
    }

    @Test
    public void checkIsReady() {
        CoverageStoreInfo store = addCommunityStore(SAMPLE_FILE);
        addCoverage(store, sample.crs());

        CheckResult result = check(store);

        assertEquals(CheckOutcome.READY, result.outcome());
        MigrationPlan plan = result.plan();
        assertEquals(Optional.of(server.urlOf(SAMPLE_FILE)), plan.targetUrl());
        assertEquals("http", plan.targetParameters().get("storage.provider"));
    }

    @Test
    public void migratedLayerServes() throws IOException {
        CoverageStoreInfo store = addCommunityStore(SAMPLE_FILE);
        CoverageInfo coverage = addCoverage(store, sample.crs());

        migrator().apply(store, CommunityCogMigration.ID, check(store).plan());

        Catalog catalog = getCatalog();
        CoverageStoreInfo migrated = catalog.getCoverageStore(store.getId());
        assertEquals("COG", migrated.getType());
        assertEquals(server.urlOf(SAMPLE_FILE), migrated.getURL());
        CoverageInfo migratedCoverage = catalog.getCoverage(coverage.getId());
        assertNull(migratedCoverage.getNativeCoverageName());
        GridCoverage2DReader reader = (GridCoverage2DReader) migratedCoverage.getGridCoverageReader(null, null);
        GeneralBounds envelope = reader.getOriginalEnvelope();
        assertTrue(envelope.toString(), envelope.equals(sample.bounds(), 1e-9, true));
    }

    @Test
    public void revertGivesItBack() {
        CoverageStoreInfo store = addCommunityStore(SAMPLE_FILE);
        CoverageInfo coverage = addCoverage(store, sample.crs());
        StoreMigrator migrator = migrator();
        migrator.apply(store, CommunityCogMigration.ID, check(store).plan());

        migrator.revert(store, migration::restore);

        Catalog catalog = getCatalog();
        CoverageStoreInfo reverted = catalog.getCoverageStore(store.getId());
        assertEquals("GeoTIFF", reverted.getType());
        assertEquals("cog://" + server.urlOf(SAMPLE_FILE), reverted.getURL());
        assertFalse(reverted.getMetadata().containsKey(CommunitySettingsEntry.KEY));
        assertEquals(COVERAGE, catalog.getCoverage(coverage.getId()).getNativeCoverageName());
    }

    // No provider of encrypted fields is installed for GeoTIFF stores without the community module
    @Test
    public void geoTiffPasswordStaysAsIs() {
        CoverageStoreInfo store = addCommunityStore(SAMPLE_FILE);
        store.getConnectionParameters().put("password", "p");

        boolean encrypts = StorePasswords.ofGeoServer().encryptsOnSave(store, "password");

        assertFalse(encrypts);
    }

    @Test
    public void strippedTiffBlocks() throws InterruptedException {
        CoverageStoreInfo store = addCommunityStore(STRIPPED_FILE);
        addCoverage(store, sample.crs());
        int requestsBefore = server.requests();

        CheckResult result = check(store);

        int requestsAfter = server.requests();
        Thread.sleep(QUIET_PERIOD.toMillis());
        assertEquals(CheckOutcome.BLOCKED, result.outcome());
        MigrationNote note = result.notes().get(0);
        assertEquals("CogMigration.cannotOpen", note.messageKey());
        assertTrue("the check reads the file", requestsAfter > requestsBefore);
        assertEquals("requests after the check", requestsAfter, server.requests());
    }

    @Test
    public void wrongSavedCrsIsADifference() throws Exception {
        CoverageStoreInfo store = addCommunityStore(SAMPLE_FILE);
        addCoverage(store, CRS.decode("EPSG:3857"));

        CheckResult result = check(store);

        LayerComparison layer = result.layers().get(0);
        String found = CRS.toSRS(sample.crs());
        MigrationNote expected = MigrationNote.difference("CogMigration.crsDiffers", "EPSG:3857", found);
        assertEquals(List.of(expected), layer.notes());
    }

    // The page runs its jobs on the shared pool, over the secured catalog, as the administrator logged in
    @Test
    public void pageServiceMigrates() {
        CoverageStoreInfo store = addCommunityStore(SAMPLE_FILE);
        addCoverage(store, sample.crs());
        List<String> storeIds = List.of(store.getId());
        loginAsAdmin();
        try {
            StoreMigrations migrations = StoreMigrations.of(GeoServerExtensions.bean(GeoServerApplication.class));

            migrations.check(storeIds);
            assertEquals(RowState.READY, stateAfterJob(migrations, store));
            migrations.migrate(storeIds);
            assertEquals(RowState.MIGRATED, stateAfterJob(migrations, store));
            assertEquals("COG", getCatalog().getCoverageStore(store.getId()).getType());
            migrations.revert(storeIds);
            assertEquals(RowState.NOT_CHECKED, stateAfterJob(migrations, store));
            assertEquals("GeoTIFF", getCatalog().getCoverageStore(store.getId()).getType());
        } finally {
            logout();
        }
    }

    /**
     * The state of the store once its job ends, waiting up to {@link #JOB_TIMEOUT}. The message of a failed assertion
     * shows the failure kept by the job.
     */
    private static RowState stateAfterJob(StoreMigrations migrations, StoreInfo store) {
        Instant deadline = Instant.now().plus(JOB_TIMEOUT);
        MigrationRow row = rowOf(migrations, store);
        while (row.state() == RowState.WORKING && Instant.now().isBefore(deadline)) {
            pause();
            row = rowOf(migrations, store);
        }
        if (row.state() == RowState.WORKING || row.state() == RowState.FAILED) {
            Optional<MigrationDetails> details = migrations.details(store.getId());
            fail("job ended " + row.state() + ": " + details.map(MigrationDetails::failure));
        }
        return row.state();
    }

    private static MigrationRow rowOf(StoreMigrations migrations, StoreInfo store) {
        List<MigrationRow> rows = migrations.rows();
        Optional<MigrationRow> row = rows.stream()
                .filter(listed -> listed.storeId().equals(store.getId()))
                .findFirst();
        return row.orElseThrow(() -> new AssertionError("no row of " + store.getName()));
    }

    private static void pause() {
        try {
            Thread.sleep(POLL_INTERVAL.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while waiting for a migration job", e);
        }
    }

    private CheckResult check(StoreInfo store) {
        Catalog catalog = getCatalog();
        List<ResourceInfo> resources = catalog.getResourcesByStore(store, ResourceInfo.class);
        MigrationPlan plan = migration.translate(store, resources);
        return migration.verify(store, resources, plan, catalog);
    }

    private StoreMigrator migrator() {
        return new StoreMigrator(getCatalog(), BackupCipher.NONE, CLOCK);
    }

    /** A store as saved by the community module for the HTTP range reader: a GeoTIFF store without settings entry. */
    private CoverageStoreInfo addCommunityStore(String fileName) {
        Catalog catalog = getCatalog();
        CoverageStoreInfo store = catalog.getFactory().createCoverageStore();
        store.setName(STORE);
        store.setWorkspace(catalog.getDefaultWorkspace());
        store.setType("GeoTIFF");
        store.setEnabled(true);
        store.setURL("cog://" + server.urlOf(fileName));
        catalog.add(store);
        return catalog.getCoverageStore(store.getId());
    }

    /** The coverage of the sample and its layer, with the bounds and bands of the sample and the given CRS. */
    private CoverageInfo addCoverage(CoverageStoreInfo store, CoordinateReferenceSystem nativeCrs) {
        Catalog catalog = getCatalog();
        CatalogFactory factory = catalog.getFactory();
        NamespaceInfo namespace =
                catalog.getNamespaceByPrefix(store.getWorkspace().getName());
        CoverageInfo coverage = factory.createCoverage();
        coverage.setName(COVERAGE);
        coverage.setNativeName(COVERAGE);
        coverage.setNativeCoverageName(COVERAGE);
        coverage.setNativeFormat("GeoTIFF");
        coverage.setStore(store);
        coverage.setNamespace(namespace);
        coverage.setEnabled(true);
        coverage.setNativeCRS(nativeCrs);
        coverage.setSRS(CRS.toSRS(nativeCrs));
        coverage.setNativeBoundingBox(sample.referencedBounds());
        coverage.setLatLonBoundingBox(sample.latLonBounds());
        coverage.getDimensions().addAll(dimensions(factory, sample.bands()));
        catalog.add(coverage);
        LayerInfo layer = factory.createLayer();
        layer.setResource(coverage);
        layer.setDefaultStyle(catalog.getStyleByName(StyleInfo.DEFAULT_RASTER));
        catalog.add(layer);
        return catalog.getCoverage(coverage.getId());
    }

    private static List<CoverageDimensionInfo> dimensions(CatalogFactory factory, int bands) {
        List<CoverageDimensionInfo> dimensions = new ArrayList<>();
        for (int band = 1; band <= bands; band++) {
            CoverageDimensionInfo dimension = factory.createCoverageDimension();
            dimension.setName("BAND_" + band);
            dimensions.add(dimension);
        }
        return dimensions;
    }

    /**
     * The CRS, bounds and band count of a fixture, read by the reader of the plugin from the file.
     *
     * @param crs the CRS of the fixture
     * @param bounds the bounds of the fixture in its CRS
     * @param bands the number of bands of the fixture
     */
    private record FixtureFacts(CoordinateReferenceSystem crs, GeneralBounds bounds, int bands) {

        static FixtureFacts of(Path file) throws IOException {
            CogSource source = new CogSource(file.toUri().toString(), new Properties());
            CogGridCoverage2DReader reader = new CogGridCoverage2DReader(source);
            try {
                int bands = reader.getImageLayout().getSampleModel(null).getNumBands();
                return new FixtureFacts(reader.getCoordinateReferenceSystem(), reader.getOriginalEnvelope(), bands);
            } finally {
                reader.dispose();
            }
        }

        ReferencedEnvelope referencedBounds() {
            return ReferencedEnvelope.reference(bounds);
        }

        ReferencedEnvelope latLonBounds() {
            try {
                return referencedBounds().transform(DefaultGeographicCRS.WGS84, true);
            } catch (Exception e) {
                throw new IllegalStateException("cannot transform the bounds of the fixture to WGS84", e);
            }
        }
    }

    /**
     * A local HTTP server of fixture files. It answers HEAD requests, and a Range request with the first range asked,
     * as a 206 with its Content-Range. It counts the requests it receives.
     */
    private static final class FixtureServer {

        private static final String RANGE_UNIT = "bytes=";

        /** The server bound to a free port of the loopback interface. */
        private final HttpServer http;

        /** The content of the files by name. */
        private final Map<String, byte[]> files;

        /** The number of requests received. */
        private final AtomicInteger requests = new AtomicInteger();

        private FixtureServer(HttpServer http, Map<String, byte[]> files) {
            this.http = http;
            this.files = files;
        }

        static FixtureServer serving(Map<String, Path> paths) throws IOException {
            Map<String, byte[]> files = new HashMap<>();
            for (Map.Entry<String, Path> path : paths.entrySet()) {
                files.put(path.getKey(), Files.readAllBytes(path.getValue()));
            }
            HttpServer http = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            FixtureServer server = new FixtureServer(http, Map.copyOf(files));
            http.createContext("/", server::answer);
            http.start();
            return server;
        }

        String urlOf(String fileName) {
            return "http://localhost:" + http.getAddress().getPort() + "/" + fileName;
        }

        int requests() {
            return requests.get();
        }

        void stop() {
            http.stop(0);
        }

        private void answer(HttpExchange exchange) throws IOException {
            requests.incrementAndGet();
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                byte[] content = files.get(path.substring(1));
                if (content == null) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                answerWith(exchange, content);
            }
        }

        private static void answerWith(HttpExchange exchange, byte[] content) throws IOException {
            Headers headers = exchange.getResponseHeaders();
            headers.set("Accept-Ranges", "bytes");
            headers.set("Content-Type", "image/tiff");
            if ("HEAD".equals(exchange.getRequestMethod())) {
                headers.set("Content-Length", String.valueOf(content.length));
                exchange.sendResponseHeaders(200, -1);
                return;
            }
            String range = exchange.getRequestHeaders().getFirst("Range");
            if (range == null) {
                send(exchange, 200, content, 0, content.length);
                return;
            }
            answerRange(exchange, content, range);
        }

        /** Answers the first range of the header. */
        private static void answerRange(HttpExchange exchange, byte[] content, String range) throws IOException {
            String firstRange =
                    range.substring(RANGE_UNIT.length()).split(",")[0].trim();
            int dash = firstRange.indexOf('-');
            int length = content.length;
            int start = Integer.parseInt(firstRange.substring(0, dash));
            String endText = firstRange.substring(dash + 1);
            int end = endText.isEmpty() ? length - 1 : Math.min(Integer.parseInt(endText), length - 1);
            if (start >= length) {
                exchange.getResponseHeaders().set("Content-Range", "bytes */" + length);
                exchange.sendResponseHeaders(416, -1);
                return;
            }
            exchange.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + length);
            send(exchange, 206, content, start, end - start + 1);
        }

        private static void send(HttpExchange exchange, int status, byte[] content, int offset, int length)
                throws IOException {
            exchange.sendResponseHeaders(status, length);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write(content, offset, length);
            }
        }
    }
}
