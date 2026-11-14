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

import java.awt.image.DataBuffer;
import java.awt.image.Raster;
import java.awt.image.RenderedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import org.geotools.api.data.DataSourceException;
import org.geotools.coverage.grid.GridCoverage2D;
import org.geotools.referencing.CRS;
import org.geotools.util.factory.Hints;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import com.github.benmanes.caffeine.cache.Ticker;

import io.tileverse.storage.RangeReader;

import io.tileverse.cog.Fixtures;
import io.tileverse.cog.collection.CogCollection;
import io.tileverse.cog.collection.CogLocation;
import io.tileverse.cog.collection.FixtureFolder;

/**
 * Holds {@link CogCollectionGridCoverage2DReader} over a {@link NamedStorageCogCollection} of fixture copies standing
 * in for a bucket: the rules of the reader itself, what it names, how the coverages read against the single-object
 * reader of the same file, and what happens to a broken, removed or unknown coverage. The listing and naming of the
 * collection are held by {@code NamedStorageCogCollectionTest}.
 */
class CogCollectionGridCoverage2DReaderTest {

    private static final Hints HINTS = new Hints(Hints.FORCE_LONGITUDE_FIRST_AXIS_ORDER, Boolean.TRUE);

    @TempDir
    Path folder;

    /**
     * Fake time for the listing cooldown and the reader expiry, advanced by the tests of the cooldown and of the reader
     * expiry.
     */
    private final AtomicLong nanos = new AtomicLong();

    private final Ticker ticker = nanos::get;

    private CogCollectionGridCoverage2DReader reader;

    private final List<CogGridCoverage2DReader> singleReaders = new ArrayList<>();

    @AfterEach
    void disposeReaders() {
        if (reader != null) {
            reader.dispose();
        }
        singleReaders.forEach(CogGridCoverage2DReader::dispose);
    }

    // ----------------------------------------------------------------------------------------
    // Construction
    // ----------------------------------------------------------------------------------------

    @Test
    void namesAndCountComeFromTheListing() throws IOException {
        FixtureFolder.put(folder, "b.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "A.TIF", Fixtures.COG_DEFLATE);

        open(directoryUrl());

        assertThat(reader.getGridCoverageNames()).containsExactly("A", "b");
        assertThat(reader.getGridCoverageCount()).isEqualTo(2);
    }

    @Test
    void anEmptyDirectoryFailsConstruction() {
        String url = directoryUrl();

        assertThatThrownBy(() -> open(url))
                .isInstanceOf(DataSourceException.class)
                .hasMessage("no Cloud Optimized GeoTIFF among the objects directly under " + folder.toUri());
    }

    @Test
    void aGlobMatchingNothingFailsConstructionNamingThePattern() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        String url = globUrl("*.tiff");

        assertThatThrownBy(() -> open(url))
                .isInstanceOf(DataSourceException.class)
                .hasMessage("no Cloud Optimized GeoTIFF among the objects matching *.tiff under " + folder.toUri());
    }

    @Test
    void aGlobOfFoldersMatchesNoObject() throws IOException {
        FixtureFolder.put(folder, "2024-a/scene.tif", Fixtures.COG_DEFLATE);
        String url = globUrl("2024-*/");

        assertThatThrownBy(() -> open(url))
                .isInstanceOf(DataSourceException.class)
                .hasMessage("no Cloud Optimized GeoTIFF among the objects matching 2024-*/ under " + folder.toUri());
    }

    @Test
    void twoKeysMappingToOneNameFailConstruction() throws IOException {
        FixtureFolder.put(folder, "a/b.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "a.b.tif", Fixtures.COG_DEFLATE);
        String url = globUrl("**/*.tif");

        assertThatThrownBy(() -> open(url))
                .isInstanceOf(DataSourceException.class)
                .hasMessageContaining("both map to the coverage name a.b");
    }

    // ----------------------------------------------------------------------------------------
    // Opening on first use
    // ----------------------------------------------------------------------------------------

    @Test
    void constructionListsNamesWithoutOpeningTheObjects() throws IOException {
        FixtureFolder.put(folder, "broken.tif", Fixtures.REJECT_STRIPPED);
        FixtureFolder.put(folder, "good.tif", Fixtures.COG_DEFLATE);

        open(directoryUrl());

        assertThat(reader.getGridCoverageNames()).containsExactly("broken", "good");
        assertThat(reader.openReaders()).isZero();
        assertThat(reader.getCoordinateReferenceSystem("good")).isNotNull();
        assertThat(reader.openReaders()).isEqualTo(1);
    }

    @Test
    void anObjectThatIsNotACogFailsItsOwnCoverageOnEachCallAndStaysUnopened() throws IOException {
        FixtureFolder.put(folder, "broken.tif", Fixtures.REJECT_STRIPPED);
        FixtureFolder.put(folder, "good.tif", Fixtures.COG_DEFLATE);
        CountedOpenCollection counted = new CountedOpenCollection(storageCollection(directoryUrl()), "broken");
        counted.releaseOpens();
        open(directoryUrl(), counted, Duration.ZERO);

        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> reader.getCoordinateReferenceSystem("broken"))
                    .isInstanceOf(UncheckedIOException.class)
                    .hasMessageContaining("broken.tif is not a Cloud Optimized GeoTIFF");
        }
        assertThat(counted.opens()).as("a failed open caches nothing").isEqualTo(2);
        assertThat(reader.openReaders()).isZero();
        assertThat(reader.read("good")).isNotNull();
    }

    @Test
    void aRemovedObjectFailsOnlyItsOwnCoverage() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        Path removed = FixtureFolder.put(folder, "b.tif", Fixtures.COG_DEFLATE);
        open(directoryUrl());
        Files.delete(removed);

        assertThatThrownBy(() -> reader.read("b"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("no coverage named b among the objects directly under " + folder.toUri());
        assertThat(reader.read("a")).isNotNull();
    }

    static Stream<String> fixtures() {
        return Stream.of(
                Fixtures.COG_DEFLATE,
                Fixtures.COG_JPEG,
                Fixtures.COG_BIGTIFF,
                Fixtures.COG_MASKED,
                Fixtures.COG_NODATA,
                Fixtures.COG_SCALED);
    }

    @ParameterizedTest
    @MethodSource("fixtures")
    void aCoverageDescribesAndReadsLikeTheSingleObjectReaderOfTheSameFile(String fixture) throws IOException {
        Path file = FixtureFolder.put(folder, "scenes/" + fixture, fixture);
        open(globUrl("**/*.tif"));
        CogGridCoverage2DReader single = singleReaderOf(file);
        String name = "scenes." + fixture.substring(0, fixture.length() - ".tif".length());

        assertThat(CRS.equalsIgnoreMetadata(
                        reader.getCoordinateReferenceSystem(name), single.getCoordinateReferenceSystem()))
                .isTrue();
        assertThat(reader.getOriginalEnvelope(name)).isEqualTo(single.getOriginalEnvelope());
        assertThat(reader.getOriginalGridRange(name)).isEqualTo(single.getOriginalGridRange());
        assertThat(Arrays.deepEquals(reader.getResolutionLevels(name), single.getResolutionLevels()))
                .isTrue();
        assertThat(reader.getImageLayout(name).getSampleModel(null).getNumBands())
                .isEqualTo(single.getImageLayout().getSampleModel(null).getNumBands());

        GridCoverage2D coverage = reader.read(name);

        assertThat(coverage.getName().toString()).isEqualTo(name);
        assertSameSamples(coverage, single.read());
    }

    @Test
    void twoCoveragesKeepTheirOwnPixels() throws IOException {
        FixtureFolder.put(folder, "plain.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "scaled.tif", Fixtures.COG_SCALED);
        open(directoryUrl());

        GridCoverage2D plain = reader.read("plain");
        GridCoverage2D scaled = reader.read("scaled");

        assertThat(plain.getRenderedImage().getSampleModel().getDataType()).isEqualTo(DataBuffer.TYPE_BYTE);
        assertThat(scaled.getRenderedImage().getSampleModel().getDataType()).isEqualTo(DataBuffer.TYPE_DOUBLE);
        assertThat(sampleAt(plain, 10, 10, 0)).isEqualTo(90.0);
        assertThat(sampleAt(scaled, 10, 10, 0)).isEqualTo(90 * 0.5 - 10);
    }

    @Test
    void twoThreadsReadingDifferentCoveragesAtOnceEachGetTheirOwn() throws Exception {
        FixtureFolder.put(folder, "big.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "small.tif", Fixtures.COG_NONE);
        open(directoryUrl());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<GridCoverage2D> big = pool.submit(() -> decoded(reader.read("big")));
            Future<GridCoverage2D> small = pool.submit(() -> decoded(reader.read("small")));

            assertThat(big.get().getRenderedImage().getWidth()).isEqualTo(1024);
            assertThat(small.get().getRenderedImage().getWidth()).isEqualTo(256);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void twoThreadsOpeningOneCoverageOpenItOnce() throws Exception {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        CountedOpenCollection slow = new CountedOpenCollection(storageCollection(directoryUrl()), "a");
        open(directoryUrl(), slow, Duration.ZERO);
        FutureTask<GridCoverage2D> first = new FutureTask<>(() -> reader.read("a"));
        FutureTask<GridCoverage2D> second = new FutureTask<>(() -> reader.read("a"));
        try {
            new Thread(first, "first-reader").start();
            slow.awaitOpen();
            Thread secondReader = new Thread(second, "second-reader");
            secondReader.start();
            awaitBlocked(secondReader);
        } finally {
            slow.releaseOpens();
        }

        assertThat(first.get(10, TimeUnit.SECONDS)).isNotNull();
        assertThat(second.get(10, TimeUnit.SECONDS)).isNotNull();
        assertThat(slow.opens()).isEqualTo(1);
    }

    @Test
    void aSlowFirstOpenHoldsBackNoOtherCoverage() throws Exception {
        FixtureFolder.put(folder, "Aa.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "BB.tif", Fixtures.COG_DEFLATE);
        String slowName = "Aa";
        String otherName = "BB";
        assertThat(slowName.hashCode())
                .as("one hash code puts both coverages in one bin of the map behind the reader cache")
                .isEqualTo(otherName.hashCode());
        CountedOpenCollection slow = new CountedOpenCollection(storageCollection(directoryUrl()), "Aa");
        open(directoryUrl(), slow, Duration.ZERO);
        ExecutorService callers = Executors.newFixedThreadPool(2);
        try {
            Future<GridCoverage2D> slowRead = callers.submit(() -> reader.read("Aa"));
            slow.awaitOpen();

            Future<GridCoverage2D> otherRead = callers.submit(() -> reader.read("BB"));

            assertThat(otherRead.get(10, TimeUnit.SECONDS)).isNotNull();
            slow.releaseOpens();
            assertThat(slowRead.get(10, TimeUnit.SECONDS)).isNotNull();
        } finally {
            slow.releaseOpens();
            callers.shutdownNow();
        }
    }

    @Test
    void aKeyWithSpacesReadsByName() throws IOException {
        FixtureFolder.put(folder, "my scene.tif", Fixtures.COG_DEFLATE);

        open(directoryUrl());

        assertThat(reader.getGridCoverageNames()).containsExactly("my scene");
        assertThat(reader.read("my scene").getName().toString()).isEqualTo("my scene");
    }

    // ----------------------------------------------------------------------------------------
    // No-name calls, unknown names, format, disposal
    // ----------------------------------------------------------------------------------------

    @Test
    void noNameCallsServeTheOnlyCoverage() throws IOException {
        Path file = FixtureFolder.put(folder, "only.tif", Fixtures.COG_DEFLATE);
        open(directoryUrl());
        CogGridCoverage2DReader single = singleReaderOf(file);

        assertThat(reader.getOriginalGridRange()).isEqualTo(single.getOriginalGridRange());
        assertThat(CRS.equalsIgnoreMetadata(
                        reader.getCoordinateReferenceSystem(), single.getCoordinateReferenceSystem()))
                .isTrue();
        assertThat(reader.read().getName().toString()).isEqualTo("only");
    }

    @Test
    void noNameCallsNeedANameWhenThereAreSeveralCoverages() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "b.tif", Fixtures.COG_DEFLATE);
        open(directoryUrl());

        assertThatThrownBy(() -> reader.read())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(folder.toUri()
                        + " lists 2 coverages; a coverage name is required: publish with nativeCoverageName");
        assertThatThrownBy(() -> reader.getOriginalEnvelope()).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anUnknownNameIsRejectedNamingTheScope() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        open(directoryUrl());

        assertThatThrownBy(() -> reader.read("zzz"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("no coverage named zzz among the objects directly under " + folder.toUri());
    }

    @Test
    void theReaderBelongsToTheCogFormatAndKeepsTheStoreSource() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        open(directoryUrl());

        assertThat(reader.getFormat()).isInstanceOf(CogFormat.class);
        assertThat(reader.getSource()).isEqualTo(new CogSource(directoryUrl(), new Properties()));
    }

    @Test
    void disposeClosesTheOpenReadersAndTheCollection() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        open(directoryUrl());
        reader.read("a");
        assertThat(reader.openReaders()).isEqualTo(1);

        reader.dispose();

        assertThat(reader.openReaders()).isZero();
        assertThatThrownBy(() -> reader.read("a")).hasMessageContaining("closed");
    }

    @Test
    void aReaderOpenedAfterItsStoreWasDisposedIsDisposedByItsOpener() throws Exception {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection storage = storageCollection(directoryUrl());
        CountedOpenCollection slow = new CountedOpenCollection(storage, "a");
        slow.leaveStorageOpenOnClose();
        open(directoryUrl(), slow, Duration.ZERO);
        FutureTask<GridCoverage2D> lateRead = new FutureTask<>(() -> reader.read("a"));
        try {
            new Thread(lateRead, "late-reader").start();
            slow.awaitOpen();

            reader.dispose();
            slow.releaseOpens();

            assertThatThrownBy(() -> lateRead.get(10, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(IllegalStateException.class)
                    .hasRootCauseMessage("the Cloud Optimized GeoTIFF is closed");
            assertThat(reader.openReaders()).isZero();
        } finally {
            slow.releaseOpens();
            storage.close();
        }
    }

    // ----------------------------------------------------------------------------------------
    // Live listing
    // ----------------------------------------------------------------------------------------

    @Test
    void aFileAddedAfterTheFirstListingAppearsOnTheNextNamesCall() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        open(directoryUrl());
        assertThat(reader.getGridCoverageNames()).containsExactly("a");

        FixtureFolder.put(folder, "b.tif", Fixtures.COG_DEFLATE);

        assertThat(reader.getGridCoverageNames()).containsExactly("a", "b");
        assertThat(reader.read("b")).isNotNull();
    }

    @Test
    void aFileRemovedAfterTheFirstListingDisappearsOnTheNextNamesCall() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        Path removed = FixtureFolder.put(folder, "b.tif", Fixtures.COG_DEFLATE);
        open(directoryUrl());

        Files.delete(removed);

        assertThat(reader.getGridCoverageNames()).containsExactly("a");
    }

    @Test
    void theCountAnswersFromTheLastListingWithoutListing() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        open(directoryUrl());
        FixtureFolder.put(folder, "b.tif", Fixtures.COG_DEFLATE);

        assertThat(reader.getGridCoverageCount()).isEqualTo(1);
        reader.getGridCoverageNames();
        assertThat(reader.getGridCoverageCount()).isEqualTo(2);
    }

    @Test
    void namesWithinTheCooldownReuseTheLastListing() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        open(directoryUrl(), Duration.ofHours(1));
        FixtureFolder.put(folder, "b.tif", Fixtures.COG_DEFLATE);

        assertThat(reader.getGridCoverageNames()).containsExactly("a");

        nanos.addAndGet(Duration.ofHours(1).toNanos());

        assertThat(reader.getGridCoverageNames()).containsExactly("a", "b");
    }

    @Test
    void anObjectAddedAfterTheLastListingReadsAtOnceWithNoListing() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection collection = storageCollection(directoryUrl());
        OutageCollection counted = new OutageCollection(collection);
        open(directoryUrl(), counted, Duration.ofHours(1));
        FixtureFolder.put(folder, "b.tif", Fixtures.COG_DEFLATE);

        assertThat(reader.read("b")).isNotNull();
        assertThat(counted.listings()).isEqualTo(1);
        assertThat(counted.lookups()).isEqualTo(1);
    }

    @Test
    void aRepeatedMissOfOneNameIsLookedUpOncePerCooldownAndNeverListed() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection collection = storageCollection(directoryUrl());
        OutageCollection counted = new OutageCollection(collection);
        open(directoryUrl(), counted, Duration.ofHours(1));

        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> reader.read("zzz"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("no coverage named zzz among the objects directly under " + folder.toUri());
        }
        assertThat(counted.lookups()).isEqualTo(1);

        nanos.addAndGet(Duration.ofHours(1).toNanos());

        assertThatThrownBy(() -> reader.read("zzz")).isInstanceOf(IllegalArgumentException.class);
        assertThat(counted.lookups()).isEqualTo(2);
        assertThat(counted.listings())
                .as("the listing made when the store opened")
                .isEqualTo(1);
    }

    @Test
    void aFailedNamesListingPropagatesAndKeepsTheCount() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection collection = storageCollection(directoryUrl());
        OutageCollection outage = new OutageCollection(collection);
        open(directoryUrl(), outage, Duration.ZERO);

        outage.fail();

        assertThatThrownBy(() -> reader.getGridCoverageNames())
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageStartingWith("cannot list ");
        assertThat(reader.getGridCoverageCount()).isEqualTo(1);
    }

    @Test
    void aFailedListingOrLookupIsNotRepeatedInsideItsCooldown() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection collection = storageCollection(directoryUrl());
        OutageCollection outage = new OutageCollection(collection);
        open(directoryUrl(), outage, Duration.ofHours(1));
        outage.fail();
        nanos.addAndGet(Duration.ofHours(1).toNanos());

        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> reader.getGridCoverageNames())
                    .isInstanceOf(UncheckedIOException.class)
                    .hasMessageStartingWith("cannot list ");
        }
        assertThat(outage.listings())
                .as("one failed listing answers both calls")
                .isEqualTo(2);

        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> reader.read("b"))
                    .isInstanceOf(DataSourceException.class)
                    .hasMessageStartingWith("cannot look up b");
        }
        assertThat(outage.lookups()).as("one failed lookup answers both reads").isEqualTo(1);

        nanos.addAndGet(Duration.ofHours(1).toNanos());

        assertThatThrownBy(() -> reader.getGridCoverageNames())
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageStartingWith("cannot list ");
        assertThat(outage.listings()).isEqualTo(3);
    }

    @Test
    void aMissReplaysTheAnswerOfItsLookupUntilItsCooldownEnds() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection collection = storageCollection(directoryUrl());
        OutageCollection outage = new OutageCollection(collection);
        open(directoryUrl(), outage, Duration.ofHours(1));
        nanos.addAndGet(Duration.ofHours(1).toNanos());

        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> reader.read("zzz"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("no coverage named zzz among the objects directly under " + folder.toUri());
        }
        outage.fail();
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> reader.read("a"))
                    .isInstanceOf(DataSourceException.class)
                    .hasMessage("cannot look up a: simulated outage");
        }
        assertThat(outage.lookups()).as("one lookup per missed name").isEqualTo(2);

        outage.recover();
        assertThatThrownBy(() -> reader.read("a"))
                .as("the outage ended, its cooldown did not")
                .isInstanceOf(DataSourceException.class);
        nanos.addAndGet(Duration.ofHours(1).toNanos());

        assertThat(reader.read("a")).isNotNull();
        assertThat(outage.lookups()).isEqualTo(3);
    }

    @Test
    void anUncheckedListingFailureAnswersTheNamesCallsOfItsCooldownAsItWas() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection collection = storageCollection(directoryUrl());
        OutageCollection outage = new OutageCollection(collection);
        open(directoryUrl(), outage, Duration.ofHours(1));
        outage.failUnchecked();
        nanos.addAndGet(Duration.ofHours(1).toNanos());

        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> reader.getGridCoverageNames())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("simulated unchecked failure");
        }
        assertThat(outage.listings())
                .as("one failed listing answers both calls")
                .isEqualTo(2);
    }

    @Test
    void zeroCoveragesAfterARelistingKeepTheStoreOpenAndRejectNoNameCalls() throws IOException {
        Path only = FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        open(directoryUrl());
        Files.delete(only);

        assertThat(reader.getGridCoverageNames()).isEmpty();
        assertThat(reader.getGridCoverageCount()).isZero();
        assertThatThrownBy(() -> reader.read())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("no Cloud Optimized GeoTIFF among the objects directly under " + folder.toUri());
    }

    @Test
    void anIdleReaderIsDisposedAndReopenedOnTheNextCall() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        open(directoryUrl());
        reader.read("a");
        assertThat(reader.openReaders()).isEqualTo(1);

        nanos.addAndGet(CogCollectionGridCoverage2DReader.READER_IDLE_EXPIRY
                .plusMinutes(1)
                .toNanos());
        reader.cleanUpReaders();

        assertThat(reader.openReaders()).isZero();
        assertThat(reader.read("a")).isNotNull();
        assertThat(reader.openReaders()).isEqualTo(1);
    }

    // ----------------------------------------------------------------------------------------
    // Bounded listing and lookup by key
    // ----------------------------------------------------------------------------------------

    @Test
    void openingListsUntilTwoCoveragesAreFound() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "b.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "c.tif", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection collection = storageCollection(directoryUrl());
        OutageCollection counted = new OutageCollection(collection);

        open(directoryUrl(), counted, Duration.ZERO, 50);

        assertThat(counted.listings()).isEqualTo(1);
        assertThat(counted.lastMaxEntries()).isEqualTo(50);
        assertThat(counted.lastMaxNames()).isEqualTo(2);
        assertThat(reader.getGridCoverageCount()).isEqualTo(2);
        assertThatThrownBy(() -> reader.read())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(folder.toUri() + " lists more than one coverage; a coverage name is required: publish with"
                        + " nativeCoverageName");
    }

    @Test
    void aFolderOverTheLimitOpensFailsItsNamesCallAndReadsByName() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "b.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "c.tif", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection collection = storageCollection(directoryUrl());

        open(directoryUrl(), collection, Duration.ZERO, 2);

        assertThatThrownBy(() -> reader.getGridCoverageNames())
                .isInstanceOf(UncheckedIOException.class)
                .hasMessage("cannot list the objects directly under " + folder.toUri()
                        + ": more than 2 entries; publish a coverage by its native name over REST, narrow the store"
                        + " URL, or raise the store's listing limit (cog.listing.limit)");
        assertThat(reader.read("a")).isNotNull();
        assertThat(reader.read("b")).isNotNull();
        assertThat(reader.read("c")).isNotNull();
        assertThat(reader.getGridCoverageCount()).isEqualTo(2);
    }

    @Test
    void aFolderOverTheLimitReadsACoverageNamedByItsPartialListingByKey() throws IOException {
        seedThreeTopLevelCoverages();
        String listed = aNameListedWithin(2, directoryUrl());
        NamedStorageCogCollection collection = storageCollection(directoryUrl());
        OutageCollection counted = new OutageCollection(collection);
        open(directoryUrl(), counted, Duration.ofHours(1), 2);
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> reader.getGridCoverageNames()).isInstanceOf(UncheckedIOException.class);
        }
        assertThat(counted.listings())
                .as("opening, then the listing stopped at the limit answering both names calls")
                .isEqualTo(2);
        assertThat(reader.holdsNames())
                .as("the names examined before the limit answer nothing")
                .isFalse();

        assertThat(reader.read(listed)).isNotNull();
        assertThat(counted.lookups())
                .as("a listing stopped at the limit answers no read")
                .isEqualTo(1);
    }

    @Test
    void theLimitIsPrintedWithAThousandsSeparator() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection collection = storageCollection(directoryUrl());
        OutageCollection endless = new OutageCollection(collection);
        open(directoryUrl(), endless, Duration.ZERO, 10_000);

        endless.truncateListings();

        assertThatThrownBy(() -> reader.getGridCoverageNames()).hasMessageContaining(": more than 10,000 entries; ");
    }

    @Test
    void afterAListingStoppedAtTheLimitTheCountIsTwoAndNoNameCallsNeedAName() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection collection = storageCollection(directoryUrl());
        OutageCollection endless = new OutageCollection(collection);
        open(directoryUrl(), endless, Duration.ZERO);
        assertThat(reader.getGridCoverageCount()).isEqualTo(1);

        endless.truncateListings();
        assertThatThrownBy(() -> reader.getGridCoverageNames()).isInstanceOf(UncheckedIOException.class);

        assertThat(reader.getGridCoverageCount())
                .as("one coverage found before the limit, others may follow")
                .isEqualTo(2);
        assertThatThrownBy(() -> reader.read())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(folder.toUri() + " lists more than one coverage; a coverage name is required: publish with"
                        + " nativeCoverageName");
    }

    @Test
    void aFirstListingStoppedBeforeNamingACoverageOpensTheStore() throws IOException {
        FixtureFolder.put(folder, "notes.txt", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "readme.txt", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection collection = storageCollection(directoryUrl());

        open(directoryUrl(), collection, Duration.ZERO, 1);

        assertThat(reader.getGridCoverageCount()).isEqualTo(2);
    }

    @Test
    void anEmptyFolderWithSubfoldersNamesThemInTheFailure() throws IOException {
        FixtureFolder.put(folder, "2024/scene.tif", Fixtures.COG_DEFLATE);
        String url = directoryUrl();

        assertThatThrownBy(() -> open(url))
                .isInstanceOf(DataSourceException.class)
                .hasMessage("no Cloud Optimized GeoTIFF among the objects directly under " + folder.toUri()
                        + "; its folders, such as 2024/, are not searched: point the store at the folder holding the"
                        + " GeoTIFFs, or use a glob such as " + folder.toUri() + "**/*.tif");
    }

    @Test
    void anEmptyFolderWithTwoSubfoldersJoinsThemWithAnd() throws IOException {
        FixtureFolder.put(folder, "1/scene.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "10/scene.tif", Fixtures.COG_DEFLATE);
        String url = directoryUrl();
        List<String> folders = foldersInListingOrder();
        assertThat(folders).containsExactlyInAnyOrder("1/", "10/");
        String enumerated = folders.get(0) + " and " + folders.get(1);

        assertThatThrownBy(() -> open(url))
                .isInstanceOf(DataSourceException.class)
                .hasMessage(noCoverageWithFoldersMessage(enumerated));
    }

    @Test
    void anEmptyFolderWithThreeSubfoldersEnumeratesThemWithCommasAndAnd() throws IOException {
        FixtureFolder.put(folder, "1/scene.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "10/scene.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "11/scene.tif", Fixtures.COG_DEFLATE);
        String url = directoryUrl();
        List<String> folders = foldersInListingOrder();
        assertThat(folders).containsExactlyInAnyOrder("1/", "10/", "11/");
        String enumerated = folders.get(0) + ", " + folders.get(1) + " and " + folders.get(2);

        assertThatThrownBy(() -> open(url))
                .isInstanceOf(DataSourceException.class)
                .hasMessage(noCoverageWithFoldersMessage(enumerated));
    }

    @Test
    void theNamesListingIsReleasedAfterItsCooldown() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        open(directoryUrl(), Duration.ofHours(1));
        reader.getGridCoverageNames();
        assertThat(reader.holdsNames()).isTrue();

        nanos.addAndGet(Duration.ofHours(1).toNanos());

        assertThat(reader.holdsNames()).isFalse();
        assertThat(reader.read("a")).as("a read needs no listing").isNotNull();
    }

    @Test
    void aReadOfAListedNameNeedsNoLookup() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection collection = storageCollection(directoryUrl());
        OutageCollection counted = new OutageCollection(collection);
        open(directoryUrl(), counted, Duration.ofHours(1));

        assertThat(reader.read("a")).isNotNull();
        assertThat(counted.lookups()).isZero();
    }

    @Test
    void aSecondReadOfALookedUpNameMakesNoSecondLookup() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection collection = storageCollection(directoryUrl());
        OutageCollection counted = new OutageCollection(collection);
        open(directoryUrl(), counted, Duration.ZERO);

        assertThat(reader.read("a")).isNotNull();
        assertThat(reader.read("a")).isNotNull();
        assertThat(counted.lookups()).isEqualTo(1);
    }

    static Stream<String> namesNoListingProduces() {
        return Stream.of("../outside", "a/b", "", ".hidden");
    }

    @ParameterizedTest
    @MethodSource("namesNoListingProduces")
    void aNameNoListingProducesIsUnknown(String name) throws IOException {
        FixtureFolder.put(folder, "inner/a.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "outside.tif", Fixtures.COG_DEFLATE);
        Path innerFolder = folder.resolve("inner");
        String inner = innerFolder.toUri().toString();
        open(inner);

        assertThatThrownBy(() -> reader.read(name))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("no coverage named " + name + " among the objects directly under " + inner);
    }

    @Test
    void twoThreadsAskingForAnUnlistedCoverageLookItUpOnce() throws Exception {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection collection = storageCollection(directoryUrl());
        OutageCollection counted = new OutageCollection(collection);
        open(directoryUrl(), counted, Duration.ZERO);
        counted.holdLookups();
        FutureTask<GridCoverage2D> first = new FutureTask<>(() -> reader.read("a"));
        FutureTask<GridCoverage2D> second = new FutureTask<>(() -> reader.read("a"));
        try {
            new Thread(first, "first-reader").start();
            counted.awaitLookup();
            Thread secondReader = new Thread(second, "second-reader");
            secondReader.start();
            awaitBlocked(secondReader);
        } finally {
            counted.releaseLookups();
        }

        assertThat(first.get(10, TimeUnit.SECONDS)).isNotNull();
        assertThat(second.get(10, TimeUnit.SECONDS)).isNotNull();
        assertThat(counted.lookups()).isEqualTo(1);
        assertThat(reader.openReaders()).isEqualTo(1);
    }

    @Test
    void aFailedLookupFailsTheCallersJoinedToIt() throws Exception {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        NamedStorageCogCollection collection = storageCollection(directoryUrl());
        OutageCollection outage = new OutageCollection(collection);
        open(directoryUrl(), outage, Duration.ZERO);
        outage.fail();
        outage.holdLookups();
        FutureTask<GridCoverage2D> first = new FutureTask<>(() -> reader.read("a"));
        FutureTask<GridCoverage2D> second = new FutureTask<>(() -> reader.read("a"));
        try {
            new Thread(first, "first-reader").start();
            outage.awaitLookup();
            Thread secondReader = new Thread(second, "second-reader");
            secondReader.start();
            awaitBlocked(secondReader);
        } finally {
            outage.releaseLookups();
        }

        assertThatThrownBy(() -> first.get(10, TimeUnit.SECONDS))
                .hasCauseInstanceOf(DataSourceException.class)
                .hasRootCauseMessage("cannot look up a: simulated outage");
        assertThatThrownBy(() -> second.get(10, TimeUnit.SECONDS))
                .hasCauseInstanceOf(DataSourceException.class)
                .hasRootCauseMessage("cannot look up a: simulated outage");
        assertThat(outage.lookups()).isEqualTo(1);
        assertThat(reader.openReaders()).isZero();
    }

    // ----------------------------------------------------------------------------------------
    // A glob store and the keys with a dot of their own
    // ----------------------------------------------------------------------------------------

    @Test
    void aGlobReadsANestedCoverageByKeyWithNoListing() throws IOException {
        seedThreeTopLevelCoverages();
        FixtureFolder.put(folder, "2024/9/scene.tif", Fixtures.COG_DEFLATE);
        String url = globUrl("**/*.tif");
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection counted = new OutageCollection(collection);
        open(url, counted, Duration.ZERO);

        assertThat(reader.read("2024.9.scene")).isNotNull();
        assertThat(counted.listings())
                .as("the listing made when the store opened")
                .isEqualTo(1);
    }

    @Test
    void aGlobResolvesAKeyWithADotOfItsOwnWithOneListingAndTheNextOneWithNone() throws IOException {
        seedThreeTopLevelCoverages();
        FixtureFolder.put(folder, "v1.2/dem.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "v1.3/dem.tif", Fixtures.COG_DEFLATE);
        String url = globUrl("**/*.tif");
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection counted = new OutageCollection(collection);
        open(url, counted, Duration.ZERO);

        assertThat(reader.read("v1.2.dem")).isNotNull();
        assertThat(counted.listings()).isEqualTo(2);

        assertThat(reader.read("v1.3.dem")).isNotNull();
        assertThat(counted.listings())
                .as("the keys kept by the last listing answer")
                .isEqualTo(2);
    }

    @Test
    void aListingMadeForAMissedNameOfAGlobAnswersTheNamesCallsOfItsCooldown() throws IOException {
        seedThreeTopLevelCoverages();
        FixtureFolder.put(folder, "v1.2/dem.tif", Fixtures.COG_DEFLATE);
        String url = globUrl("**/*.tif");
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection counted = new OutageCollection(collection);
        open(url, counted, Duration.ofSeconds(5));

        assertThat(reader.read("v1.2.dem")).isNotNull();

        assertThat(reader.getGridCoverageNames()).containsExactly("a", "b", "c", "v1.2.dem");
        assertThat(counted.listings())
                .as("opening, then the listing made for the name")
                .isEqualTo(2);
    }

    @Test
    void aMissingCoverageOfAGlobIsListedForNoSoonerThanTenTimesTheLastListing() throws IOException {
        seedThreeTopLevelCoverages();
        String url = globUrl("**/*.tif");
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection counted = new OutageCollection(collection);
        open(url, counted, Duration.ofSeconds(5));
        counted.duringListing(() -> nanos.addAndGet(Duration.ofSeconds(20).toNanos()));

        assertThatThrownBy(() -> reader.read("gone.dem")).isInstanceOf(IllegalArgumentException.class);
        assertThat(counted.listings())
                .as("opening, then one listing for the missing name")
                .isEqualTo(2);

        nanos.addAndGet(Duration.ofSeconds(6).toNanos());
        assertThatThrownBy(() -> reader.read("gone.dem")).isInstanceOf(IllegalArgumentException.class);
        assertThat(counted.listings())
                .as("past the miss cooldown, inside ten times the listing")
                .isEqualTo(2);

        nanos.addAndGet(Duration.ofSeconds(200).toNanos());
        assertThatThrownBy(() -> reader.read("gone.dem")).isInstanceOf(IllegalArgumentException.class);
        assertThat(counted.listings()).isEqualTo(3);
    }

    @Test
    void aMissingCoverageOfAGlobIsListedForNoSoonerThanTheCooldownAfterAnInstantListing() throws IOException {
        seedThreeTopLevelCoverages();
        String url = globUrl("**/*.tif");
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection counted = new OutageCollection(collection);
        open(url, counted, Duration.ofSeconds(5));

        assertThatThrownBy(() -> reader.read("gone.dem")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> reader.read("gone.too")).isInstanceOf(IllegalArgumentException.class);
        assertThat(counted.listings())
                .as("opening, then one listing for both missing names")
                .isEqualTo(2);

        nanos.addAndGet(Duration.ofSeconds(5).toNanos());
        assertThatThrownBy(() -> reader.read("gone.again")).isInstanceOf(IllegalArgumentException.class);
        assertThat(counted.listings()).isEqualTo(3);
    }

    @Test
    void aMissingCoverageOfAGlobIsLookedUpOncePerReadWhileNoListingIsDue() throws IOException {
        seedThreeTopLevelCoverages();
        String url = globUrl("**/*.tif");
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection counted = new OutageCollection(collection);
        open(url, counted, Duration.ofSeconds(5));
        counted.duringListing(() -> nanos.addAndGet(Duration.ofSeconds(20).toNanos()));

        assertThatThrownBy(() -> reader.read("gone.dem")).isInstanceOf(IllegalArgumentException.class);
        assertThat(counted.lookups()).as("one lookup, then the listing").isEqualTo(1);

        nanos.addAndGet(Duration.ofSeconds(6).toNanos());
        assertThatThrownBy(() -> reader.read("gone.dem"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("no coverage named gone.dem among the objects matching **/*.tif under " + folder.toUri());
        assertThat(counted.lookups())
                .as("no listing ended since the lookup and none is due: no second lookup")
                .isEqualTo(2);
        assertThat(counted.listings()).isEqualTo(2);
    }

    @Test
    void aCallerWaitingForTheListingOfAnotherResolvesFromItsKeysWithNoSecondListing() throws Exception {
        seedThreeTopLevelCoverages();
        FixtureFolder.put(folder, "v1.2/dem.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "v1.3/dem.tif", Fixtures.COG_DEFLATE);
        String url = globUrl("**/*.tif");
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection counted = new OutageCollection(collection);
        open(url, counted, Duration.ofSeconds(5));
        FutureTask<GridCoverage2D> listingRead = new FutureTask<>(() -> reader.read("v1.2.dem"));
        FutureTask<GridCoverage2D> waitingRead = new FutureTask<>(() -> reader.read("v1.3.dem"));

        startTheSecondWhileTheFirstLists(counted, listingRead, waitingRead);

        assertThat(listingRead.get(10, TimeUnit.SECONDS)).isNotNull();
        assertThat(waitingRead.get(10, TimeUnit.SECONDS)).isNotNull();
        assertThat(counted.listings())
                .as("opening, then the one listing waited for by both")
                .isEqualTo(2);
        assertThat(counted.lookups())
                .as("one by the listing caller; two by the waiting one, before the listing and after it")
                .isEqualTo(3);
    }

    @Test
    void aCallerWaitingForTheListingOfAnotherLooksUpAgainWithoutHoldingBackAListing() throws Exception {
        seedThreeTopLevelCoverages();
        FixtureFolder.put(folder, "v1.2/dem.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "v1.3/dem.tif", Fixtures.COG_DEFLATE);
        String url = globUrl("**/*.tif");
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection counted = new OutageCollection(collection);
        open(url, counted, Duration.ofSeconds(5));
        FutureTask<GridCoverage2D> listingRead = new FutureTask<>(() -> reader.read("v1.2.dem"));
        FutureTask<GridCoverage2D> waitingRead = new FutureTask<>(() -> reader.read("v1.3.dem"));
        FutureTask<String[]> namesCall = new FutureTask<>(() -> reader.getGridCoverageNames());
        try {
            startTheSecondWhileTheFirstLists(counted, listingRead, waitingRead, counted::holdLookups);
            counted.awaitLookup();
            nanos.addAndGet(Duration.ofSeconds(5).toNanos());

            new Thread(namesCall, "names-caller").start();

            assertThat(namesCall.get(5, TimeUnit.SECONDS))
                    .as("past the cooldown a names call lists, while the second lookup of the waiting read is held")
                    .containsExactly("a", "b", "c", "v1.2.dem", "v1.3.dem");
        } finally {
            counted.releaseLookups();
        }
        assertThat(listingRead.get(10, TimeUnit.SECONDS)).isNotNull();
        assertThat(waitingRead.get(10, TimeUnit.SECONDS)).isNotNull();
        assertThat(counted.listings())
                .as("opening, the listing waited for, the listing of the names call")
                .isEqualTo(3);
        assertThat(counted.lookups())
                .as("one by the listing caller; two by the waiting one, before the listing and after it")
                .isEqualTo(3);
    }

    @Test
    void aGlobOverTheLimitReadsByKeyAndSaysWhyAnotherNameIsNotFound() throws IOException {
        seedThreeTopLevelCoverages();
        FixtureFolder.put(folder, "2024/scene.tif", Fixtures.COG_DEFLATE);
        String url = globUrl("**/*.tif");
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection counted = new OutageCollection(collection);
        open(url, counted, Duration.ZERO, 2);

        assertThat(reader.read("2024.scene")).isNotNull();
        assertThatThrownBy(() -> reader.read("v1.2.dem"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("no coverage named v1.2.dem among the objects matching **/*.tif under " + folder.toUri()
                        + ": with more than 2 entries a coverage is found by its key alone, the name with . read as"
                        + " /; narrow the store URL or raise the store's listing limit (cog.listing.limit)");
        assertThatThrownBy(() -> reader.getGridCoverageNames())
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageStartingWith("cannot list the objects matching **/*.tif under " + folder.toUri()
                        + ": more than 2 entries; ");
    }

    @Test
    void aGlobOverTheLimitSaysWhyToTheReadsOfOneCooldownWithOneListing() throws IOException {
        seedThreeTopLevelCoverages();
        String url = globUrl("**/*.tif");
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection counted = new OutageCollection(collection);
        open(url, counted, Duration.ofSeconds(5), 2);

        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> reader.read("v1.2.dem"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(unknownOverTheLimitOfTwo("v1.2.dem"));
        }
        assertThat(counted.listings())
                .as("opening, then one listing for both reads")
                .isEqualTo(2);
        assertThat(counted.lookups()).as("one lookup for both reads").isEqualTo(1);
    }

    @Test
    void aGlobOverTheLimitSaysWhyUntilItsNextListingIsDue() throws IOException {
        seedThreeTopLevelCoverages();
        String url = globUrl("**/*.tif");
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection counted = new OutageCollection(collection);
        open(url, counted, Duration.ofSeconds(5), 2);
        counted.duringListing(() -> nanos.addAndGet(Duration.ofSeconds(20).toNanos()));

        assertThatThrownBy(() -> reader.read("v1.2.dem"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(unknownOverTheLimitOfTwo("v1.2.dem"));

        nanos.addAndGet(Duration.ofSeconds(6).toNanos());
        assertThatThrownBy(() -> reader.read("v1.2.dem"))
                .as("past the miss cooldown, inside ten times the listing")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(unknownOverTheLimitOfTwo("v1.2.dem"));
        assertThat(counted.listings())
                .as("opening, then one listing for both reads")
                .isEqualTo(2);
        assertThat(counted.lookups()).as("one lookup per read").isEqualTo(2);
    }

    @Test
    void aCallerWaitingForAListingStoppedAtTheLimitIsToldWhyItsNameIsNotFound() throws Exception {
        seedThreeTopLevelCoverages();
        String url = globUrl("**/*.tif");
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection counted = new OutageCollection(collection);
        open(url, counted, Duration.ofSeconds(5), 2);
        FutureTask<GridCoverage2D> listingRead = new FutureTask<>(() -> reader.read("v1.2.dem"));
        FutureTask<GridCoverage2D> waitingRead = new FutureTask<>(() -> reader.read("v1.3.dem"));

        startTheSecondWhileTheFirstLists(counted, listingRead, waitingRead);

        assertThatThrownBy(() -> listingRead.get(10, TimeUnit.SECONDS))
                .hasCauseInstanceOf(IllegalArgumentException.class)
                .hasRootCauseMessage(unknownOverTheLimitOfTwo("v1.2.dem"));
        assertThatThrownBy(() -> waitingRead.get(10, TimeUnit.SECONDS))
                .hasCauseInstanceOf(IllegalArgumentException.class)
                .hasRootCauseMessage(unknownOverTheLimitOfTwo("v1.3.dem"));
        assertThat(counted.listings())
                .as("opening, then the one listing waited for by both")
                .isEqualTo(2);
        assertThat(counted.lookups())
                .as("one per caller: a listing stopped at the limit kept no key to look up again")
                .isEqualTo(2);
    }

    @Test
    void aCallerWaitingForAFailedListingGetsItsFailureWithNoSecondLookup() throws Exception {
        seedThreeTopLevelCoverages();
        FixtureFolder.put(folder, "v1.2/dem.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "v1.3/dem.tif", Fixtures.COG_DEFLATE);
        String url = globUrl("**/*.tif");
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection outage = new OutageCollection(collection);
        open(url, outage, Duration.ofSeconds(5));
        outage.failListings();
        FutureTask<GridCoverage2D> listingRead = new FutureTask<>(() -> reader.read("v1.2.dem"));
        FutureTask<GridCoverage2D> waitingRead = new FutureTask<>(() -> reader.read("v1.3.dem"));

        startTheSecondWhileTheFirstLists(outage, listingRead, waitingRead);

        assertThatThrownBy(() -> listingRead.get(10, TimeUnit.SECONDS))
                .hasCauseInstanceOf(DataSourceException.class)
                .hasRootCauseMessage(globListingOutage());
        assertThatThrownBy(() -> waitingRead.get(10, TimeUnit.SECONDS))
                .hasCauseInstanceOf(DataSourceException.class)
                .hasRootCauseMessage(globListingOutage());
        assertThat(outage.listings())
                .as("opening, then the one listing waited for by both")
                .isEqualTo(2);
        assertThat(outage.lookups())
                .as("one per caller: a failed listing kept no key to look up again")
                .isEqualTo(2);
    }

    @Test
    void aFailedListingOfAGlobAnswersTheNamesNotFoundByKeyForTenTimesItsDuration() throws IOException {
        seedThreeTopLevelCoverages();
        FixtureFolder.put(folder, "v1.2/dem.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "v1.3/dem.tif", Fixtures.COG_DEFLATE);
        String url = globUrl("**/*.tif");
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection outage = new OutageCollection(collection);
        open(url, outage, Duration.ofSeconds(5));
        outage.duringListing(() -> nanos.addAndGet(Duration.ofSeconds(20).toNanos()));
        outage.failListings();

        assertThatThrownBy(() -> reader.read("v1.2.dem"))
                .isInstanceOf(DataSourceException.class)
                .hasMessage(globListingOutage());
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> reader.read("v1.3.dem"))
                    .as("another name, inside the wait of the failed listing")
                    .isInstanceOf(DataSourceException.class)
                    .hasMessage(globListingOutage());
        }
        assertThat(outage.listings()).as("opening, then the failed listing").isEqualTo(2);
        assertThat(outage.lookups()).as("one lookup per name").isEqualTo(2);

        nanos.addAndGet(Duration.ofSeconds(194).toNanos());
        assertThatThrownBy(() -> reader.read("v1.3.dem"))
                .isInstanceOf(DataSourceException.class)
                .hasMessage(globListingOutage());
        assertThat(outage.listings())
                .as("past the miss cooldown, inside ten times the failed listing")
                .isEqualTo(2);

        nanos.addAndGet(Duration.ofSeconds(6).toNanos());
        assertThatThrownBy(() -> reader.read("v1.3.dem")).isInstanceOf(DataSourceException.class);
        assertThat(outage.listings()).isEqualTo(3);
    }

    @Test
    void aFailedListingMadeForAMissedNameAnswersTheNamesCallsOfItsCooldown() throws IOException {
        seedThreeTopLevelCoverages();
        String url = globUrl("**/*.tif");
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection outage = new OutageCollection(collection);
        open(url, outage, Duration.ofSeconds(5));
        outage.failListings();

        assertThatThrownBy(() -> reader.read("v1.2.dem"))
                .isInstanceOf(DataSourceException.class)
                .hasMessage(globListingOutage());

        assertThatThrownBy(() -> reader.getGridCoverageNames())
                .isInstanceOf(UncheckedIOException.class)
                .hasMessage(globListingOutage());
        assertThat(outage.listings())
                .as("opening, then the failed listing answering both calls")
                .isEqualTo(2);
    }

    @Test
    void aGlobOverTheLimitSaysWhyForADottedNameNamedByItsListing() throws IOException {
        FixtureFolder.put(folder, "v1.1/dem.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "v1.2/dem.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "v1.3/dem.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "v1.4/dem.tif", Fixtures.COG_DEFLATE);
        String url = globUrl("**/*.tif");
        String listed = aNameListedWithin(2, url);
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection counted = new OutageCollection(collection);
        open(url, counted, Duration.ofSeconds(5), 2);

        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> reader.read(listed))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(unknownOverTheLimitOfTwo(listed));
        }
        assertThat(counted.listings())
                .as("opening, then one listing for both reads")
                .isEqualTo(2);

        nanos.addAndGet(Duration.ofSeconds(6).toNanos());
        assertThatThrownBy(() -> reader.read(listed))
                .as("past the names cooldown")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(unknownOverTheLimitOfTwo(listed));
        assertThat(counted.listings()).isEqualTo(3);
    }

    @Test
    void aNamesCallOverTheLimitSaysWhyToADottedNameUntilTheNextListingIsDue() throws IOException {
        seedThreeTopLevelCoverages();
        String url = globUrl("**/*.tif");
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection counted = new OutageCollection(collection);
        open(url, counted, Duration.ofSeconds(5), 2);
        counted.duringListing(() -> nanos.addAndGet(Duration.ofSeconds(20).toNanos()));
        assertThatThrownBy(() -> reader.getGridCoverageNames())
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageStartingWith("cannot list the objects matching **/*.tif under " + folder.toUri()
                        + ": more than 2 entries; ");

        nanos.addAndGet(Duration.ofSeconds(6).toNanos());

        assertThatThrownBy(() -> reader.read("v1.2.dem"))
                .as("past the names cooldown, inside ten times the listing")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(unknownOverTheLimitOfTwo("v1.2.dem"));
        assertThat(counted.listings())
                .as("opening, then the listing of the names call")
                .isEqualTo(2);
    }

    @Test
    void aListingEndingDuringTheLookupOfACoverageStillResolvesIt() throws IOException {
        seedThreeTopLevelCoverages();
        FixtureFolder.put(folder, "v1.2/dem.tif", Fixtures.COG_DEFLATE);
        String url = globUrl("**/*.tif");
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection counted = new OutageCollection(collection);
        open(url, counted, Duration.ofSeconds(5));
        counted.afterNextLookup(() -> reader.getGridCoverageNames());

        assertThat(reader.read("v1.2.dem")).isNotNull();
        assertThat(counted.listings())
                .as("opening, then the names listing ending during the lookup")
                .isEqualTo(2);
        assertThat(counted.lookups())
                .as("the lookup too early for the listing, then one after it")
                .isEqualTo(2);
    }

    static Stream<String> namesWithNoPossibleObject() {
        return Stream.of("a/b", "../outside", "");
    }

    @ParameterizedTest
    @MethodSource("namesWithNoPossibleObject")
    void aGlobIsNotListedForANameWithNoPossibleObject(String name) throws IOException {
        FixtureFolder.put(folder, "inner/a/b.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "outside.tif", Fixtures.COG_DEFLATE);
        Path innerFolder = folder.resolve("inner");
        String inner = innerFolder.toUri().toString();
        String url = inner + "**/*.tif";
        NamedStorageCogCollection collection = storageCollection(url);
        OutageCollection counted = new OutageCollection(collection);
        open(url, counted, Duration.ZERO);

        assertThatThrownBy(() -> reader.read(name))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("no coverage named " + name + " among the objects matching **/*.tif under " + inner);
        assertThat(counted.listings())
                .as("the listing made when the store opened")
                .isEqualTo(1);
    }

    @Test
    void aMissingCoverageOfAFolderIsNeverListed() throws IOException {
        seedThreeTopLevelCoverages();
        NamedStorageCogCollection collection = storageCollection(directoryUrl());
        OutageCollection counted = new OutageCollection(collection);
        open(directoryUrl(), counted, Duration.ZERO);

        assertThatThrownBy(() -> reader.read("gone.dem")).isInstanceOf(IllegalArgumentException.class);
        assertThat(counted.listings()).isEqualTo(1);
    }

    /** Three coverages at the top of the test folder: more than the two sought when a store opens. */
    private void seedThreeTopLevelCoverages() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "b.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "c.tif", Fixtures.COG_DEFLATE);
    }

    /**
     * A coverage named by a listing of {@code url} stopped at {@code limit} entries: the filesystem promises no order.
     */
    private static String aNameListedWithin(int limit, String url) throws IOException {
        try (NamedStorageCogCollection collection = storageCollection(url)) {
            NamedCogListing listing = collection.list(limit, Integer.MAX_VALUE);
            assertThat(listing.complete()).as("the listing stops at the limit").isFalse();
            SortedMap<String, CogCollection.Item> byName = listing.byName();
            return byName.firstKey();
        }
    }

    /** The failure of a listing of the glob of the test folder while the fake fails its listings. */
    private String globListingOutage() {
        return "cannot list the objects matching **/*.tif under " + folder.toUri() + ": simulated outage";
    }

    /** The failure of a name not found in the glob of the test folder once a listing stopped at a limit of two. */
    private String unknownOverTheLimitOfTwo(String coverageName) {
        return "no coverage named " + coverageName + " among the objects matching **/*.tif under " + folder.toUri()
                + ": with more than 2 entries a coverage is found by its key alone, the name with . read as /; narrow"
                + " the store URL or raise the store's listing limit (cog.listing.limit)";
    }

    private void startTheSecondWhileTheFirstLists(
            OutageCollection collection, FutureTask<GridCoverage2D> listingRead, FutureTask<GridCoverage2D> waitingRead)
            throws InterruptedException {
        startTheSecondWhileTheFirstLists(collection, listingRead, waitingRead, () -> {});
    }

    /**
     * Starts {@code listingRead}, holds the listing made for it inside {@code collection}, starts {@code waitingRead},
     * and once the second read waits for the listing runs {@code beforeTheListingEnds} and lets the listing end.
     */
    private void startTheSecondWhileTheFirstLists(
            OutageCollection collection,
            FutureTask<GridCoverage2D> listingRead,
            FutureTask<GridCoverage2D> waitingRead,
            Runnable beforeTheListingEnds)
            throws InterruptedException {
        CountDownLatch listingStarted = new CountDownLatch(1);
        CountDownLatch listingReleased = new CountDownLatch(1);
        collection.duringListing(() -> {
            listingStarted.countDown();
            awaitReleased(listingReleased);
        });
        try {
            new Thread(listingRead, "listing-reader").start();
            assertThat(listingStarted.await(10, TimeUnit.SECONDS))
                    .as("a listing starts")
                    .isTrue();
            Thread waitingReader = new Thread(waitingRead, "waiting-reader");
            waitingReader.start();
            awaitBlocked(waitingReader);
            beforeTheListingEnds.run();
        } finally {
            listingReleased.countDown();
        }
    }

    /** Holds the calling thread until {@code released} counts down: a listing in flight. */
    private static void awaitReleased(CountDownLatch released) {
        try {
            if (!released.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("the listing was never released");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while listing", e);
        }
    }

    // ----------------------------------------------------------------------------------------
    // Helpers
    // ----------------------------------------------------------------------------------------

    private CogCollectionGridCoverage2DReader open(String url) throws IOException {
        return open(url, Duration.ZERO);
    }

    private CogCollectionGridCoverage2DReader open(String url, Duration cooldown) throws IOException {
        NamedStorageCogCollection collection = storageCollection(url);
        return open(url, collection, cooldown);
    }

    /**
     * Opens a collection reader over the fake ticker, maintaining its cache on the calling thread to evict and dispose
     * idle readers synchronously; a zero cooldown lists again on each names call.
     */
    private CogCollectionGridCoverage2DReader open(String url, NamedCogCollection collection, Duration cooldown)
            throws IOException {
        CogSource source = new CogSource(url, new Properties());
        reader = new CogCollectionGridCoverage2DReader(source, collection, HINTS, cooldown, ticker, Runnable::run);
        return reader;
    }

    private CogCollectionGridCoverage2DReader open(
            String url, NamedCogCollection collection, Duration cooldown, int limit) throws IOException {
        CogSource source = new CogSource(url, new Properties());
        reader = new CogCollectionGridCoverage2DReader(
                source, collection, HINTS, cooldown, ticker, Runnable::run, limit);
        return reader;
    }

    private static NamedStorageCogCollection storageCollection(String url) throws IOException {
        Properties noProvider = new Properties();
        CogLocation.Collection location = (CogLocation.Collection) CogLocation.parse(url, noProvider);
        return new NamedStorageCogCollection(location, noProvider);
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

    /** The subfolders of the test folder in the order of a listing: the filesystem promises none. */
    private List<String> foldersInListingOrder() throws IOException {
        try (NamedStorageCogCollection collection = storageCollection(directoryUrl())) {
            NamedCogListing listing = collection.list(Integer.MAX_VALUE, Integer.MAX_VALUE);
            return listing.folders();
        }
    }

    private String noCoverageWithFoldersMessage(String enumeratedFolders) {
        return "no Cloud Optimized GeoTIFF among the objects directly under " + folder.toUri()
                + "; its folders, such as " + enumeratedFolders + ", are not searched: point the store at the folder"
                + " holding the GeoTIFFs, or use a glob such as " + folder.toUri() + "**/*.tif";
    }

    private CogGridCoverage2DReader singleReaderOf(Path file) throws IOException {
        CogSource source = new CogSource(file.toUri().toString(), new Properties());
        CogGridCoverage2DReader single = new CogGridCoverage2DReader(source, HINTS);
        singleReaders.add(single);
        return single;
    }

    /** A read with its pixels pulled on the calling thread, leaving nothing lazy for the assertions to trigger. */
    private static GridCoverage2D decoded(GridCoverage2D coverage) {
        coverage.getRenderedImage().getData();
        return coverage;
    }

    /**
     * Waits until {@code thread} blocks: on the open in flight of another reader, on an open of its own, or on the
     * listing in flight of another caller.
     */
    private static void awaitBlocked(Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (isRunning(thread)) {
            assertThat(System.nanoTime()).as("%s blocks", thread.getName()).isLessThan(deadline);
            Thread.onSpinWait();
        }
    }

    private static boolean isRunning(Thread thread) {
        Thread.State state = thread.getState();
        return state == Thread.State.NEW || state == Thread.State.RUNNABLE;
    }

    private static double sampleAt(GridCoverage2D coverage, int x, int y, int band) {
        RenderedImage image = coverage.getRenderedImage();
        return image.getData().getSampleDouble(image.getMinX() + x, image.getMinY() + y, band);
    }

    /** Compares the samples at twenty points spread over the image, band by band. */
    private static void assertSameSamples(GridCoverage2D actual, GridCoverage2D expected) {
        Raster data = actual.getRenderedImage().getData();
        Raster expectedData = expected.getRenderedImage().getData();
        assertThat(data.getBounds()).isEqualTo(expectedData.getBounds());
        assertThat(data.getNumBands()).isEqualTo(expectedData.getNumBands());
        for (int probe = 0; probe < 20; probe++) {
            int x = data.getMinX() + probe * (data.getWidth() - 1) / 19;
            int y = data.getMinY() + (19 - probe) * (data.getHeight() - 1) / 19;
            for (int band = 0; band < data.getNumBands(); band++) {
                assertThat(data.getSampleDouble(x, y, band))
                        .as("sample at %d,%d band %d", x, y, band)
                        .isEqualTo(expectedData.getSampleDouble(x, y, band));
            }
        }
    }

    /**
     * A collection counting its listings and lookups and, on demand, failing them, answering its listings as stopped at
     * a bound, holding its lookups or running an action inside its listings or its next lookup: a storage outage after
     * a successful listing, a collection larger than the limit, a slow metadata request, a slow listing, a listing
     * ending during a lookup.
     */
    private static final class OutageCollection implements NamedCogCollection {

        private final NamedCogCollection delegate;

        private final AtomicInteger listings = new AtomicInteger();

        private final AtomicInteger lookups = new AtomicInteger();

        private volatile boolean failing;

        private volatile boolean failingListings;

        private volatile boolean failingUnchecked;

        private volatile int lastMaxEntries;

        private volatile int lastMaxNames;

        private volatile boolean truncating;

        private volatile CountDownLatch lookupStarted = new CountDownLatch(1);

        private volatile CountDownLatch lookupsReleased = new CountDownLatch(0);

        private volatile Runnable duringListing = () -> {};

        private volatile Runnable afterNextLookup = () -> {};

        OutageCollection(NamedCogCollection delegate) {
            this.delegate = delegate;
        }

        void fail() {
            failing = true;
        }

        /** Ends the outage started by {@link #fail()}. */
        void recover() {
            failing = false;
        }

        /** Fails the listings from now on and leaves the lookups answering: the failure of a listing alone. */
        void failListings() {
            failingListings = true;
        }

        /** Fails the listings from now on with an unchecked exception: a collection not wrapping its failures. */
        void failUnchecked() {
            failingUnchecked = true;
        }

        /** The listings attempted so far, the failed ones included. */
        int listings() {
            return listings.get();
        }

        /** The lookups by name attempted so far. */
        int lookups() {
            return lookups.get();
        }

        /** The bound on entries of the last listing asked for. */
        int lastMaxEntries() {
            return lastMaxEntries;
        }

        /** The bound on names of the last listing asked for. */
        int lastMaxNames() {
            return lastMaxNames;
        }

        /** Answers the listings from now on as stopped at a bound: a collection larger than the limit. */
        void truncateListings() {
            truncating = true;
        }

        /**
         * Makes the lookups from now on wait until {@link #releaseLookups()}: a slow metadata request.
         * {@link #awaitLookup()} then waits for the first of them.
         */
        void holdLookups() {
            lookupStarted = new CountDownLatch(1);
            lookupsReleased = new CountDownLatch(1);
        }

        void releaseLookups() {
            lookupsReleased.countDown();
        }

        void awaitLookup() throws InterruptedException {
            assertThat(lookupStarted.await(10, TimeUnit.SECONDS))
                    .as("a lookup starts")
                    .isTrue();
        }

        /**
         * Runs {@code action} inside the listings from now on, the failing ones included: a test advances its clock
         * there to make a listing slow, or holds the listing there.
         */
        void duringListing(Runnable action) {
            duringListing = action;
        }

        /**
         * Runs {@code action} once, inside the next lookup, after its answer is made: a test lists there, for a listing
         * ending while a lookup is in flight.
         */
        void afterNextLookup(Runnable action) {
            afterNextLookup = action;
        }

        @Override
        public String location() {
            return delegate.location();
        }

        @Override
        public String scope() {
            return delegate.scope();
        }

        @Override
        public NamedCogListing list(int maxEntries, int maxNames) throws IOException {
            listings.incrementAndGet();
            lastMaxEntries = maxEntries;
            lastMaxNames = maxNames;
            duringListing.run();
            if (failing || failingListings) {
                throw new DataSourceException("cannot list " + delegate.scope() + ": simulated outage");
            }
            if (failingUnchecked) {
                throw new IllegalStateException("simulated unchecked failure");
            }
            NamedCogListing listed = delegate.list(maxEntries, maxNames);
            if (truncating) {
                return new NamedCogListing(listed.byName(), false, listed.folders());
            }
            return listed;
        }

        @Override
        public Optional<CogCollection.Item> find(String coverageName) throws IOException {
            lookups.incrementAndGet();
            lookupStarted.countDown();
            awaitLookupsReleased();
            if (failing) {
                throw new DataSourceException("cannot look up " + coverageName + ": simulated outage");
            }
            Optional<CogCollection.Item> found = delegate.find(coverageName);
            runAfterLookupOnce();
            return found;
        }

        private void awaitLookupsReleased() {
            try {
                if (!lookupsReleased.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("the lookups were never released");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while looking up", e);
            }
        }

        private void runAfterLookupOnce() {
            Runnable action = afterNextLookup;
            afterNextLookup = () -> {};
            action.run();
        }

        @Override
        public boolean lookupIsExact() {
            return delegate.lookupIsExact();
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }

    /**
     * A collection counting the opens of one coverage and holding them until released: a first open slowed by a remote
     * backend. Released before the first open, it only counts. On demand its storage outlives its {@link #close()}: an
     * open in flight then completes after the store was disposed.
     */
    private static final class CountedOpenCollection implements NamedCogCollection {

        private final NamedCogCollection delegate;

        private final String countedName;

        private final AtomicInteger opens = new AtomicInteger();

        private final CountDownLatch openStarted = new CountDownLatch(1);

        private final CountDownLatch opensReleased = new CountDownLatch(1);

        /** Whether {@link #close()} leaves the delegate open, for the test to close. */
        private volatile boolean storageLeftOpen;

        CountedOpenCollection(NamedCogCollection delegate, String countedName) {
            this.delegate = delegate;
            this.countedName = countedName;
        }

        /** The opens of the counted coverage so far. */
        int opens() {
            return opens.get();
        }

        void awaitOpen() throws InterruptedException {
            assertThat(openStarted.await(10, TimeUnit.SECONDS))
                    .as("an open of %s starts", countedName)
                    .isTrue();
        }

        void releaseOpens() {
            opensReleased.countDown();
        }

        /** Makes {@link #close()} leave the storage open: a request already sent answers after the store closed. */
        void leaveStorageOpenOnClose() {
            storageLeftOpen = true;
        }

        @Override
        public String location() {
            return delegate.location();
        }

        @Override
        public String scope() {
            return delegate.scope();
        }

        @Override
        public NamedCogListing list(int maxEntries, int maxNames) throws IOException {
            NamedCogListing listed = delegate.list(maxEntries, maxNames);
            SortedMap<String, CogCollection.Item> counted = new TreeMap<>(listed.byName());
            counted.computeIfPresent(countedName, (name, object) -> new CountedObject(object));
            return new NamedCogListing(counted, listed.complete(), listed.folders());
        }

        @Override
        public Optional<CogCollection.Item> find(String coverageName) throws IOException {
            Optional<CogCollection.Item> found = delegate.find(coverageName);
            if (coverageName.equals(countedName)) {
                return found.map(CountedObject::new);
            }
            return found;
        }

        @Override
        public boolean lookupIsExact() {
            return delegate.lookupIsExact();
        }

        @Override
        public void close() throws IOException {
            if (!storageLeftOpen) {
                delegate.close();
            }
        }

        private void awaitRelease() {
            try {
                boolean released = opensReleased.await(10, TimeUnit.SECONDS);
                if (!released) {
                    throw new IllegalStateException("the open of " + countedName + " was never released");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while opening " + countedName, e);
            }
        }

        private final class CountedObject implements CogCollection.Item {

            private final CogCollection.Item delegate;

            CountedObject(CogCollection.Item delegate) {
                this.delegate = delegate;
            }

            @Override
            public String id() {
                return delegate.id();
            }

            @Override
            public String uri() {
                return delegate.uri();
            }

            @Override
            public RangeReader open() {
                opens.incrementAndGet();
                openStarted.countDown();
                awaitRelease();
                return delegate.open();
            }
        }
    }
}
