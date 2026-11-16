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
package io.tileverse.geoserver.web.storage.migration;

import java.io.Serializable;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.geoserver.catalog.Catalog;
import org.geoserver.catalog.DataStoreInfo;
import org.geoserver.catalog.ResourceInfo;
import org.geoserver.catalog.StoreInfo;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * A migration of the data stores of type "Old" to the type "New", for the tests. Its verification returns the answers
 * queued by a test, in order, then READY results without notes. Its translation throws the exception set by a test, if
 * any. It records the authentication seen by the last verification. Its answers about reverts and stores it cannot
 * migrate are set by a test, and it records the last restore call. It reads no environment unless a test gives it one,
 * and it records the options of the last translation.
 */
public final class FakeMigration implements StoreMigration {

    public static final String ID = "fake-migration";

    public static final String KIND = "FakeMigration.kind";

    /** The parameter of a migrated store holding its location. */
    public static final String PATH = "path";

    /** The id of this migration. */
    private final String id;

    /** The label key of the kind of this migration. */
    private final String kindLabelKey;

    /** The answers of the next verifications, in order. Verifications may run on another thread. */
    private final Queue<Answer> answers = new ConcurrentLinkedQueue<>();

    /** Null until a verification runs. */
    private volatile Authentication seenAuthentication;

    /** Thrown by the translations when not null. */
    private volatile RuntimeException translationFailure;

    /** Whether the recognized stores include the migrated ones, against the contract. */
    private volatile boolean recognizesMigratedStores;

    /** The answer of revertBlocker, null for none. */
    private volatile MigrationNote revertBlocker;

    /** The answer of revertNotice, null for none. */
    private volatile MigrationNote revertNotice;

    /** The answer of notMigratable, null for none. */
    private volatile MigrationNote notMigratable;

    /** The store given to the last restore call, null before any. */
    private volatile StoreInfo restoredStore;

    /** The backup given to the last restore call, null before any. */
    private volatile StoreBackup restoredBackup;

    /** Thrown by the restore calls when not null. */
    private volatile RuntimeException restoreFailure;

    /** Whether this migration reads settings from the environment. */
    private volatile boolean readsEnvironment;

    /** The settings of the environment set on the server and read by this migration. */
    private volatile List<EnvironmentSetting> environment = List.of();

    /** Added to the plan of a translation asked not to copy the credentials of the environment, when not null. */
    private volatile MigrationNote withoutCredentials;

    /** The options of the last translation, null before any. */
    private volatile MigrationOptions seenOptions;

    /** The migration of id {@link #ID} and kind {@link #KIND}. */
    public FakeMigration() {
        this(ID, KIND);
    }

    public FakeMigration(String id, String kindLabelKey) {
        this.id = id;
        this.kindLabelKey = kindLabelKey;
    }

    /** The next verification returns a result with these notes. */
    public void nextNotes(MigrationNote... notes) {
        answers.add(new Answer(List.of(notes), null));
    }

    /** The next verification throws this exception. */
    public void nextFailure(RuntimeException failure) {
        answers.add(new Answer(List.of(), failure));
    }

    /** The next verification throws this error, as a broken library on the classpath would. */
    public void nextError(Error error) {
        answers.add(new Answer(List.of(), error));
    }

    /** The next translations throw this exception. */
    public void failTranslations(RuntimeException failure) {
        translationFailure = failure;
    }

    /** From now on, the recognized stores include the migrated ones, as a careless migration would. */
    public void recognizeMigratedStores() {
        recognizesMigratedStores = true;
    }

    /** From now on, a revert of a migrated store is refused with this note. */
    public void answerRevertBlocker(MigrationNote blocker) {
        revertBlocker = blocker;
    }

    /** From now on, the revert confirmation of a migrated store shows this note. */
    public void answerRevertNotice(MigrationNote notice) {
        revertNotice = notice;
    }

    /** From now on, the recognized stores cannot be migrated, for the reason given by this note. */
    public void answerNotMigratable(MigrationNote reason) {
        notMigratable = reason;
    }

    /** From now on, the restore calls throw this exception. */
    public void failRestores(RuntimeException failure) {
        restoreFailure = failure;
    }

    /** From now on, this migration reads the environment and finds these settings set. */
    public void answerEnvironment(EnvironmentSetting... settings) {
        readsEnvironment = true;
        environment = List.of(settings);
    }

    /** From now on, a translation asked not to copy the credentials of the environment adds this note to its plan. */
    public void differenceWithoutCredentials(MigrationNote note) {
        withoutCredentials = note;
    }

    /** The options of the last translation, null before any. */
    public MigrationOptions seenOptions() {
        return seenOptions;
    }

    /** The store given to the last restore call, null before any. */
    public StoreInfo restoredStore() {
        return restoredStore;
    }

    /** The backup given to the last restore call, null before any. */
    public StoreBackup restoredBackup() {
        return restoredBackup;
    }

    /** The authentication seen by the last verification, null before any. */
    public Authentication seenAuthentication() {
        return seenAuthentication;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String kindLabelKey() {
        return kindLabelKey;
    }

    @Override
    public List<StoreInfo> recognize(Catalog catalog) {
        List<DataStoreInfo> stores = catalog.getDataStores();
        return stores.stream()
                .filter(this::isRecognized)
                .map(StoreInfo.class::cast)
                .toList();
    }

    private boolean isRecognized(DataStoreInfo store) {
        if (MigrationMarker.isOn(store)) {
            return recognizesMigratedStores;
        }
        return "Old".equals(store.getType());
    }

    /** The path of a migrated store; the page finds the location of the other stores by itself. */
    @Override
    public Optional<String> location(StoreInfo store) {
        if (!MigrationMarker.isOn(store)) {
            return Optional.empty();
        }
        Serializable path = store.getConnectionParameters().get(PATH);
        return Optional.ofNullable(path).map(String::valueOf);
    }

    @Override
    public Optional<MigrationNote> revertBlocker(StoreInfo store, StoreBackup backup) {
        return Optional.ofNullable(revertBlocker);
    }

    @Override
    public void restore(StoreInfo store, StoreBackup backup) {
        restoredStore = store;
        restoredBackup = backup;
        if (restoreFailure != null) {
            throw restoreFailure;
        }
    }

    @Override
    public Optional<MigrationNote> revertNotice(StoreInfo store, StoreBackup backup) {
        return Optional.ofNullable(revertNotice);
    }

    @Override
    public Optional<MigrationNote> notMigratable(StoreInfo store) {
        return Optional.ofNullable(notMigratable);
    }

    @Override
    public List<EnvironmentSetting> environment() {
        return environment;
    }

    @Override
    public boolean readsEnvironment() {
        return readsEnvironment;
    }

    @Override
    public MigrationPlan translate(StoreInfo store, List<ResourceInfo> resources) {
        MigrationPlan.Builder plan = planOf(store, resources);
        return plan.build();
    }

    @Override
    public MigrationPlan translate(StoreInfo store, List<ResourceInfo> resources, MigrationOptions options) {
        seenOptions = options;
        MigrationPlan.Builder plan = planOf(store, resources);
        if (!options.copyEnvironmentCredentials() && withoutCredentials != null) {
            plan.note(withoutCredentials);
        }
        return plan.build();
    }

    /** The plan of the catalog tests, with the original parameters for display. */
    private MigrationPlan.Builder planOf(StoreInfo store, List<ResourceInfo> resources) {
        if (translationFailure != null) {
            throw translationFailure;
        }
        Object uri = store.getConnectionParameters().get("uri");
        MigrationPlan.Builder plan = MigrationPlan.to("New")
                .parameter(PATH, String.valueOf(uri))
                .secret("pass", "SK")
                .source("uri", String.valueOf(uri))
                .source("secret", MigrationPlan.MASK)
                .removeMetadata("legacy");
        for (ResourceInfo resource : resources) {
            plan.nativeName(resource.getId(), resource.getName());
        }
        return plan;
    }

    @Override
    public CheckResult verify(StoreInfo store, List<ResourceInfo> resources, MigrationPlan plan, Catalog catalog) {
        seenAuthentication = SecurityContextHolder.getContext().getAuthentication();
        Answer answer = answers.poll();
        if (answer == null) {
            return new CheckResult(plan, layersOf(resources), List.of());
        }
        if (answer.failure() != null) {
            throwUnchecked(answer.failure());
        }
        return new CheckResult(plan, layersOf(resources), answer.notes());
    }

    /** The answers hold runtime exceptions and errors only. */
    private static void throwUnchecked(Throwable failure) {
        if (failure instanceof Error error) {
            throw error;
        }
        throw (RuntimeException) failure;
    }

    private static List<LayerComparison> layersOf(List<ResourceInfo> resources) {
        return resources.stream().map(FakeMigration::layerOf).toList();
    }

    private static LayerComparison layerOf(ResourceInfo resource) {
        return new LayerComparison(
                resource.getId(), resource.getName(), resource.getNativeName(), resource.getName(), List.of());
    }

    /**
     * What a verification returns: the notes of its result, or the runtime exception or error it throws when not null.
     */
    private record Answer(List<MigrationNote> notes, Throwable failure) {}
}
