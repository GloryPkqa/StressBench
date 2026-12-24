package com.pkqa.stressbench;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;

/** Observe existing messages without changing log levels, cancelling events, or storing chat. */
final class AlertMonitor extends AbstractAppender implements AutoCloseable {
    private static final Pattern FLY = Pattern.compile("^(?:\\[betterguard\\] )?(sb_bot_\\d+) flagged for fly\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern AFK = Pattern.compile("^Player (sb_bot_\\d+) went AFK\\b", Pattern.CASE_INSENSITIVE);
    private final Set<String> flying = new HashSet<>(), afk = new HashSet<>();
    private final Set<String> names = new HashSet<>(), everAfk = new HashSet<>();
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
        this.names.clear();
        this.names.addAll(names);
        listening = true;
        flyCount = 0;
        flying.clear();
        afk.clear();
    }

    synchronized void track(String name) {
        names.add(name);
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

    @Override public void append(LogEvent event) {
        String source = event.getLoggerName();
        if (source == null || !listening) return;
        if ((guard && source.equalsIgnoreCase("betterguard") && event.getLevel() == Level.WARN)
            || (essentials && source.equals("com.zerog.neoessentials.chat.AfkManager") && event.getLevel() == Level.INFO)) {
            observe(source, event.getLevel(), event.getMessage().getFormattedMessage());
        }
    }

    synchronized void observe(String source, Level level, String message) {
        if (guard && source.equalsIgnoreCase("betterguard") && level == Level.WARN) {
            var match = FLY.matcher(message);
            if (match.find() && names.contains(match.group(1))) {
                flyCount++;
                flying.add(match.group(1));
            }
        } else if (essentials && source.equals("com.zerog.neoessentials.chat.AfkManager") && level == Level.INFO) {
            var match = AFK.matcher(message);
            if (match.find() && names.contains(match.group(1))) {
                afk.add(match.group(1));
                everAfk.add(match.group(1));
            }
        }
    }

    record Counts(int flyEvents, int flyBots, int afkBots) {}

    synchronized Counts end() {
        listening = false;
        names.clear();
        return counts();
    }

    private Counts counts() {
        return new Counts(guard && root != null ? flyCount : -1, guard && root != null ? flying.size() : -1,
            essentials && root != null ? afk.size() : -1);
    }

    @Override public void close() {
        end();
        if (root != null) root.removeAppender(this);
        root = null;
        stop();
    }
}
