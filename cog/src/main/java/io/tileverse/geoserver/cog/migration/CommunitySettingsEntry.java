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
package io.tileverse.geoserver.cog.migration;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Optional;

import org.geoserver.catalog.MetadataMap;
import org.geoserver.catalog.StoreInfo;

/**
 * The settings entry written by the community module in the metadata of its stores. The entry holds an object of a
 * class of the community module, read and rebuilt here by reflection: this plugin does not depend on that module, and
 * the module may be gone from the server.
 */
final class CommunitySettingsEntry {

    static final String KEY = "CogSettings.Key";

    private static final String SETTINGS_CLASS = "org.geoserver.cog.CogSettings";

    private static final String KIND_CLASS = "org.geoserver.cog.CogSettings$RangeReaderType";

    /** The state of the entry in the metadata of a store. */
    enum State {
        /** The store has no entry: the community module reads it with its defaults. */
        ABSENT,
        /** The entry holds a settings object. */
        PRESENT,
        /**
         * The key is there with a null value. GeoServer loads the entry this way when the store was loaded without the
         * classes of the community module.
         */
        LOST;

        /** The name of the state in the backup of a migrated store. */
        String savedName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private CommunitySettingsEntry() {}

    static State stateOf(StoreInfo store) {
        MetadataMap metadata = store.getMetadata();
        if (metadata == null || !metadata.containsKey(KEY)) {
            return State.ABSENT;
        }
        if (metadata.get(KEY) == null) {
            return State.LOST;
        }
        return State.PRESENT;
    }

    /** The constant name of the range reader of the settings, empty when the settings cannot be read. */
    static Optional<String> kindNameOf(Object settings) {
        Optional<Object> kind = valueOf(settings, "getRangeReaderSettings");
        return kind.filter(Enum.class::isInstance).map(value -> ((Enum<?>) value).name());
    }

    /** Whether the settings ask for the caching stream; false when the settings cannot be read. */
    static boolean cachingOf(Object settings) {
        Optional<Object> caching = valueOf(settings, "isUseCachingStream");
        return caching.filter(Boolean.TRUE::equals).isPresent();
    }

    private static Optional<Object> valueOf(Object settings, String getterName) {
        if (settings == null) {
            return Optional.empty();
        }
        try {
            Method getter = settings.getClass().getMethod(getterName);
            return Optional.ofNullable(getter.invoke(settings));
        } catch (ReflectiveOperationException | SecurityException e) {
            return Optional.empty();
        }
    }

    /** Whether the settings class of the community module loads through the given class loader. */
    static boolean communityClassesPresent(ClassLoader loader) {
        try {
            Class.forName(SETTINGS_CLASS, false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /**
     * A new settings object of the community module, as its store page writes it.
     *
     * @throws IllegalStateException when the classes of the community module cannot be loaded or used
     */
    static Object rebuild(RangeReaderKind kind, boolean useCachingStream, ClassLoader loader) {
        try {
            Class<?> settingsClass = Class.forName(SETTINGS_CLASS, true, loader);
            Class<?> kindClass = Class.forName(KIND_CLASS, true, loader);
            Method setKind = settingsClass.getMethod("setRangeReaderSettings", kindClass);
            Method setCaching = settingsClass.getMethod("setUseCachingStream", boolean.class);
            Object settings = settingsClass.getConstructor().newInstance();
            setKind.invoke(settings, constantNamed(kindClass, kind.communityName()));
            setCaching.invoke(settings, useCachingStream);
            return settings;
        } catch (ReflectiveOperationException | LinkageError | SecurityException e) {
            throw new IllegalStateException("The settings of the community module cannot be rebuilt: " + e, e);
        }
    }

    private static Object constantNamed(Class<?> enumClass, String name) throws NoSuchFieldException {
        for (Object constant : enumClass.getEnumConstants()) {
            if (((Enum<?>) constant).name().equals(name)) {
                return constant;
            }
        }
        throw new NoSuchFieldException(enumClass.getName() + " has no constant " + name);
    }
}
