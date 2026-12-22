import React, { useMemo, useState } from 'react';
import { LazyLoadImage } from 'react-lazy-load-image-component';
import { buildPosterUri } from './Media.jsx';

/**
 * Clear all history for the current user.
 */
const clearAllHistory = async () => {
    const response = await fetch('/localmovie/v1/media/history', {
        method: 'DELETE'
    });
    return response.ok;
};

/**
 * Remove a single item from history.
 */
const removeFromHistory = async (mediaFileId) => {
    const response = await fetch(`/localmovie/v1/media/${encodeURIComponent(mediaFileId)}/history`, {
        method: 'DELETE'
    });
    return response.ok;
};

/**
 * Groups history items by series for a "Continue Watching" experience.
 * Episodes are grouped under their series, movies remain standalone.
 */
const groupHistoryItems = (mediaList) => {
    const groups = new Map();

    for (const mediaFile of mediaList) {
        const seriesInfo = getSeriesInfo(mediaFile);

        if (seriesInfo) {
            // This is an episode - group by series
            const existing = groups.get(seriesInfo.seriesId);
            if (!existing) {
                // First episode of this series we've seen (most recent due to sort order)
                groups.set(seriesInfo.seriesId, {
                    id: seriesInfo.seriesId,
                    title: seriesInfo.seriesTitle,
                    posterId: seriesInfo.seriesId, // Use series ID for poster
                    isSeries: true,
                    mostRecentEpisode: mediaFile,
                    seasonNumber: seriesInfo.seasonNumber,
                    episodeNumber: mediaFile.media?.number,
                    episodeTitle: mediaFile.media?.title
                });
            }
            // Keep only the first (most recent) episode per series
        } else {
            // Standalone movie or video
            groups.set(mediaFile.mediaFileId, {
                id: mediaFile.mediaFileId,
                title: mediaFile.media?.title || mediaFile.fileName,
                posterId: mediaFile.mediaFileId,
                isSeries: false,
                movie: mediaFile
            });
        }
    }

    return Array.from(groups.values());
};

/**
 * Extract series info from a media file using the parent chain.
 * Returns null if not an episode.
 */
const getSeriesInfo = (mediaFile) => {
    const parent = mediaFile.parent;
    if (!parent) return null;

    // For episodes: parent is season, parent.parent is series
    if (parent.mediaFileType === 'SEASON') {
        const season = parent;
        const series = season.parent;

        return {
            seriesId: series?.mediaFileId || season.mediaFileId,
            seriesTitle: series?.title || season.title || 'Unknown Series',
            seasonNumber: season.number
        };
    }

    // Direct child of series (no season folder)
    if (parent.mediaFileType === 'SERIES') {
        return {
            seriesId: parent.mediaFileId,
            seriesTitle: parent.title || 'Unknown Series',
            seasonNumber: null
        };
    }

    return null;
};

/**
 * Format milliseconds to human-readable duration.
 */
const formatDuration = (millis) => {
    if (!millis || millis <= 0) return null;

    const totalSeconds = Math.floor(millis / 1000);
    const hours = Math.floor(totalSeconds / 3600);
    const minutes = Math.floor((totalSeconds % 3600) / 60);

    if (hours > 0) {
        return `${hours}h ${minutes}m`;
    }
    return `${minutes}m`;
};

/**
 * Get the resume position from mediaViews in milliseconds.
 * Position is stored in seconds, so we convert to milliseconds for display.
 */
const getResumePosition = (mediaFile) => {
    const views = mediaFile.mediaViews;
    if (!views || views.length === 0) return null;

    // Get the most recent view with position > 0
    const view = views[0];
    if (view && view.position > 0) {
        return view.position * 1000;  // Convert seconds to milliseconds
    }
    return null;
};

const HistoryCard = ({ group, playMedia, onRemove }) => {
    const mediaFile = group.mostRecentEpisode || group.movie;
    const resumePosition = getResumePosition(mediaFile);
    const resumeText = formatDuration(resumePosition);

    const handleClick = () => {
        playMedia(mediaFile, resumePosition > 0);
    };

    const handleKeyPress = (event) => {
        if (event.key === 'Enter' || event.key === ' ') {
            event.preventDefault();
            handleClick();
        }
    };

    const handleRemove = async (e) => {
        e.stopPropagation();
        const success = await removeFromHistory(mediaFile.mediaFileId);
        if (success && onRemove) {
            onRemove(group.id);
        }
    };

    // Build episode info text
    let episodeText = '';
    if (group.isSeries && group.mostRecentEpisode) {
        const parts = [];
        if (group.seasonNumber) parts.push(`S${group.seasonNumber}`);
        if (group.episodeNumber) parts.push(`E${group.episodeNumber}`);
        if (parts.length > 0) episodeText += parts.join(' ');
        if (group.episodeTitle) {
            if (episodeText) episodeText += ' · ';
            episodeText += group.episodeTitle;
        }
    }

    return (
        <div
            className="history-card"
            onClick={handleClick}
            onKeyPress={handleKeyPress}
            tabIndex={0}
            role="button"
            aria-label={`Continue watching ${group.title}${episodeText ? `: ${episodeText}` : ''}`}
        >
            <button
                className="history-card__remove-btn"
                onClick={handleRemove}
                aria-label="Remove from history"
                title="Remove from history"
            >
                ✕
            </button>
            <div className="history-card__poster">
                <LazyLoadImage
                    onError={(e) => { e.target.onerror = null; e.target.src = "noPicture.gif"; }}
                    src={buildPosterUri(group.posterId)}
                    alt={`${group.title} poster`}
                    effect="opacity"
                    threshold={100}
                />
            </div>

            <div className="history-card__content">
                <h3 className="history-card__title">{group.title}</h3>

                {episodeText && (
                    <p className="history-card__episode">{episodeText}</p>
                )}

                {resumeText ? (
                    <p className="history-card__resume">Resume at {resumeText}</p>
                ) : group.isSeries && (
                    <p className="history-card__resume">Up next</p>
                )}
            </div>

            <button
                className="history-card__play-btn"
                onClick={(e) => { e.stopPropagation(); handleClick(); }}
                aria-label="Continue watching"
            >
                <span className="history-card__play-icon">▶</span>
            </button>
        </div>
    );
};

export const HistoryList = ({ media, playMedia, onRefresh }) => {
    const groupedHistory = useMemo(() => groupHistoryItems(media), [media]);
    const [removedIds, setRemovedIds] = useState(new Set());
    const [isClearing, setIsClearing] = useState(false);

    const handleRemove = (id) => {
        setRemovedIds(prev => new Set([...prev, id]));
    };

    const handleClearAll = async () => {
        if (!window.confirm('Clear all viewing history? This cannot be undone.')) return;

        setIsClearing(true);
        const success = await clearAllHistory();
        setIsClearing(false);

        if (success && onRefresh) {
            onRefresh();
        }
    };

    const visibleHistory = groupedHistory.filter(g => !removedIds.has(g.id));

    if (visibleHistory.length === 0) {
        return (
            <div className="empty-state" role="status">
                <h2>Nothing to continue</h2>
                <p>Movies and shows you haven't finished will appear here.</p>
            </div>
        );
    }

    return (
        <main className="history-list" aria-label="Continue watching">
            <div className="history-list__header">
                <h2 className="history-list__heading">Continue Watching</h2>
                <button
                    className="history-list__clear-btn"
                    onClick={handleClearAll}
                    disabled={isClearing}
                    aria-label="Clear all history"
                >
                    {isClearing ? 'Clearing...' : 'Clear All'}
                </button>
            </div>
            <div className="history-list__items" role="list">
                {visibleHistory.map(group => (
                    <HistoryCard
                        key={group.id}
                        group={group}
                        playMedia={playMedia}
                        onRemove={handleRemove}
                    />
                ))}
            </div>
        </main>
    );
};
