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
package io.tileverse.geotools.cog;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.util.HashMap;
import java.util.Objects;
import java.util.Properties;

import org.geotools.api.coverage.grid.GridCoverageWriter;
import org.geotools.api.data.DataSourceException;
import org.geotools.coverage.grid.io.AbstractGridCoverage2DReader;
import org.geotools.coverage.grid.io.AbstractGridFormat;
import org.geotools.coverage.grid.io.imageio.GeoToolsWriteParams;
import org.geotools.parameter.DefaultParameterDescriptorGroup;
import org.geotools.parameter.ParameterGroup;
import org.geotools.util.factory.Hints;

import io.tileverse.storage.Storage;
import io.tileverse.storage.StorageConfig;
import io.tileverse.storage.StorageFactory;

import io.tileverse.cog.collection.CogLocation;

/**
 * The COG coverage store format: its name and description, the read parameters honored by
 * {@link CogGridCoverage2DReader}, and how to recognize and open one Cloud Optimized GeoTIFF, or the COGs of a
 * directory or glob as the coverages of one store.
 *
 * <p>Read only: every writing method throws {@link UnsupportedOperationException}.
 */
public final class CogFormat extends AbstractGridFormat {

    /** Creates the format with its name, description and read parameters. */
    public CogFormat() {
        writeParameters = null;
        mInfo = new HashMap<>();
        mInfo.put("name", "COG");
        mInfo.put("description", "Cloud Optimized GeoTIFF (tileverse-storage backed)");
        mInfo.put("vendor", "Tileverse.io");
        mInfo.put("version", "1.0");
        mInfo.put("docURL", "https://tileverse.io");
        readParameters = new ParameterGroup(new DefaultParameterDescriptorGroup(
                mInfo,
                READ_GRIDGEOMETRY2D,
                INPUT_TRANSPARENT_COLOR,
                OVERVIEW_POLICY,
                SUGGESTED_TILE_SIZE,
                RESCALE_PIXELS,
                BANDS));
    }

    /**
     * Whether this format can open the object named by {@code source}, decided without reading it. A {@link CogSource}
     * always qualifies. A {@link File}, or a {@link URI} or {@link String} with no scheme or a file or HTTP(S) scheme,
     * qualifies by a {@code .tif} or {@code .tiff} extension. Any other scheme qualifies when tileverse-storage has a
     * backend for it. A directory or glob string qualifies by the same rules as a string naming one object.
     *
     * <p>HTTP(S) locations are judged by extension because the provider registry may send a HEAD request to tell
     * candidate backends apart, and this method must never reach the network.
     *
     * @param source the object to test
     * @param hints ignored
     * @return true if {@link #getReader(Object)} could be asked to open {@code source}
     */
    @Override
    public boolean accepts(Object source, Hints hints) {
        if (source instanceof CogSource) {
            return true;
        }
        if (source instanceof File file) {
            return CogLocation.hasTiffExtension(file.getName());
        }
        if (source instanceof URI uri) {
            return acceptsLocation(uri.toString());
        }
        if (source instanceof String location) {
            return acceptsLocation(location);
        }
        return false;
    }

    /**
     * Opens {@code source} with longitude first axis order, the default of {@code GeoTiffReader(Object)}.
     *
     * @param source the {@link CogSource} to open
     * @return a reader, or null if {@code source} is not a {@link CogSource}
     * @throws UncheckedIOException if {@code source} cannot be opened, with the reason in its message
     */
    @Override
    public AbstractGridCoverage2DReader getReader(Object source) {
        return getReader(source, null);
    }

    /**
     * Opens {@code source} with {@code hints}: a {@link CogGridCoverage2DReader} for a URL naming one object, a
     * {@link CogCollectionGridCoverage2DReader} for a directory or glob. {@link CogLocation} classifies the URL; a
     * {@link CogLocation.Probed} location is resolved with one metadata request: the object of that name when it
     * exists, the directory of that name otherwise.
     *
     * <p>A {@link CogSource} failing to open throws instead of returning null: GeoServer replaces a null reader with a
     * message saying nothing about the cause, and shows the message of an exception as is.
     *
     * @param source the {@link CogSource} to open
     * @param hints the hints to open with; null means {@link Hints#FORCE_LONGITUDE_FIRST_AXIS_ORDER}
     * @return a reader, or null if {@code source} is not a {@link CogSource}
     * @throws UncheckedIOException if {@code source} cannot be opened, with the reason in its message
     */
    @Override
    public AbstractGridCoverage2DReader getReader(Object source, Hints hints) {
        if (!(source instanceof CogSource cogSource)) {
            return null;
        }
        try {
            return openReader(cogSource, effectiveHints(hints));
        } catch (IOException e) {
            throw new UncheckedIOException(e.getMessage(), e);
        }
    }

    private static AbstractGridCoverage2DReader openReader(CogSource source, Hints hints) throws IOException {
        CogLocation location = locationOf(source);
        if (location instanceof CogLocation.Collection listed) {
            NamedStorageCogCollection collection = new NamedStorageCogCollection(listed, source.storageParams());
            return new CogCollectionGridCoverage2DReader(source, collection, hints);
        }
        if (location instanceof CogLocation.Probed probed) {
            return openProbed(source, probed, hints);
        }
        return new CogGridCoverage2DReader(source, hints);
    }

    private static CogLocation locationOf(CogSource source) throws DataSourceException {
        try {
            return CogLocation.parse(source.uri(), source.storageParams());
        } catch (IllegalArgumentException e) {
            throw new DataSourceException(e.getMessage(), e);
        }
    }

    /** Opens the object at a probed location when one exists there, and the directory of that name otherwise. */
    private static AbstractGridCoverage2DReader openProbed(CogSource source, CogLocation.Probed probed, Hints hints)
            throws IOException {
        if (objectExists(probed, source.storageParams())) {
            return new CogGridCoverage2DReader(source, hints);
        }
        try {
            NamedStorageCogCollection collection =
                    new NamedStorageCogCollection(probed.asCollection(), source.storageParams());
            return new CogCollectionGridCoverage2DReader(source, collection, hints);
        } catch (IOException e) {
            throw new DataSourceException(probed.url() + " names no object, and as a directory: " + e.getMessage(), e);
        }
    }

    /** One metadata request against the parent container: the only storage access of the dispatch. */
    private static boolean objectExists(CogLocation.Probed probed, Properties storageParams)
            throws DataSourceException {
        try (Storage parent = StorageFactory.open(probed.parent(), storageParams)) {
            return parent.stat(probed.name()).isPresent();
        } catch (IOException | RuntimeException e) {
            throw new DataSourceException(
                    "cannot tell whether " + probed.url() + " is an object or a directory: " + reasonOf(e), e);
        }
    }

    private static String reasonOf(Exception failure) {
        return Objects.toString(failure.getMessage(), failure.getClass().getName());
    }

    /** Always throws {@link UnsupportedOperationException}: this format is read only. */
    @Override
    public GridCoverageWriter getWriter(Object destination) {
        throw new UnsupportedOperationException("the COG format does not support writing");
    }

    /** Always throws {@link UnsupportedOperationException}: this format is read only. */
    @Override
    public GridCoverageWriter getWriter(Object destination, Hints hints) {
        throw new UnsupportedOperationException("the COG format does not support writing");
    }

    /** Always throws {@link UnsupportedOperationException}: this format is read only. */
    @Override
    public GeoToolsWriteParams getDefaultImageIOWriteParameters() {
        throw new UnsupportedOperationException("the COG format does not support writing");
    }

    /** The caller's hints, or longitude first axis order when there are none. */
    static Hints effectiveHints(Hints hints) {
        return hints != null ? hints : new Hints(Hints.FORCE_LONGITUDE_FIRST_AXIS_ORDER, Boolean.TRUE);
    }

    private static boolean acceptsLocation(String location) {
        URI uri = tryParseUri(location);
        String scheme = uri == null ? null : uri.getScheme();
        if (uri == null || scheme == null || isFileScheme(scheme) || isHttpScheme(scheme)) {
            return CogLocation.hasTiffExtension(location);
        }
        return knownToProviderRegistry(uri);
    }

    private static URI tryParseUri(String location) {
        try {
            return URI.create(location);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean isFileScheme(String scheme) {
        return "file".equalsIgnoreCase(scheme);
    }

    private static boolean isHttpScheme(String scheme) {
        return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
    }

    private static boolean knownToProviderRegistry(URI uri) {
        try {
            StorageFactory.findProvider(new StorageConfig(uri));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
