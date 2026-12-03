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

import java.io.Closeable;
import java.io.IOException;
import java.util.Optional;

import io.tileverse.cog.collection.CogCollection;

/**
 * A set of named Cloud Optimized GeoTIFF objects, the source read by a {@link CogCollectionGridCoverage2DReader}:
 * listed by coverage name, opened one object at a time. {@link NamedStorageCogCollection} lists a directory or glob of
 * a tileverse-storage container; a catalog of assets can implement the same operations.
 */
public interface NamedCogCollection extends Closeable {

    /**
     * Where the collection is, for messages: the container URI, or the catalog.
     *
     * @return the location
     */
    String location();

    /**
     * What is listed, as a noun phrase for messages: "the objects directly under s3://bucket/prefix/", "the objects
     * matching *.tif under s3://bucket/prefix/".
     *
     * @return the phrase
     */
    String scope();

    /**
     * Lists the objects by coverage name, up to a bound.
     *
     * @param maxEntries the most entries to examine, objects and folders alike, at least 1: on object storage the cost
     *     of a listing is a request per page of entries examined, named or not
     * @param maxNames the most coverages to name, at least 1
     * @return the objects found, and whether the listing reached the end of the collection
     * @throws IOException if the collection cannot be listed, or two examined objects map to one name
     */
    NamedCogListing list(int maxEntries, int maxNames) throws IOException;

    /**
     * Finds the object of a coverage without listing the collection. A collection with an inexact lookup also finds the
     * coverages named by its last complete {@link #list}: the reader releases the names of a listing within seconds and
     * asks here again for a name not told by its key.
     *
     * @param coverageName a coverage name
     * @return the object, or empty when none is found; empty too, with no request, for a name produced by no listing,
     *     such as an empty one or the name of a hidden object
     * @throws IOException if the collection cannot be asked
     */
    Optional<CogCollection.Item> find(String coverageName) throws IOException;

    /**
     * Whether a coverage not found by {@link #find} does not exist. True when a name tells its object, as a file name
     * in a folder does. False when a name can stand for objects not tried by {@code find}: a listing may still name
     * them, and {@code find} then resolves the names of the last complete listing.
     *
     * @return true if {@code find} is exact
     */
    boolean lookupIsExact();
}
