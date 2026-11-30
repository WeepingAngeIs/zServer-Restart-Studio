package dev.anya.restartstudio.server;

import net.minecraft.server.MinecraftServer;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.apache.logging.log4j.core.layout.PatternLayout;

import java.util.concurrent.atomic.AtomicBoolean;

/** Captures warnings/errors swallowed by vanilla save methods as well as exceptions.
 * The save window is deliberately conservative: any warning vetoes an unattended stop.
 */
public final class SaveGuard {
    private SaveGuard() { }
    public static boolean flush(MinecraftServer server) {
        LoggerContext context = (LoggerContext) LogManager.getContext(false);
        AtomicBoolean failed = new AtomicBoolean();
        AbstractAppender monitor = new AbstractAppender("RestartStudioSaveGuard", null,
                PatternLayout.createDefaultLayout(), true, Property.EMPTY_ARRAY) {
            @Override public void append(LogEvent event) {
                if (event.getLevel().isMoreSpecificThan(Level.WARN)) failed.set(true);
            }
        };
        monitor.start();
        var configuration = context.getConfiguration();
        configuration.addAppender(monitor);
        configuration.getRootLogger().addAppender(monitor, Level.WARN, null);
        context.updateLoggers();
        try {
            boolean saved = server.saveEverything(false, true, true);
            return saved && !failed.get();
        } finally {
            configuration.getRootLogger().removeAppender(monitor.getName());
            configuration.getAppenders().remove(monitor.getName());
            context.updateLoggers();
            monitor.stop();
        }
    }
}
