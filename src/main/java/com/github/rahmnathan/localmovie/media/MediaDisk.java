package com.github.rahmnathan.localmovie.media;

import java.io.File;

import static com.github.rahmnathan.localmovie.data.MediaPath.MEDIA_ROOT_FOLDER;

/** A disk that is offline looks like one where every file was deleted. This tells the two apart. */
public final class MediaDisk {

    private MediaDisk() {
    }

    /** @return false if the media folder holding this file can't be read or is empty (nothing mounted) */
    public static boolean isReachable(File file) {
        String path = file.getAbsolutePath();
        int rootIndex = path.indexOf(MEDIA_ROOT_FOLDER);
        File folder = rootIndex < 0 ? file.getAbsoluteFile().getParentFile() : new File(path.substring(0, rootIndex + MEDIA_ROOT_FOLDER.length()));
        String[] content = folder.list();
        return content != null && content.length > 0;
    }
}
