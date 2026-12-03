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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

/** Holds the packed keys of a listing: each key is found again by its coverage name, and nothing else is. */
class PackedKeysTest {

    @Test
    void eachKeyIsFoundByItsCoverageName() {
        List<String> keys = List.of("b.tif", "a/b.TIF", "v1.2/dem.tif", "a.tiff", "my scene.tif", "caf\u00e9/x.tif");

        PackedKeys packed = PackedKeys.of(inNameOrder(keys));

        for (String key : keys) {
            String name = CoverageNames.nameOfKey(key).orElseThrow();
            assertThat(packed.keyOf(name)).as("the key of %s", name).contains(key);
        }
    }

    @Test
    void aNameOutsideTheListingHasNoKey() {
        List<String> keys = List.of("b.tif", "d.tif");

        PackedKeys packed = PackedKeys.of(inNameOrder(keys));

        assertThat(packed.keyOf("a")).isEmpty();
        assertThat(packed.keyOf("c")).isEmpty();
        assertThat(packed.keyOf("e")).isEmpty();
        assertThat(packed.keyOf("")).isEmpty();
    }

    @Test
    void anEmptyListingHasNoKeys() {
        PackedKeys packed = PackedKeys.of(List.of());

        assertThat(packed.keyOf("a")).isEmpty();
        assertThat(packed.keyOf("")).isEmpty();
    }

    /** The keys in natural order of their coverage names, as handed over by a listing. */
    private static List<String> inNameOrder(List<String> keys) {
        TreeMap<String, String> byName = new TreeMap<>();
        for (String key : keys) {
            String name = CoverageNames.nameOfKey(key).orElseThrow();
            byName.put(name, key);
        }
        return new ArrayList<>(byName.values());
    }
}
