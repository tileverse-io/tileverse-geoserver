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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;
import java.util.SortedMap;
import java.util.stream.Stream;

import org.geotools.api.data.DataSourceException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import io.tileverse.storage.RangeReader;

import io.tileverse.cog.Fixtures;
import io.tileverse.cog.collection.CogCollection;
import io.tileverse.cog.collection.CogLocation;
import io.tileverse.cog.collection.FixtureFolder;

/**
 * Holds {@link NamedStorageCogCollection} over a folder of fixture copies standing in for a bucket: how a listing names
 * its objects, how a coverage name is looked up, and how failures read. The listing itself, with its bounds, its
 * filters and its folders, is held by the tests of the tileverse collection.
 */
class NamedStorageCogCollectionTest {

    @TempDir
    Path folder;

    private NamedStorageCogCollection collection;

    @AfterEach
    void closeCollection() throws IOException {
        if (collection != null) {
            collection.close();
        }
    }

    @Test
    void aDirectoryListsItsTopLevelTiffsInNaturalOrder() throws IOException {
        FixtureFolder.put(folder, "b.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "A.TIF", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "nested/c.tif", Fixtures.COG_DEFLATE);
        Files.writeString(folder.resolve("notes.txt"), "not a raster");
        Files.createDirectories(folder.resolve("folder.tif"));

        SortedMap<String, CogCollection.Item> objects = listAll(directoryUrl());

        assertThat(objects.keySet()).containsExactly("A", "b");
    }

    @Test
    void aRecursiveGlobListsNestedTiffsWithDottedNamesAndMatchesCaseAsWritten() throws IOException {
        FixtureFolder.put(folder, "b.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "A.TIF", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "nested/deep/c.tif", Fixtures.COG_DEFLATE);

        SortedMap<String, CogCollection.Item> objects = listAll(globUrl("**/*.tif"));

        assertThat(objects.keySet()).containsExactly("b", "nested.deep.c");
    }

    @Test
    void twoKeysMappingToOneNameFailTheListingNamingBoth() throws IOException {
        FixtureFolder.put(folder, "a/b.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "a.b.tif", Fixtures.COG_DEFLATE);
        open(globUrl("**/*.tif"));

        assertThatThrownBy(() -> collection.list(Integer.MAX_VALUE, Integer.MAX_VALUE))
                .isInstanceOf(DataSourceException.class)
                .hasMessageContaining("a/b.tif")
                .hasMessageContaining("a.b.tif")
                .hasMessageContaining("both map to the coverage name a.b; rename one");
    }

    @Test
    void aMissingDirectoryFailsConstruction() {
        String url = folder.resolve("missing").toUri() + "/";

        assertThatThrownBy(() -> open(url))
                .isInstanceOf(DataSourceException.class)
                .hasMessageStartingWith("cannot open ")
                .hasMessageContaining("missing");
    }

    @Test
    void aListingFailureNamesTheScope() throws IOException {
        FixtureFolder.put(folder, "scene.tif", Fixtures.COG_DEFLATE);
        open(globUrl("**/*.tif"));
        // A closed storage fails the listing, as a storage outage would.
        collection.close();

        assertThatThrownBy(() -> collection.list(Integer.MAX_VALUE, Integer.MAX_VALUE))
                .isInstanceOf(DataSourceException.class)
                .hasMessageStartingWith("cannot list the objects matching **/*.tif under " + folder.toUri() + ": ");
    }

    // The grammar passes the .. segment of a glob through; the store refuses it when it opens, before any listing.
    @Test
    void anInvalidGlobFailsConstruction() {
        String url = globUrl("*/../*.tif");

        assertThatThrownBy(() -> open(url))
                .isInstanceOf(DataSourceException.class)
                .hasMessageStartingWith("cannot open ")
                .hasMessageContaining("*/../*.tif");
    }

    @Test
    void theNameLimitStopsTheListingEarly() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "b.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "c.tif", Fixtures.COG_DEFLATE);

        NamedCogListing listing = open(directoryUrl()).list(Integer.MAX_VALUE, 2);

        assertThat(listing.byName()).hasSize(2);
        assertThat(listing.complete()).isFalse();
    }

    static Stream<String> lookedUpSpellings() {
        return Stream.of("scene.tif", "scene.tiff", "scene.TIF", "scene.TIFF");
    }

    @ParameterizedTest
    @MethodSource("lookedUpSpellings")
    void aFolderFindsACoverageUnderEachCommonSpellingOfItsExtension(String key) throws IOException {
        Path file = FixtureFolder.put(folder, key, Fixtures.COG_DEFLATE);

        Optional<CogCollection.Item> found = open(directoryUrl()).find("scene");

        assertThat(found).isPresent();
        CogCollection.Item object = found.get();
        try (RangeReader reader = object.open()) {
            assertThat(reader.size()).hasValue(Files.size(file));
        }
    }

    @Test
    void inAFolderTheTifSpellingWinsOverTiff() throws IOException {
        Path tif = FixtureFolder.put(folder, "x.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "x.tiff", Fixtures.COG_LZW);

        Optional<CogCollection.Item> found = open(directoryUrl()).find("x");

        CogCollection.Item object = found.get();
        assertThat(object.uri()).isEqualTo(folder.toUri() + "x.tif");
        try (RangeReader reader = object.open()) {
            assertThat(reader.size()).hasValue(Files.size(tif));
        }
    }

    @Test
    void aFolderLooksUpANameWithADotAsWritten() throws IOException {
        FixtureFolder.put(folder, "scene.v2.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "scene/v2.tif", Fixtures.COG_LZW);

        Optional<CogCollection.Item> found = open(directoryUrl()).find("scene.v2");

        CogCollection.Item object = found.get();
        assertThat(object.uri()).isEqualTo(folder.toUri() + "scene.v2.tif");
    }

    @Test
    void aGlobFindsANestedKeyReadingDotsAsSlashes() throws IOException {
        FixtureFolder.put(folder, "2024/9/scene.tif", Fixtures.COG_DEFLATE);

        Optional<CogCollection.Item> found = open(globUrl("**/*.tif")).find("2024.9.scene");

        CogCollection.Item object = found.get();
        assertThat(object.uri()).isEqualTo(folder.toUri() + "2024/9/scene.tif");
    }

    @Test
    void aGlobFindsATopLevelKeyWithADotAsWritten() throws IOException {
        FixtureFolder.put(folder, "scene.v2.tif", Fixtures.COG_DEFLATE);

        Optional<CogCollection.Item> found = open(globUrl("**/*.tif")).find("scene.v2");

        CogCollection.Item object = found.get();
        assertThat(object.uri()).isEqualTo(folder.toUri() + "scene.v2.tif");
    }

    @Test
    void underAGlobTheNameWithDotsReadAsSlashesWinsOverTheNameAsWritten() throws IOException {
        FixtureFolder.put(folder, "scene/v2.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "scene.v2.tif", Fixtures.COG_LZW);

        Optional<CogCollection.Item> found = open(globUrl("**/*.tif")).find("scene.v2");

        CogCollection.Item object = found.get();
        assertThat(object.uri()).isEqualTo(folder.toUri() + "scene/v2.tif");
    }

    @Test
    void aGlobSkipsAKeyOutsideItsPattern() throws IOException {
        FixtureFolder.put(folder, "other/scene.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "2024-a/scene.tif", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection glob = open(globUrl("2024-*/*.tif"));

        Optional<CogCollection.Item> outsideThePattern = glob.find("other.scene");
        Optional<CogCollection.Item> matchingThePattern = glob.find("2024-a.scene");

        assertThat(outsideThePattern).isEmpty();
        assertThat(matchingThePattern).isPresent();
    }

    @Test
    void aGlobFindsAKeyWithADotOfItsOwnOnceACompleteListingSawIt() throws IOException {
        FixtureFolder.put(folder, "v1.2/dem.tif", Fixtures.COG_DEFLATE);
        open(globUrl("**/*.tif"));

        Optional<CogCollection.Item> beforeAListing = collection.find("v1.2.dem");
        assertThat(beforeAListing).as("before a listing").isEmpty();

        collection.list(Integer.MAX_VALUE, Integer.MAX_VALUE);

        Optional<CogCollection.Item> found = collection.find("v1.2.dem");
        assertThat(found).isPresent();
        CogCollection.Item object = found.get();
        assertThat(object.uri()).isEqualTo(folder.toUri() + "v1.2/dem.tif");
    }

    @Test
    void aListingStoppedAtABoundKeepsNoKeys() throws IOException {
        FixtureFolder.put(folder, "v1.2/dem.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "v1.3/dem.tif", Fixtures.COG_DEFLATE);
        open(globUrl("**/*.tif"));

        collection.list(1, Integer.MAX_VALUE);

        Optional<CogCollection.Item> one = collection.find("v1.2.dem");
        Optional<CogCollection.Item> other = collection.find("v1.3.dem");
        assertThat(one).isEmpty();
        assertThat(other).isEmpty();
    }

    @Test
    void aKeptKeyOfADeletedObjectIsNotFound() throws IOException {
        Path file = FixtureFolder.put(folder, "v1.2/dem.tif", Fixtures.COG_DEFLATE);
        open(globUrl("**/*.tif"));
        collection.list(Integer.MAX_VALUE, Integer.MAX_VALUE);

        Files.delete(file);

        Optional<CogCollection.Item> found = collection.find("v1.2.dem");
        assertThat(found).isEmpty();
    }

    @Test
    void aKeptKeyWinsOverACandidateKeyCreatedAfterTheListing() throws IOException {
        FixtureFolder.put(folder, "v1.2/dem.tif", Fixtures.COG_DEFLATE);
        open(globUrl("**/*.tif"));
        collection.list(Integer.MAX_VALUE, Integer.MAX_VALUE);

        FixtureFolder.put(folder, "v1/2/dem.tif", Fixtures.COG_LZW);

        Optional<CogCollection.Item> found = collection.find("v1.2.dem");
        CogCollection.Item object = found.get();
        assertThat(object.uri()).isEqualTo(folder.toUri() + "v1.2/dem.tif");
    }

    @Test
    void aKeptKeyOfADeletedObjectGivesWayToTheCandidateKeys() throws IOException {
        Path listed = FixtureFolder.put(folder, "v1.2/dem.tif", Fixtures.COG_DEFLATE);
        open(globUrl("**/*.tif"));
        collection.list(Integer.MAX_VALUE, Integer.MAX_VALUE);

        Files.delete(listed);
        FixtureFolder.put(folder, "v1/2/dem.tif", Fixtures.COG_LZW);

        Optional<CogCollection.Item> found = collection.find("v1.2.dem");
        CogCollection.Item object = found.get();
        assertThat(object.uri()).isEqualTo(folder.toUri() + "v1/2/dem.tif");
    }

    static Stream<String> namesNoListingProduces() {
        return Stream.of("", ".hidden", "a/b", "../outside", "..outside", "a..b", "inner/");
    }

    @ParameterizedTest
    @MethodSource("namesNoListingProduces")
    void aNameNoListingProducesIsNotFound(String name) throws IOException {
        FixtureFolder.put(folder, "outside.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "inner/a/b.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "inner/.hidden.tif", Fixtures.COG_DEFLATE);
        Path innerFolder = folder.resolve("inner");
        String inner = innerFolder.toUri().toString();

        NamedStorageCogCollection directory = open(inner);
        Optional<CogCollection.Item> inAFolder = directory.find(name);
        directory.close();
        NamedStorageCogCollection glob = open(inner + "**/*.tif");
        Optional<CogCollection.Item> underAGlob = glob.find(name);

        assertThat(inAFolder).as("in a folder").isEmpty();
        assertThat(underAGlob).as("under a glob").isEmpty();
    }

    static Stream<String> namesCostingNoRequest() {
        return Stream.of("", ".hidden", "a/b", "../outside", "..outside", "inner/");
    }

    @ParameterizedTest
    @MethodSource("namesCostingNoRequest")
    void aNameNoListingProducesCostsNoRequest(String name) throws IOException {
        // A closed storage fails a request: an empty answer shows that none was made.
        NamedStorageCogCollection closedDirectory = open(directoryUrl());
        closedDirectory.close();
        NamedStorageCogCollection closedGlob = open(globUrl("**/*.tif"));
        closedGlob.close();

        Optional<CogCollection.Item> inAFolder = closedDirectory.find(name);
        Optional<CogCollection.Item> underAGlob = closedGlob.find(name);

        assertThat(inAFolder).as("in a folder").isEmpty();
        assertThat(underAGlob).as("under a glob").isEmpty();
    }

    @ParameterizedTest
    @MethodSource("namesCostingNoRequest")
    void aNameNoListingProducesCostsNoRequestWithKeptKeysInPlace(String name) throws IOException {
        FixtureFolder.put(folder, "v1.2/dem.tif", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection closedGlob = open(globUrl("**/*.tif"));
        closedGlob.list(Integer.MAX_VALUE, Integer.MAX_VALUE);
        // A closed storage fails a request: an empty answer shows that none was made.
        closedGlob.close();

        Optional<CogCollection.Item> found = closedGlob.find(name);

        assertThat(found).isEmpty();
    }

    @Test
    void aMissingObjectIsNotFound() throws IOException {
        FixtureFolder.put(folder, "scene.tif", Fixtures.COG_DEFLATE);

        Optional<CogCollection.Item> found = open(directoryUrl()).find("other");

        assertThat(found).isEmpty();
    }

    @Test
    void aLookupIsExactInAFolderAndAGuessUnderAGlob() throws IOException {
        FixtureFolder.put(folder, "scene.tif", Fixtures.COG_DEFLATE);

        NamedStorageCogCollection directory = open(directoryUrl());
        assertThat(directory.lookupIsExact()).isTrue();
        directory.close();

        NamedStorageCogCollection glob = open(globUrl("**/*.tif"));
        assertThat(glob.lookupIsExact()).isFalse();
    }

    @Test
    void aLookupFailureNamesTheCoverageAndTheScope() throws IOException {
        FixtureFolder.put(folder, "scene.tif", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection closed = open(directoryUrl());
        closed.close();

        assertThatThrownBy(() -> closed.find("scene"))
                .isInstanceOf(DataSourceException.class)
                .hasMessageStartingWith(
                        "cannot look up scene among the objects directly under " + folder.toUri() + ": ")
                .hasMessageContaining("closed");
    }

    private NamedStorageCogCollection open(String url) throws DataSourceException {
        Properties noProvider = new Properties();
        CogLocation.Collection location = (CogLocation.Collection) CogLocation.parse(url, noProvider);
        collection = new NamedStorageCogCollection(location, noProvider);
        return collection;
    }

    private SortedMap<String, CogCollection.Item> listAll(String url) throws IOException {
        return open(url).list(Integer.MAX_VALUE, Integer.MAX_VALUE).byName();
    }

    /**
     * The test folder as a directory URL, ending with the slash added by {@code Path.toUri()} for an existing folder.
     */
    private String directoryUrl() {
        return folder.toUri().toString();
    }

    private String globUrl(String glob) {
        return folder.toUri() + glob;
    }
}
