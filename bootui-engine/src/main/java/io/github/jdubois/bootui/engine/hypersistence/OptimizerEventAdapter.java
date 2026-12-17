package io.github.jdubois.bootui.engine.hypersistence;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.RandomAccess;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Binds the public event API of an application-owned Hypersistence Optimizer without a vendor dependency.
 *
 * <p>This adapter does not validate licensing or create an optimizer. The caller owns discovery and lifecycle.
 */
public final class OptimizerEventAdapter {

    /** The public Optimizer facade, named by string so this class links without the vendor JAR. */
    public static final String OPTIMIZER_TYPE = "io.hypersistence.optimizer.HypersistenceOptimizer";

    private static final Logger LOGGER = Logger.getLogger(OptimizerEventAdapter.class.getName());
    private static final Set<String> PRIORITIES = Set.of("BLOCKER", "CRITICAL", "MAJOR", "MINOR");
    private static final Set<String> CATEGORIES = Set.of("CONFIGURATION", "MAPPING", "RUNTIME");
    private static final int MAX_TYPE_LENGTH = 160;
    /**
     * The public base types of the findings about the database itself rather than Hibernate: server settings, JDBC
     * Driver properties, and connection pools. Versions without them report every finding to the Hibernate panel.
     */
    private static final List<String> DATABASE_EVENT_TYPES = List.of(
            "io.hypersistence.optimizer.jdbc.event.server.DatabaseServerEvent",
            "io.hypersistence.optimizer.jdbc.event.JdbcDriverEvent",
            "io.hypersistence.optimizer.jdbc.event.pool.ConnectionPoolEvent");

    private final Object optimizer;
    private final Object config;
    private final Class<?> eventType;
    private final Class<?> handlerType;
    private final Method events;
    private final Method priority;
    private final Method addHandler;
    private final Method handlers;
    private final Method category;
    private final Class<?> durationType;
    private final Method duration;
    private final Method description;
    private final Method infoUrl;
    private final List<Class<?>> databaseTypes;

    /**
     * Binds an existing optimizer. A missing or incompatible public API is reported to the caller; no vendor class
     * is resolved when this class itself is loaded.
     */
    public OptimizerEventAdapter(Object optimizer) throws ReflectiveOperationException {
        if (optimizer == null) {
            throw new IllegalArgumentException("optimizer must not be null");
        }
        ClassLoader loader = optimizer.getClass().getClassLoader();
        Class<?> optimizerType = Class.forName(OPTIMIZER_TYPE, false, loader);
        if (!optimizerType.isInstance(optimizer)) {
            throw new IllegalArgumentException("Object is not a Hypersistence Optimizer");
        }
        eventType = Class.forName("io.hypersistence.optimizer.core.event.Event", false, loader);
        handlerType = Class.forName("io.hypersistence.optimizer.core.event.EventHandler", false, loader);
        Class<?> configType = Class.forName("io.hypersistence.optimizer.core.config.Config", false, loader);
        this.optimizer = optimizer;
        this.events = optimizerType.getMethod("getEvents");
        this.priority = eventType.getMethod("getPriority");
        this.config = invoke(optimizerType.getMethod("config"), optimizer);
        if (!configType.isInstance(config)) {
            throw new IllegalArgumentException("Optimizer returned an incompatible configuration");
        }
        this.addHandler = configType.getMethod("addEventHandler", handlerType);
        this.handlers = configType.getMethod("getEventHandlers");
        Method categoryMethod = null;
        try {
            Class<?> categoryType =
                    Class.forName("io.hypersistence.optimizer.core.event.persistence.EventCategory", false, loader);
            categoryMethod = categoryType.getMethod("of", eventType);
        } catch (ClassNotFoundException | NoSuchMethodException ignored) {
            // Older Optimizer versions do not expose event classification.
        }
        this.category = categoryMethod;
        Class<?> optionalDurationType = null;
        Method optionalDuration = null;
        try {
            optionalDurationType =
                    Class.forName("io.hypersistence.optimizer.core.event.DurationAwareEvent", false, loader);
            optionalDuration = optionalDurationType.getMethod("getDurationMillis");
        } catch (ClassNotFoundException | NoSuchMethodException ignored) {
            // Duration is optional.
        }
        this.durationType = optionalDurationType;
        this.duration = optionalDuration;
        this.description = optionalMethod(eventType, "getDescription");
        this.infoUrl = optionalMethod(eventType, "getInfoUrl");
        List<Class<?>> database = new ArrayList<>();
        for (String name : DATABASE_EVENT_TYPES) {
            try {
                Class<?> type = Class.forName(name, false, loader);
                if (eventType.isAssignableFrom(type)) {
                    database.add(type);
                }
            } catch (ClassNotFoundException | LinkageError ignored) {
                // Older Optimizer versions have no database-level findings; an unlinkable one is treated alike.
            }
        }
        this.databaseTypes = List.copyOf(database);
    }

    private static Method optionalMethod(Class<?> type, String name) {
        try {
            return type.getMethod(name);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    /** A bounded read of the retained events; {@code truncated} means the vendor list held more than the bound. */
    public record Batch(List<OptimizerEvent> events, boolean truncated) {
        public Batch {
            events = List.copyOf(events);
        }
    }

    /**
     * The public Optimizer facade type visible to {@code loader}, without initializing it, or {@code null} when the
     * Optimizer is absent or cannot be linked. An absent JAR is normal; an incompatible one is logged once by the
     * caller's single lookup.
     */
    public static Class<?> optimizerType(ClassLoader loader) {
        try {
            return Class.forName(OPTIMIZER_TYPE, false, loader);
        } catch (ClassNotFoundException ignored) {
            return null;
        } catch (LinkageError ex) {
            LOGGER.warning("Hypersistence Optimizer is incompatible with this application ("
                    + ex.getClass().getSimpleName() + ")");
            return null;
        }
    }

    /**
     * Reads at most {@code maxEvents} retained events without mutating the optimizer's list or keeping any of them. The
     * read holds the list's own monitor, as a synchronized list requires, and touches at most {@code maxEvents}
     * positions, so its cost is bounded however long the history is.
     *
     * <p>On a random-access list, a longer history keeps its oldest three quarters of the bound, with the bootstrap
     * configuration and mapping findings, and its newest quarter, with recent runtime findings. Otherwise only the
     * oldest {@code maxEvents} are read and the batch is marked truncated, rather than walking the whole history.</p>
     */
    public synchronized Batch snapshot(int maxEvents) throws ReflectiveOperationException {
        if (maxEvents <= 0) {
            throw new IllegalArgumentException("maxEvents must be positive");
        }
        Object value = invoke(events, optimizer);
        if (!(value instanceof List<?> source)) {
            throw new IllegalStateException("Optimizer returned an incompatible event list");
        }
        List<Object> read = new ArrayList<>();
        boolean truncated;
        synchronized (source) {
            if (source instanceof RandomAccess) {
                int size = source.size();
                truncated = size > maxEvents;
                int newest = truncated ? maxEvents / 4 : 0;
                int head = truncated ? maxEvents - newest : size;
                for (int i = 0; i < head; i++) {
                    read.add(source.get(i));
                }
                for (int i = size - newest; i < size; i++) {
                    read.add(source.get(i));
                }
            } else {
                Iterator<?> iterator = source.iterator();
                while (read.size() < maxEvents && iterator.hasNext()) {
                    read.add(iterator.next());
                }
                truncated = iterator.hasNext();
            }
        }
        // Each event is adapted again on every snapshot; no vendor event outlives this call.
        List<OptimizerEvent> result = new ArrayList<>(read.size());
        for (Object event : read) {
            result.add(adapt(event));
        }
        return new Batch(result, truncated);
    }

    /**
     * Registers an additive handler and returns a subscription that removes only that handler. Consumer failures are
     * logged and contained so they cannot interrupt the host application's database work.
     */
    public AutoCloseable subscribe(Consumer<OptimizerEvent> consumer) throws ReflectiveOperationException {
        if (consumer == null) {
            throw new IllegalArgumentException("consumer must not be null");
        }
        AtomicBoolean active = new AtomicBoolean(true);
        Object handler = Proxy.newProxyInstance(
                handlerType.getClassLoader(), new Class<?>[] {handlerType}, (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (method.getName()) {
                            case "equals" -> proxy == args[0];
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "toString" -> "BootUI Optimizer event handler";
                            default -> throw new IllegalStateException("Unexpected Object method");
                        };
                    }
                    if ("handle".equals(method.getName()) && args != null && args.length == 1 && active.get()) {
                        try {
                            consumer.accept(adapt(args[0]));
                        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                            LOGGER.warning("Could not capture a Hypersistence Optimizer event ("
                                    + ex.getClass().getSimpleName() + ")");
                        }
                        return null;
                    }
                    if ("handle".equals(method.getName())) {
                        return null;
                    }
                    throw new IllegalStateException("Unexpected Optimizer handler method: " + method.getName());
                });
        invoke(addHandler, config, handler);
        return () -> {
            active.set(false);
            Object value = invoke(handlers, config);
            if (!(value instanceof List<?> registered)) {
                throw new IllegalStateException("Optimizer returned an incompatible handler list");
            }
            registered.remove(handler);
        };
    }

    private OptimizerEvent adapt(Object event) throws ReflectiveOperationException {
        if (!eventType.isInstance(event)) {
            throw new IllegalArgumentException("Optimizer returned an incompatible event");
        }
        String type = event.getClass().getSimpleName();
        if (type.isEmpty() || type.length() > MAX_TYPE_LENGTH || !type.matches("[A-Za-z_$][A-Za-z0-9_$]*")) {
            throw new IllegalArgumentException("Optimizer event type is not a valid identifier");
        }
        Object priorityValue = invoke(priority, event);
        String priorityName = priorityValue instanceof Enum<?> value ? value.name() : "";
        if (!PRIORITIES.contains(priorityName)) {
            throw new IllegalArgumentException("Optimizer event has an unknown priority");
        }
        String categoryName = "UNKNOWN";
        if (category != null) {
            Object categoryValue = invoke(category, null, event);
            if (categoryValue instanceof Enum<?> value && CATEGORIES.contains(value.name())) {
                categoryName = value.name();
            }
        }
        Long durationMs = null;
        if (durationType != null && durationType.isInstance(event)) {
            Object value = invoke(duration, event);
            if (value instanceof Long millis && millis >= 0) {
                durationMs = millis;
            }
        }
        return new OptimizerEvent(
                type,
                categoryName,
                priorityName,
                durationMs,
                OptimizerDescriptions.sanitize(optionalText(description, event)),
                OptimizerDescriptions.infoUrl(optionalText(infoUrl, event)),
                scope(event));
    }

    private OptimizerScope scope(Object event) {
        for (Class<?> type : databaseTypes) {
            if (type.isInstance(event)) {
                return OptimizerScope.DATABASE;
            }
        }
        return OptimizerScope.HIBERNATE;
    }

    /** Free text is a detail: a vendor failure to render it drops the text, not the finding. */
    private static Object optionalText(Method method, Object event) {
        if (method == null) {
            return null;
        }
        try {
            return method.invoke(event);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static Object invoke(Method method, Object target, Object... args) throws ReflectiveOperationException {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException ex) {
            throw new ReflectiveOperationException("Optimizer API invocation failed", ex.getCause());
        }
    }
}
