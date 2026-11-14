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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.SortedMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.imagen.ImageLayout;
import org.geotools.api.coverage.grid.Format;
import org.geotools.api.coverage.grid.GridEnvelope;
import org.geotools.api.data.DataSourceException;
import org.geotools.api.data.ResourceInfo;
import org.geotools.api.parameter.GeneralParameterValue;
import org.geotools.api.parameter.ParameterDescriptor;
import org.geotools.api.referencing.crs.CoordinateReferenceSystem;
import org.geotools.api.referencing.datum.PixelInCell;
import org.geotools.api.referencing.operation.MathTransform;
import org.geotools.coverage.grid.GridCoverage2D;
import org.geotools.coverage.grid.io.AbstractGridCoverage2DReader;
import org.geotools.coverage.grid.io.GroundControlPoints;
import org.geotools.coverage.grid.io.OverviewPolicy;
import org.geotools.geometry.GeneralBounds;
import org.geotools.util.factory.Hints;
import org.geotools.util.logging.Logging;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.RemovalCause;
import com.github.benmanes.caffeine.cache.Scheduler;
import com.github.benmanes.caffeine.cache.Ticker;

import io.tileverse.storage.RangeReader;

import io.tileverse.cog.CogImage;
import io.tileverse.cog.collection.CogCollection;

import it.geosolutions.imageio.maskband.DatasetLayout;

/**
 * Reads the objects of a {@link NamedCogCollection} as the coverages of one store, one per object, under the names of
 * the collection's listing. The inverse of GeoServer's {@code SingleGridCoverage2DReader}: the per-name methods route
 * to a {@link CogGridCoverage2DReader} opened for the named object on first use and kept while in use, and the no-name
 * methods serve the one coverage of a single-match store.
 *
 * <p>The size of the collection costs the reader no avoidable work. Construction lists until two coverages are found:
 * enough for GeoServer's store page to report a wrong prefix, missing credentials or an empty container, and to tell
 * one coverage from several. {@link #getGridCoverageNames()} lists up to a limit of entries, at most once per cooldown,
 * fails past the limit, and holds its listing for that cooldown only. A read finds its object by key through
 * {@link NamedCogCollection#find} and lists nothing. Under a glob a name does not always tell its key: the collection
 * is listed for a name not found by key, no sooner than ten times the duration of its last listing. Between two
 * listings the last one answers such a name: with its failure, with the reason when it stopped at the limit, as unknown
 * when it reached the end. A listing stopped at the limit resolves no name, the names examined included: the same read
 * would resolve or fail with time. {@link #getGridCoverageCount()} never lists: GeoServer calls it at request time.
 */
public class CogCollectionGridCoverage2DReader extends AbstractGridCoverage2DReader {

    private static final Logger LOGGER = Logging.getLogger(CogCollectionGridCoverage2DReader.class);

    /**
     * The lifetime of a names listing answering the names calls and of a miss answering the later reads of its name,
     * and the least wait between two listings made for missed names.
     */
    static final Duration DEFAULT_LISTING_COOLDOWN = Duration.ofSeconds(5);

    /**
     * How long an unused per-object reader stays open. Minutes, not seconds: a coverage decodes its tiles after
     * {@code read} returns, through its per-object reader.
     */
    static final Duration READER_IDLE_EXPIRY = Duration.ofMinutes(10);

    /** The coverages sought when the store opens: enough to tell one coverage from several. */
    private static final int COVERAGES_SOUGHT_AT_OPEN = 2;

    /** The one key of {@link #namesAnswers}. */
    private static final String NAMES = "names";

    /** A listing made for a missed name is not repeated sooner than this many times its own duration. */
    private static final long LISTING_REPEAT_FACTOR = 10;

    private final NamedCogCollection collection;

    /** The store's connection parameters, handed to the per-object readers for their messages and source identity. */
    private final Properties storageParams;

    private final Ticker ticker;

    private final long cooldownNanos;

    /** The most entries examined by a listing. */
    private final int listingLimit;

    /** Serializes listings: concurrent callers wait for the one in flight instead of listing again. */
    private final ReentrantLock listingLock = new ReentrantLock();

    /**
     * The per-object readers by coverage name, as futures completed by the first caller of a coverage: concurrent
     * callers join the open in flight, and a failed open leaves the cache.
     */
    private final Cache<String, CompletableFuture<CogGridCoverage2DReader>> readers;

    /** The last names listing, or its failure, under the key {@link #NAMES}: held for one cooldown, then released. */
    private final Cache<String, NamesAnswer> namesAnswers;

    /** The number of coverages found by the last listing, and whether it reached the end of the collection. */
    private volatile Census census;

    /** The last listing up to the limit: its end, its duration and its outcome; null before the first one. */
    private volatile EndedScopeListing lastScopeListing;

    /**
     * The failure of the last lookup of a name, by name, held for one cooldown and thrown again to the reads of that
     * name: requests for a missing object ask the storage once per cooldown, not once per read, and an outage keeps
     * reading as an outage.
     */
    private final Cache<String, Exception> misses;

    /**
     * A names listing, or the failure of one, answered to the names calls of one cooldown: one of the two is set. A
     * listing stopped at the limit is held without its names.
     */
    private record NamesAnswer(NamedCogListing listing, Exception failure) {}

    /**
     * The number of coverages found by a listing, whether it reached the end of the collection, and the name of the
     * coverage when it found one alone, null otherwise.
     */
    private record Census(int found, boolean complete, String onlyName) {}

    /**
     * The end of a listing up to the limit and its duration, on the ticker, with its outcome: whether it reached the
     * end of the scope, and its failure, null unless it failed. The outcome answers the names not found by key until
     * the next listing.
     */
    private record EndedScopeListing(long endedAtNanos, long tookNanos, boolean complete, Exception failure) {}

    /** The next step for a name not found by key, chosen under the listing lock. */
    private enum MissStep {
        LOOK_UP_AGAIN,
        LIST,
        ANSWER_FROM_LAST_LISTING
    }

    /**
     * Opens the store, listing its collection until two coverages are found. The reader takes ownership of the
     * collection: it is closed on {@link #dispose()}, and when the first listing fails.
     *
     * @param source the store URL, its storage parameters and its listing limit
     * @param collection the objects to serve
     * @param hints the hints to read with, handed to each per-object reader
     * @throws IOException if the collection cannot be listed, two listed objects map to one name, or the collection
     *     holds no Cloud Optimized GeoTIFF
     */
    public CogCollectionGridCoverage2DReader(CogSource source, NamedCogCollection collection, Hints hints)
            throws IOException {
        this(
                source,
                collection,
                hints,
                DEFAULT_LISTING_COOLDOWN,
                Ticker.systemTicker(),
                ForkJoinPool.commonPool(),
                limitOf(source));
    }

    /** As the seven-argument constructor, with the default listing limit: for tests. */
    CogCollectionGridCoverage2DReader(
            CogSource source,
            NamedCogCollection collection,
            Hints hints,
            Duration listingCooldown,
            Ticker ticker,
            Executor maintenanceExecutor)
            throws IOException {
        this(source, collection, hints, listingCooldown, ticker, maintenanceExecutor, CogListingLimit.DEFAULT);
    }

    /**
     * As the public constructor, with the listing cooldown, the clock, the maintenance executor and the listing limit
     * chosen by the caller: for tests.
     *
     * @param maintenanceExecutor the executor of cache maintenance and of the disposal of removed readers; no open runs
     *     on it
     * @param listingLimit the most entries examined by a listing, at least 1
     */
    CogCollectionGridCoverage2DReader(
            CogSource source,
            NamedCogCollection collection,
            Hints hints,
            Duration listingCooldown,
            Ticker ticker,
            Executor maintenanceExecutor,
            int listingLimit)
            throws IOException {
        super(requireNonNull(source, "source cannot be null"), hints);
        this.collection = requireNonNull(collection, "collection cannot be null");
        this.storageParams = source.storageParams();
        this.ticker = requireNonNull(ticker, "ticker cannot be null");
        requireNonNull(listingCooldown, "listingCooldown cannot be null");
        this.cooldownNanos = listingCooldown.toNanos();
        requireNonNull(maintenanceExecutor, "maintenanceExecutor cannot be null");
        if (listingLimit < 1) {
            throw new IllegalArgumentException("listingLimit must be at least 1: " + listingLimit);
        }
        this.listingLimit = listingLimit;
        this.readers = buildReaderCache(ticker, maintenanceExecutor);
        this.namesAnswers = buildCooldownCache(listingCooldown, ticker, maintenanceExecutor);
        this.misses = buildCooldownCache(listingCooldown, ticker, maintenanceExecutor);
        try {
            NamedCogListing first = collection.list(listingLimit, COVERAGES_SOUGHT_AT_OPEN);
            requireACoverage(first);
            this.census = censusOf(first);
            answerNamesWith(first);
        } catch (IOException | RuntimeException e) {
            closeCollectionQuietly(e);
            throw e;
        }
    }

    private static int limitOf(CogSource source) {
        requireNonNull(source, "source cannot be null");
        return CogListingLimit.of(source.listingLimit());
    }

    /** A listing stopped at the limit before naming a coverage proves nothing either way: the store opens. */
    private void requireACoverage(NamedCogListing first) throws DataSourceException {
        if (first.complete() && first.byName().isEmpty()) {
            String message = noCoverageMessage(first.folders());
            throw new DataSourceException(message);
        }
    }

    /**
     * A first listing reaching the end of the collection has the names of the whole collection: it answers the names
     * calls.
     */
    private void answerNamesWith(NamedCogListing first) {
        if (first.complete()) {
            namesAnswers.put(NAMES, new NamesAnswer(first, null));
        }
    }

    /**
     * Returns the format of COG coverage stores. A store type built on this reader overrides it.
     *
     * @return a new {@link CogFormat}
     */
    @Override
    public Format getFormat() {
        return new CogFormat();
    }

    // ------------------------------------------------------------------------------------------
    // Names
    // ------------------------------------------------------------------------------------------

    /**
     * The coverage names, in natural order, from a listing of up to the limit of entries. The listing answers the calls
     * of one cooldown and is then released: the new-layer page and the REST listing see objects added since, a burst of
     * calls lists once, and the names of a large collection do not stay in memory. A failed listing answers the calls
     * of its cooldown too.
     *
     * @return the names
     * @throws UncheckedIOException if the collection cannot be listed, or holds more entries than the limit
     */
    @Override
    public String[] getGridCoverageNames() {
        try {
            NamedCogListing listing = namesListing();
            SortedMap<String, CogCollection.Item> byName = listing.byName();
            return byName.keySet().toArray(String[]::new);
        } catch (IOException e) {
            throw new UncheckedIOException(e.getMessage(), e);
        }
    }

    /**
     * The number of coverages found by the latest listing when it reached the end of the collection. After a listing
     * stopped at a bound the count is unknown: the answer is then 2, or the number of coverages found by that listing
     * when larger, because GeoServer asks, at request time, only whether there is one coverage. Never lists.
     *
     * @return the count
     */
    @Override
    public int getGridCoverageCount() {
        Census current = census;
        if (current.complete()) {
            return current.found();
        }
        return Math.max(COVERAGES_SOUGHT_AT_OPEN, current.found());
    }

    private NamedCogListing namesListing() throws IOException {
        NamesAnswer answer = namesAnswers.getIfPresent(NAMES);
        if (answer == null) {
            answer = listNamesOnce();
        }
        if (answer.failure() != null) {
            throw replayed(answer.failure());
        }
        NamedCogListing listing = answer.listing();
        if (!listing.complete()) {
            throw new DataSourceException(namesOverTheLimitMessage());
        }
        return listing;
    }

    /** One listing for the callers arriving together: the first lists, the others take its answer. */
    private NamesAnswer listNamesOnce() {
        listingLock.lock();
        try {
            NamesAnswer answer = namesAnswers.getIfPresent(NAMES);
            if (answer == null) {
                answer = answerNamesByListing();
            }
            return answer;
        } finally {
            listingLock.unlock();
        }
    }

    /**
     * Lists the scope and holds the answer for the names calls of one cooldown, for a names call and for the read of a
     * missed name alike.
     */
    private NamesAnswer answerNamesByListing() {
        NamesAnswer answer = listNames();
        namesAnswers.put(NAMES, answer);
        return answer;
    }

    /**
     * A failure is an answer too, checked or not: during an outage the names calls list once per cooldown, not once per
     * call.
     */
    private NamesAnswer listNames() {
        try {
            NamedCogListing listing = listScope();
            NamedCogListing answering = withoutUnreadNames(listing);
            return new NamesAnswer(answering, null);
        } catch (IOException | RuntimeException e) {
            return new NamesAnswer(null, e);
        }
    }

    /**
     * Lists the collection up to the limit and keeps its count of coverages: {@link #getGridCoverageCount()} and the
     * no-name calls answer from it without listing. The end, the duration and the outcome of the listing are kept as
     * well, those of a failed listing included: they tell when a listing made for a missed name is due, and answer the
     * names not found by key until then.
     */
    private NamedCogListing listScope() throws IOException {
        long startedAt = ticker.read();
        try {
            NamedCogListing listing = collection.list(listingLimit, Integer.MAX_VALUE);
            this.census = censusOf(listing);
            forgetMissesOf(listing);
            this.lastScopeListing = endedListing(startedAt, listing.complete(), null);
            return listing;
        } catch (IOException | RuntimeException e) {
            this.lastScopeListing = endedListing(startedAt, false, e);
            throw e;
        }
    }

    private static Census censusOf(NamedCogListing listing) {
        SortedMap<String, CogCollection.Item> byName = listing.byName();
        String onlyName = byName.size() == 1 ? byName.firstKey() : null;
        return new Census(byName.size(), listing.complete(), onlyName);
    }

    /** A name found by a listing is looked up again on its next miss. */
    private void forgetMissesOf(NamedCogListing listing) {
        Set<String> found = listing.byName().keySet();
        misses.invalidateAll(found);
    }

    private EndedScopeListing endedListing(long startedAt, boolean complete, Exception failure) {
        long endedAt = ticker.read();
        return new EndedScopeListing(endedAt, endedAt - startedAt, complete, failure);
    }

    /**
     * The names of a listing stopped at the limit answer nothing: the names call fails over the limit, and a read
     * resolves from a listing of the whole scope alone. The outcome of such a listing is held without them.
     */
    private static NamedCogListing withoutUnreadNames(NamedCogListing listing) {
        if (listing.complete()) {
            return listing;
        }
        SortedMap<String, CogCollection.Item> noNames = Collections.emptySortedMap();
        List<String> folders = listing.folders();
        return new NamedCogListing(noNames, false, folders);
    }

    // ------------------------------------------------------------------------------------------
    // Per-name methods, routed to the reader of the named object
    // ------------------------------------------------------------------------------------------

    @Override
    public GridCoverage2D read(String coverageName, GeneralParameterValue... parameters) throws IOException {
        return reader(coverageName).read(parameters);
    }

    @Override
    public CoordinateReferenceSystem getCoordinateReferenceSystem(String coverageName) {
        return readerUnchecked(coverageName).getCoordinateReferenceSystem();
    }

    @Override
    public GeneralBounds getOriginalEnvelope(String coverageName) {
        return readerUnchecked(coverageName).getOriginalEnvelope();
    }

    @Override
    public GridEnvelope getOriginalGridRange(String coverageName) {
        return readerUnchecked(coverageName).getOriginalGridRange();
    }

    @Override
    public MathTransform getOriginalGridToWorld(String coverageName, PixelInCell pixInCell) {
        return readerUnchecked(coverageName).getOriginalGridToWorld(pixInCell);
    }

    @Override
    public double[][] getResolutionLevels(String coverageName) throws IOException {
        return reader(coverageName).getResolutionLevels();
    }

    @Override
    public double[] getReadingResolutions(String coverageName, OverviewPolicy policy, double[] requestedResolution)
            throws IOException {
        return reader(coverageName).getReadingResolutions(policy, requestedResolution);
    }

    @Override
    public ImageLayout getImageLayout(String coverageName) throws IOException {
        return reader(coverageName).getImageLayout();
    }

    @Override
    public Set<ParameterDescriptor<List>> getDynamicParameters(String coverageName) throws IOException {
        return reader(coverageName).getDynamicParameters();
    }

    @Override
    public DatasetLayout getDatasetLayout(String coverageName) {
        return readerUnchecked(coverageName).getDatasetLayout();
    }

    @Override
    public GridEnvelope getOverviewGridEnvelope(String coverageName, int overviewIndex) throws IOException {
        return reader(coverageName).getOverviewGridEnvelope(overviewIndex);
    }

    @Override
    public String[] getMetadataNames(String coverageName) {
        return readerUnchecked(coverageName).getMetadataNames();
    }

    @Override
    public String getMetadataValue(String coverageName, String name) {
        return readerUnchecked(coverageName).getMetadataValue(name);
    }

    @Override
    public ResourceInfo getInfo(String coverageName) {
        return readerUnchecked(coverageName).getInfo(coverageName);
    }

    @Override
    public GroundControlPoints getGroundControlPoints(String coverageName) {
        return readerUnchecked(coverageName).getGroundControlPoints();
    }

    // ------------------------------------------------------------------------------------------
    // No-name methods: the one coverage of a single-match store
    // ------------------------------------------------------------------------------------------

    @Override
    public GridCoverage2D read(GeneralParameterValue... parameters) throws IOException {
        return singleReader().read(parameters);
    }

    @Override
    public CoordinateReferenceSystem getCoordinateReferenceSystem() {
        return singleReaderUnchecked().getCoordinateReferenceSystem();
    }

    @Override
    public GeneralBounds getOriginalEnvelope() {
        return singleReaderUnchecked().getOriginalEnvelope();
    }

    @Override
    public GridEnvelope getOriginalGridRange() {
        return singleReaderUnchecked().getOriginalGridRange();
    }

    @Override
    public MathTransform getOriginalGridToWorld(PixelInCell pixInCell) {
        return singleReaderUnchecked().getOriginalGridToWorld(pixInCell);
    }

    @Override
    public double[][] getResolutionLevels() throws IOException {
        return singleReader().getResolutionLevels();
    }

    @Override
    public double[] getReadingResolutions(OverviewPolicy policy, double[] requestedResolution) throws IOException {
        return singleReader().getReadingResolutions(policy, requestedResolution);
    }

    @Override
    public ImageLayout getImageLayout() throws IOException {
        return singleReader().getImageLayout();
    }

    @Override
    public Set<ParameterDescriptor<List>> getDynamicParameters() throws IOException {
        return singleReader().getDynamicParameters();
    }

    @Override
    public DatasetLayout getDatasetLayout() {
        return singleReaderUnchecked().getDatasetLayout();
    }

    @Override
    public GridEnvelope getOverviewGridEnvelope(int overviewIndex) throws IOException {
        return singleReader().getOverviewGridEnvelope(overviewIndex);
    }

    @Override
    public String[] getMetadataNames() {
        return singleReaderUnchecked().getMetadataNames();
    }

    @Override
    public String getMetadataValue(String name) {
        return singleReaderUnchecked().getMetadataValue(name);
    }

    @Override
    public GroundControlPoints getGroundControlPoints() {
        return singleReaderUnchecked().getGroundControlPoints();
    }

    // ------------------------------------------------------------------------------------------
    // Per-object readers
    // ------------------------------------------------------------------------------------------

    /**
     * The reader of a named coverage, resolved and opened on the first call and shared afterwards. The first caller
     * resolves and opens on its own thread, outside the cache's map computation: a slow lookup or open holds back no
     * other coverage, and concurrent callers of the same coverage join it.
     */
    private CogGridCoverage2DReader reader(String coverageName) throws IOException {
        requireNonNull(coverageName, "coverageName cannot be null");
        CompletableFuture<CogGridCoverage2DReader> created = new CompletableFuture<>();
        CompletableFuture<CogGridCoverage2DReader> opening = readers.get(coverageName, name -> created);
        if (opening == created) {
            completeOpening(coverageName, opening);
        }
        try {
            return opening.join();
        } catch (CompletionException e) {
            throw openFailureOf(e);
        }
    }

    /**
     * Resolves the object, opens its reader and completes {@code opening} with it. A failure leaves the cache before
     * failing the future: the next call starts over. An {@link Error} fails the future too: an incomplete future would
     * keep its joined callers waiting forever.
     */
    @SuppressWarnings("java:S1181") // caught to fail the joined callers, then rethrown to this caller by reader()
    private void completeOpening(String coverageName, CompletableFuture<CogGridCoverage2DReader> opening) {
        CogGridCoverage2DReader opened;
        try {
            CogCollection.Item object = objectOf(coverageName);
            opened = openReader(object, coverageName);
        } catch (IOException | RuntimeException | Error e) {
            readers.asMap().remove(coverageName, opening);
            opening.completeExceptionally(e);
            return;
        }
        opening.complete(opened);
        disposeUnlessCached(coverageName, opening, opened);
    }

    /**
     * Disposes a reader whose entry left the cache while it opened, such as on a {@link #dispose()} racing the open:
     * the callers joined to it fail as after a store reset.
     */
    private void disposeUnlessCached(
            String coverageName, CompletableFuture<CogGridCoverage2DReader> opening, CogGridCoverage2DReader opened) {
        if (readers.asMap().get(coverageName) != opening) {
            opened.dispose();
        }
    }

    /**
     * The failure of a resolution or an open in the form thrown to the callers: the checked exception, or the unchecked
     * one unchanged.
     */
    private static IOException openFailureOf(CompletionException failure) {
        Throwable cause = failure.getCause();
        if (cause instanceof UncheckedIOException unchecked) {
            return unchecked.getCause();
        }
        if (cause instanceof IOException checked) {
            return checked;
        }
        if (cause instanceof RuntimeException unknownOrUnexpected) {
            throw unknownOrUnexpected;
        }
        if (cause instanceof Error error) {
            throw error;
        }
        throw failure;
    }

    /** As {@link #reader}, for the methods declaring no checked exception. */
    private CogGridCoverage2DReader readerUnchecked(String coverageName) {
        try {
            return reader(coverageName);
        } catch (IOException e) {
            throw new UncheckedIOException(e.getMessage(), e);
        }
    }

    /**
     * The object of a coverage with no reader yet: from the names listing while a complete one is held, else looked up
     * by key. A failed lookup, a name found by nothing included, answers the reads of its name for one cooldown.
     */
    private CogCollection.Item objectOf(String coverageName) throws IOException {
        CogCollection.Item listed = listedObject(coverageName);
        if (listed != null) {
            return listed;
        }
        Exception missed = misses.getIfPresent(coverageName);
        if (missed != null) {
            throw replayed(missed);
        }
        return lookedUpObject(coverageName);
    }

    private CogCollection.Item listedObject(String coverageName) {
        NamesAnswer answer = namesAnswers.getIfPresent(NAMES);
        if (answer == null) {
            return null;
        }
        return objectIn(answer, coverageName);
    }

    /**
     * The object of a name in a names answer, null when the answer resolves none. Only a listing of the whole scope
     * resolves a name: resolved from a listing stopped at the limit, the same read would resolve or fail with time.
     */
    private static CogCollection.Item objectIn(NamesAnswer answer, String coverageName) {
        NamedCogListing listing = answer.listing();
        if (listing == null || !listing.complete()) {
            return null;
        }
        SortedMap<String, CogCollection.Item> byName = listing.byName();
        return byName.get(coverageName);
    }

    /**
     * A failure held for later callers, in its original form for the next one: the checked exception is returned, the
     * unchecked one thrown as it was.
     */
    private static IOException replayed(Exception held) {
        if (held instanceof IOException checked) {
            return checked;
        }
        throw (RuntimeException) held;
    }

    /** Looks the object up by key: a failure becomes the miss of the name, and a name found has no miss left. */
    private CogCollection.Item lookedUpObject(String coverageName) throws IOException {
        try {
            Optional<CogCollection.Item> found = lookUp(coverageName);
            if (found.isEmpty()) {
                throw unknownCoverage(coverageName);
            }
            misses.invalidate(coverageName);
            return found.get();
        } catch (IOException | RuntimeException e) {
            misses.put(coverageName, e);
            throw e;
        }
    }

    /**
     * Finds the object by key. A name written by no listing is unknown at no request. The answer of a collection with
     * an exact lookup is final. Another collection may hold the object under a key not told by the name: a listing of
     * its scope answers then, a new one when one is due. The last listing is noted before the lookup: a listing ending
     * during the lookup counts as a later one.
     */
    private Optional<CogCollection.Item> lookUp(String coverageName) throws IOException {
        if (cannotNameAnObject(coverageName)) {
            return Optional.empty();
        }
        EndedScopeListing listingBeforeLookup = lastScopeListing;
        Optional<CogCollection.Item> found = collection.find(coverageName);
        if (found.isPresent() || collection.lookupIsExact()) {
            return found;
        }
        return lookUpAfterListing(coverageName, listingBeforeLookup);
    }

    /**
     * A listing writes {@code /} as {@code .} and leaves no name empty, and GeoServer accepts no {@code /} in a
     * coverage name: a listing made for such a name would spend its requests to prove nothing.
     */
    private static boolean cannotNameAnObject(String coverageName) {
        return coverageName.isEmpty() || coverageName.contains("/");
    }

    /**
     * Chooses the next step under the listing lock: a caller arriving while another lists waits, then takes the answer
     * of that listing instead of listing a second time. A second lookup runs after the release of the lock: under it,
     * the callers waiting for one listing would ask the storage one after another and hold back a due listing.
     */
    private Optional<CogCollection.Item> lookUpAfterListing(String coverageName, EndedScopeListing listingBeforeLookup)
            throws IOException {
        listingLock.lock();
        try {
            MissStep step = stepAfterMiss(listingBeforeLookup);
            if (step == MissStep.LIST) {
                return lookUpByListing(coverageName);
            }
            if (step == MissStep.ANSWER_FROM_LAST_LISTING) {
                return answerOfLastListing(coverageName);
            }
        } finally {
            listingLock.unlock();
        }
        return collection.find(coverageName);
    }

    /** While no listing is due, the last one answers at no request. */
    private MissStep stepAfterMiss(EndedScopeListing listingBeforeLookup) {
        if (listingEndedSince(listingBeforeLookup)) {
            return stepAfterNewerListing();
        }
        if (scopeListingIsDue()) {
            return MissStep.LIST;
        }
        return MissStep.ANSWER_FROM_LAST_LISTING;
    }

    /** Compared by identity: two listings can share an end, a duration and an outcome on a coarse clock. */
    private boolean listingEndedSince(EndedScopeListing earlier) {
        return lastScopeListing != earlier;
    }

    /**
     * The collection keeps the keys of a complete listing alone: after one, a second lookup may find the key. After a
     * failed listing or a listing stopped at the limit it would repeat the first lookup: the listing answers.
     */
    private MissStep stepAfterNewerListing() {
        EndedScopeListing newer = lastScopeListing;
        if (newer.complete()) {
            return MissStep.LOOK_UP_AGAIN;
        }
        return MissStep.ANSWER_FROM_LAST_LISTING;
    }

    /**
     * A listing made for a missed name waits ten times its own duration, and at least the cooldown, before running
     * again: requests for a deleted object must not turn into listings back to back.
     */
    private boolean scopeListingIsDue() {
        EndedScopeListing last = lastScopeListing;
        if (last == null) {
            return true;
        }
        long wait = Math.max(cooldownNanos, LISTING_REPEAT_FACTOR * last.tookNanos());
        return ticker.read() - last.endedAtNanos() >= wait;
    }

    /** Lists the scope for the name; the listing, a failed one included, answers the names calls of its cooldown. */
    private Optional<CogCollection.Item> lookUpByListing(String coverageName) throws IOException {
        NamesAnswer answer = answerNamesByListing();
        CogCollection.Item listed = objectIn(answer, coverageName);
        if (listed == null) {
            return answerOfLastListing(coverageName);
        }
        return Optional.of(listed);
    }

    /**
     * The answer of the last listing to a name not resolved by key nor by that listing. Only a listing of the whole
     * scope proves the name unknown: a failed listing answers with its failure, and a listing stopped at the limit with
     * the reason.
     */
    private Optional<CogCollection.Item> answerOfLastListing(String coverageName) throws IOException {
        EndedScopeListing last = lastScopeListing;
        if (last.failure() != null) {
            throw replayed(last.failure());
        }
        if (!last.complete()) {
            throw unknownOverTheLimit(coverageName);
        }
        return Optional.empty();
    }

    private IllegalArgumentException unknownCoverage(String coverageName) {
        return new IllegalArgumentException("no coverage named " + coverageName + " among " + collection.scope());
    }

    private IllegalArgumentException unknownOverTheLimit(String coverageName) {
        return new IllegalArgumentException("no coverage named " + coverageName + " among " + collection.scope()
                + ": with more than " + printedLimit() + " entries a coverage is found by its key alone, the name"
                + " with . read as /; narrow the store URL or raise the store's listing limit ("
                + CogListingLimit.STORE_PARAMETER + ")");
    }

    /**
     * The reader of the one coverage: GeoServer wraps a one-coverage reader with a null name and calls the no-name
     * methods.
     */
    private CogGridCoverage2DReader singleReader() throws IOException {
        Census current = census;
        if (current.complete() && current.found() == 1) {
            return reader(current.onlyName());
        }
        throw new IllegalStateException(noSingleCoverageMessage(current));
    }

    private String noSingleCoverageMessage(Census current) {
        if (current.complete() && current.found() == 0) {
            return noCoverageMessage(List.of());
        }
        String count = "more than one coverage";
        if (current.complete()) {
            count = current.found() + " coverages";
        }
        return collection.location() + " lists " + count
                + "; a coverage name is required: publish with nativeCoverageName";
    }

    private CogGridCoverage2DReader singleReaderUnchecked() {
        try {
            return singleReader();
        } catch (IOException e) {
            throw new UncheckedIOException(e.getMessage(), e);
        }
    }

    /**
     * Opens {@code object} as a reader named {@code coverageName}. A failure is thrown as {@link UncheckedIOException}:
     * {@link #completeOpening} fails the future with it, and {@link #reader} unwraps it.
     */
    private CogGridCoverage2DReader openReader(CogCollection.Item object, String coverageName) {
        String objectUri = object.uri();
        try {
            RangeReader objectReader = object.open();
            CogImage image = CogImage.open(objectReader);
            CogSource objectSource = new CogSource(objectUri, storageParams);
            return new CogGridCoverage2DReader(objectSource, hints, image, coverageName);
        } catch (IOException | RuntimeException e) {
            DataSourceException failure = CogGridCoverage2DReader.asDataSourceException(e, objectUri);
            throw new UncheckedIOException(failure);
        }
    }

    /**
     * Idle readers expire, and the removal listener disposes the open readers of removed entries on the maintenance
     * executor, whatever the cause of removal. An entry removed while its reader opens is left to its opener. The
     * system scheduler expires readers without traffic. Caffeine loads nothing here: the first caller of a coverage
     * completes its future in {@link #completeOpening}.
     */
    private static Cache<String, CompletableFuture<CogGridCoverage2DReader>> buildReaderCache(
            Ticker ticker, Executor maintenanceExecutor) {
        return Caffeine.newBuilder()
                .expireAfterAccess(READER_IDLE_EXPIRY)
                .ticker(ticker)
                .scheduler(Scheduler.systemScheduler())
                .executor(maintenanceExecutor)
                .removalListener(CogCollectionGridCoverage2DReader::disposeRemoved)
                .build();
    }

    private static void disposeRemoved(
            String coverageName, CompletableFuture<CogGridCoverage2DReader> opening, RemovalCause cause) {
        disposeIfOpen(opening);
    }

    /**
     * A cache dropping an entry one cooldown after it was written: the names of a large collection and the failures of
     * missed names do not stay in memory.
     */
    private static <V> Cache<String, V> buildCooldownCache(
            Duration cooldown, Ticker ticker, Executor maintenanceExecutor) {
        return Caffeine.newBuilder()
                .expireAfterWrite(cooldown)
                .ticker(ticker)
                .scheduler(Scheduler.systemScheduler())
                .executor(maintenanceExecutor)
                .build();
    }

    // ------------------------------------------------------------------------------------------
    // Disposal and messages
    // ------------------------------------------------------------------------------------------

    /** Disposes the open per-object readers, then closes the collection read by them. Safe to call more than once. */
    @Override
    public void dispose() {
        super.dispose();
        disposeOpenReaders();
        readers.invalidateAll();
        namesAnswers.invalidateAll();
        misses.invalidateAll();
        try {
            collection.close();
        } catch (IOException e) {
            LOGGER.log(Level.FINE, "failed to close " + collection.location(), e);
        }
    }

    /**
     * Disposes the open readers on the calling thread as it removes them: the removal listener disposes them as well,
     * but on the maintenance executor, possibly after the collection closes. A reader still opening is disposed by its
     * opener, which finds its entry gone.
     */
    private void disposeOpenReaders() {
        ConcurrentMap<String, CompletableFuture<CogGridCoverage2DReader>> openingByName = readers.asMap();
        List<String> names = List.copyOf(openingByName.keySet());
        for (String name : names) {
            CompletableFuture<CogGridCoverage2DReader> removed = openingByName.remove(name);
            disposeIfOpen(removed);
        }
    }

    private static void disposeIfOpen(CompletableFuture<CogGridCoverage2DReader> opening) {
        if (opening != null && isOpen(opening)) {
            CogGridCoverage2DReader opened = opening.getNow(null);
            opened.dispose();
        }
    }

    /** The per-object readers open right now, leaving out the opens in flight or failed; for tests. */
    int openReaders() {
        Collection<CompletableFuture<CogGridCoverage2DReader>> openings =
                readers.asMap().values();
        long open = openings.stream()
                .filter(CogCollectionGridCoverage2DReader::isOpen)
                .count();
        return Math.toIntExact(open);
    }

    private static boolean isOpen(CompletableFuture<CogGridCoverage2DReader> opening) {
        return opening.isDone() && !opening.isCompletedExceptionally();
    }

    /** Runs the cache maintenance, expiring idle readers against the ticker; for tests. */
    void cleanUpReaders() {
        readers.cleanUp();
    }

    /** Whether the names of a listing are held right now, after expiring them against the ticker; for tests. */
    boolean holdsNames() {
        namesAnswers.cleanUp();
        NamesAnswer answer = namesAnswers.getIfPresent(NAMES);
        if (answer == null || answer.listing() == null) {
            return false;
        }
        NamedCogListing listing = answer.listing();
        SortedMap<String, CogCollection.Item> byName = listing.byName();
        return !byName.isEmpty();
    }

    private void closeCollectionQuietly(Exception primaryFailure) {
        try {
            collection.close();
        } catch (IOException | RuntimeException closeFailure) {
            primaryFailure.addSuppressed(closeFailure);
        }
    }

    private String noCoverageMessage(List<String> folders) {
        String message = "no Cloud Optimized GeoTIFF among " + collection.scope();
        if (folders.isEmpty()) {
            return message;
        }
        return message + "; its folders, such as " + enumerated(folders) + ", are not searched: point the store at"
                + " the folder holding the GeoTIFFs, or use a glob such as " + containerWithSlash() + "**/*.tif";
    }

    /** "1/", "1/ and 10/", "1/, 10/ and 11/". */
    private static String enumerated(List<String> folders) {
        if (folders.size() == 1) {
            return folders.get(0);
        }
        List<String> allButLast = folders.subList(0, folders.size() - 1);
        String last = folders.get(folders.size() - 1);
        return String.join(", ", allButLast) + " and " + last;
    }

    private String containerWithSlash() {
        String location = collection.location();
        if (location.endsWith("/")) {
            return location;
        }
        return location + "/";
    }

    private String namesOverTheLimitMessage() {
        return "cannot list " + collection.scope() + ": more than " + printedLimit()
                + " entries; publish a coverage by its native name over REST, narrow the store URL, or raise the"
                + " store's listing limit (" + CogListingLimit.STORE_PARAMETER + ")";
    }

    private String printedLimit() {
        return String.format(Locale.ROOT, "%,d", listingLimit);
    }
}
