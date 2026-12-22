package com.github.rahmnathan.localmovie.media.event.files;

import com.github.rahmnathan.localmovie.media.event.MediaJobArtifacts;
import org.apache.commons.io.monitor.FileAlterationListener;
import org.apache.commons.io.monitor.FileAlterationMonitor;
import org.apache.commons.io.monitor.FileAlterationObserver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.nio.file.WatchEvent;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static java.nio.file.StandardWatchEventKinds.ENTRY_CREATE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_DELETE;

public class DirectoryMonitorListener implements FileAlterationListener {
    private final Logger logger = LoggerFactory.getLogger(DirectoryMonitorListener.class);
    private final Set<DirectoryMonitorObserver> observers;
    private final FileAlterationMonitor monitor;

    public DirectoryMonitorListener(FileAlterationMonitor monitor, Set<DirectoryMonitorObserver> observers) {
        this.monitor = monitor;
        this.observers = observers;
    }

    @Override
    public void onStart(FileAlterationObserver fileAlterationObserver) {
        // no-op
    }

    @Override
    public void onDirectoryCreate(File file) {
        if (MediaJobArtifacts.isSubtitleSyncArtifact(file)) {
            logger.debug("Ignoring background media job artifact directory {}", file);
            return;
        }

        notifyObservers(ENTRY_CREATE, file);
        FileAlterationObserver observer = new FileAlterationObserver(file);
        observer.addListener(this);
        monitor.addObserver(observer);
    }

    @Override
    public void onDirectoryChange(File file) {
        // no-op
    }

    @Override
    public void onDirectoryDelete(File file) {
        if (MediaJobArtifacts.isSubtitleSyncArtifact(file)) {
            logger.debug("Ignoring background media job artifact directory deletion {}", file);
            return;
        }

        notifyObservers(ENTRY_DELETE, file);
    }

    @Override
    public void onFileCreate(File file) {
        if (MediaJobArtifacts.isSubtitleSyncArtifact(file)) {
            logger.debug("Ignoring background media job artifact file {}", file);
            return;
        }

        notifyObservers(ENTRY_CREATE, file);
    }

    @Override
    public void onFileChange(File file) {
        // no-op
    }

    @Override
    public void onFileDelete(File file) {
        if (MediaJobArtifacts.isSubtitleSyncArtifact(file)) {
            logger.debug("Ignoring background media job artifact file deletion {}", file);
            return;
        }

        notifyObservers(ENTRY_DELETE, file);
    }

    @Override
    public void onStop(FileAlterationObserver fileAlterationObserver) {
        // no-op
    }

    private void notifyObservers(WatchEvent.Kind event, File file) {
        logger.info("Detected media event {} at path {}", event, file);
        observers.forEach(observer -> CompletableFuture.runAsync(() -> {
            try {
                observer.directoryModified(event, file);
            } catch (Exception e) {
                // Nobody looks at the future, so this is the only place a failure can be reported.
                logger.error("Failed to handle media event {} at path {}", event, file, e);
            }
        }));
    }
}
