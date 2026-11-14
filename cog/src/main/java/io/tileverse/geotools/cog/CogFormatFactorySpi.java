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

import java.awt.RenderingHints;
import java.util.Collections;
import java.util.Map;

import org.geotools.coverage.grid.io.AbstractGridFormat;
import org.geotools.coverage.grid.io.GridFormatFactorySpi;

/**
 * Registers {@link CogFormat} with GeoTools' {@code GridFormatFinder}.
 *
 * <p>The format is available when the imageio-ext TIFF reader and tileverse-storage are on the classpath, unless the
 * {@code tileverse.geotools.cog.disabled} system property is {@code true}, which hides it without uninstalling the
 * plugin.
 */
public class CogFormatFactorySpi implements GridFormatFactorySpi {

    private static final String DISABLED_SYS_PROP = "tileverse.geotools.cog.disabled";

    private static final String TIFF_IMAGE_READER_CLASS = "it.geosolutions.imageioimpl.plugins.tiff.TIFFImageReader";

    private static final String STORAGE_FACTORY_CLASS = "io.tileverse.storage.StorageFactory";

    /**
     * Resolved once: {@code GridFormatFinder} asks every factory for its availability on each format lookup, and a
     * class lookup through a web application class loader is not free.
     */
    private static final boolean READER_LIBRARIES_PRESENT =
            isOnTheClasspath(TIFF_IMAGE_READER_CLASS) && isOnTheClasspath(STORAGE_FACTORY_CLASS);

    public CogFormatFactorySpi() {}

    /**
     * Creates a new {@link CogFormat}.
     *
     * @return a new {@link CogFormat}
     * @throws UnsupportedOperationException if the format is not available, with the reason
     */
    @Override
    public AbstractGridFormat createFormat() {
        requireAvailable();
        return new CogFormat();
    }

    private static void requireAvailable() {
        if (isDisabled()) {
            throw new UnsupportedOperationException(
                    "the COG format is disabled by the " + DISABLED_SYS_PROP + " system property");
        }
        if (!READER_LIBRARIES_PRESENT) {
            throw new UnsupportedOperationException(
                    "the COG format requires the imageio-ext TIFF reader and the tileverse-storage provider registry");
        }
    }

    /**
     * Whether the COG format can be used.
     *
     * @return false when the {@code tileverse.geotools.cog.disabled} system property is {@code true} or a required
     *     library is missing
     */
    @Override
    public boolean isAvailable() {
        return !isDisabled() && READER_LIBRARIES_PRESENT;
    }

    private static boolean isDisabled() {
        return Boolean.getBoolean(DISABLED_SYS_PROP);
    }

    private static boolean isOnTheClasspath(String className) {
        try {
            Class.forName(className);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * This factory has no implementation hints.
     *
     * @return an empty map
     */
    @Override
    public Map<RenderingHints.Key, ?> getImplementationHints() {
        return Collections.emptyMap();
    }
}
