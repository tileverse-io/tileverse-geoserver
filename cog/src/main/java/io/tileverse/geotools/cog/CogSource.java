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

import static java.util.Objects.requireNonNull;

import java.util.OptionalInt;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import io.tileverse.cog.collection.CogLocation;

/**
 * The location of a Cloud Optimized GeoTIFF, or of a folder or glob of them, with the storage parameters to reach it
 * and, for a store of several, the store's own listing limit. The parameters are copied, keeping the source immutable.
 *
 * @param uri an absolute URI such as {@code file:...}, {@code s3://...} or {@code https://...}, or a filesystem path
 * @param storageParams the {@code storage.*} backend parameters; empty for a location needing none, such as a local
 *     file. The byte-range cache is on unless the parameters turn it off: map requests read the same ranges over and
 *     over, and the storage serves the repeats from memory. Local files have no byte-range cache whatever the setting.
 * @param listingLimit the most entries examined by a listing of this store, or empty to use the deployment's; see
 *     {@link CogListingLimit}
 */
public record CogSource(String uri, Properties storageParams, OptionalInt listingLimit) {

    private static final String CACHING_ENABLED = "storage.caching.enabled";

    /** A URL with {@code ://}, as {@code s3://bucket} and {@code file:///data}; anything else is a bare path. */
    private static final Pattern URL_SCHEME = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*://");

    public CogSource {
        requireNonNull(uri, "uri cannot be null");
        requireNonNull(storageParams, "storageParams cannot be null");
        requireNonNull(listingLimit, "listingLimit cannot be null");
        if (listingLimit.isPresent() && listingLimit.getAsInt() <= 0) {
            throw new IllegalArgumentException("listingLimit must be above zero: " + listingLimit.getAsInt());
        }
        storageParams = withCachingByDefault(copyOf(storageParams));
    }

    /**
     * A source with no listing limit of its own.
     *
     * @param uri the location
     * @param storageParams the {@code storage.*} backend parameters
     */
    public CogSource(String uri, Properties storageParams) {
        this(uri, storageParams, OptionalInt.empty());
    }

    /**
     * The coverage name: the object name without its extension. The location is read as {@link CogLocation} reads it: a
     * URL with {@code ://} without its query and fragment, a bare path as given.
     *
     * @return the coverage name
     */
    public String coverageName() {
        String objectName = lastSegmentOf(uri);
        int extensionStart = objectName.lastIndexOf('.');
        if (extensionStart > 0) {
            return objectName.substring(0, extensionStart);
        }
        return objectName;
    }

    /** The last path segment of the location; both {@code /} and a Windows {@code \\} separate segments. */
    private static String lastSegmentOf(String location) {
        String path = URL_SCHEME.matcher(location).find() ? withoutQueryAndFragment(location) : location;
        int lastSeparator = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return path.substring(lastSeparator + 1);
    }

    /** They start at the first {@code ?} or {@code #}: a presigned URL's signature is no part of the object name. */
    private static String withoutQueryAndFragment(String url) {
        for (int index = 0; index < url.length(); index++) {
            char character = url.charAt(index);
            if (character == '?' || character == '#') {
                return url.substring(0, index);
            }
        }
        return url;
    }

    /**
     * Names the location and the storage parameters, never their values: a parameter may hold a secret, and
     * {@code AbstractGridCoverage2DReader.getInfo()} copies this string into the description of a reader.
     *
     * @return the location and the sorted parameter names
     */
    @Override
    public String toString() {
        Set<String> parameterNames = new TreeSet<>(storageParams.stringPropertyNames());
        return "CogSource[uri=" + uri + ", storageParams=" + parameterNames + "]";
    }

    private static Properties withCachingByDefault(Properties storageParams) {
        storageParams.putIfAbsent(CACHING_ENABLED, Boolean.TRUE.toString());
        return storageParams;
    }

    private static Properties copyOf(Properties storageParams) {
        Properties copy = new Properties();
        for (String name : storageParams.stringPropertyNames()) {
            copy.setProperty(name, storageParams.getProperty(name));
        }
        return copy;
    }
}
