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

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Optional;

/**
 * The keys of a listing, found again by coverage name, in one byte array: a store of several hundred thousand objects
 * keeps them for a tenth of the memory of a map of its entries. The name of a key is derived when compared, by
 * {@link CoverageNames#nameOfKey}.
 */
final class PackedKeys {

    /** The keys as UTF-8, one after the other, in natural order of their coverage names. */
    private final byte[] bytes;

    /** The end offsets of the keys in {@link #bytes}. */
    private final int[] ends;

    private PackedKeys(byte[] bytes, int[] ends) {
        this.bytes = bytes;
        this.ends = ends;
    }

    /**
     * Packs the keys of a listing.
     *
     * @param keysInNameOrder keys with a TIFF extension and distinct coverage names, in natural order of those names
     * @return the packed keys
     */
    static PackedKeys of(Collection<String> keysInNameOrder) {
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        int[] ends = new int[keysInNameOrder.size()];
        int index = 0;
        for (String key : keysInNameOrder) {
            byte[] utf8 = key.getBytes(StandardCharsets.UTF_8);
            packed.write(utf8, 0, utf8.length);
            ends[index] = packed.size();
            index++;
        }
        return new PackedKeys(packed.toByteArray(), ends);
    }

    /**
     * The key of a coverage.
     *
     * @param coverageName a coverage name
     * @return its key, or empty when the listing named no such coverage
     */
    Optional<String> keyOf(String coverageName) {
        int low = 0;
        int high = ends.length - 1;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            String key = keyAt(middle);
            int order = nameOf(key).compareTo(coverageName);
            if (order == 0) {
                return Optional.of(key);
            }
            if (order < 0) {
                low = middle + 1;
            } else {
                high = middle - 1;
            }
        }
        return Optional.empty();
    }

    private String keyAt(int index) {
        int start = index == 0 ? 0 : ends[index - 1];
        return new String(bytes, start, ends[index] - start, StandardCharsets.UTF_8);
    }

    private static String nameOf(String key) {
        return CoverageNames.nameOfKey(key).orElseThrow(() -> new IllegalStateException(key + " has no coverage name"));
    }
}
