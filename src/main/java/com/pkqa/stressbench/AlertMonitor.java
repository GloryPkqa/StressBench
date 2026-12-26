package com.pkqa.stressbench;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;

/** Observe existing messages without changing log levels, cancelling events, accessing the world, or storing chat. */
final class AlertMonitor extends AbstractAppender implements AutoCloseable {
    private static final Pattern FLY = Pattern.compile("^(?:\\[betterguard\\] )?(sb_bot_\\d+) flagged for fly\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern AFK = Pattern.compile("^Player (sb_bot_\\d+) went AFK\\b", Pattern.CASE_INSENSITIVE);

    enum BotRole {
        WALKER,
        STATIONARY,
        UNKNOWN
    }

    enum AfkKind {
        UNAVAILABLE,
        NONE,
        STATIONARY_ONLY,
        WALKING_ONLY,
        BOTH,
        UNKNOWN_ROLE;

        static AfkKind fromCountOnly(int count) {
            return count < 0 ? UNAVAILABLE : (count == 0 ? NONE : UNKNOWN_ROLE);
        }

        static AfkKind classify(boolean available, Iterable<BotRole> observedRoles) {
            if (!available) return UNAVAILABLE;
            int walkers = 0, stationary = 0, unknown = 0;
            for (BotRole role : observedRoles) {
                if (role == BotRole.WALKER) walkers++;
                else if (role == BotRole.STATIONARY) stationary++;
                else unknown++;
            }
            if (walkers + stationary + unknown == 0) return NONE;
            if (unknown > 0) return UNKNOWN_ROLE;
            if (walkers > 0 && stationary > 0) return BOTH;
            return walkers > 0 ? WALKING_ONLY : STATIONARY_ONLY;
        }
    }

    private final Set<String> flying = new HashSet<>();
    private final Map<String, BotRole> roles = new HashMap<>();
    private final Map<String, BotRole> afk = new HashMap<>();
    private final Map<String, BotRole> everAfk = new HashMap<>();
    private volatile boolean listening;
    private Logger root;
    private int flyCount;
    private final boolean guard, essentials;

    AlertMonitor(boolean guard, boolean essentials) {
        super("StressBenchObserver", null, null, true, Property.EMPTY_ARRAY);
        this.guard = guard;
        this.essentials = essentials;
    }

    void attach() {
        if ((guard || essentials) && LogManager.getRootLogger() instanceof Logger logger) {
            start();
            logger.addAppender(this);
            root = logger;
        }
    }

    synchronized void begin(Set<String> names) {
        Map<String, BotRole> unknownRoles = new HashMap<>();
        if (names != null) {
            for (String name : names) {
                if (name != null) unknownRoles.put(name, BotRole.UNKNOWN);
            }
        }
        begin(unknownRoles);
    }

    synchronized void begin(Map<String, BotRole> botRoles) {
        this.roles.clear();
        if (botRoles != null) {
            for (var entry : botRoles.entrySet()) {
                if (entry.getKey() != null) {
                    this.roles.put(entry.getKey(), entry.getValue() != null ? entry.getValue() : BotRole.UNKNOWN);
                }
            }
        }
        listening = true;
        flyCount = 0;
        flying.clear();
        afk.clear();
    }

    synchronized void track(String name) {
        track(name, BotRole.UNKNOWN);
    }

    synchronized void track(String name, BotRole role) {
        if (name != null) {
            roles.put(name, role != null ? role : BotRole.UNKNOWN);
        }
    }

    synchronized Counts startHold() {
        Counts warmup = counts();
        flyCount = 0;
        flying.clear();
        afk.clear();
        return warmup;
    }

    synchronized int afkSeen() {
        return essentials && root != null ? everAfk.size() : -1;
    }

    synchronized AfkKind everAfkKind() {
        return AfkKind.classify(essentials && root != null, everAfk.values());
    }

    @Override public void append(LogEvent event) {
        String source = event.getLoggerName();
        if (source == null || !listening) return;
        if ((guard && source.equalsIgnoreCase("betterguard") && event.getLevel() == Level.WARN)
            || (essentials && source.equals("com.zerog.neoessentials.chat.AfkManager") && event.getLevel() == Level.INFO)) {
            observe(source, event.getLevel(), event.getMessage().getFormattedMessage());
        }
    }

    synchronized void observe(String source, Level level, String message) {
        if (message == null) return;
        if (guard && source != null && source.equalsIgnoreCase("betterguard") && level == Level.WARN) {
            var match = FLY.matcher(message);
            if (match.find() && roles.containsKey(match.group(1))) {
                flyCount++;
                flying.add(match.group(1));
            }
        } else if (essentials && "com.zerog.neoessentials.chat.AfkManager".equals(source) && level == Level.INFO) {
            var match = AFK.matcher(message);
            if (match.find()) {
                String botName = match.group(1);
                BotRole role = roles.get(botName);
                if (role != null) {
                    afk.merge(botName, role, (prev, next) -> prev != BotRole.UNKNOWN ? prev : next);
                    everAfk.merge(botName, role, (prev, next) -> prev != BotRole.UNKNOWN ? prev : next);
                }
            }
        }
    }

    record Counts(int flyEvents, int flyBots, int afkBots, AfkKind afkKind) {
        Counts {
            if (afkKind == null) {
                afkKind = AfkKind.fromCountOnly(afkBots);
            }
        }

        Counts(int flyEvents, int flyBots, int afkBots) {
            this(flyEvents, flyBots, afkBots, AfkKind.fromCountOnly(afkBots));
        }
    }

    synchronized Counts end() {
        listening = false;
        Counts snapshot = counts();
        roles.clear();
        flyCount = 0;
        flying.clear();
        afk.clear();
        return snapshot;
    }

    synchronized void resetRun() {
        end();
        everAfk.clear();
    }

    private Counts counts() {
        boolean guardAvail = guard && root != null;
        boolean afkAvail = essentials && root != null;
        return new Counts(
            guardAvail ? flyCount : -1,
            guardAvail ? flying.size() : -1,
            afkAvail ? afk.size() : -1,
            AfkKind.classify(afkAvail, afk.values())
        );
    }

    @Override public void close() {
        resetRun();
        if (root != null) root.removeAppender(this);
        root = null;
        stop();
    }
}
