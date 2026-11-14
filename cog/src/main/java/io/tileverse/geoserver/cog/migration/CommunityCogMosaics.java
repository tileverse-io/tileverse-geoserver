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

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import org.geoserver.catalog.Catalog;
import org.geoserver.catalog.CoverageStoreInfo;
import org.geoserver.catalog.ResourceInfo;
import org.geoserver.catalog.StoreInfo;
import org.geoserver.platform.GeoServerResourceLoader;
import org.geoserver.platform.resource.Resource;
import org.geotools.util.logging.Logging;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;

import io.tileverse.geoserver.web.storage.migration.CheckResult;
import io.tileverse.geoserver.web.storage.migration.MigrationNote;
import io.tileverse.geoserver.web.storage.migration.MigrationPlan;
import io.tileverse.geoserver.web.storage.migration.StoreMigration;

/**
 * Lists the image mosaics of COG granules as stores that cannot be migrated yet. GeoServer keeps such a mosaic as an
 * ImageMosaic store; only the files of its folder tell that its granules are COGs. The page shows these stores to the
 * administrator, without a check.
 */
public final class CommunityCogMosaics implements StoreMigration {

    public static final String ID = "community-cog-mosaic";

    private static final Logger LOGGER = Logging.getLogger(CommunityCogMosaics.class);

    private static final String KIND_LABEL_KEY = "CogMosaicMigration.kind";
    private static final String NOT_YET = "CogMosaicMigration.notYet";

    private static final String MOSAIC_TYPE = "ImageMosaic";
    private static final String PROPERTIES_SUFFIX = ".properties";
    private static final String INDEXER_XML = "indexer.xml";
    private static final String COG_KEY = "Cog";

    /** A URL scheme of two characters or more: a one-letter prefix is a Windows drive. */
    private static final Pattern SCHEME = Pattern.compile("([a-zA-Z][a-zA-Z0-9+.-]+):");

    /** Bounds the remembered answers, far above the number of mosaics of a catalog. */
    private static final long REMEMBERED_STORES = 10_000;

    /** How long an answer is remembered: an administrator may add an indexer file to the folder of a mosaic. */
    private static final Duration REMEMBERED_FOR = Duration.ofMinutes(5);

    /** Resolves the store URLs against the data directory. */
    private final GeoServerResourceLoader resourceLoader;

    /**
     * Whether a mosaic reads COG granules, by store id and URL. The page lists the stores every two seconds while jobs
     * run, and the granules of a mosaic keep their format.
     */
    private final Cache<StoreLocation, Boolean> answers;

    public CommunityCogMosaics(GeoServerResourceLoader resourceLoader) {
        this(resourceLoader, Ticker.systemTicker());
    }

    /** Reads the time of the remembered answers from the ticker, for tests. */
    CommunityCogMosaics(GeoServerResourceLoader resourceLoader, Ticker ticker) {
        this.resourceLoader = Objects.requireNonNull(resourceLoader, "resourceLoader");
        this.answers = Caffeine.newBuilder()
                .maximumSize(REMEMBERED_STORES)
                .expireAfterWrite(REMEMBERED_FOR)
                .ticker(ticker)
                .build();
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String kindLabelKey() {
        return KIND_LABEL_KEY;
    }

    @Override
    public List<StoreInfo> recognize(Catalog catalog) {
        List<CoverageStoreInfo> stores = catalog.getCoverageStores();
        return stores.stream()
                .filter(this::isCogMosaic)
                .map(StoreInfo.class::cast)
                .toList();
    }

    @Override
    public Optional<MigrationNote> notMigratable(StoreInfo store) {
        return Optional.of(notYet());
    }

    @Override
    public MigrationPlan translate(StoreInfo store, List<ResourceInfo> resources) {
        MigrationPlan.Builder plan = MigrationPlan.to(store.getType());
        return plan.note(notYet()).build();
    }

    @Override
    public CheckResult verify(StoreInfo store, List<ResourceInfo> resources, MigrationPlan plan, Catalog catalog) {
        return new CheckResult(plan, List.of(), List.of());
    }

    @Override
    public Optional<String> location(StoreInfo store) {
        if (!(store instanceof CoverageStoreInfo coverageStore)) {
            return Optional.empty();
        }
        return Optional.ofNullable(coverageStore.getURL());
    }

    private static MigrationNote notYet() {
        return MigrationNote.blocker(NOT_YET);
    }

    private boolean isCogMosaic(CoverageStoreInfo store) {
        String url = store.getURL();
        boolean isMosaic = MOSAIC_TYPE.equalsIgnoreCase(store.getType());
        if (!isMosaic || url == null) {
            return false;
        }
        StoreLocation location = new StoreLocation(store.getId(), url);
        return rememberedAnswer(location);
    }

    /**
     * Reads the folder outside the cache: the cache would read it under a lock of its map. Two requests may read the
     * same folder at once, and both find the same answer.
     */
    private boolean rememberedAnswer(StoreLocation location) {
        Boolean remembered = answers.getIfPresent(location);
        if (remembered != null) {
            return remembered;
        }
        boolean answer = readsCogGranules(location.url());
        answers.put(location, answer);
        return answer;
    }

    /** An unreadable folder answers no: reading a mosaic folder must never fail the listing of the page. */
    private boolean readsCogGranules(String url) {
        try {
            Optional<Resource> folder = localFolder(url);
            return folder.isPresent() && declaresCog(folder.get());
        } catch (IOException | XMLStreamException | RuntimeException e) {
            LOGGER.log(Level.FINE, e, () -> "Cannot read the mosaic folder of " + url);
            return false;
        }
    }

    /** The folder of a local mosaic. A URL naming a properties file means the folder of that file. */
    private Optional<Resource> localFolder(String url) {
        if (isRemote(url)) {
            return Optional.empty();
        }
        Resource location = resourceLoader.fromURL(url);
        if (location == null) {
            return Optional.empty();
        }
        Resource folder = location.name().endsWith(PROPERTIES_SUFFIX) ? location.parent() : location;
        boolean isFolder = folder != null && folder.getType() == Resource.Type.DIRECTORY;
        return isFolder ? Optional.of(folder) : Optional.empty();
    }

    private static boolean isRemote(String url) {
        Matcher scheme = SCHEME.matcher(url);
        return scheme.lookingAt() && !"file".equalsIgnoreCase(scheme.group(1));
    }

    /** Reads the indexer files and the properties files of the folder, not its subfolders. */
    static boolean declaresCog(Resource folder) throws IOException, XMLStreamException {
        List<Resource> children = folder.list();
        for (Resource child : children) {
            if (mayDeclareCog(child) && fileDeclaresCog(child)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Looks at the name before the type: a folder may hold tens of thousands of granules, and the type of each one
     * costs a call to the file system.
     */
    private static boolean mayDeclareCog(Resource child) {
        String name = child.name();
        boolean indexName = INDEXER_XML.equals(name) || name.endsWith(PROPERTIES_SUFFIX);
        return indexName && child.getType() == Resource.Type.RESOURCE;
    }

    private static boolean fileDeclaresCog(Resource file) throws IOException, XMLStreamException {
        String name = file.name();
        if (INDEXER_XML.equals(name)) {
            return indexerXmlDeclaresCog(file);
        }
        if (name.endsWith(PROPERTIES_SUFFIX)) {
            return propertiesDeclareCog(file);
        }
        return false;
    }

    private static boolean propertiesDeclareCog(Resource file) throws IOException {
        Properties properties = new Properties();
        try (InputStream in = file.in()) {
            properties.load(in);
        }
        return isTrue(properties.getProperty(COG_KEY));
    }

    /** Looks for a {@code <parameter name="Cog" value="true"/>} element. */
    private static boolean indexerXmlDeclaresCog(Resource file) throws IOException, XMLStreamException {
        try (InputStream in = file.in()) {
            XMLStreamReader reader = secureXmlFactory().createXMLStreamReader(in);
            try {
                return hasCogParameter(reader);
            } finally {
                reader.close();
            }
        }
    }

    private static boolean hasCogParameter(XMLStreamReader reader) throws XMLStreamException {
        while (reader.hasNext()) {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT && isCogParameter(reader)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isCogParameter(XMLStreamReader element) {
        boolean isParameter = "parameter".equals(element.getLocalName());
        boolean namedCog = COG_KEY.equals(element.getAttributeValue(null, "name"));
        return isParameter && namedCog && isTrue(element.getAttributeValue(null, "value"));
    }

    /** A parser of the indexer file must not read DTDs or external entities named by the file. */
    private static XMLInputFactory secureXmlFactory() {
        XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        return factory;
    }

    /** Reads a flag as the image mosaic reader does: "true" in any case, surrounding spaces ignored. */
    private static boolean isTrue(String value) {
        return value != null && Boolean.parseBoolean(value.trim());
    }

    /** The key of a remembered answer: a change of the store URL reads the folder again. */
    private record StoreLocation(String storeId, String url) {}
}
