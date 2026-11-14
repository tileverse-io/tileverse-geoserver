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

import java.net.URI;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;

import org.geotools.api.data.DataSourceException;

import io.tileverse.cog.collection.CogCollection;

/**
 * The coverage names of a listed container: one per object with a TIFF extension, the key relative to the container
 * with the extension dropped and {@code /} replaced by {@code .}. A {@code /} in a published name splits GeoServer's
 * REST paths and nests the coverage's folder in the data directory, and the default published name is the native one.
 */
final class CoverageNames {

    /**
     * Longest first: {@code .tiff} ends with {@code iff}, never with {@code .tif}, but the order keeps that obvious.
     */
    private static final List<String> TIFF_EXTENSIONS = List.of(".tiff", ".tif");

    /**
     * The extension spellings tried by a lookup by name, the common ones first. A listing accepts the extension in
     * upper, lower or mixed case; a lookup tries these four.
     */
    static final List<String> LOOKUP_EXTENSIONS = List.of(".tif", ".tiff", ".TIF", ".TIFF");

    private CoverageNames() {}

    /**
     * Names the objects of a listing.
     *
     * @param objects the listed objects, each identified by its key relative to the container, with a TIFF extension
     * @param container the listed container, for messages
     * @return the objects in natural order of coverage name
     * @throws DataSourceException if two objects map to one name
     */
    static SortedMap<String, CogCollection.Item> byName(Collection<CogCollection.Item> objects, URI container)
            throws DataSourceException {
        SortedMap<String, CogCollection.Item> byName = new TreeMap<>();
        for (CogCollection.Item object : objects) {
            String name = nameOfListed(object.id());
            CogCollection.Item other = byName.putIfAbsent(name, object);
            if (other != null) {
                throw new DataSourceException(other.id() + " and " + object.id() + " under " + container
                        + " both map to the coverage name " + name + "; rename one or narrow the store URL");
            }
        }
        return byName;
    }

    private static String nameOfListed(String key) {
        return nameOfKey(key).orElseThrow(() -> new IllegalStateException(key + " has no coverage name"));
    }

    /**
     * The coverage name of a key.
     *
     * @param key a key relative to the container
     * @return the name, or empty for a key without a TIFF extension
     */
    static Optional<String> nameOfKey(String key) {
        return tiffExtensionOf(key).map(extension -> nameOf(key, extension));
    }

    private static String nameOf(String key, String extension) {
        String withoutExtension = key.substring(0, key.length() - extension.length());
        return withoutExtension.replace('/', '.');
    }

    private static Optional<String> tiffExtensionOf(String key) {
        String lowerCased = key.toLowerCase(Locale.ROOT);
        return TIFF_EXTENSIONS.stream().filter(lowerCased::endsWith).findFirst();
    }
}
