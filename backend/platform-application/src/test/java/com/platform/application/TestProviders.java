package com.platform.application;

import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.ObjectProvider;

import java.util.stream.Stream;

/**
 * {@link ObjectProvider}s for unit tests that construct services by hand: the optional beans a
 * service takes as {@code ObjectProvider<T>} constructor parameters are absent ({@link #empty()}),
 * present ({@link #of}), or set later in the test ({@link #settable()}).
 */
public final class TestProviders {

    private TestProviders() {
    }

    /** A provider serving {@code bean}; absent when {@code bean} is null. */
    public static <T> ObjectProvider<T> of(T bean) {
        Settable<T> provider = new Settable<>();
        provider.set(bean);
        return provider;
    }

    /** A provider with no bean (an optional bean missing from the context). */
    public static <T> ObjectProvider<T> empty() {
        return new Settable<>();
    }

    /** A provider whose bean the test sets (or replaces) after constructing the service under test. */
    public static <T> Settable<T> settable() {
        return new Settable<>();
    }

    /** An optional bean resolved on every use, like Spring's provider; absent until {@link #set}. */
    public static final class Settable<T> implements ObjectProvider<T> {

        private T value;

        public void set(T value) {
            this.value = value;
        }

        @Override
        public T getObject() {
            if (value == null) {
                throw new NoSuchBeanDefinitionException("not provided in this test");
            }
            return value;
        }

        @Override
        public T getObject(Object... args) {
            return getObject();
        }

        @Override
        public T getIfAvailable() {
            return value;
        }

        @Override
        public T getIfUnique() {
            return value;
        }

        @Override
        public Stream<T> stream() {
            return value == null ? Stream.empty() : Stream.of(value);
        }

        @Override
        public Stream<T> orderedStream() {
            return stream();
        }
    }
}
