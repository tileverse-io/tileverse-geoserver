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

import java.io.Serializable;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Properties;

import org.geoserver.catalog.CoverageInfo;
import org.geoserver.catalog.CoverageReaderInputObjectConverter;
import org.geoserver.catalog.CoverageStoreInfo;
import org.geoserver.platform.ExtensionPriority;
import org.geotools.util.factory.Hints;

import io.tileverse.geotools.cog.CogFormat;
import io.tileverse.geotools.cog.CogListingLimit;
import io.tileverse.geotools.cog.CogSource;

/**
 * Resolves the {@link CogSource} opened by a {@link CogFormat} reader: the store location paired with the
 * {@code storage.*} parameters and the listing limit of the store. Only the {@code convert} form receiving the
 * {@link CoverageStoreInfo} can recognize a COG store.
 *
 * <p>Runs at {@link ExtensionPriority#HIGHEST} because GeoServer uses the first converter that answers, and its
 * built-in {@code CoverageReaderFileConverter} claims any {@code file:} location regardless of store type. Answering
 * only for stores of type {@code COG} keeps this converter from taking the location of any other store.
 */
public class CogCoverageReaderInputObjectConverter
        implements CoverageReaderInputObjectConverter<CogSource>, ExtensionPriority {

    private static final String COG_STORE_TYPE = "COG";
    private static final String STORAGE_PARAM_PREFIX = "storage.";

    /** Never resolves: without the {@link CoverageStoreInfo}, a COG location cannot be recognized. */
    @Override
    public Optional<CogSource> convert(Object input, CoverageInfo coverageInfo, Hints hints) {
        return Optional.empty();
    }

    @Override
    public Optional<CogSource> convert(
            Object input, CoverageInfo coverageInfo, CoverageStoreInfo coverageStoreInfo, Hints hints) {
        if (coverageStoreInfo == null || !COG_STORE_TYPE.equals(coverageStoreInfo.getType())) {
            return Optional.empty();
        }
        Map<String, Serializable> connectionParameters = coverageStoreInfo.getConnectionParameters();
        Properties storageParams = storageParams(connectionParameters);
        OptionalInt listingLimit = listingLimit(connectionParameters);
        return Optional.of(new CogSource(String.valueOf(input), storageParams, listingLimit));
    }

    @Override
    public int getPriority() {
        return ExtensionPriority.HIGHEST;
    }

    /**
     * The {@code storage.*} connection parameters as Strings, the only form parsed by tileverse-storage. The migration
     * of community stores opens its translated stores with the same parameters.
     */
    public static Properties storageParams(Map<String, ? extends Serializable> connectionParameters) {
        Properties storageParams = new Properties();
        if (connectionParameters == null) {
            return storageParams;
        }
        connectionParameters.forEach((key, value) -> putIfStorageParam(storageParams, key, value));
        return storageParams;
    }

    private static void putIfStorageParam(Properties storageParams, String key, Serializable value) {
        if (key.startsWith(STORAGE_PARAM_PREFIX) && value != null) {
            storageParams.setProperty(key, String.valueOf(value));
        }
    }

    /** The store's own listing limit. A bad value fails here because GeoServer shows this failure in the store page. */
    private static OptionalInt listingLimit(Map<String, Serializable> connectionParameters) {
        if (connectionParameters == null) {
            return OptionalInt.empty();
        }
        Serializable stored = connectionParameters.get(CogListingLimit.STORE_PARAMETER);
        return CogListingLimit.parseStoreParameter(stored);
    }
}
