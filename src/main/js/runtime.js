/**
 * Format duration in seconds to human-readable format (e.g., "1h 42m" or "45m")
 */
export const formatRuntime = (seconds) => {
    if (!seconds || seconds <= 0) return null;

    const hours = Math.floor(seconds / 3600);
    const minutes = Math.floor((seconds % 3600) / 60);

    if (hours > 0) {
        return `${hours}h ${minutes}m`;
    }
    return `${minutes}m`;
};

/**
 * Runtime in seconds: OMDb runtime when known, otherwise the duration the player reported on a past view.
 */
export const getRuntimeSeconds = (mediaFile) => {
    const minutes = mediaFile?.media?.runtimeMinutes;
    if (minutes && minutes > 0) return minutes * 60;
    const views = mediaFile?.mediaViews;
    return views?.length > 0 ? views[0]?.duration || null : null;
};
