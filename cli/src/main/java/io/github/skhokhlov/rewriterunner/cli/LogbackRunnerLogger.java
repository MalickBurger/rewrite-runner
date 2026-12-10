package io.github.skhokhlov.rewriterunner.cli;

import io.github.skhokhlov.rewriterunner.RunnerLogger;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LogbackRunnerLogger implements RunnerLogger {
    private final boolean showInfo;
    private final boolean showDebug;
    private final Logger log = LoggerFactory.getLogger("io.github.skhokhlov.rewriterunner");

    public LogbackRunnerLogger(boolean showInfo, boolean showDebug) {
        this.showInfo = showInfo;
        this.showDebug = showDebug;
    }

    @Override
    public void lifecycle(String message) {
        log.info(message);
    }

    @Override
    public void info(String message) {
        if (showInfo || showDebug) {
            log.info(message);
        }
    }

    @Override
    public void debug(String message) {
        if (showDebug) {
            log.debug(message);
        }
    }

    @Override
    public void warn(String message) {
        log.warn(message);
    }

    @Override
    public void error(String message, @Nullable Throwable cause) {
        if (cause != null) {
            log.error(message, cause);
        } else {
            log.error(message);
        }
    }
}
